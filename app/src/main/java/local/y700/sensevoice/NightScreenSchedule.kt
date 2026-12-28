package local.y700.sensevoice

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import java.time.ZonedDateTime

/** One scheduled lock, independent of the camera foreground service and camera permission. */
internal object NightScreenSchedule {
    private const val TAG="Y700NightScreen"
    private const val RETRY_MS=5_000L
    internal const val ACTION_TICK="local.y700.googlevoice.NIGHT_SCREEN_TICK"
    private val main=Handler(Looper.getMainLooper())
    private var app:Context?=null
    private var armedAt:Long?=null
    private var loggedResult:String?=null
    private val tick=Runnable{app?.let(::evaluate)}
    private val changes=SharedPreferences.OnSharedPreferenceChangeListener{_,key->
        if(key==null||key in setOf(MotionLogic.NIGHT,MotionLogic.START,MotionLogic.END,
            MotionLogic.ENABLED,MasterPause.KEY,"frame_enabled"))app?.let{rearm(it)}
    }

    private fun optedIn(p:SharedPreferences)=p.getBoolean(MotionLogic.NIGHT,true)&&(
        p.getBoolean(MotionLogic.ENABLED,false)||p.getBoolean("frame_enabled",false)||
        p.contains(MotionLogic.NIGHT)||p.contains(MotionLogic.START)||p.contains(MotionLogic.END))

    internal fun quiet(c:Context,now:ZonedDateTime=ZonedDateTime.now()):Boolean {
        val p=prefs(c)
        return optedIn(p)&&MotionLogic.quiet(now.hour*60+now.minute,
            p.getInt(MotionLogic.START,MotionLogic.DEFAULT_START),p.getInt(MotionLogic.END,MotionLogic.DEFAULT_END))
    }

    internal fun rearm(c:Context,refreshAlarm:Boolean=false) {
        val application=c.applicationContext
        val update=Runnable {
            if(app==null) {
                app=application
                prefs(application).registerOnSharedPreferenceChangeListener(changes)
            }
            if(refreshAlarm)armedAt=null
            evaluate(application)
        }
        if(Looper.myLooper()==Looper.getMainLooper())update.run() else main.post(update)
    }

    private fun pending(c:Context)=PendingIntent.getBroadcast(c,34,
        Intent(c,NightScreenReceiver::class.java).setAction(ACTION_TICK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun schedule(c:Context,at:Long?,wall:Long) {
        main.removeCallbacks(tick)
        val alarm=c.getSystemService(AlarmManager::class.java)
        if(at==null) {
            // Refresh broadcasts can enter a new process with a previous alarm already installed.
            alarm.cancel(pending(c))
            armedAt=null
            return
        }
        // A running accessibility/frame process reaches the configured second while interactive.
        // The non-wakeup RTC backup never wakes an already sleeping display.
        main.postDelayed(tick,(at-wall).coerceAtLeast(1))
        if(armedAt==at)return
        val intent=pending(c)
        val exact=Build.VERSION.SDK_INT<31||alarm.canScheduleExactAlarms()
        val scheduled=runCatching {
            if(exact)alarm.setExactAndAllowWhileIdle(AlarmManager.RTC,at,intent)
            else alarm.setAndAllowWhileIdle(AlarmManager.RTC,at,intent)
        }.recoverCatching{alarm.setAndAllowWhileIdle(AlarmManager.RTC,at,intent)}
        if(scheduled.isSuccess) {
            armedAt=at
            if(at-wall>RETRY_MS)Log.i(TAG,"ARMED atEpochMs="+at)
        } else Log.w(TAG,"Alarm unavailable; live timer armed")
    }

    private fun evaluate(c:Context) {
        val p=prefs(c)
        val now=ZonedDateTime.now()
        val wall=now.toInstant().toEpochMilli()
        val start=p.getInt(MotionLogic.START,MotionLogic.DEFAULT_START)
        val end=p.getInt(MotionLogic.END,MotionLogic.DEFAULT_END)
        val enabled=optedIn(p)&&!MasterPause.paused(c)
        var plan=NightScreenLogic.plan(now,enabled,start,end,p.getString(MotionLogic.LAST_NIGHT_OFF,null))
        val due=plan.due
        if(due!=null) {
            val interactive=c.getSystemService(PowerManager::class.java).isInteractive
            val secure=c.getSystemService(KeyguardManager::class.java).isKeyguardSecure
            if(interactive&&!secure&&!FrameService.voiceActive()&&FrameFade.beginNight(c)){
                schedule(c,wall+RETRY_MS,wall)
                return
            }
            val result=NightScreenLogic.screenOff(interactive,secure,FrameService.voiceActive(),FotooDateService::requestNightScreenOff)
            val event=due.day+" "+result.name
            if(loggedResult!=event) {
                Log.i(TAG,event)
                loggedResult=event
            }
            if(!result.complete) {
                // Retry within the grace window, but never enforce screen-off later in the night.
                schedule(c,wall+RETRY_MS,wall)
                return
            }
            if(!p.edit().putString(MotionLogic.LAST_NIGHT_OFF,due.day).commit()) {
                Log.w(TAG,"Could not persist tonight's completed action")
            }
            plan=NightScreenLogic.plan(now,enabled,start,end,due.day)
        }
        schedule(c,plan.next,wall)
    }
}

class NightScreenReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        when(intent.action) {
            NightScreenSchedule.ACTION_TICK,Intent.ACTION_MY_PACKAGE_REPLACED,Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,Intent.ACTION_TIMEZONE_CHANGED->NightScreenSchedule.rearm(context,true)
        }
    }
}
