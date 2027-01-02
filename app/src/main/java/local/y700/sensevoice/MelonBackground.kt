package local.y700.sensevoice

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.SystemClock
import android.util.Log

/** No Activity launch or simulated touch. Only Melon's already authorized media session. */
internal object MelonBackground{
    const val TAG="Y700Melon"
    data class Result(val ok:Boolean,val reason:String)
    data class Snapshot(val title:String,val artist:String,val state:Int,val position:Long,val speed:Float,val updated:Long)
    fun snapshot(s:MediaController?):Snapshot{
        val m=s?.metadata;val p=s?.playbackState
        return Snapshot(m?.getString(MediaMetadata.METADATA_KEY_TITLE)?:m?.description?.title?.toString().orEmpty(),
            m?.getString(MediaMetadata.METADATA_KEY_ARTIST)?:m?.description?.subtitle?.toString().orEmpty(),
            p?.state?:0,p?.position?:-1,p?.playbackSpeed?:0f,p?.lastPositionUpdateTime?:0)
    }
    private fun mediaId(s:MediaController?)=s?.metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty()
    fun matches(track:ThemeTrack,s:MediaController?):Boolean{
        val now=snapshot(s)
        if(track.id.isNotBlank()&&mediaId(s)==track.id)return MelonSearchLogic.norm(now.title)==MelonSearchLogic.norm(track.title)
        return MelonSearchLogic.exactTrack(track.title,track.artist,now.title,now.artist)
    }
    /** Each method must verify the selected title/artist before the queue can advance. */
    fun requestTrack(c:Context,track:ThemeTrack,alive:()->Boolean,timeout:Long=12500L):Result{
        val end=SystemClock.elapsedRealtime()+timeout
        val title=track.title
        val artist=track.artist
        if(title.isBlank()||artist.isBlank())return Result(false,"invalid_track")
        val methods=listOf("structured","plain","title_first")
        for((idx,method) in methods.withIndex()){
            val nowMs=SystemClock.elapsedRealtime()
            val remainingTotal=end-nowMs
            if(!alive()||remainingTotal<=0L)return Result(false,"cancelled_or_timeout")
            val s=MelonController.session(c)?:return Result(false,"no_session")
            val actions=s.playbackState?.actions?:0L
            val search=(actions and PlaybackState.ACTION_PLAY_FROM_SEARCH)!=0L
            if(!search)continue
            val extras=Bundle().apply{
                putString("android.intent.extra.artist",artist)
                putString("android.intent.extra.title",title)
                putString("android.intent.extra.focus","vnd.android.cursor.item/audio")
            }
            val before=snapshot(s)
            try{
                when(method){
                    "structured"->s.transportControls.playFromSearch("$artist $title",extras)
                    "plain"->s.transportControls.playFromSearch("$artist $title",Bundle())
                    "title_first"->s.transportControls.playFromSearch("$title $artist",Bundle())
                }
                Log.i(TAG,"TRACK_ATTEMPT method=$method id="+track.id+" title="+title+" artist="+artist)
            }catch(e:Exception){Log.w(TAG,"TRACK_REJECTED method=$method "+e.javaClass.simpleName);continue}
            val methodsLeft=(methods.size-idx).coerceAtLeast(1)
            val slice=if(methodsLeft==1)remainingTotal.coerceAtMost(3100L)
                else (remainingTotal/methodsLeft).coerceIn(1800L,3100L)
            val until=minOf(end,SystemClock.elapsedRealtime()+slice)
            var confirmedAt=0L
            var wrongSince=0L
            var lastResumeAt=0L
            while(alive()&&SystemClock.elapsedRealtime()<until){
                val loopNow=SystemClock.elapsedRealtime()
                val current=MelonController.session(c)
                val now=snapshot(current)
                val matched=matches(track,current)
                if(now.state==PlaybackState.STATE_PLAYING&&now.speed>0f&&matched){
                    wrongSince=0L
                    if(confirmedAt==0L)confirmedAt=loopNow
                    if(loopNow-confirmedAt>=350L){
                        Log.i(TAG,"TRACK_VERIFIED method=$method id="+track.id+" position="+now.position)
                        return Result(true,method)
                    }
                }else{
                    confirmedAt=0L
                    // Some Melon versions select metadata without starting playback after a pause.
                    if(matched&&now.state==PlaybackState.STATE_PAUSED&&loopNow+500L<until&&loopNow-lastResumeAt>=900L){
                        lastResumeAt=loopNow
                        runCatching{current?.transportControls?.play()}
                    }
                    // If Melon switched to and stabilized on a clearly different song, move to next method early.
                    val changed=now.title.isNotBlank()&&(now.title!=before.title||now.artist!=before.artist)
                    if(!matched&&changed&&now.state==PlaybackState.STATE_PLAYING&&now.speed>0f){
                        if(wrongSince==0L)wrongSince=loopNow
                        if(methodsLeft>1&&loopNow-wrongSince>=700L){
                            Log.i(TAG,"TRACK_EARLY_SWITCH method=$method observedTitle="+now.title)
                            break
                        }
                    }else wrongSince=0L
                }
                Thread.sleep(150)
            }
            val now=snapshot(MelonController.session(c))
            Log.i(TAG,"TRACK_UNVERIFIED method=$method state="+now.state+" observedTitle="+now.title+" observedArtist="+now.artist+" changed="+(before.title!=now.title||before.artist!=now.artist))
        }
        return Result(false,"not_verified")
    }
    fun request(c:Context,title:String,artist:String,alive:()->Boolean,timeout:Long=6500):Result{
        val s=MelonController.session(c)?:return Result(false,"no_session")
        val method="search"
        if((s.playbackState?.actions?:0L) and PlaybackState.ACTION_PLAY_FROM_SEARCH==0L)return Result(false,"unsupported_search")
        if(title.isBlank()||artist.isBlank()||!alive())return Result(false,"invalid_or_cancelled")
        val before=snapshot(s)
        val extras=Bundle().apply{
            putString("android.intent.extra.artist",artist)
            putString("android.intent.extra.title",title)
            putString("android.intent.extra.focus","vnd.android.cursor.item/audio")
        }
        try{
            s.transportControls.playFromSearch("$artist $title",extras)
        }catch(e:Exception){Log.w(TAG,"background method=$method exception="+e.javaClass.simpleName);return Result(false,"command_rejected")}
        Log.i(TAG,"background method=$method sent actions="+s.playbackState?.actions)
        val end=SystemClock.elapsedRealtime()+timeout
        var lastResumeAt=0L
        while(alive()&&SystemClock.elapsedRealtime()<end){
            val loopNow=SystemClock.elapsedRealtime()
            val current=MelonController.session(c)
            val now=snapshot(current)
            val matched=MelonSearchLogic.exactTrack(title,artist,now.title,now.artist)
            if(now.state==PlaybackState.STATE_PLAYING&&now.speed>0f&&matched){
                Log.i(TAG,"background method=$method verified state="+now.state+" position="+now.position+" speed="+now.speed)
                return Result(true,"playing")
            }
            if(matched&&now.state==PlaybackState.STATE_PAUSED&&loopNow+500L<end&&loopNow-lastResumeAt>=900L){
                lastResumeAt=loopNow
                runCatching{current?.transportControls?.play()}
            }
            Thread.sleep(160)
        }
        val now=snapshot(MelonController.session(c))
        val changed=before.title!=now.title||before.artist!=now.artist
        Log.i(TAG,"background method=$method unverified state="+now.state+" position="+now.position+" speed="+now.speed+" changed="+changed)
        return Result(false,if(!alive())"cancelled" else "not_verified")
    }
}
