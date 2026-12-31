package local.y700.sensevoice

import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Color
import android.os.*
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.roundToLong

internal object FadeTiming {
    const val KEY="frame_fade_ms"
    const val DEFAULT=500
    fun duration(speed:Int,opening:Boolean,from:Float=if(opening)0f else 1f):Long {
        val base=when(speed){300,700->speed;else->DEFAULT}
        val distance=abs((if(opening)1f else 0f)-from.coerceIn(0f,1f))
        return ((base+if(opening)0 else 200)*distance).roundToLong()
    }
    fun curve(x:Float):Float=x*x*(3f-2f*x)
}

/** One short-lived shade above Fotoo and all its cards. Main thread only.
 * Brightness is a window override. Removing the window restores system policy
 * even if the process dies. Never write the global brightness or auto mode.
 */
internal object FrameFade {
    private val main=Handler(Looper.getMainLooper())
    private var shade:View?=null
    private var manager:WindowManager?=null
    private var animator:ValueAnimator?=null
    private var level=1f
    private var normal=1f
    private var prepared=false
    private var night=false
    private var serial=0L
    @Volatile var closing=false
        private set
    private val expiry=Runnable{reset()}
    private var timer:Runnable?=null
    private fun speed(c:Context)=prefs(c).getInt(FadeTiming.KEY,FadeTiming.DEFAULT)
    private fun eligible(c:Context)=!MasterPause.paused(c)&&
        !c.getSystemService(KeyguardManager::class.java).isKeyguardSecure&&
        prefs(c).getString("frame_package",PhotoFrameController.DEFAULT_FRAME)==PhotoFrameController.DEFAULT_FRAME
    private fun visible(c:Context)=eligible(c)&&c.getSystemService(PowerManager::class.java).isInteractive&&
        !c.getSystemService(KeyguardManager::class.java).isKeyguardLocked&&
        PhotoFrameController.currentFrameForeground(c,PhotoFrameController.DEFAULT_FRAME)

    private fun attach(c:Context,start:Float):Boolean {
        if(shade!=null)return true
        val service=FotooDateService.lyricOverlayContext()?:return false
        return runCatching {
            val wm=service.getSystemService(WindowManager::class.java)
            val v=View(service).apply{setBackgroundColor(Color.BLACK);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
            normal=(Settings.System.getInt(c.contentResolver,Settings.System.SCREEN_BRIGHTNESS,128)/255f).coerceIn(0.01f,1f)
            val lp=FrameInfoOverlay.overlayParams(-1,-1).apply{
                type=WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                title="Slideshow:FrameFade"
                alpha=1f-start
                screenBrightness=normal*start
                windowAnimations=0
                if(Build.VERSION.SDK_INT>=30)setFitInsetsTypes(0)
            }
            wm.addView(v,lp)
            shade=v;manager=wm;level=start
            main.postDelayed(expiry,3000)
            true
        }.getOrDefault(false)
    }

    private fun stopAnimation(){
        serial++
        animator?.apply{removeAllListeners();removeAllUpdateListeners();cancel()}
        animator=null
    }
    private fun reset(){
        stopAnimation()
        main.removeCallbacks(expiry)
        shade?.let{runCatching{manager?.removeViewImmediate(it)}}
        shade=null;manager=null;prepared=false;closing=false;night=false;level=1f
    }
    private fun cancelTimer(){timer?.let{main.removeCallbacks(it)};timer=null}
    fun clear(){cancelTimer();reset()}
    fun stopMotion(){cancelTimer();if(!night)reset()}

    private fun animate(c:Context,opening:Boolean,done:()->Unit){
        stopAnimation()
        val ticket=serial
        val start=level
        val end=if(opening)1f else 0f
        closing=!opening
        main.removeCallbacks(expiry);main.postDelayed(expiry,2000)
        val animation=ValueAnimator.ofFloat(0f,1f)
        animator=animation
        animation.duration=FadeTiming.duration(speed(c),opening,start)
        animation.interpolator=LinearInterpolator()
        animation.addUpdateListener {
            val v=shade?:return@addUpdateListener
            level=start+(end-start)*FadeTiming.curve(it.animatedFraction)
            val lp=v.layoutParams as WindowManager.LayoutParams
            lp.alpha=1f-level
            lp.screenBrightness=normal*level
            runCatching{manager?.updateViewLayout(v,lp)}.onFailure{reset()}
        }
        animation.addListener(object:android.animation.AnimatorListenerAdapter(){
            override fun onAnimationEnd(a:android.animation.Animator){
                if(ticket==serial){animator=null;done()}
            }
        })
        animation.start()
    }

    fun prepare(c:Context){
        if(!eligible(c)||c.getSystemService(PowerManager::class.java).isInteractive)return
        clear()
        prepared=attach(c,0f)
    }
    fun screenOn(c:Context){
        if(!prepared)return
        prepared=false
        val ticket=serial
        val deadline=SystemClock.uptimeMillis()+850
        val wait=object:Runnable {
            override fun run(){
                if(ticket!=serial)return
                if(!eligible(c)){reset();return}
                if(visible(c)){animate(c,true){reset()};return}
                if(SystemClock.uptimeMillis()<deadline)main.postDelayed(this,50) else reset()
            }
        }
        main.post(wait)
    }

    fun renew(c:Context,holdMs:Long){
        cancelTimer()
        if(night)return
        if(closing)animate(c,true){reset()}
        val task=object:Runnable{
            private var retries=0
            override fun run(){
                if(timer!==this)return
                timer=null
                if(FrameService.voiceActive()||!MotionService.running||!prefs(c).getBoolean(MotionLogic.ENABLED,false)||
                    NightScreenSchedule.quiet(c))return
                if(visible(c)){close(c,false);return}
                if(retries++<6&&eligible(c)&&c.getSystemService(PowerManager::class.java).isInteractive){
                    timer=this
                    main.postDelayed(this,200L)
                }
            }
        }
        android.util.Log.d("Y700Frame","FADE_ARM holdMs="+holdMs)
        timer=task
        main.postDelayed(task,(holdMs-FadeTiming.duration(speed(c),false)).coerceAtLeast(0))
    }

    // A pending night fade reports completion only after the lock actually succeeds.
    fun beginNight(c:Context):Boolean {
        if(night)return true
        if(!visible(c))return false
        cancelTimer()
        return close(c,true)
    }
    private fun close(c:Context,scheduled:Boolean):Boolean {
        if(Build.VERSION.SDK_INT<28||!attach(c,1f))return false
        android.util.Log.i("Y700Frame","FADE_CLOSE scheduled="+scheduled)
        night=scheduled
        animate(c,false){
            val valid=visible(c)&&if(scheduled)NightScreenSchedule.quiet(c)
                else !FrameService.voiceActive()&&MotionService.running&&prefs(c).getBoolean(MotionLogic.ENABLED,false)&&!NightScreenSchedule.quiet(c)
            if(!valid||!FotooDateService.requestNightScreenOff()) {
                animate(c,true){reset()}
            }else{
                closing=false
                // Keep the black frame through the system power transition, with a fail-safe.
                main.removeCallbacks(expiry);main.postDelayed(expiry,550)
            }
        }
        return true
    }
}
