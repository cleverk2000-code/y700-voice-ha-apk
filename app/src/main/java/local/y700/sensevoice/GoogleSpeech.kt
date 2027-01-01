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
    @Volatile var lastRecovered=false
        private set
    @Volatile var lastRecoveryStable=false
        private set
    @Volatile var lastMusicOnly=false
        private set
    private class Session{
        @Volatile var live=false
        @Volatile var pcmError=false
        @Volatile var sent=false
        var silence:RetrySilenceTimer?=null
        val done=CountDownLatch(1)
        val finished=AtomicBoolean(false)
        val ended=AtomicBoolean(false)
        val endPlayed=AtomicBoolean(false)
        var quiet=false
        val readyCue=AtomicBoolean(false)
        @Volatile var text:String?=null
        @Volatile var failure:String?=null
        @Volatile var heard=false
        @Volatile var commandPartialSeen=false
        var providerEnded=false
        @Volatile var localEndpoint=false
        val partialHistory=FinalPartialHistory()
        @Volatile var noSpeech=false
        var recognizer:SpeechRecognizer?=null
        var timeout:Runnable?=null
    }
    private fun endCue(s:Session){
        s.ended.set(true)
        if(s.endPlayed.compareAndSet(false,true))cues.end()
    }
    private fun finish(s:Session,text:String?=null,error:String?=null,noSpeech:Boolean=false){
        if(!s.finished.compareAndSet(false,true))return
        s.text=text;s.failure=error;s.noSpeech=noSpeech
        s.timeout?.let{main.removeCallbacks(it)}
        s.silence?.stop()
        try{s.recognizer?.cancel()}catch(_:Exception){}
        try{s.recognizer?.destroy()}catch(_:Exception){}
        s.recognizer=null
        if(error!="취소됨"&&!s.pcmError&&(!s.quiet||(text!=null&&text!=WakeTranscript.FOLLOW_READY)))endCue(s)
        s.done.countDown()
    }
    fun canAcceptHandoff()=android.os.Build.VERSION.SDK_INT>=33&&android.os.SystemClock.elapsedRealtime()>=directUntil
    fun cancel(){val s=current?:return;main.post{finish(s,error="취소됨")}}
    fun recognize(silenceTimeoutMs:Long=0L,partial:((String)->Unit)?=null,
        start:WakePcmStart?=null,follow:((String)->String?)?=null,
        recovery:FinalRecoveryMode=FinalRecoveryMode.NONE,alive:()->Boolean):String{
        if(start!=null){
            // The captured utterance must never be resent to a new recognizer.
            // If PCM ingress is rejected, the caller opens a fresh ready-chime turn.
            try{return session(silenceTimeoutMs,partial,alive,true,start,follow,recovery)}
            catch(_:PcmUnavailable){directUntil=android.os.SystemClock.elapsedRealtime()+60000;throw NoSpeechVoice("연속 음성 입력을 열지 못했습니다.")}
            finally{start.close()}
        }
        val p=prefs(context)
        val usePcm=android.os.Build.VERSION.SDK_INT>=33 &&
            android.os.SystemClock.elapsedRealtime()>=directUntil &&
            WakeFrontEndProfile.preference(p.getString(WakeFrontEndProfile.KEY,null),android.os.Build.MODEL)==WakeFrontEndProfile.BEAMFORM
        if(usePcm){
            try{return session(silenceTimeoutMs,partial,alive,true,null,follow,recovery)}
            catch(_:PcmUnavailable){
                directUntil=android.os.SystemClock.elapsedRealtime()+60000
                android.util.Log.w("Y700PCM","PCM_DIRECT_FALLBACK")
            }
        }
        return session(silenceTimeoutMs,partial,alive,false,null,follow,recovery)
    }
    private class PcmUnavailable:Exception()
    private fun session(silenceTimeoutMs:Long,partial:((String)->Unit)?,alive:()->Boolean,external:Boolean,
        start:WakePcmStart?,follow:((String)->String?)?,recovery:FinalRecoveryMode):String{
        check(alive()){"취소됨"}
        // Drain the previous end/TTS cue before activating the next microphone session.
        if(start==null)cues.awaitQuiet()
        check(alive()){"취소됨"}
        lastAlternatives=emptyList()
        lastRecovered=false
        lastRecoveryStable=false
        lastMusicOnly=false
        val input=if(external)start?.mic?:runCatching{StereoInput.open(context)}.getOrNull()?:throw PcmUnavailable() else null
        fun closeMic(){if(start!=null)start.close() else input?.close()}
        val pipe=if(external)runCatching{CommandPcm()}.getOrNull()?:run{closeMic();throw PcmUnavailable()} else null
        val quietMode=(start!=null&&!start.readyCue)||follow!=null
        val route=if(follow!=null)"follow" else if(start?.readyCue==true)"buffered_ready" else if(start!=null)"continuous" else if(external)"ready_pcm" else "ready_platform"
        fun transformed(line:String):String?=when{
            follow!=null->follow(line)
            start!=null->WakeTranscript.command(line,start.phrase,start.knownPrefixes)
            else->line.trim().takeIf{it.isNotEmpty()}
        }
        val s=Session().apply{this.quiet=quietMode;live=quietMode};current=s
        fun terminalFallback(raw:List<String?>,error:Int?=null):FinalRecovered?{
            if(!s.heard||!alive()||follow!=null||s.finished.get()||current!==s)return null
            return s.partialHistory.recover(raw,s.providerEnded||s.localEndpoint,
                android.os.SystemClock.elapsedRealtime(),recovery,error)?.also{
                lastRecovered=true
                lastRecoveryStable=it.stable
                lastMusicOnly=it.musicOnly
            }
        }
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
                        if(quietMode){
                            window.stage(if(start!=null)"이어 말하기 · 듣는 중…" else "추가 명령 대기…")
                            s.silence?.ready()
                            return
                        }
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
                    override fun onEndOfSpeech(){if(!s.finished.get()){s.providerEnded=true;window.stage("구글 음성인식 중…");if(quietMode)s.ended.set(true) else endCue(s)}}
                    override fun onError(code:Int){
                        if(external&&!s.heard&&(code==SpeechRecognizer.ERROR_AUDIO||code==SpeechRecognizer.ERROR_CLIENT||
                            code==SpeechRecognizer.ERROR_RECOGNIZER_BUSY||pipe?.consumed==0))s.pcmError=true
                        if(s.finished.get())return
                        val fallback=terminalFallback(emptyList(),code)
                        android.util.Log.i("Y700VoiceFinal","route="+route+" callback=error code="+code+
                            " heard="+s.heard+" usablePartial="+s.commandPartialSeen+" musicOnly="+lastMusicOnly)
                        if(fallback!=null){finish(s,text=fallback.text);return}
                        finish(s,error=errorMessage(code),noSpeech=noSpeechError(code,s.heard)||
                            (quietMode&&!s.commandPartialSeen&&code in setOf(SpeechRecognizer.ERROR_NO_MATCH,SpeechRecognizer.ERROR_SPEECH_TIMEOUT)))
                    }
                    override fun onResults(results:Bundle?){
                        if(s.finished.get())return
                        val raw=results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        val choices=FinalRecognition.choices(raw,::transformed)
                        val recovered=if(choices.isEmpty())terminalFallback(raw) else null
                        lastAlternatives=choices.drop(1)
                        android.util.Log.i("Y700VoiceFinal","route="+route+" callback=results raw="+raw.size+
                            " nonblank="+raw.count{!it.isNullOrBlank()}+" usable="+choices.size+
                            " heard="+s.heard+" usablePartial="+s.commandPartialSeen+
                            " providerEnded="+s.providerEnded+" localEndpoint="+s.localEndpoint+
                            " recovered="+lastRecovered+" stable="+lastRecoveryStable+" musicOnly="+lastMusicOnly)
                        val text=choices.firstOrNull()?:recovered?.text
                        if(text.isNullOrBlank()){
                            // No usable terminal result. Retry through the existing
                            // bounded flow, with a fresh cue after a seamless miss.
                            finish(s,error="음성을 인식하지 못했습니다.",
                                noSpeech=if(quietMode)!s.commandPartialSeen||raw.all{it.isNullOrBlank()} else !s.heard)
                        }else finish(s,text=text)
                    }
                    override fun onPartialResults(results:Bundle?){
                        if(!s.finished.get())results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull{!it.isNullOrBlank()}?.let{
                                s.heard=true;s.silence?.stop()
                                val value=transformed(it)
                                if(follow==null)s.partialHistory.observe(value,android.os.SystemClock.elapsedRealtime())
                                value?.let{
                                    if(it!=WakeTranscript.FOLLOW_READY)s.commandPartialSeen=true
                                    if(follow==null){window.partial(it);partial?.invoke(it)}
                                }
                            }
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
                s.timeout=Runnable{finish(s,error="음성인식 시간 초과",noSpeech=follow!=null||!s.heard)}.also{main.postDelayed(it,if(follow!=null)5200L else 25000L)}
                r.startListening(intent)
                s.sent=true
            }catch(e:Exception){s.pcmError=external;finish(s,error=e.message?:"음성인식 시작 실패")}
        }
        try{
            if(input!=null&&pipe!=null){
                try{
                    val front=start?.front?:WakeFrontEnd(WakeFrontEndProfile.BEAMFORM)
                    try{
                            val level=start?.gain?:FarFieldGain()
                            val enhancer=if(prefs(context).getBoolean(VoiceUpgrade.NOISE,true))VoiceEnhancer() else null
                            val manual=WakeTuning.gain(prefs(context).getInt(WakeTuning.GAIN,0))
                            val started=android.os.SystemClock.elapsedRealtime()
                            var lastVoice=0L
                            var voiced=0
                            var logged=false
                            var seeded=false
                            while(alive()&&!s.finished.get()&&!s.ended.get()){
                                if(start!=null&&!s.sent){Thread.sleep(4);continue}
                                if(start!=null&&!seeded){
                                    seeded=true
                                    start.seed.forEach{frame->pipe.write(frame){alive()&&!s.finished.get()&&!s.ended.get()}}
                                }
                                input.read(front.input)
                                val now=android.os.SystemClock.elapsedRealtime()
                                if(!s.sent)continue
                                front.advance()
                                check(!front.spatialDegraded)
                                // Do not forward the ready chime to the recognizer.
                                var commandFrame=front.output
                                if(!s.live && (s.readyCue.get()||(start==null&&now-started<1200))){
                                    front.output.fill(0)
                                }else{
                                    val speaking=level.apply(front.output,manual,front.speechProb,front.snrTenths)
                                    if(speaking){voiced++;lastVoice=now}
                                    commandFrame=enhancer?.apply(front.output,front.speechProb,speaking)?:front.output
                                }
                                pipe.write(commandFrame){alive()&&!s.finished.get()&&!s.ended.get()}
                                if(!logged&&pipe.consumed>=6400){
                                    android.util.Log.i("Y700PCM","COMMAND_BEAM_16K consumed="+pipe.consumed)
                                    logged=true
                                }
                                // A locally observed complete voiced utterance followed
                                // by silence is valid endpoint evidence even if the
                                // external-PCM provider skips onEndOfSpeech.
                                if(voiced>=6&&s.heard&&now-lastVoice>1400){
                                    s.localEndpoint=true
                                    break
                                }
                                if(now-started>=15000||(!s.heard&&voiced<6&&now-started>6500L))break
                            }
                    }finally{if(start==null)front.close()}
                }catch(t:Throwable){
                    if(!s.finished.get()&&!s.ended.get()){
                        s.pcmError=true
                        main.post{finish(s,error="마이크 입력 전환")}
                    }
                }finally{try{closeMic()}finally{pipe.eof()}}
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
