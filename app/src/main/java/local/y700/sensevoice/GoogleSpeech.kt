package local.y700.sensevoice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Use a discovered Google provider, not this app's own recognition service. */
internal class GoogleSpeech(private val context:Context,private val window:VoiceWindow,private val cues:VoiceCues){
    companion object{
        fun component(c:Context):ComponentName?{
            val providers=c.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE),0)
                .mapNotNull{it.serviceInfo?.takeIf{s->s.enabled&&s.exported&&s.applicationInfo.enabled}}
                .filter{it.packageName in setOf("com.google.android.googlequicksearchbox","com.google.android.tts")}
                .map{ComponentName(it.packageName,it.name)}
            val preferred=Settings.Secure.getString(c.contentResolver,"voice_recognition_service")?.let{ComponentName.unflattenFromString(it)}
            return providers.firstOrNull{it==preferred}?:providers.firstOrNull{it.packageName=="com.google.android.googlequicksearchbox"}?:providers.firstOrNull()
        }
        // NO_MATCH alone is ambiguous; preserve retries after a detected utterance.
        fun noSpeechError(code:Int,heard:Boolean)=!heard&&
            (code==SpeechRecognizer.ERROR_SPEECH_TIMEOUT||code==SpeechRecognizer.ERROR_NO_MATCH)
        fun errorMessage(code:Int):String=when(code){
            SpeechRecognizer.ERROR_NO_MATCH,SpeechRecognizer.ERROR_SPEECH_TIMEOUT->"음성을 인식하지 못했습니다."
            SpeechRecognizer.ERROR_NETWORK,SpeechRecognizer.ERROR_NETWORK_TIMEOUT,SpeechRecognizer.ERROR_SERVER->"구글 음성 서비스 연결 실패"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS->"마이크 권한 확인"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY->"음성인식 서비스 사용 중"
            SpeechRecognizer.ERROR_AUDIO->"마이크 오류"
            else->"구글 음성인식 오류 ("+code+")"
        }
    }
    private val main=Handler(Looper.getMainLooper())
    @Volatile private var current:Session?=null
    @Volatile var lastAlternatives:List<String> = emptyList()
        private set
    @Volatile private var directUntil=0L
    private class Session{
        @Volatile var live=false
        @Volatile var pcmError=false
        @Volatile var sent=false
        var silence:RetrySilenceTimer?=null
        val done=CountDownLatch(1)
        val finished=AtomicBoolean(false)
        val ended=AtomicBoolean(false)
        val readyCue=AtomicBoolean(false)
        @Volatile var text:String?=null
        @Volatile var failure:String?=null
        @Volatile var heard=false
        @Volatile var partialSeen=false
        @Volatile var noSpeech=false
        var recognizer:SpeechRecognizer?=null
        var timeout:Runnable?=null
    }
    private fun endCue(s:Session){if(s.ended.compareAndSet(false,true))cues.end()}
    private fun finish(s:Session,text:String?=null,error:String?=null,noSpeech:Boolean=false){
        if(!s.finished.compareAndSet(false,true))return
        s.text=text;s.failure=error;s.noSpeech=noSpeech
        s.timeout?.let{main.removeCallbacks(it)}
        s.silence?.stop()
        try{s.recognizer?.cancel()}catch(_:Exception){}
        try{s.recognizer?.destroy()}catch(_:Exception){}
        s.recognizer=null
        if(error!="취소됨"&&!s.pcmError)endCue(s)
        s.done.countDown()
    }
    fun cancel(){val s=current?:return;main.post{finish(s,error="취소됨")}}
    fun recognize(silenceTimeoutMs:Long=0L,partial:((String)->Unit)?=null,alive:()->Boolean):String{
        val p=prefs(context)
        val usePcm=android.os.Build.VERSION.SDK_INT>=33 &&
            android.os.SystemClock.elapsedRealtime()>=directUntil &&
            WakeFrontEndProfile.preference(p.getString(WakeFrontEndProfile.KEY,null),android.os.Build.MODEL)==WakeFrontEndProfile.BEAMFORM
        if(usePcm){
            try{return session(silenceTimeoutMs,partial,alive,true)}
            catch(_:PcmUnavailable){
                directUntil=android.os.SystemClock.elapsedRealtime()+60000
                android.util.Log.w("Y700PCM","PCM_DIRECT_FALLBACK")
            }
        }
        return session(silenceTimeoutMs,partial,alive,false)
    }
    private class PcmUnavailable:Exception()
    private fun session(silenceTimeoutMs:Long,partial:((String)->Unit)?,alive:()->Boolean,external:Boolean):String{
        check(alive()){"취소됨"}
        // Drain the previous end/TTS cue before activating the next microphone session.
        cues.awaitQuiet()
        check(alive()){"취소됨"}
        lastAlternatives=emptyList()
        val input=if(external)runCatching{StereoInput.open(context)}.getOrNull()?:throw PcmUnavailable() else null
        val pipe=if(external)runCatching{CommandPcm()}.getOrNull()?:run{input?.close();throw PcmUnavailable()} else null
        val s=Session();current=s
        main.post{
            if(!alive()||s.finished.get()){finish(s,error="취소됨");return@post}
            try{
                val provider=component(context)?:error("Google 음성인식 서비스 없음")
                val r=SpeechRecognizer.createSpeechRecognizer(context,provider)
                s.recognizer=r
                s.silence=RetrySilenceTimer(main,silenceTimeoutMs){
                    if(!s.heard&&!s.finished.get()){
                        android.util.Log.i("Y700VoiceRetry","retry silence timeout ms="+silenceTimeoutMs)
                        finish(s,error="음성이 감지되지 않았습니다.",noSpeech=true)
                    }
                }
                r.setRecognitionListener(object:RecognitionListener{
                    override fun onReadyForSpeech(params:Bundle?){
                        if(s.finished.get()||!s.readyCue.compareAndSet(false,true))return
                        window.stage("말씀하세요 · 구글 음성인식")
                        android.util.Log.i("Y700VoiceCue","recognizer_ready")
                        cues.start(alive={alive()&&!s.finished.get()&&!s.ended.get()}){
                            s.live=true
                            main.post{if(!s.finished.get()&&!s.heard&&!s.ended.get())s.silence?.ready()}
                        }
                    }
                    override fun onBeginningOfSpeech(){if(!s.finished.get()){s.heard=true;s.silence?.stop();window.stage("듣는 중…")}}
                    override fun onRmsChanged(rmsdB:Float){}
                    override fun onBufferReceived(buffer:ByteArray?){}
                    override fun onEndOfSpeech(){if(!s.finished.get()){window.stage("구글 음성인식 중…");endCue(s)}}
                    override fun onError(code:Int){
                        if(external&&!s.heard&&(code==SpeechRecognizer.ERROR_AUDIO||code==SpeechRecognizer.ERROR_CLIENT||
                            code==SpeechRecognizer.ERROR_RECOGNIZER_BUSY||pipe?.consumed==0))s.pcmError=true
                        finish(s,error=errorMessage(code),noSpeech=noSpeechError(code,s.heard))
                    }
                    override fun onResults(results:Bundle?){
                        val raw=results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        val choices=raw.map{it.trim()}.filter{it.isNotBlank()}.distinct().take(5)
                        if(!s.finished.get())android.util.Log.i("Y700VoiceFinal","route="+(if(external)"ready_pcm" else "ready_platform")+
                            " callback=results raw="+raw.size+" nonblank="+raw.count{it.isNotBlank()}+" usable="+choices.size+
                            " heard="+s.heard+" usablePartial="+s.partialSeen)
                        if(!s.finished.get())lastAlternatives=choices.drop(1)
                        val text=choices.firstOrNull()
                        if(text.isNullOrBlank())finish(s,error="인식된 문장이 없습니다.",noSpeech=!s.heard) else finish(s,text=text)
                    }
                    override fun onPartialResults(results:Bundle?){
                        if(!s.finished.get())results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf{it.isNotBlank()}?.let{s.heard=true;s.partialSeen=true;s.silence?.stop();window.partial(it);partial?.invoke(it)}
                    }
                    override fun onEvent(eventType:Int,params:Bundle?){}
                })
                val intent=Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE,"ko-KR")
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true)
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,5)
                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,false)
                pipe?.attach(intent)
                s.timeout=Runnable{finish(s,error="음성인식 시간 초과",noSpeech=!s.heard)}.also{main.postDelayed(it,25000)}
                r.startListening(intent)
                s.sent=true
            }catch(e:Exception){s.pcmError=external;finish(s,error=e.message?:"음성인식 시작 실패")}
        }
        try{
            if(input!=null&&pipe!=null){
                try{
                    input.use{mic->
                        WakeFrontEnd(WakeFrontEndProfile.BEAMFORM).use{front->
                            val level=FarFieldGain()
                            val manual=WakeTuning.gain(prefs(context).getInt(WakeTuning.GAIN,0))
                            val start=android.os.SystemClock.elapsedRealtime()
                            var lastVoice=0L
                            var voiced=0
                            var logged=false
                            while(alive()&&!s.finished.get()&&!s.ended.get()){
                                mic.read(front.input)
                                val now=android.os.SystemClock.elapsedRealtime()
                                if(!s.sent)continue
                                front.advance()
                                check(!front.spatialDegraded)
                                // Do not forward the ready chime to the recognizer.
                                if(!s.live && (s.readyCue.get()||now-start<1200)){
                                    front.output.fill(0)
                                }else if(level.apply(front.output,manual,front.speechProb,front.snrTenths)){
                                    voiced++
                                    lastVoice=now
                                }
                                pipe.write(front.output){alive()&&!s.finished.get()&&!s.ended.get()}
                                if(!logged&&pipe.consumed>=6400){
                                    android.util.Log.i("Y700PCM","COMMAND_BEAM_16K consumed="+pipe.consumed)
                                    logged=true
                                }
                                if(now-start>=15000 || (voiced>=6 && s.heard && now-lastVoice>1400) ||
                                    (!s.heard&&voiced<6&&now-start>6500))break
                            }
                        }
                    }
                }catch(t:Throwable){
                    if(!s.finished.get()&&!s.ended.get()){
                        s.pcmError=true
                        main.post{finish(s,error="마이크 입력 전환")}
                    }
                }finally{pipe.eof()}
            }
            if(!s.done.await(30,TimeUnit.SECONDS)){
                main.post{finish(s,error="음성인식 시간 초과",noSpeech=!s.heard)}
                s.done.await(1,TimeUnit.SECONDS);cues.awaitQuiet()
                check(alive()){"취소됨"}
                if(external&&!s.heard)throw PcmUnavailable()
                if(!s.heard)throw NoSpeechVoice("음성이 감지되지 않았습니다.")
                throw RetryableVoice("음성인식 시간 초과")
            }
            cues.awaitQuiet()
            check(alive()){"취소됨"}
            if(external&&s.failure!=null&&s.failure!="취소됨"&&!s.heard&&(s.pcmError||pipe?.consumed==0))throw PcmUnavailable()
            s.failure?.let{if(s.noSpeech)throw NoSpeechVoice(it) else throw RetryableVoice(it)}
            return s.text?:throw RetryableVoice("인식 결과 없음")
        }finally{
            main.post{finish(s,error="취소됨")}
            pipe?.close()
            current=null
        }
    }
}

/** Main-thread-only one-shot timer. It starts when the provider is ready, not during TTS,
 * and is permanently disarmed by speech onset, a partial result or session teardown. */
internal class RetrySilenceTimer(private val handler:Handler,private val delayMs:Long,onSilence:()->Unit){
    private var started=false
    private var stopped=false
    private val task=Runnable{if(!stopped){stopped=true;onSilence()}}
    fun ready(){if(delayMs>0&&!started&&!stopped){started=true;handler.postDelayed(task,delayMs)}}
    fun stop(){stopped=true;handler.removeCallbacks(task)}
}
