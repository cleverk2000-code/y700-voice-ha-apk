package local.y700.sensevoice

import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.*
import android.os.*
import android.provider.Settings

/** Opt-in display routing. No touch listener, accessibility service or extra microphone. */
internal class PhotoFrameController(private val context:Context){
    companion object {
        const val DEFAULT_FRAME="com.bo.fotoo"
        const val FOTOO_AUTO_PLAY="frame_fotoo_auto_play"
        private const val FOTOO_SPLASH="com.bo.fotoo.ui.splash.FTSplashActivity"
        // Fotoo 2.6.5: exported splash forwards all extras to its private home.
        // The alarm-start route is the same entry used by Fotoo's own scheduled start.
        // Never clear its task/data, click its UI or bypass its own playback restrictions.
        fun prepareLaunch(intent:Intent,pkg:String,autoPlay:Boolean):Intent{
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            if(autoPlay&&pkg==DEFAULT_FRAME&&intent.component?.className==FOTOO_SPLASH){
                intent.putExtra("EXTRA_ALARM_START",true)
                intent.putExtra("EXTRA_SRC",5)
            }
            return intent
        }
        fun launchIntent(c:Context,pkg:String):Intent?=
            c.packageManager.getLaunchIntentForPackage(pkg)?.let{
                prepareLaunch(it,pkg,prefs(c).getBoolean(FOTOO_AUTO_PLAY,true))
            }
        const val HA="io.homeassistant.companion.android"
        const val HA_MINIMAL="io.homeassistant.companion.android.minimal"
        fun enabled(c:Context)=!MasterPause.paused(c)&&prefs(c).getBoolean("frame_enabled",false)
        fun usageAllowed(c:Context):Boolean=try{
            val ops=c.getSystemService(AppOpsManager::class.java)
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,android.os.Process.myUid(),c.packageName)==AppOpsManager.MODE_ALLOWED
        }catch(_:Exception){false}
        fun currentFrameForeground(c:Context,target:String?):Boolean {
            if(target==null)return false
            FotooDateService.focusedAppPackage()?.let{return it==target}
            if(target==DEFAULT_FRAME&&FotooDateService.hasActiveFotooWindow())return true
            if(!usageAllowed(c))return false
            return runCatching{
                val now=System.currentTimeMillis()
                val events=c.getSystemService(UsageStatsManager::class.java)
                    .queryEvents((now-3600000L).coerceAtLeast(0),now+1)
                val e=UsageEvents.Event()
                var pkg:String?=null
                var cls:String?=null
                while(events.hasNextEvent()){
                    events.getNextEvent(e)
                    when(e.eventType){
                        UsageEvents.Event.ACTIVITY_RESUMED->{pkg=e.packageName;cls=e.className}
                        UsageEvents.Event.ACTIVITY_PAUSED,UsageEvents.Event.ACTIVITY_STOPPED->
                            if(pkg==e.packageName&&cls==e.className){pkg=null;cls=null}
                    }
                }
                pkg==target
            }.getOrDefault(false)
        }
        fun mayShowFrame(enabled:Boolean,busy:Boolean,interactive:Boolean,locked:Boolean)=enabled&&!busy&&interactive&&!locked
        fun returnDelay(seconds:Int,elapsed:Long):Long=(seconds*1000L-elapsed).coerceAtLeast(0L)
    }
    private val main=Handler(Looper.getMainLooper())
    private val power=context.getSystemService(PowerManager::class.java)
    private val keyguard=context.getSystemService(KeyguardManager::class.java)
    @Volatile private var busy=false
    private val generation=java.util.concurrent.atomic.AtomicLong(0)
    @Volatile private var closed=false
    private var registered=false
    private var voiceDeadline=0L
    private var finishedAt=0L
    private var lastInteraction=0L
    private var pendingHa=false
    @Volatile private var destination="ha"
    private val showHa=object:Runnable{
        override fun run(){
            if(closed||!busy||!pendingHa||!enabled(context))return
            if(!power.isInteractive||keyguard.isKeyguardLocked){
                if(SystemClock.elapsedRealtime()<voiceDeadline)main.postDelayed(this,250)
                return
            }
            pendingHa=false
            if(!open(HA))open(HA_MINIMAL)
        }
    }
    private val showFrame=Runnable{
        if(!closed&&!VideoReturn.inVideoSession()&&mayShowFrame(enabled(context),busy,power.isInteractive,keyguard.isKeyguardLocked))
        {
            val target=prefs(context).getString("frame_package",DEFAULT_FRAME)?:DEFAULT_FRAME
            if(currentFrameForeground(context,target))FrameOverlayHost.refresh() else open(target)
        }
    }
    // A screen-on notification is not an instruction to relaunch an already visible frame.
    private val showFrameOnWake=Runnable{
        if(MotionFrameWake.pending())return@Runnable
        val target=prefs(context).getString("frame_package",DEFAULT_FRAME)?:DEFAULT_FRAME
        if(NightScreenLogic.canAutoLaunchFrame(NightScreenSchedule.quiet(context),
                FotooDateService.focusedAppPackage()==target))showFrame.run()
    }
    private val returnFrame=object:Runnable{
        override fun run(){
            if(closed||NightScreenSchedule.quiet(context)||!mayShowFrame(enabled(context),busy,power.isInteractive,keyguard.isKeyguardLocked))return
            val seconds=prefs(context).getInt("frame_return",60)
            if(seconds<=0)return
            // Usage events are best-effort; never assume an unrelated foreground app is HA.
            if(!usageAllowed(context))return
            val now=System.currentTimeMillis()
            val usage=context.getSystemService(UsageStatsManager::class.java)
            var foreground:String?=null
            try{
                val events=usage.queryEvents((finishedAt-300000L).coerceAtLeast(0),now+1)
                val event=UsageEvents.Event()
                while(events.hasNextEvent()){
                    events.getNextEvent(event)
                    if(event.eventType==UsageEvents.Event.ACTIVITY_RESUMED)foreground=event.packageName
                    if(event.eventType==UsageEvents.Event.ACTIVITY_PAUSED&&foreground==event.packageName)foreground=null
                    if(event.eventType==UsageEvents.Event.USER_INTERACTION&&isHa(event.packageName)&&event.timeStamp>=finishedAt)
                        lastInteraction=maxOf(lastInteraction,event.timeStamp)
                }
            }catch(_:Exception){return}
            if(!isHa(foreground))return
            val remaining=returnDelay(seconds,now-lastInteraction)
            if(remaining>0)main.postDelayed(this,remaining) else showFrame.run()
        }
    }
    private val receiver=object:BroadcastReceiver(){
        override fun onReceive(c:Context,i:Intent){
            when(i.action){
                Intent.ACTION_SCREEN_OFF->{
                    FrameOverlayHost.screenOff()
                    main.removeCallbacks(showFrame)
                    main.removeCallbacks(showFrameOnWake);main.removeCallbacks(returnFrame);main.removeCallbacks(showHa)
                }
                Intent.ACTION_SCREEN_ON->{
                    FrameOverlayHost.refresh()
                    main.removeCallbacks(showFrameOnWake);main.removeCallbacks(returnFrame)
                    if(busy){main.removeCallbacks(showHa);if(pendingHa)main.postDelayed(showHa,300)}
                    else if(!NightScreenSchedule.quiet(context))main.postDelayed(showFrameOnWake,500)
                }
                Intent.ACTION_USER_PRESENT->{
                    FrameOverlayHost.refresh()
                    if(busy&&pendingHa){main.removeCallbacks(showHa);main.post(showHa)}
                    else if(!busy&&!NightScreenSchedule.quiet(context)){main.removeCallbacks(showFrameOnWake);main.postDelayed(showFrameOnWake,300)}
                }
            }
        }
    }
    internal fun requestFrameForProbe(){main.post{if(!closed&&enabled(context)&&power.isInteractive&&!keyguard.isKeyguardLocked)open(prefs(context).getString("frame_package",DEFAULT_FRAME)?:DEFAULT_FRAME)}}
    private fun isHa(pkg:String?)=pkg==HA||pkg==HA_MINIMAL
    private fun open(pkg:String):Boolean=try{
        if(!Settings.canDrawOverlays(context))false
        else launchIntent(context,pkg)?.let{
            context.startActivity(it)
            true
        }?:false
    }catch(_:Exception){false}
    fun start(){
        if(registered||closed)return
        val filter=IntentFilter().apply{addAction(Intent.ACTION_SCREEN_ON);addAction(Intent.ACTION_SCREEN_OFF);addAction(Intent.ACTION_USER_PRESENT)}
        try{
            if(Build.VERSION.SDK_INT>=33)context.registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED)
            else @Suppress("DEPRECATION") context.registerReceiver(receiver,filter)
            registered=true
            FrameOverlayHost.attachFrame(context,this)
        }catch(_:Exception){}
    }
    // Called on the wake thread before screenWake or any recognition starts.
    fun beginVoice(){
        if(closed||!enabled(context))return
        val session=generation.incrementAndGet()
        busy=true
        destination="keep"
        main.post{
            if(closed||!busy||generation.get()!=session)return@post
            main.removeCallbacks(showFrame);main.removeCallbacks(returnFrame);main.removeCallbacks(showHa)
            pendingHa=destination=="ha"
            voiceDeadline=SystemClock.elapsedRealtime()+5000
            if(pendingHa)main.postDelayed(showHa,100)
        }
    }
    fun voiceDestination(next:String){
        if(!busy||closed)return
        destination=next
        val session=generation.get()
        main.post{
            if(closed||!busy||generation.get()!=session)return@post
            main.removeCallbacks(showHa)
            pendingHa=next=="ha"
            if(pendingHa){voiceDeadline=SystemClock.elapsedRealtime()+5000;main.post(showHa)}
        }
    }
    fun finishVoice(){
        // A newer wake session must never be ended by an older callback.
        val session=generation.get()
        main.post{
            if(closed||!busy||generation.get()!=session)return@post
            busy=false;pendingHa=false;main.removeCallbacks(showHa)
            main.removeCallbacks(returnFrame)
            finishedAt=System.currentTimeMillis();lastInteraction=finishedAt
            val seconds=prefs(context).getInt("frame_return",60)
            when(destination){
                "frame"->{main.removeCallbacks(showFrame);main.postDelayed(showFrame,250)}
                "ha"->if(enabled(context)&&seconds>0&&power.isInteractive)main.postDelayed(returnFrame,maxOf(4500L,seconds*1000L))
            }
        }
    }
    fun close(){
        closed=true;busy=false
        main.removeCallbacksAndMessages(null)
        FrameOverlayHost.detachFrame(this)
        if(registered){try{context.unregisterReceiver(receiver)}catch(_:Exception){};registered=false}
    }
}
