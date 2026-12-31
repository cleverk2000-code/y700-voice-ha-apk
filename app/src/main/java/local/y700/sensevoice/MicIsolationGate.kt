package local.y700.sensevoice

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A temporary, explicitly armed diagnostic lease, not a user setting.
 * Never changes saved wake, motion, frame, default assistant or permissions.
 * No microphone/audio data is retained. An expired lease cannot suppress services.
 */
internal object MicIsolationGate {
    private const val KEY="mic_isolation_deadline_2754"
    private const val STAGE="mic_isolation_stage_2754"
    private const val LEASE=420000L
    @JvmStatic fun active(c:Context):Boolean{
        val left=prefs(c).getLong(KEY,0L)-System.currentTimeMillis()
        return left in 1..LEASE
    }
    fun blocks(c:Context):Boolean{
        if(!active(c))return false
        val stage=prefs(c).getInt(STAGE,0)
        return when(c){
            is FrameService->stage<1
            is MotionService->stage<2
            else->true
        }
    }
    @JvmStatic fun arm(c:Context):Boolean {
        if(prefs(c).getBoolean(MasterPause.KEY,false))return false
        if(!prefs(c).edit().putLong(KEY,System.currentTimeMillis()+LEASE).putInt(STAGE,0).commit())return false
        for(service in listOf(WakeService::class.java,MotionService::class.java,FrameService::class.java))
            runCatching{c.stopService(Intent(c,service))}
        return true
    }
    @JvmStatic fun clear(c:Context){
        prefs(c).edit().remove(KEY).remove(STAGE).commit()
        FrameOverlayHost.refresh()
        MasterPause.restoreConfigured(c)
        Log.i("Y700ColdMic","RESTORE_REQUESTED")
    }

    /** Explicit cumulative additions to the previously successful isolated path.
     * All remain local, no recognition calls, no cue or synthesized playback. */
    @JvmStatic fun stage(c:Activity,step:Int):AutoCloseable{
        check(active(c)&&step in 0..4)
        check(prefs(c).edit().putInt(STAGE,step).commit())
        val l=CountDownLatch(1)
        var tts:VoiceTtsRouter?=null
        var failure:Exception?=null
        c.runOnUiThread{
            try{
                val p=prefs(c)
                if(step>=1&&p.getBoolean("frame_enabled",false)&&!FrameService.running)
                    c.startForegroundService(Intent(c,FrameService::class.java))
                if(step>=2&&p.getBoolean(MotionLogic.ENABLED,false)&&!MotionService.running)
                    c.startForegroundService(Intent(c,MotionService::class.java).setAction("restore"))
                if(step>=3)tts=VoiceTtsRouter(c)
            }catch(e:Exception){failure=e}
            finally{l.countDown()}
        }
        check(l.await(3,TimeUnit.SECONDS)&&failure==null){"stage start"}
        var detector:SherpaWakeDetector?=null
        var front:WakeFrontEnd?=null
        try{
            if(step>=1){
                val p=prefs(c)
                val until=SystemClock.elapsedRealtime()+4000
                while(SystemClock.elapsedRealtime()<until&&(
                        (step>=1&&p.getBoolean("frame_enabled",false)&&!FrameService.running)||
                        (step>=2&&p.getBoolean(MotionLogic.ENABLED,false)&&!MotionService.running)))SystemClock.sleep(100)
                check(step<1||!p.getBoolean("frame_enabled",false)||FrameService.running){"frame not running"}
                check(step<2||!p.getBoolean(MotionLogic.ENABLED,false)||MotionService.running){"motion not running"}
            }
            if(step>=3)check(tts?.awaitReady(5000)==true){"tts not initialized"}
            if(step>=4){
                val p=prefs(c)
                val phrase=p.getString(WakeTuning.PHRASE,WakeTuning.DEFAULT_PHRASE)?:WakeTuning.DEFAULT_PHRASE
                detector=SherpaWakeDetector(c,phrase,p.getInt(WakeTuning.SENSITIVITY,50))
                front=WakeFrontEnd(WakeFrontEndProfile.BEAMFORM)
            }
            Log.i("Y700ColdMic","MODULE_STAGE step="+step+" frame="+FrameService.running+" motion="+MotionService.running+
                " wake="+WakeService.running+" tts="+(tts!=null)+" dsp="+(front!=null))
            val f=front;val k=detector;val t=tts
            return AutoCloseable{
                runCatching{f?.close()};runCatching{k?.close()}
                runCatching{t?.close()}
            }
        }catch(e:Exception){runCatching{front?.close()};runCatching{detector?.close()};runCatching{tts?.close()};throw e}
    }
}
