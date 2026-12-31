package local.y700.sensevoice

import android.content.Context
import android.media.MediaRouter
import android.media.session.MediaController
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// Opt-in client only. No listening port or Groq credentials on the box.
internal class BoxBridge(private val c:Context) {
    private val pool=Executors.newSingleThreadScheduledExecutor()
    private val watchdog=Executors.newSingleThreadScheduledExecutor()
    private var retryAt=0L
    private var retrySeconds=1
    private val http=OkHttpClient.Builder().pingInterval(5,TimeUnit.SECONDS)
        .connectTimeout(4,TimeUnit.SECONDS).readTimeout(7,TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    private val settings=prefs(c)
    private val info by lazy { GroqInformation(c,child=true) }
    private var detector:SherpaWakeDetector?=null
    private var voice:VoiceTtsRouter?=null
    private var player:MelonController?=null
    @Volatile private var socket:WebSocket?=null
    @Volatile private var closed=false
    private var config=""
    private val lyrics=BoxLyrics(c){socket}
    private var speech:BoxSpeech?=null
    private var cooldown=0L

    init { watchdog.scheduleWithFixedDelay({ runCatching { maintain() } },0,1,TimeUnit.SECONDS) }
    @Synchronized private fun disconnected(ws:WebSocket) {
        if(socket!==ws || closed) return
        socket=null;connected=false
        retryAt=android.os.SystemClock.elapsedRealtime()+retrySeconds*1000L
        retrySeconds=(retrySeconds*2).coerceAtMost(15)
        pool.execute { speech?.close();speech=null;detector?.reset() }
    }
    @Synchronized private fun opened(ws:WebSocket) {
        if(closed || socket!==ws) ws.cancel() else {connected=true;retrySeconds=1}
    }
    @Synchronized
    private fun maintain() {
        val url=settings.getString("box_url","").orEmpty()
        val token=settings.getString("box_token","").orEmpty()
        if(config!=url+token){
            config=url+token
            retryAt=0L;retrySeconds=1
            socket?.cancel()
            socket=null;connected=false
        }
        if(closed || socket!=null || !url.startsWith("wss://") || token.length<32) return
        if(android.os.SystemClock.elapsedRealtime()<retryAt) return
        val req=Request.Builder().url(url).header("Authorization","Bearer "+token).build()
        socket=http.newWebSocket(req,object:WebSocketListener(){
            override fun onOpen(ws:WebSocket,response:Response){opened(ws)}
            override fun onClosed(ws:WebSocket,code:Int,reason:String){disconnected(ws)}
            override fun onFailure(ws:WebSocket,t:Throwable,response:Response?){ disconnected(ws) }
            override fun onClosing(ws:WebSocket,code:Int,reason:String){ ws.close(1000,null); disconnected(ws) }
            override fun onMessage(ws:WebSocket,bytes:ByteString){
                if(closed || bytes.size !in 1..400001) return
                val received=android.os.SystemClock.elapsedRealtime()
                pool.execute {
                    if(socket!==ws || closed) return@execute
                    runCatching {
                        val data=bytes.toByteArray()
                        when(data[0].toInt()){
                            0 -> if(received>=cooldown && android.os.SystemClock.elapsedRealtime()-received<600){
                                val wake=detector ?: SherpaWakeDetector(c,"아리야",settings.getInt(WakeTuning.SENSITIVITY,50)).also{detector=it}
                                val buf=ByteBuffer.wrap(data,1,data.size-1).order(ByteOrder.LITTLE_ENDIAN)
                                while(buf.remaining()>=640){
                                    if(wake.detect(ShortArray(320){buf.short})){
                                        wake.reset()
                                        cooldown=received+2400
                                        ws.send("wake")
                                        break
                                    }
                                }
                            }
                            1 -> {
                                speech?.close();speech=null
                                detector?.reset()
                                say(ws,"네, 무엇을 도와드릴까요?")
                            }
                            3 -> {
                                val mic=speech ?: BoxSpeech(c){ words ->
                                    ws.send(JSONObject().put("partial",words).toString())
                                }.also{speech=it}
                                mic.feed(data)
                            }
                            4 -> {speech?.close();speech=null}
                            2 -> {
                                val answer=runCatching { ask(ws) }
                                    .getOrDefault("잘 듣지 못했어요. 한 번 더 말해 줄래요?")
                                if(socket===ws){ws.send(JSONObject().put("answer",answer).toString());say(ws,answer)}
                            }
                        }
                    }.onFailure { ws.send("error") }
                }
            }
        })
    }
    private fun say(ws:WebSocket,text:String) {
        val engine=voice ?: VoiceTtsRouter(c).also{voice=it}
        val file=File.createTempFile("box-",".wav",c.cacheDir)
        try {
            check(engine.awaitReady(5000) && engine.synthesize(text,file))
            check(file.length() in 44L..8000000L)
            check(ws.send(file.readBytes().toByteString()))
        } finally { file.delete() }
    }
    private fun ask(ws:WebSocket):String {
        val mic=checkNotNull(speech)
        speech=null
        val text=mic.finish()
        check(text.isNotBlank() && ws===socket)
        ws.send(JSONObject().put("question",text).toString())
        val music=MusicRouter.parse(text)
        if(music!=null) {
            if(!MelonController.enabled(c)) return "태블릿에서 멜론을 켜 주세요."
            val m=player ?: MelonController(c).also{player=it}
            val hit=if(music.action==MusicAction.SEARCH) m.boxMatch(music.query){socket===ws} else null
            ws.send(JSONObject().put("action",music.action.name).put("track",hit ?: JSONObject.NULL).toString())
            
            if(music.action !in setOf(MusicAction.SEARCH,MusicAction.PLAY,MusicAction.PAUSE,MusicAction.STOP,MusicAction.NEXT,MusicAction.PREVIOUS))
                return "노래 제목을 말해 주세요."
            if(music.action==MusicAction.SEARCH && hit==null) return "가수와 제목을 같이 말해 줄래요?"
            check(socket===ws)
            if(!selectSpeaker(c,true)) return "멜론에서 아리야 박스 스피커를 먼저 선택해 주세요."
            val alive={socket===ws && boxSelected(c)}
            check(alive())
            val result=if(hit!=null) m.playBoxMatch(hit,alive) else m.execute(music,alive=alive)
            return result.text.ifBlank { if(result.ok) "알겠어요." else "재생하지 못했어요." }
        }
        if(!settings.getBoolean("voice_groq_enabled",true)) return "태블릿에서 일반 질문을 켜 주세요."
        val q=InfoQuestionRouter.parse(text){false} ?: InfoQuestion(InfoKind.GENERAL)
        return info.answer(q,text,{_,_->},{socket===ws}).text
    }
    @Synchronized fun close(){
        closed=true
        watchdog.shutdownNow()
        socket?.cancel()
        socket=null;connected=false
        lyrics.close()
        http.dispatcher.cancelAll()
        pool.execute { speech?.close(); detector?.close(); voice?.close(); player?.close() }
        pool.shutdown()
    }
    companion object {
        @Volatile var connected=false
            private set
        // Only use an exact, enabled Android route. A DLNA-only controller may not
        // publish one; in that case do not silently play on the local speaker.
        fun selectSpeaker(c:Context,box:Boolean):Boolean {
            if(!box && !boxSelected(c)) return true
            if(box && boxSelected(c)) return true
            if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()) return false
            val selected=java.util.concurrent.FutureTask<Boolean> {
                val router=c.getSystemService(MediaRouter::class.java) ?: return@FutureTask false
                val type=MediaRouter.ROUTE_TYPE_LIVE_AUDIO
                val route=(0 until router.routeCount).map { router.getRouteAt(it) }.singleOrNull {
                    it.isEnabled && (it.supportedTypes and type)!=0 &&
                        (if(box) it.name.toString()=="Ariya BOX" else it.name.toString().contains("Edifier",true))
                } ?: return@FutureTask false
                router.selectRoute(type,route)
                true
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post(selected)
            if(!runCatching { selected.get(1,TimeUnit.SECONDS) }.getOrDefault(false)){
                selected.cancel(false)
                return false
            }
            repeat(15){
                val current=c.getSystemService(MediaRouter::class.java)?.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO)
                if(box && boxSelected(c)) return true
                if(!box && current?.name.toString().contains("Edifier",true) &&
                    MelonController.session(c)?.playbackInfo?.playbackType==MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL) return true
                Thread.sleep(100)
            }
            return false
        }
        fun boxSelected(c:Context):Boolean {
            val active=MelonController.session(c)?.playbackInfo ?: return false
            if(active.playbackType!=MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) return false
            val route=c.getSystemService(MediaRouter::class.java)?.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO)
            return route?.name?.toString()=="Ariya BOX"
        }
    }
}
