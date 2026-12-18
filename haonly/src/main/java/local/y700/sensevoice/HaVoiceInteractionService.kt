package local.y700.sensevoice

import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

class HaVoiceInteractionService:VoiceInteractionService()
class HaSideKeyActivity:HaVoiceActivity(){
    override val sideKeyEntry=true
}
class HaFallbackAssistActivity:HaVoiceActivity(){
    override val sideKeyEntry=true
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        if(intent?.action!=Intent.ACTION_ASSIST||!isAssistant())finish()
    }
    override fun onWindowFocusChanged(hasFocus:Boolean){
        if(!isFinishing)super.onWindowFocusChanged(hasFocus)
    }
}
class HaVoiceSessionService:VoiceInteractionSessionService(){
    override fun onNewSession(args:Bundle?):VoiceInteractionSession=object:VoiceInteractionSession(this){
        override fun onCreate(){
            super.onCreate()
            setDisabledShowContext(SHOW_WITH_ASSIST or SHOW_WITH_SCREENSHOT)
        }
        override fun onPrepareShow(args:Bundle?,showFlags:Int){
            super.onPrepareShow(args,showFlags)
            setUiEnabled(false)
        }
        override fun onShow(args:Bundle?,showFlags:Int){
            super.onShow(args,showFlags)
            try{
                if(context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked!=true)
                    startAssistantActivity(Intent(context,HaSideKeyActivity::class.java))
            }finally{hide()}
        }
    }
}
// Android expects assistant recognition metadata on some builds. App speech is
// handled by the device's selected external recognizer, never by this endpoint.
class HaRecognitionBridge:RecognitionService(){
    override fun onStartListening(intent:Intent?,callback:Callback){callback.error(SpeechRecognizer.ERROR_CLIENT)}
    override fun onStopListening(callback:Callback){}
    override fun onCancel(callback:Callback){}
}
