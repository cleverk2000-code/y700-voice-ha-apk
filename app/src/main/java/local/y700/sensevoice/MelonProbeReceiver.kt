package local.y700.sensevoice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/** Platform DUMP permission required. Only fixed music diagnostics, no arbitrary command dispatch. */
class MelonProbeReceiver:BroadcastReceiver(){
    companion object{
        private val busy=AtomicBoolean(false)
        private val themes=setOf("분위기 좋은 음악 틀어줘","카페 음악 틀어줘","재즈 음악 틀어줘","발라드 음악 틀어줘","크리스마스 음악 틀어줘","잔잔한 피아노곡 틀어줘")
    }
    override fun onReceive(context:Context,intent:Intent){
        if(intent.action!="local.y700.googlevoice.MELON_MEDIA_PROBE")return
        val method=intent.getStringExtra("method")?:return
        if(method=="voice_cue_status"){
            Log.i("Y700VoiceCue","mode="+RoutedVoiceAudio.mode(context)+" wake_running="+WakeService.running+" voice_active="+FrameService.voiceActive())
            return
        }
        if(method=="voice_cue_test"){
            if(FrameService.voiceActive())return
            val pending=goAsync()
            Thread({
                val out=RoutedVoiceAudio(context.applicationContext)
                try{
                    val ok=out.playCue(VoicePcmCodec.cue(true,VoiceCues.START_MS)){!FrameService.voiceActive()}
                    Log.i("Y700VoiceCue","probe_ready played="+ok)
                }finally{out.close();pending.finish()}
            },"voice-cue-probe").start()
            return
        }
        if(method=="frame_status"){
            val p=prefs(context);val c=MelonController.session(context);val playback=c?.playbackState?.state?:-1
            Log.i("Y700LyricProbe","frame_running="+FrameService.running+" frame_enabled="+PhotoFrameController.enabled(context)+" voice_active="+FrameService.voiceActive()+" mode="+LyricLogic.mode(p)+" show="+p.getBoolean(LyricLogic.SHOW,true)+" accessibility="+(FotooDateService.lyricOverlayContext()!=null)+" session="+(c!=null)+" playback="+playback+" calendar_transparency="+p.getInt(FrameInfoOverlay.CALENDAR_TRANSPARENCY,FrameInfoOverlay.DEFAULT_TRANSPARENCY).coerceIn(0,100))
            return
        }
        if(method=="check_current_lyrics"){
            if(!MelonController.enabled(context)||!MelonController.access(context)||
                MasterPause.paused(context)||FrameService.voiceActive())return
            val session=MelonController.session(context)?:return
            if(!busy.compareAndSet(false,true))return
            val pending=goAsync()
            val app=context.applicationContext
            Thread({
                try{
                    val lookup=LyricsOverlay(app)
                    try{
                        val result=lookup.checkSelectedTrack(session)
                        Log.i("Y700LyricProbe","direct_source="+(result?.source?.name?:"NONE")+
                            " rows="+(result?.lines?.size?:0)+" error="+(result?.hadError?:true)+
                            " instrumental="+(result?.instrumental?:false))
                    }finally{lookup.close()}
                }catch(e:Exception){
                    Log.w("Y700LyricProbe","direct_failure="+e.javaClass.simpleName)
                }finally{busy.set(false);pending.finish()}
            },"current-lyrics-check").start()
            return
        }
        if(method=="frame_open"){
            Log.i("Y700LyricProbe","frame_open_requested="+FrameService.frameForProbe())
            return
        }
        if(method=="play_current"){
            val session=MelonController.session(context)
            runCatching{session?.transportControls?.play()}
            Log.i("Y700LyricProbe","play_current_session="+(session!=null))
            return
        }
        val title=intent.getStringExtra("title").orEmpty()
        val artist=intent.getStringExtra("artist").orEmpty()
        val phrase=intent.getStringExtra("phrase").orEmpty()
        if(method=="youtube"){
            if(phrase !in setOf("유튜브에서 캐치캐치 검색해줘","유튜브에서 캐치캐치 틀어줘","유튜브 꺼줘"))return
        }else if(method=="retirement_diagnostic"){
            if(phrase !in setOf("멜론에서 소연의 퇴사할게요 틀어 줘","멜론에서 퇴사할게요 틀어 줘"))return
        }else if(method=="command"){
            if(phrase !in setOf("멜론에서 소연의 퇴사할게요 틀어 줘","아이유의 좋은 날 틀어 줘","아이유 밤편지 틀어 줘","아이유 너랑 나 틀어 줘","악뮤의 다이노소어 틀어줘","최예나 캐치캐치 틀어줘"))return
        }else if(method=="theme"||method=="raw"){
            if(phrase !in themes)return
        }else if(method !in setOf("next","previous","seek_end")&&(method!="search"||title.length !in 1..100||artist.length !in 1..100))return
        if(!busy.compareAndSet(false,true))return
        val pending=goAsync()
        val c=context.applicationContext
        Thread({
            try{
                if(method=="youtube"){
                    val command=YouTubeRouter.parse(phrase)?:return@Thread
                    val controller=YouTubeController(c)
                    val deadline=SystemClock.elapsedRealtime()+9000L
                    try{
                        val result=controller.execute(command){SystemClock.elapsedRealtime()<deadline}
                        Log.i(YouTubeController.TAG,"PROBE action="+command.action+" ok="+result.ok+" reply="+result.text)
                    }finally{controller.close()}
                }else if(!MelonController.enabled(c)||!MelonController.access(c)){
                    Log.i(MelonBackground.TAG,"PROBE result=disabled_or_permission_missing")
                }else if(method=="raw"){
                    val s=MelonController.session(c)
                    if(s!=null){
                        val before=MelonBackground.snapshot(s)
                        val sizeBefore=s.queue?.size?:0
                        s.transportControls.playFromSearch(phrase.removeSuffix(" 틀어줘"),android.os.Bundle())
                        Thread.sleep(4000)
                        val after=MelonBackground.snapshot(MelonController.session(c))
                        Log.i(MelonBackground.TAG,"RAW_THEME_PROBE changed="+(before.title!=after.title)+" beforeQueue="+sizeBefore+" afterQueue="+(MelonController.session(c)?.queue?.size?:0)+" title="+after.title+" artist="+after.artist)
                    }
                }else if(method=="seek_end"){
                    Log.i(MelonBackground.TAG,"THEME_SEEK_PROBE ok="+MelonThemeQueue.seekNearEndForTest())
                }else if(method in setOf("theme","next","previous")){
                    val command=when(method){
                        "next"->MusicCommand(MusicAction.NEXT)
                        "previous"->MusicCommand(MusicAction.PREVIOUS)
                        else->MusicRouter.parse(phrase)
                    }
                    if(command!=null){
                        val controller=MelonController(c)
                        val deadline=SystemClock.elapsedRealtime()+27000L
                        try{
                            controller.beginVoice()
                            val result=controller.execute(command,7500L,18000L){SystemClock.elapsedRealtime()<deadline}
                            Log.i(MelonBackground.TAG,"THEME_PROBE method="+method+" ok="+result.ok+" "+MelonThemeQueue.status())
                        }finally{controller.finishVoice();controller.close()}
                    }
                }else if(method=="retirement_diagnostic"){
                    // Fixed allowlisted read-only diagnostic. No playback or HA calls.
                    val normal=MusicRouter.parse(phrase)?:return@Thread
                    val ok=listOf(phrase,WakeTranscript.command("아리야 "+phrase,"아리야")).all{line->
                        listOf<Int?>(null,7,6).all{code->
                            val history=FinalPartialHistory()
                            history.observe(line,100)
                            val hit=history.recover(emptyList(),false,2100,FinalRecoveryMode.COMMAND,code)
                            hit!=null && hit.musicOnly && MusicRouter.parse(hit.text)==normal
                        }
                    }
                    Log.i("Y700VoiceFinal","MUSIC_HANDOFF ok="+ok+" enabled="+MelonController.enabled(c))
                    if(!ok)return@Thread
                    val q=normal.query
                    val controller=MelonController(c)
                    val deadline=SystemClock.elapsedRealtime()+10500L
                    try{controller.probeRetirement(q){SystemClock.elapsedRealtime()<deadline}}
                    finally{controller.close()}
                }else if(method=="command"){
                    val command=MusicRouter.parse(phrase)
                    if(command?.action!=MusicAction.SEARCH)Log.i(MelonBackground.TAG,"PROBE command parse_failed")
                    else{
                        val controller=MelonController(c)
                        val deadline=SystemClock.elapsedRealtime()+20000
                        try{
                            controller.beginVoice()
                            val result=controller.execute(command,10000,6500){SystemClock.elapsedRealtime()<deadline}
                            Log.i(MelonBackground.TAG,"PROBE command ok="+result.ok+" destination="+result.destination)
                        }finally{controller.finishVoice();controller.close()}
                    }
                }else{
                    val result=MelonBackground.request(c,title,artist,{true},5500)
                    Log.i(MelonBackground.TAG,"PROBE method=search ok="+result.ok+" reason="+result.reason)
                }
            }catch(e:Exception){Log.w(MelonBackground.TAG,"PROBE exception="+e.javaClass.simpleName)}
            finally{busy.set(false);pending.finish()}
        },"melon-media-probe").start()
    }
}
