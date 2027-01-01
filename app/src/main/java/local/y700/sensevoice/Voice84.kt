package local.y700.sensevoice
import android.content.*
import android.os.*
import android.provider.Settings
import android.app.AppOpsManager
import android.service.notification.NotificationListenerService
internal object Voice84 {
    val keys=setOf("aec_enabled","pitch_preprocess","compound_commands","groq_planner","fotoo_polygon","permission_recovery")
    fun on(c:Context,k:String)=prefs(c).getBoolean(k,k!="pitch_preprocess")
    private fun granted(c:Context,key:String,cls:Class<*>)=
        Settings.Secure.getString(c.contentResolver,key).orEmpty().split(':').any{ComponentName.unflattenFromString(it)==ComponentName(c,cls)}
    fun diagnostics(c:Context,b:Bundle,recover:Boolean=false){
        val p=prefs(c)
        keys.forEach{b.putBoolean(it,on(c,it))}
        b.putString("groq_model",p.getString("groq_model","openai/gpt-oss-20b"))
        b.putString("groq_fallback",p.getString("groq_fallback","llama-3.3-70b-versatile"))
        b.putBoolean("aecEffective",Reply84.active)
        b.putString("pitchPath",Reply84.pitchMode)
        b.putString("aecState",Reply84.reason)
        b.putInt("echoReduction10",Reply84.erle10)
        b.putInt("echoFrames",Reply84.measured)
        b.putInt("echoFallbacks",Reply84.failures)
        b.putInt("playbackDelayMs",Reply84.delayMs)
        val listener=granted(c,"enabled_notification_listeners",MelonListener::class.java)
        b.putBoolean("listenerAllowed",listener)
        b.putBoolean("listenerBound",MelonListener.bound84)
        b.putBoolean("fotooAllowed",granted(c,Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,FotooDateService::class.java))
        b.putBoolean("usageStats",runCatching{c.getSystemService(AppOpsManager::class.java).checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,Process.myUid(),c.packageName)==AppOpsManager.MODE_ALLOWED}.getOrDefault(false))
        b.putBoolean("backgroundRestricted",Build.VERSION.SDK_INT>=28&&c.getSystemService(android.app.ActivityManager::class.java).isBackgroundRestricted)
        if(!recover||!on(c,"permission_recovery")||MasterPause.paused(c))return
        val now=System.currentTimeMillis()
        if(now-p.getLong("rebind84",0) in 0L..120000L)return
        p.edit().putLong("rebind84",now).apply()
        if(listener&&!MelonListener.bound84)runCatching{NotificationListenerService.requestRebind(ComponentName(c,MelonListener::class.java))}
        if(VoiceStandby.wanted(c)&&!WakeService.running)runCatching{VoiceStandby.ensure(c,false)}
    }
}
class Recovery84:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){runCatching{Voice84.diagnostics(context,Bundle(),true)}}
}