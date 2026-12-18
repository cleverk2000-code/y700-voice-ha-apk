package local.y700.sensevoice

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import android.content.*
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.voice.*
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

// Android binds the selected default assistant at boot. User consent remains
// the gate; never start a microphone if wake listening was not enabled.
class LocalAssistantService:VoiceInteractionService(){
    override fun onReady(){
        super.onReady()
        if(MasterPause.paused(this))return
        if(PhotoFrameController.enabled(this)){
            try{startForegroundService(Intent(this,FrameService::class.java))}catch(_:Exception){/* Manual start remains available. */}
        }
        if(!prefs(this).getBoolean("side_key_mode",false)&&prefs(this).getBoolean("wake_enabled",false)&&checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED){
            try{
                startForegroundService(Intent(this,WakeService::class.java))
            }catch(_:Exception){WakeService.status="자동 시작 제한 · 앱에서 대기 시작"}
        }
    }
    override fun onLaunchVoiceAssistFromKeyguard(){
        if(MasterPause.paused(this))return
        if(prefs(this).getBoolean("side_key_mode",false)){
            startActivity(Intent(this,SideKeyVoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    override fun onShutdown(){stopService(Intent(this,WakeService::class.java));super.onShutdown()}
}
class LocalAssistantSessionService:VoiceInteractionSessionService(){
    override fun onNewSession(args:Bundle?):VoiceInteractionSession=object:VoiceInteractionSession(this){
        override fun onShow(args:Bundle?,showFlags:Int){
            super.onShow(args,showFlags)
            if(MasterPause.paused(context)){hide();return}
            try{
                val target=if(prefs(context).getBoolean("side_key_mode",false))SideKeyVoiceActivity::class.java else DirectVoiceActivity::class.java
                startAssistantActivity(Intent(context,target))
            }finally{hide()}
        }
    }
}
class LocalRecognitionService:RecognitionService(){
    // This app implements its own local capture pipeline, not arbitrary third-party
    // Android speech recognizer requests.
    override fun onStartListening(i:Intent?,c:Callback){c.error(SpeechRecognizer.ERROR_CLIENT)}
    override fun onStopListening(c:Callback){}
    override fun onCancel(c:Callback){}
}

/** Private, user-invoked entry point. No recording before secure keyguard is dismissed. */
class SideKeyVoiceActivity:Activity(){
    private var dispatched=false
    private var dismissing=false
    private val handler=Handler(Looper.getMainLooper())
    override fun onCreate(b:Bundle?){
        super.onCreate(b)
        if(Build.VERSION.SDK_INT>=27){setShowWhenLocked(true);setTurnScreenOn(true)}
        else window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        setContentView(FrameLayout(this))
    }
    override fun onResume(){super.onResume();if(hasWindowFocus())attempt()}
    override fun onWindowFocusChanged(hasFocus:Boolean){
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus)attempt()
    }
    private fun fail(message:String){
        Toast.makeText(this,message,Toast.LENGTH_LONG).show()
        finish()
    }
    private fun attempt(){
        if(dispatched||dismissing||isFinishing||isDestroyed||!hasWindowFocus())return
        if(MasterPause.paused(this)){finish();return}
        val p=prefs(this)
        if(!p.getBoolean("side_key_mode",false)){finish();return}
        val keyguard=getSystemService(KeyguardManager::class.java)
        if(keyguard.isKeyguardLocked){
            dismissing=true
            keyguard.requestDismissKeyguard(this,object:KeyguardManager.KeyguardDismissCallback(){
                override fun onDismissSucceeded(){dismissing=false;handler.post{attempt()}}
                override fun onDismissCancelled(){finish()}
                override fun onDismissError(){fail("잠금 해제 후 다시 호출하세요.")}
            })
            return
        }
        if(keyguard.isDeviceLocked){fail("잠금 해제 후 다시 호출하세요.");return}
        if(WakeService.running){finish();return}
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            fail("Slideshow 앱에서 마이크 권한을 먼저 허용하세요.");return
        }
        if(!Settings.canDrawOverlays(this)){fail("Slideshow 앱에서 음성제어 창 표시 권한을 허용하세요.");return}
        if(GoogleSpeech.component(this)==null){fail("Google 음성인식 서비스를 찾지 못했습니다.");return}
        val url=remoteUrl(p.getString("remote_url",DEFAULT_HA_URL)?:DEFAULT_HA_URL)
        if(url==null||AuthVault.get(this,url)==null){fail("Slideshow 앱에서 HA 인증을 먼저 등록하세요.");return}
        dispatched=true
        p.edit().putBoolean("wake_enabled",false).apply()
        try{
            startForegroundService(Intent(this,WakeService::class.java).setAction("send_once"))
            handler.postDelayed({if(!isFinishing)finish()},1200)
        }catch(_:Exception){fail("음성 서비스 시작 실패")}
    }
    override fun onDestroy(){handler.removeCallbacksAndMessages(null);super.onDestroy()}
}
