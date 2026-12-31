package local.y700.sensevoice

import android.Manifest
import android.app.Activity
import android.os.*
import android.content.*
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.*
import android.view.Gravity
import java.net.URI
import java.security.SecureRandom
import java.net.NetworkInterface
import java.net.Inet4Address

const val DEFAULT_HA_IP = ""
const val DEFAULT_HA_URL = ""
fun prefs(c: Context) = c.getSharedPreferences("voice", Context.MODE_PRIVATE)
fun privateIp(s: String): Boolean {
    val p=s.split(".").map { it.toIntOrNull() ?: -1 }
    return p.size==4 && p.all{it in 0..255} && (p[0]==10 || (p[0]==192 && p[1]==168) || (p[0]==172 && p[1] in 16..31))
}
fun remoteUrl(s:String):String? = try {
    val u=URI(s.trim()); if(u.scheme=="https" && u.host!=null && u.userInfo==null && u.query==null && u.fragment==null && (u.path.isNullOrEmpty() || u.path=="/")) s.trim().trimEnd('/') else null
}catch(_:Exception){null}

class MainActivity : Activity() {
    private var routed=false
    override fun onCreate(b:Bundle?){
        super.onCreate(b)
        runCatching { FotooLocationDb.ensureScheduled(this) }
        setContentView(android.view.View(this).apply{setBackgroundColor(android.graphics.Color.BLACK)})
    }
    override fun onWindowFocusChanged(hasFocus:Boolean){
        super.onWindowFocusChanged(hasFocus)
        if(!hasFocus||routed||isFinishing||isDestroyed)return
        routed=true
        if(MicIsolationGate.active(this)){finish();return}
        val p=prefs(this)
        val frame=PhotoFrameController.launchIntent(this,VideoReturn.framePackage(this))
        // Keep current settings; open settings instead if Fotoo or its overlay permissions are absent.
        if(frame==null||!PhotoFrameController.enabled(this)||!Settings.canDrawOverlays(this)||!PhotoFrameController.usageAllowed(this)){
            startActivity(Intent(this,DirectVoiceActivity::class.java));finish();return
        }
        if(!FrameService.running)runCatching{startForegroundService(Intent(this,FrameService::class.java))}
        if(p.getBoolean(MotionLogic.ENABLED,false)&&!MotionService.running&&
            checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)
            runCatching{startForegroundService(Intent(this,MotionService::class.java).setAction("restore"))}
        if(p.getBoolean("wake_enabled",false)&&!p.getBoolean("side_key_mode",false)&&!WakeService.running&&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)
            runCatching{startForegroundService(Intent(this,WakeService::class.java))}
        // Keep the visible activity until Android has handled service startup.
        Handler(Looper.getMainLooper()).postDelayed({
            if(!isFinishing&&!isDestroyed&&!MasterPause.paused(this)){
                try{startActivity(frame)}catch(_:Exception){startActivity(Intent(this,DirectVoiceActivity::class.java))}
                finish()
            }
        },900)
    }
}
