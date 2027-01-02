package local.y700.sensevoice

import android.content.Context
import android.media.MediaMetadata as Meta
import android.media.session.PlaybackState
import android.os.SystemClock
import java.util.concurrent.*
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject

internal class BoxLyrics(private val c:Context,private val socket:()->WebSocket?){
    private val clock=Executors.newSingleThreadScheduledExecutor()
    private val fetcher=Executors.newSingleThreadExecutor()
    private val client=OkHttpClient.Builder().followRedirects(false).build()
    @Volatile private var track:LyricTrack?=null
    @Volatile private var rows:List<LyricLine> = emptyList()
    private var last=""
    private var job:Future<*>?=null
    init {clock.scheduleWithFixedDelay({runCatching{tick()}},0,200,TimeUnit.MILLISECONDS)}
    private fun tick(){
        val ws=socket()
        val session=if(ws!=null && BoxBridge.boxSelected(c)) MelonController.session(c) else null
        val state=session?.playbackState
        val meta=session?.metadata
        if(ws==null || meta==null || state==null || state.state!=PlaybackState.STATE_PLAYING){
            if(last.isNotEmpty())ws?.send("{\"lyrics\":[]}")
            last=""
            if(session==null){track=null;rows=emptyList();job?.cancel(true)}
            return
        }
        val t=LyricTrack(meta.getString(Meta.METADATA_KEY_TITLE).orEmpty(),
            meta.getString(Meta.METADATA_KEY_ARTIST).orEmpty(),meta.getString(Meta.METADATA_KEY_ALBUM).orEmpty(),
            meta.getLong(Meta.METADATA_KEY_DURATION),meta.getString(Meta.METADATA_KEY_MEDIA_ID).orEmpty())
        if(t!=track){
            track=t;rows=emptyList();last=""
            job?.cancel(true)
            job=fetcher.submit {
                val active={track==t && socket()===ws && !Thread.currentThread().isInterrupted}
                val disk=runCatching{LyricsDiskCache.get(c,t)}.getOrNull()
                if(disk!=null){
                    if(active()) rows=if(disk.instrumental) emptyList() else disk.lines
                    return@submit
                }
                val provider=LyricProviders({url,ms->
                    val request=Request.Builder().url(url).header("User-Agent","AriyaBOX/0.1").build()
                    check(request.url.isHttps)
                    val call=client.newCall(request)
                    call.timeout().timeout(ms,TimeUnit.MILLISECONDS)
                    call.execute().use {response->
                        if(response.code==404||response.code==204)return@use null
                        if(!response.isSuccessful)throw LyricProviders.HttpFailure(response.code)
                        LyricProviders.Reply(response.peekBody(2000000L).string(),
                            response.header("X-Match-Track-Id"),response.header("X-Match-Score")?.toDoubleOrNull())
                    }
                },{SystemClock.elapsedRealtime()},active,parallelFirstTwo=true)
                val found=provider.lookup(t)
                if(found.lines.isNotEmpty()||found.instrumental){
                    LyricsDiskCache.put(c,t,found.lines,found.instrumental,found.source?.name?:"TRACK_TITLE")
                }
                if(active()) rows=if(found.instrumental) emptyList() else found.lines
            }
        }
        val position=LyricLogic.position(state.position,state.lastPositionUpdateTime,SystemClock.elapsedRealtime(),
            state.playbackSpeed,t.duration)
        val lines=rows
        val window=if(lines.isEmpty()) listOf("",t.title,t.artist)
            else LyricLogic.windowWithInterlude(lines,(position-250L).coerceAtLeast(0L)).subList(1,4)
        val message=JSONObject().put("lyrics",JSONArray(window.map{it.take(140)})).toString()
        if(message!=last && ws.send(message)) last=message
    }
    fun close(){track=null;clock.shutdownNow();job?.cancel(true);client.dispatcher.cancelAll();fetcher.shutdownNow()}
}
