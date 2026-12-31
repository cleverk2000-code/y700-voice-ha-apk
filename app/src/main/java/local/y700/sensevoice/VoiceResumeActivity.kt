package local.y700.sensevoice

import android.app.*
import android.content.*
import android.os.*
import android.provider.Settings
import android.util.Log

/** Only resume an opted-in listener. Never stop a healthy or busy service. */
internal object VoiceStandby {
    fun wanted(c:Context):Boolean {
        val p=prefs(c)
        return p.getBoolean("wake_enabled",false) && !p.getBoolean("side_key_mode",false) &&
            !MasterPause.paused(c) && !MicIsolationGate.active(c) &&
            c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==0
    }
    fun missing(c:Context)=wanted(c) && !WakeService.running
    private var last=-1L
    private var attempted=false
    fun ensure(c:Context,boot:Boolean):String {
        if(!missing(c))return "idle"
        val now=SystemClock.elapsedRealtime()
        if(last>=0 && now-last<20000)return "waiting"
        last=now
        val interactive=c.getSystemService(PowerManager::class.java).isInteractive &&
            !c.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        // At boot or after a denied background start, wait for an unlocked display.
        // Never take focus from another foreground application.
        if(interactive && Settings.canDrawOverlays(c) &&
            (PhotoFrameController.currentFrameForeground(c,PhotoFrameController.DEFAULT_FRAME) ||
                (boot && PhotoFrameController.enabled(c) && VideoReturn.isHome(c,FotooDateService.focusedAppPackage())))){
            c.startActivity(Intent(c,VoiceResumeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            return "visible"
        }
        if(!boot&&!attempted){
            attempted=true
            return runCatching{
                if(missing(c))c.startForegroundService(Intent(c,WakeService::class.java).setAction("wake"))
                "requested"
            }.getOrDefault("needs_user")
        }
        return "needs_user"
    }
    fun healthy(){attempted=false}
}

/** Foreground handoff for Android's while-in-use microphone requirement.
 * No lock dismissal, screen wake, permission prompts or command execution. */
class VoiceResumeActivity:Activity(){
    private var started=false
    override fun onCreate(b:Bundle?){
        super.onCreate(b)
        setContentView(android.widget.TextView(this).apply{
            text="음성 호출 대기 복구 중"
            setTextColor(android.graphics.Color.WHITE)
            setBackgroundColor(0x88000000.toInt())
            gravity=android.view.Gravity.CENTER
        },android.view.ViewGroup.LayoutParams(-1,-2))
        window.decorView.postDelayed({if(!isFinishing)finish()},2200)
    }
    override fun onWindowFocusChanged(focus:Boolean){
        super.onWindowFocusChanged(focus)
        if(!focus||started||isFinishing)return
        started=true
        if(!getSystemService(KeyguardManager::class.java).isKeyguardLocked && VoiceStandby.missing(this)){
            runCatching{startForegroundService(Intent(this,WakeService::class.java).setAction("wake"))}
                .onFailure{Log.w("Y700Standby","resume "+it.javaClass.simpleName)}
        }
        window.decorView.postDelayed({finish()},650)
    }
}
