package local.y700.sensevoice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings

/** Separate effective state: pausing never edits the user's individual feature preferences. */
internal object MasterPause {
    internal const val KEY="slideshow_master_paused"
    fun paused(c:Context)=prefs(c).getBoolean(KEY,false)||MicIsolationGate.blocks(c)
    internal data class Features(val frame:Boolean,val motion:Boolean,val wake:Boolean)
    internal fun resumePlan(frame:Boolean,motion:Boolean,wake:Boolean,sideKey:Boolean)=Features(frame,motion,wake&&!sideKey)
    fun setFromSettings(c:Context,on:Boolean) {
        if(!prefs(c).edit().putBoolean(KEY,on).commit())return
        FrameOverlayHost.refresh()
        if(on){
            for(service in listOf(WakeService::class.java,MotionService::class.java,FrameService::class.java)) {
                runCatching { c.stopService(Intent(c,service)) }
            }
            runCatching { FotooLocationDb.pauseJobs(c) }
            return
        }
        restoreConfigured(c)
    }
    /** Resume without changing any user preference, including the real pause state. */
    fun restoreConfigured(c:Context) {
        if(paused(c))return
        runCatching { FotooLocationDb.ensureScheduled(c) }
        val p=prefs(c)
        val draw=Settings.canDrawOverlays(c)
        val notify=Build.VERSION.SDK_INT<33||c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED
        if(!notify||!draw)return
        val planned=resumePlan(p.getBoolean("frame_enabled",false),p.getBoolean(MotionLogic.ENABLED,false),p.getBoolean("wake_enabled",false),p.getBoolean("side_key_mode",false))
        if(planned.frame)
            runCatching { c.startForegroundService(Intent(c,FrameService::class.java)) }
        if(planned.motion&&c.checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)
            runCatching { c.startForegroundService(Intent(c,MotionService::class.java).setAction("restore")) }
        if(planned.wake&&c.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)
            runCatching { c.startForegroundService(Intent(c,WakeService::class.java)) }
    }
}
