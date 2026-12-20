package local.y700.sensevoice

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log

/** One short-lived route per real screen-off motion event. Never runs on a schedule tick. */
internal object MotionFrameWake {
    private const val TAG="Y700Motion"
    private val main=Handler(Looper.getMainLooper())
    data class Request(val deadline:Long)
    @Volatile private var active:Request?=null
    fun pending()=active?.let{SystemClock.elapsedRealtime()<it.deadline}?:false
    fun begin():Request {
        val r=Request(SystemClock.elapsedRealtime()+4500L)
        active=r
        Log.i(TAG,"MOTION_WAKE_BEGIN")
        return r
    }
    fun cancel(r:Request){if(active===r)active=null}
    fun complete(context:Context,r:Request){
        val c=context.applicationContext
        val power=c.getSystemService(PowerManager::class.java)
        val keyguard=c.getSystemService(KeyguardManager::class.java)
        val check=object:Runnable {
            private var dismissRequested=false
            override fun run(){
                if(active!==r)return
                if(!MotionService.running||MasterPause.paused(c)||NightScreenSchedule.quiet(c)||
                    !prefs(c).getBoolean(MotionLogic.ENABLED,false)||FrameService.voiceActive()){
                    cancel(r);return
                }
                if(SystemClock.elapsedRealtime()>=r.deadline){
                    cancel(r);Log.i(TAG,"MOTION_FRAME_WAIT_TIMEOUT");return
                }
                if(!power.isInteractive||keyguard.isKeyguardLocked){
                    if(keyguard.isKeyguardLocked&&keyguard.isKeyguardSecure){
                        Log.i(TAG,"MOTION_SCREEN_ONLY_SECURE_LOCK")
                        return
                    }
                    if(power.isInteractive&&!dismissRequested){
                        dismissRequested=true
                        runCatching{c.startActivity(Intent(c,ScreenWakeActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))}
                    }
                    main.postDelayed(this,150L);return
                }
                val target=prefs(c).getString("frame_package",PhotoFrameController.DEFAULT_FRAME)
                    ?:PhotoFrameController.DEFAULT_FRAME
                // Do not bounce Fotoo if its existing window already resumed.
                if(PhotoFrameController.currentFrameForeground(c,target)){
                    FrameOverlayHost.refresh()
                    Log.i(TAG,"MOTION_FRAME_ALREADY_VISIBLE")
                    return
                }
                val launched=Settings.canDrawOverlays(c)&&runCatching {
                    val intent=PhotoFrameController.launchIntent(c,target)?:return@runCatching false
                    c.startActivity(intent)
                    true
                }.getOrDefault(false)
                Log.i(TAG,if(launched)"MOTION_FRAME_LAUNCH_REQUESTED" else "MOTION_FRAME_LAUNCH_UNAVAILABLE")
            }
        }
        main.postDelayed(check,400L)
    }
}
