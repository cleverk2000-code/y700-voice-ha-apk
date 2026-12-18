package local.y700.sensevoice

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.WindowManager

/** Only wake on an actual voice session. Never keep the display on during idle listening. */
internal class ScreenWake(private val context:Context){
    private val main=Handler(Looper.getMainLooper())
    private val power=context.getSystemService(PowerManager::class.java)
    private val keyguard=context.getSystemService(KeyguardManager::class.java)
    private var screen:PowerManager.WakeLock?=null
    private val release=Runnable{releaseNow()}
    @Volatile private var closed=false
    companion object{
        const val MAX_HOLD_MS=120000L
        const val REPLY_HOLD_MS=4500L
        fun needsActivity(interactive:Boolean,locked:Boolean,secure:Boolean)=!secure&&(!interactive||locked)
    }
    @Suppress("DEPRECATION")
    fun begin(){
        main.post{
            if(closed)return@post
            main.removeCallbacks(release)
            releaseNow()
            val interactive=power.isInteractive
            val locked=keyguard.isKeyguardLocked
            val secure=keyguard.isKeyguardSecure
            // Use the supported turnScreenOn Activity for the lock-screen handoff.
            // A bounded screen wake lock also keeps the overlay readable through speech and TTS.
            try{
                val flags=PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    (if(!interactive)PowerManager.ACQUIRE_CAUSES_WAKEUP else 0)
                screen=power.newWakeLock(flags,"Y700GoogleVoice:command-screen").apply{
                    setReferenceCounted(false);acquire(MAX_HOLD_MS)
                }
            }catch(_:Exception){releaseNow()}
            if(needsActivity(interactive,locked,secure)){
                try{
                    context.startActivity(Intent(context,ScreenWakeActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
                }catch(_:Exception){/* Screen wake lock is the fallback. */}
            }
        }
    }
    fun finish(){main.post{if(!closed){main.removeCallbacks(release);main.postDelayed(release,REPLY_HOLD_MS)}}}
    private fun releaseNow(){
        try{screen?.let{if(it.isHeld)it.release()}}catch(_:Exception){}
        screen=null
    }
    fun close(){
        closed=true
        main.post{main.removeCallbacks(release);releaseNow()}
    }
}

/** Transient, transparent, non-exported activity. No credential bypass. */
class ScreenWakeActivity:Activity(){
    private val main=Handler(Looper.getMainLooper())
    private var requested=false
    private val timeout=Runnable{finish()}
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        if(Build.VERSION.SDK_INT>=27){
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }else{
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        main.postDelayed(timeout,3500)
    }
    override fun onWindowFocusChanged(hasFocus:Boolean){
        super.onWindowFocusChanged(hasFocus)
        if(!hasFocus||requested||isFinishing)return
        requested=true
        val km=getSystemService(KeyguardManager::class.java)
        if(km.isKeyguardSecure||!km.isKeyguardLocked){finish();return}
        // The OS dismisses only an unsecured keyguard. Never supply or bypass a credential.
        try{km.requestDismissKeyguard(this,object:KeyguardManager.KeyguardDismissCallback(){
            override fun onDismissSucceeded(){finish()}
            override fun onDismissCancelled(){finish()}
            override fun onDismissError(){finish()}
        })}catch(_:Exception){finish()}
    }
    override fun finish(){super.finish();@Suppress("DEPRECATION") overridePendingTransition(0,0)}
    override fun onDestroy(){main.removeCallbacks(timeout);super.onDestroy()}
}
