package local.y700.sensevoice

import android.content.*
import android.net.Uri
import android.os.*

class ManagerProvider : ContentProvider() {
    override fun onCreate() = true
    override fun query(u:Uri,p:Array<out String>?,s:String?,a:Array<out String>?,o:String?) = null
    override fun getType(u:Uri):String? = null
    override fun insert(u:Uri,v:ContentValues?):Uri? = null
    override fun update(u:Uri,v:ContentValues?,s:String?,a:Array<out String>?) = 0
    override fun delete(u:Uri,s:String?,a:Array<out String>?) = 0

    @Synchronized override fun call(method:String,arg:String?,extras:Bundle?):Bundle {
        val c=requireNotNull(context)
        val uid=Binder.getCallingUid()
        check(callingPackage=="local.y700.manager" &&
            c.packageManager.checkSignatures(uid,Process.myUid())==android.content.pm.PackageManager.SIGNATURE_MATCH)
        val identity=Binder.clearCallingIdentity()
        try {
            val p=prefs(c)
            var result="ok"
            when(method) {
                "status" -> if(WakeService.running)VoiceStandby.healthy() else Unit
                "ensure" -> result=VoiceStandby.ensure(c,arg=="boot")
                "set" -> {
                    val value=requireNotNull(extras?.getString("value"))
                    fun number(range:IntRange)=value.toInt().also{require(it in range)}
                    val e=p.edit()
                    when(arg){
                        "sensitivity" -> e.putInt(WakeTuning.SENSITIVITY,number(0..100))
                        "gain" -> e.putInt(WakeTuning.GAIN,number(-6..12))
                        "rate" -> e.putInt(VoiceTtsOptions.RATE,number(75..125))
                        "pitch" -> e.putInt(VoiceTtsOptions.PITCH,number(85..125))
                        "speaker" -> {require(value in VoiceTtsOptions.speakers);e.putString(VoiceTtsOptions.SPEAKER,value)}
                        "engine" -> {require(value in listOf(VoiceTtsOptions.SUPER,VoiceTtsOptions.GOOGLE));e.putString(VoiceTtsOptions.ENGINE,value)}
                        "fade" -> e.putInt(FadeTiming.KEY,number(300..700).also{require(it in listOf(300,500,700))})
                        "groq_model","groq_fallback" -> {require(value.matches(Regex("[A-Za-z0-9._/-]{1,100}")));e.putString(arg,value)}
                        else -> {require(arg in Voice84.keys&&value in setOf("true","false","1","0"));e.putBoolean(requireNotNull(arg),value=="1"||value=="true")}
                    }
                    check(e.commit())
                    if(arg=="gain"||arg=="sensitivity")WakeService.reloadTuning()
                    if(arg=="fade")MotionService.settingsChanged()
                }
                "restart" -> {
                    fun allowed()=p.getBoolean("wake_enabled",false)&&!p.getBoolean("side_key_mode",false)&&!MasterPause.paused(c)
                    check(allowed())
                    val i=Intent(c,WakeService::class.java).setAction("wake")
                    c.stopService(i)
                    Handler(Looper.getMainLooper()).postDelayed({
                        if(allowed())runCatching{c.startForegroundService(i)}
                    },1200)
                    result="restarting"
                }
                else -> error("unsupported method")
            }
            return Bundle().apply {
                Voice84.diagnostics(c,this,method=="ensure")
                putString("result",result)
                putString("version",c.packageManager.getPackageInfo(c.packageName,0).versionName)
                putBoolean("voice",WakeService.running)
                putBoolean("wakeWanted",VoiceStandby.wanted(c))
                putBoolean("batteryExempt",c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName))
                putString("micSaved",p.getString(WakeFrontEndProfile.KEY,"default"))
                putString("micPath",WakeService.micPath)
                putBoolean("aecAdvertised",runCatching{android.media.audiofx.AcousticEchoCanceler.isAvailable()}.getOrDefault(false))
                putBoolean("aecAttached",Reply84.active)
                putInt("micFrames",WakeService.micFrames)
                putBoolean("micPairDifferent",WakeService.micPairEvidence)
                putString("micProcessProbe",p.getString(SideProcessMicCheck.PREF,"not_run"))
                putString("micStatus",WakeService.micStatus)
                putBoolean("motion",MotionService.running)
                putBoolean("frame",FrameService.running)
                putBoolean("paused",MasterPause.paused(c))
                putBoolean("microphone",c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==0)
                putBoolean("overlay",android.provider.Settings.canDrawOverlays(c))
                putBoolean("boxConfigured",!p.getString("box_url","").isNullOrBlank())
                putBoolean("boxConnected",BoxBridge.connected)
                putInt("sensitivity",p.getInt(WakeTuning.SENSITIVITY,50))
                putInt("gain",p.getInt(WakeTuning.GAIN,0))
                putInt("rate",VoiceTtsOptions.rate(c))
                putInt("pitch",VoiceTtsOptions.pitch(c))
                putInt("fade",p.getInt(FadeTiming.KEY,FadeTiming.DEFAULT))
                putString("speaker",VoiceTtsOptions.speaker(c))
                putString("engine",VoiceTtsOptions.engine(c))
            }
        } finally {Binder.restoreCallingIdentity(identity)}
    }
}
