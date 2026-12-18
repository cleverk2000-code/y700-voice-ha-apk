package local.y700.sensevoice

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Slideshow-owned temporary queue. Melon's saved lists are never overwritten. */
internal object MelonThemeQueue {
    private data class State(val context:Context,val tracks:List<ThemeTrack>,val label:String,var index:Int=0,
        var position:Long=-1,var duration:Long=0,var observed:Long=0,var playing:Boolean=false,var identity:String="")
    private val lock=Any()
    private val executor=Executors.newSingleThreadScheduledExecutor{r->Thread(r,"melon-theme-queue").apply{isDaemon=true}}
    private var state:State?=null
    private var timer:ScheduledFuture<*>?=null
    private var generation=0L
    private var moving=false
    private var voiceBusy=0
    fun beginVoice(){synchronized(lock){voiceBusy++}}
    fun finishVoice(){synchronized(lock){voiceBusy=(voiceBusy-1).coerceAtLeast(0)}}
    fun clear(){synchronized(lock){generation++;state=null;moving=false;timer?.cancel(false);timer=null}}
    fun start(c:Context,tracks:List<ThemeTrack>,label:String){
        clear()
        if(tracks.size<2)return
        synchronized(lock){
            state=State(c.applicationContext,tracks,label)
            timer=executor.scheduleWithFixedDelay({runCatching{tick()}.onFailure{Log.w(MelonBackground.TAG,"theme queue tick failed",it)}},0,700,TimeUnit.MILLISECONDS)
        }
        Log.i(MelonBackground.TAG,"THEME_QUEUE_STARTED count="+tracks.size+" label="+label)
    }
    private fun position(s:MediaController):Long{
        val p=s.playbackState?:return -1
        return if(p.state==PlaybackState.STATE_PLAYING&&p.position>=0&&p.playbackSpeed>0f)
            p.position+(if(p.lastPositionUpdateTime>0L) ((SystemClock.elapsedRealtime()-p.lastPositionUpdateTime).coerceAtLeast(0L)*p.playbackSpeed).toLong() else 0L)
        else p.position
    }
    private fun matches(track:ThemeTrack,s:MediaController)=MelonBackground.matches(track,s)
    private fun identity(s:MediaController):String=s.metadata?.let{m->
        listOf(MediaMetadata.METADATA_KEY_MEDIA_ID,MediaMetadata.METADATA_KEY_ALBUM,MediaMetadata.METADATA_KEY_TITLE,MediaMetadata.METADATA_KEY_ARTIST)
            .joinToString("|"){m.getString(it).orEmpty()}
    }.orEmpty()
    private fun reset(s:State){s.position=-1;s.duration=0;s.observed=0;s.playing=false;s.identity=""}
    fun move(delta:Int,alive:()->Boolean,timeout:Long,automatic:Boolean=false):MusicReply?{
        val work=synchronized(lock){
            val q=state?:return null
            if(moving||automatic&&voiceBusy>0)return MusicReply("곡 전환 중입니다.",false)
            val index=q.index+delta
            if(index !in q.tracks.indices){
                if(automatic){clear();MelonController.session(q.context)?.transportControls?.pause()}
                return MusicReply(if(delta>0)"재생목록의 마지막 곡입니다." else "재생목록의 첫 곡입니다.",false)
            }
            moving=true
            Triple(q,index,generation)
        }
        val(q,index,token)=work
        val target=q.tracks[index]
        val result=try{
            MelonBackground.requestTrack(q.context,target,{alive()&&synchronized(lock){generation==token&&(!automatic||voiceBusy==0)}},maxOf(timeout,12500L))
        }catch(_:Exception){MelonBackground.Result(false,"exception")}
        synchronized(lock){
            if(generation!=token)return MusicReply("재생목록이 변경되었습니다.",false)
            moving=false
            if(result.ok){q.index=index;reset(q)}
            else if(automatic){clear();MelonController.session(q.context)?.transportControls?.pause()}
        }
        if(result.ok){
            Log.i(MelonBackground.TAG,"THEME_QUEUE_MOVED index="+index+" auto="+automatic+" title="+target.title+" artist="+target.artist)
            return MusicReply(target.artist+"의 "+target.title+"을 재생합니다.")
        }
        Log.w(MelonBackground.TAG,"THEME_QUEUE_MOVE_FAILED index="+index+" reason="+result.reason)
        return MusicReply("목록의 다음 곡 재생을 확인하지 못했습니다.",false)
    }
    private fun tick(){
        val advance=synchronized(lock){
            val q=state?:return
            if(moving||voiceBusy>0)return
            val s=MelonController.session(q.context)?:return
            val now=SystemClock.elapsedRealtime()
            val match=matches(q.tracks[q.index],s)
            val p=s.playbackState?.state?:0
            val pos=position(s)
            val dur=s.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?:0
            val playing=p==PlaybackState.STATE_PLAYING
            val stopped=p==PlaybackState.STATE_STOPPED||p==PlaybackState.STATE_NONE
            val transient=p==PlaybackState.STATE_BUFFERING||p==PlaybackState.STATE_CONNECTING||s.metadata==null
            val nowIdentity=identity(s)
            val changed=ThemeSearchLogic.trackChanged(match,q.identity,nowIdentity)
            val elapsed=now-q.observed
            // Melon briefly replaces or clears its state while crossing a track boundary.
            // Preserve the last confirmed playing sample rather than replacing it with a gap.
            if(transient&&q.playing&&elapsed<=4000L)return
            val ended=ThemeSearchLogic.naturalEnd(q.position,q.duration,elapsed,q.playing,!changed,pos,playing,stopped)
            if(ended){
                Log.i(MelonBackground.TAG,"THEME_OBSERVED_END index="+q.index+" changed="+changed+" pos="+q.position+" duration="+q.duration)
                true
            }else if(changed){clear();false}
            else{
                if(stopped&&q.observed>0&&!q.playing){clear();return}
                if(playing&&pos>=0&&dur>0){q.position=pos;q.duration=dur;q.observed=now;q.playing=true;q.identity=nowIdentity}
                else if(p==PlaybackState.STATE_PAUSED&&elapsed<=4000L&&q.position>=q.duration-2200L&&q.duration>0){
                    // A pause does not advance; a subsequent native track change can still prove the end.
                }else{q.playing=false;q.position=pos;q.duration=dur;q.observed=now}
                false
            }
        }
        if(advance)move(1,{true},12500L,true)
    }
    fun status():String=synchronized(lock){state?.let{"count="+it.tracks.size+" index="+it.index+" title="+it.tracks[it.index].title}?: "inactive"}
    // Only called by the existing DUMP-protected fixed diagnostic receiver.
    fun seekNearEndForTest():Boolean=synchronized(lock){
        val q=state?:return false
        val s=MelonController.session(q.context)?:return false
        val dur=s.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?:0
        if(!matches(q.tracks[q.index],s)||dur<10000L||s.playbackState?.state!=PlaybackState.STATE_PLAYING||
            ((s.playbackState?.actions?:0L) and PlaybackState.ACTION_SEEK_TO)==0L)return false
        s.transportControls.seekTo(dur-3500L)
        true
    }
}
