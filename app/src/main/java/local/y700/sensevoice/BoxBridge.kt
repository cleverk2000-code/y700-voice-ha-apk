package local.y700.sensevoice

import android.content.Context
import android.media.MediaRouter
import android.media.session.MediaController
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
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
    private val http=OkHttpClient.Builder().pingInterval(15,TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    private val settings=prefs(c)
    private val info by lazy { GroqInformation(c,child=true) }
    private var detector:SherpaWakeDetector?=null
    private var voice:VoiceTtsRouter?=null
    private var player:MelonController?=null
    @Volatile private var socket:WebSocket?=null
    @Volatile private var closed=false
    private var config=""
    private var cooldown=0L

    init { pool.scheduleWithFixedDelay({ runCatching { maintain() } },0,5,TimeUnit.SECONDS) }
    private fun maintain() {
        val url=settings.getString("box_url","").orEmpty()
        val token=settings.getString("box_token","").orEmpty()
        if(config!=url+token){
            config=url+token
            socket?.cancel()
            socket=null
        }
        if(closed || socket!=null || !url.startsWith("wss://") || token.length<32) return
        val req=Request.Builder().url(url).header("Authorization","Bearer "+token).build()
        socket=http.newWebSocket(req,object:WebSocketListener(){
            override fun onFailure(ws:WebSocket,t:Throwable,response:Response?){ if(socket===ws) socket=null }
            override fun onClosing(ws:WebSocket,code:Int,reason:String){ ws.close(1000,null); if(socket===ws) socket=null }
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
                                detector?.reset()
                                say(ws,"네, 무엇을 도와드릴까요?")
                            }
                            2 -> {
                                val answer=runCatching { ask(ws,data.copyOfRange(1,data.size)) }
                                    .getOrDefault("잘 듣지 못했어요. 한 번 더 말해 줄래요?")
                                if(socket===ws) say(ws,answer)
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
    private fun ask(ws:WebSocket,wav:ByteArray):String {
        if(!settings.getBoolean("voice_groq_enabled",true)) return "태블릿에서 일반 질문을 켜 주세요."
        val key=GroqKeyVault.get(c) ?: return "태블릿에 그록 키를 등록해 주세요."
        val form=MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model","whisper-large-v3-turbo")
            .addFormDataPart("language","ko")
            .addFormDataPart("file","question.wav",wav.toRequestBody("audio/wav".toMediaType())).build()
        val request=Request.Builder().url("https://api.groq.com/openai/v1/audio/transcriptions")
            .header("Authorization","Bearer "+key).post(form).build()
        val text=http.newCall(request).execute().use {
            check(it.isSuccessful)
            JSONObject(checkNotNull(it.body).string()).getString("text").trim().take(300)
        }
        check(text.isNotBlank() && ws===socket)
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
        val q=InfoQuestionRouter.parse(text){false} ?: InfoQuestion(InfoKind.GENERAL)
        return info.answer(q,text,{_,_->},{socket===ws}).text
    }
    fun close(){
        closed=true
        socket?.cancel()
        socket=null
        http.dispatcher.cancelAll()
        pool.execute { detector?.close(); voice?.close(); player?.close() }
        pool.shutdown()
    }
    companion object {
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
