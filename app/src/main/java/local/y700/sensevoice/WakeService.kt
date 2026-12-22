package local.y700.sensevoice

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.*
import android.os.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import io.homeassistant.companion.android.microwakeword.MicroWakeWord
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Wake audio stays local. Google receives only the wake-activated utterance. */
class WakeService:Service(){
    companion object{
        @Volatile var status="중지"
        @Volatile var running=false
        @Volatile var testStatus="시험 대기"
        @Volatile var testMicPercent=0
        private val tuningRevision=java.util.concurrent.atomic.AtomicInteger()
        fun reloadTuning(){tuningRevision.incrementAndGet()}
    }
    private val alive=AtomicBoolean(false)
    private lateinit var voiceWindow:VoiceWindow
    private lateinit var google:GoogleSpeech
    private lateinit var cues:VoiceCues
    private lateinit var melon:MelonController
    private lateinit var youtube:YouTubeController
    private lateinit var information:GroqInformation
    private lateinit var screenWake:ScreenWake
    private var thread:Thread?=null
    @Volatile private var recorder:AudioRecord?=null
    @Volatile private var wakeTestEnd=0L
    @Volatile private var testHits=0
    @Volatile private var speechBusy=false
    private val speechTestRequest=AtomicBoolean(false)
    @Volatile private var request:Call?=null
    private var tts:TextToSpeech?=null
    @Volatile private var ttsReady=false
    private data class Synthesis(val id:String,val done:CountDownLatch=CountDownLatch(1),@Volatile var ok:Boolean=false)
    @Volatile private var synthesis:Synthesis?=null
    private var lock:PowerManager.WakeLock?=null
    private val client=OkHttpClient.Builder().connectTimeout(8,TimeUnit.SECONDS).readTimeout(20,TimeUnit.SECONDS)
        .writeTimeout(10,TimeUnit.SECONDS).retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
    private val catalog=HaNameCatalog(client)
    private val catalogWorker=java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var cachedAreas:List<NamedTarget> = emptyList()
    @Volatile private var cachedOrigin:String?=null
    @Volatile private var cachedAuth:String?=null
    override fun onBind(i:Intent?)=null
    override fun onCreate(){
        super.onCreate()
        voiceWindow=VoiceWindow(this)
        information=GroqInformation(this)
        cues=VoiceCues(this)
        google=GoogleSpeech(this,voiceWindow,cues)
        screenWake=ScreenWake(this)
        melon=MelonController(this)
        youtube=YouTubeController(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("wake_local","음성 호출 대기",NotificationManager.IMPORTANCE_LOW))
        tts=TextToSpeech(this){code->
            if(code==TextToSpeech.SUCCESS){
                val engine=tts
                val voice=engine?.voices?.filter{it.locale.language=="ko"&&!it.isNetworkConnectionRequired}?.maxByOrNull{it.quality}
                if(voice!=null){engine?.voice=voice;ttsReady=true}
            }
        }
        tts?.setOnUtteranceProgressListener(object:UtteranceProgressListener(){
            override fun onStart(id:String?){}
            override fun onDone(id:String?){synthesis?.takeIf{it.id==id}?.let{it.ok=true;it.done.countDown()}}
            @Deprecated("Deprecated in Java") override fun onError(id:String?){synthesis?.takeIf{it.id==id}?.done?.countDown()}
        })
    }
    private fun note():Notification{
        val open=PendingIntent.getActivity(this,11,Intent(this,DirectVoiceActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop=PendingIntent.getService(this,12,Intent(this,WakeService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this,"wake_local").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Y700 · 음성 호출").setContentText(status).setOngoing(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null,"대기 중지",stop).build()).build()
    }
    private fun report(s:String){status=s;getSystemService(NotificationManager::class.java).notify(10302,note())}
    override fun onStartCommand(i:Intent?,flags:Int,startId:Int):Int{
        if(MasterPause.paused(this)){stopSelf();return START_NOT_STICKY}
        val p=prefs(this)
        if(i?.action=="stop"){p.edit().putBoolean("wake_enabled",false).apply();stopSelf();return START_NOT_STICKY}
        val kwsTest=i?.action==WakeTuning.LISTEN_TEST
        val speechTest=i?.action==WakeTuning.SPEECH_TEST
        val once=i?.action in listOf("test_once","send_once")||speechTest||kwsTest
        if((!once&&(!p.getBoolean("wake_enabled",false)||p.getBoolean("side_key_mode",false)))||checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){stopSelf();return START_NOT_STICKY}
        if(kwsTest||speechTest){
            if(speechBusy){testStatus="음성 처리 중입니다. 잠시 뒤 다시 시험하세요.";return if(p.getBoolean("wake_enabled",false))START_STICKY else START_NOT_STICKY}
            if(kwsTest){testHits=0;testMicPercent=0;wakeTestEnd=SystemClock.elapsedRealtime()+WakeTuning.TEST_MS;testStatus="호출어 시험 준비 중…"}
            else {wakeTestEnd=0L;speechTestRequest.set(true);testStatus="Google 음성인식 준비 중…"}
        }
        if(alive.get())return if(p.getBoolean("side_key_mode",false)||!p.getBoolean("wake_enabled",false))START_NOT_STICKY else START_STICKY
        try{
            status="준비 중"
            if(Build.VERSION.SDK_INT>=34)startForeground(10302,note(),ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(10302,note())
        }catch(_:Exception){status="Android 마이크 권한 제한 · 앱에서 시작";stopSelf();return START_NOT_STICKY}
        if(!alive.compareAndSet(false,true))return if(once||p.getBoolean("side_key_mode",false))START_NOT_STICKY else START_STICKY
        running=true
        if(p.getBoolean("awake",true))lock=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Y700GoogleVoice:wake").apply{setReferenceCounted(false);acquire()}
        val test=i?.action=="test_once"
        thread=Thread({loop(once,test,kwsTest,speechTest)},"local-wake-word").apply{start()}
        return if(once)START_NOT_STICKY else START_STICKY
    }
    private fun openRecorder():AudioRecord{
        val min=AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
        require(min>0){"마이크 형식 오류"}
        val r=AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,maxOf(min*2,4096))
        try{
            check(r.state==AudioRecord.STATE_INITIALIZED){"마이크 초기화 실패"}
            r.startRecording()
            check(r.recordingState==AudioRecord.RECORDSTATE_RECORDING){"마이크 시작 실패"}
            recorder=r;return r
        }catch(e:Exception){r.release();throw e}
    }
    private fun releaseRecorder(){
        val r=recorder;recorder=null
        try{r?.stop()}catch(_:Exception){}
        try{r?.release()}catch(_:Exception){}
    }
    private fun listen(retries:Int):String{
        check(alive.get()){"취소됨"}
        screenWake.begin()
        val text=try{google.recognize(VoiceRetry.silenceTimeout(retries)){alive.get()}.trim()}catch(e:NoSpeechVoice){
            if(VoiceRetry.cancelOnSilence(retries))throw SilentCancelVoice()
            throw e
        }
        check(alive.get()){"취소됨"}
        if(VoiceRetry.cancelled(text))throw CancelVoice()
        if(!text.any{it.isLetterOrDigit()})throw RetryableVoice("음성을 인식하지 못했습니다.")
        return text
    }
    private fun handleCommand(test:Boolean){
        val videoOrigin=if(!test)VideoReturn.foreground(this) else null
        val origin=remoteUrl(prefs(this).getString("remote_url",DEFAULT_HA_URL)?:"")
        val token=origin?.let{AuthVault.get(this,it)}
        if(origin!=cachedOrigin||token!=cachedAuth){cachedAreas=emptyList();cachedOrigin=origin;cachedAuth=token}
        val showAreas=prefs(this).getBoolean("voice_show_areas",true)
        val session=voiceWindow.begin(test,if(showAreas)cachedAreas else emptyList(),showAreas)
        val future=if(origin!=null&&token!=null)catalogWorker.submit<List<NamedTarget>>{
            val targets=catalog.fetch(origin,token)
            cachedAreas=AreaControl.sorted(targets)
            if(showAreas)voiceWindow.areas(session,cachedAreas)
            targets
        }else null
        report("구글 음성인식 시작")
        var retries=0
        var silentCancel=false
        if(!test)melon.beginVoice()
        // A shared budget for initial command, failed device selections and re-recognition.
        fun retry(reason:String):Boolean{
            if(!alive.get())return false
            val prompt=VoiceRetry.failurePrompt(reason,retries)
            if(retries>=VoiceRetry.MAX_RETRIES){
                voiceWindow.answer(prompt,true);speak(prompt);return false
            }
            retries++
            voiceWindow.retry(prompt,retries)
            speak(prompt)
            return alive.get()
        }
        try{
            while(alive.get()){
                try{
                    val t=SystemClock.elapsedRealtime()
                    val text=listen(retries)
                    voiceWindow.recognized(text,SystemClock.elapsedRealtime()-t,test)
                    val video=YouTubeRouter.parse(text)
                    if(video!=null){
                        if(test){voiceWindow.answer("유튜브 명령 시험 성공 · 실제 실행 없음");speak("유튜브 명령 인식에 성공했습니다.");return}
                        FrameService.voiceDestination("keep")
                        voiceWindow.stage("유튜브 명령 처리 중…")
                        val reply=youtube.execute(video){alive.get()}
                        if(reply.ok&&video.action in setOf(YouTubeAction.PLAY,YouTubeAction.SEARCH,YouTubeAction.OPEN,YouTubeAction.RESUME)){
                            VideoReturn.started(videoOrigin,VideoReturn.framePackage(this))
                            melon.yieldToVideo()
                        }
                        FrameService.voiceDestination(reply.destination)
                        if(alive.get()){voiceWindow.answer(reply.text,!reply.ok);speak(reply.text)}
                        return
                    }
                    val roomNames=cachedAreas.flatMap{listOf(it.name)+it.aliases}
                    val music=if(MelonController.enabled(this))MusicRouter.parse(text,roomNames) else null
                    if(music!=null){
                        if(test){voiceWindow.answer("음악 명령 시험 성공 · 실제 실행 없음");speak("음악 명령 인식에 성공했습니다.");return}
                        voiceWindow.stage("멜론 명령 처리 중…")
                        val alternates=if(music.action==MusicAction.SEARCH)google.lastAlternatives.mapNotNull{MusicRouter.parse(it,roomNames)}.filter{it.action==MusicAction.SEARCH&&MelonSearchLogic.alternateCompatible(music.query,it.query)}.map{it.query}.distinct().take(2)else emptyList()
                        var choiceEnded=false
                        val reply=melon.execute(music,alternateQueries=alternates,choose=choose@{ options->
                            val menu=options.mapIndexed{i,label->(i+1).toString()+"번. "+label}.joinToString("\n")
                            fun show(){voiceWindow.candidates(text,menu+"\n곡 번호를 말씀하세요.")}
                            show()
                            speak("어느 곡인가요? "+menu.replace(" · ", " ").replace("\n", ". ")+". 번호를 말씀하세요.")
                            while(alive.get()){
                                try{
                                    val selected=MelonVoiceChoice.index(listen(maxOf(1,retries)),options.size)
                                    if(selected!=null)return@choose selected
                                    throw RetryableVoice("목록에 있는 곡 번호를 말씀해 주세요.")
                                }catch(e:RetryableVoice){
                                    if(!retry(e.message?:"곡 번호를 확인하지 못했습니다.")){choiceEnded=true;return@choose null}
                                    show()
                                }
                            }
                            null
                        }){alive.get()}
                        if(choiceEnded)return
                        FrameService.voiceDestination(reply.destination)
                        if(alive.get()){voiceWindow.answer(reply.text,!reply.ok);speak(reply.text)}
                        return
                    }
                    val info=if(prefs(this).getBoolean("voice_groq_enabled",true)&&GroqKeyVault.configured(this))
                        InfoQuestionRouter.parse(text){MusicRouter.areaPrefix(it,roomNames)} else null
                    if(info!=null){
                        if(test){
                            val reply="정보 질문 인식 성공 · 외부 조회 없음"
                            voiceWindow.answer(reply);speak(reply);return
                        }
                        FrameService.voiceDestination("keep")
                        voiceWindow.stage("정보 확인 중…")
                        val reply=information.answer(info,text){alive.get()}
                        if(alive.get())speak(reply.text,infoError=!reply.ok)
                        return
                    }
                    FrameService.voiceDestination("ha")
                    var corrected=text
                    var targetName:String?=null
                    var direct:HaGroup?=null
                    if(!test||token!=null){
                        check(origin!=null&&token!=null){"HA 인증 필요"}
                        voiceWindow.stage("HA 기기 이름 확인 중…")
                        val targets=try{future?.get(9,TimeUnit.SECONDS)?:error("HA 이름 목록 없음")}catch(e:Exception){
                            if(!alive.get())throw e
                            throw RetryableVoice("HA 기기 목록을 확인하지 못했습니다.")
                        }
                        val threshold=prefs(this).getInt("name_similarity",80)
                        val plan=HaIntent.group(text,targets)
                        if(plan!=null){
                            if(plan.ids.isEmpty())throw RetryableVoice("해당 구역에 제어할 기기가 없습니다.")
                            val reply=if(test) AssistOutcome(plan.label+" "+plan.ids.size+"개 · 시험 모드",true,false) else sendGroup(plan)
                            if(alive.get()){voiceWindow.answer(reply.reply,!reply.success);speak(reply.reply)}
                            return
                        }
                        val areaCommand=AreaControl.parse(text)
                        if(areaCommand!=null){
                            val areas=AreaControl.candidates(areaCommand.area,targets,threshold)
                            if(areas.isNotEmpty()){
                                val selected=if(areas.size==1&&AreaControl.exact(areaCommand.area,areas[0]))areas[0] else {
                                    if(areas.size>5)throw RetryableVoice("구역 이름을 더 구체적으로 말씀해 주세요.")
                                    val options=areas.map{NameChoice(it,it.name,100)}
                                    val menu=areas.mapIndexed{i,a->('A'+i).toString()+". "+a.name}.joinToString("\n")
                                    voiceWindow.candidates(text,menu+"\n어느 구역인지 말씀하세요.")
                                    speak("어느 구역인가요? "+areas.mapIndexed{i,a->(i+1).toString()+"번, "+a.name}.joinToString(". ")+". 선택해 주세요.")
                                    var selectedArea:NamedTarget?=null
                                    while(alive.get()&&selectedArea==null){
                                        try{
                                            val answer=listen(retries)
                                            val index=NameMatcher.selection(answer,options)?:throw RetryableVoice("어느 구역인지 확인하지 못했습니다.")
                                            selectedArea=areas[index]
                                        }catch(e:RetryableVoice){
                                            if(!retry(e.message?:"구역을 확인하지 못했습니다."))return
                                            voiceWindow.candidates(text,menu+"\n어느 구역인지 말씀하세요.")
                                        }
                                    }
                                    selectedArea?:return
                                }
                                val ids=AreaControl.lights(selected,targets)
                                voiceWindow.recognized(selected.name+" 전등 "+(if(areaCommand.turnOn)"켜 줘" else "꺼 줘"),SystemClock.elapsedRealtime()-t,test)
                                voiceWindow.selectedArea(selected.id)
                                if(test){
                                    val msg=selected.name+" 조명 "+ids.size+"개 · 시험 모드"
                                    voiceWindow.answer(msg);speak(msg);return
                                }
                                if(ids.isEmpty()){
                                    val msg=selected.name+"에 제어 가능한 조명이 없습니다."
                                    voiceWindow.answer(msg,true);speak(msg);return
                                }
                                val outcome=sendAreaLights(selected,ids,areaCommand.turnOn)
                                if(alive.get()){voiceWindow.answer(outcome.reply,!outcome.success);speak(outcome.reply)}
                                return
                            }
                        }
                        val roomChoices=HaIntent.scoped(text,targets,threshold)
                        if(roomChoices!=null&&roomChoices.isEmpty()&&HaIntent.power(text)!=null)
                            throw RetryableVoice("해당 구역에서 기기를 찾지 못했습니다.")
                        val choices=roomChoices?.takeIf{it.isNotEmpty()}?:NameMatcher.choices(text,targets,threshold)
                        check(alive.get()){"취소됨"}
                        if(choices.size>5)throw RetryableVoice("일치하는 기기가 너무 많습니다. 기기 이름을 더 구체적으로 말씀해 주세요.")
                        val chosen=when(choices.size){
                            0->null
                            1->choices[0]
                            else->{
                                val options=choices.mapIndexed{index,c->('A'+index).toString()+". "+c.target.name}
                                val list=options.joinToString("\n")+"\n어느 기기인지 말씀하세요."
                                val letters=listOf("에이","비","씨","디","이")
                                voiceWindow.candidates(text,list)
                                speak("어느 기기인가요? "+choices.mapIndexed{index,c->letters[index]+", "+(index+1)+"번, "+c.target.name}.joinToString(". ")+". 선택해 주세요.")
                                var selection:NameChoice?=null
                                while(alive.get()&&selection==null){
                                    try{
                                        val answer=listen(retries)
                                        val selected=NameMatcher.selection(answer,choices)?:throw RetryableVoice("어느 기기인지 확인하지 못했습니다.")
                                        selection=choices[selected]
                                    }catch(e:RetryableVoice){
                                        if(!retry(e.message?:"선택을 확인하지 못했습니다."))return
                                        voiceWindow.candidates(text,list)
                                    }
                                }
                                selection?:return
                            }
                        }
                        if(chosen!=null){
                            corrected=chosen.command;targetName=chosen.target.name
                            chosen.target.areaId?.let{voiceWindow.selectedArea("area:"+it)}
                            val power=HaIntent.power(text)
                            if(power!=null&&chosen.target.domain in HaIntent.safeDomains){
                                direct=HaGroup(chosen.target.name,listOf(chosen.target.id),if(chosen.target.available)setOf(chosen.target.id) else emptySet(),power.on)
                            }
                        }
                        voiceWindow.recognized(corrected,SystemClock.elapsedRealtime()-t,test)
                    }
                    if(test){
                        voiceWindow.answer("음성인식 시험 성공 · HA 전송 없음")
                        speak("음성인식 시험에 성공했습니다.")
                        return
                    }
                    val result=direct?.let{sendGroup(it)}?:send(corrected,targetName)
                    if(!alive.get())return
                    if(result.retry){
                        if(!retry(result.reply))return
                        continue
                    }
                    voiceWindow.answer(result.reply,!result.success)
                    speak(result.reply)
                    return
                }catch(e:RetryableVoice){
                    if(!retry(e.message?:"음성을 인식하지 못했습니다."))return
                }
            }
        }catch(e:SilentCancelVoice){
            // A silent retry ends the entire interaction, including device selection.
            // No new spoken prompt or microphone retry; finally restores wake/frame state.
            silentCancel=true
        }catch(e:CancelVoice){
            if(alive.get()){voiceWindow.answer("취소했습니다.");speak("취소했습니다.")}
        }catch(e:Exception){
            if(alive.get()){
                report("음성 처리 실패")
                val reason=if(e is UncertainCommand)e.message!! else e.message?.take(120)?:"음성 처리 실패"
                voiceWindow.answer(reason,true);speak(reason)
            }
        }finally{if(future?.isDone==false){catalog.cancel();future.cancel(true)};if(!test)melon.finishVoice();voiceWindow.finish(immediate=silentCancel);screenWake.finish()}
    }
    private fun transcriptionTest(){
        speechBusy=true
        try{
            testStatus="알림음 뒤에 시험 문장을 말씀하세요."
            voiceWindow.begin(true)
            try{
                val started=SystemClock.elapsedRealtime()
                val text=google.recognize(2500L){alive.get()}.trim()
                check(text.isNotBlank()){ "인식된 말이 없습니다." }
                testStatus="인식: "+text
                voiceWindow.recognized(text,SystemClock.elapsedRealtime()-started,true)
                voiceWindow.answer("음성인식 시험 · 명령 전송 없음")
            }finally{
                voiceWindow.finish()
            }
        }catch(e:Exception){
            if(alive.get())testStatus="인식 실패 · "+(e.message?:"다시 말해 주세요.")
        }finally{speechBusy=false}
    }

    private fun loop(once:Boolean,test:Boolean,kwsOnly:Boolean=false,speechOnly:Boolean=false){
        var failed=false
        var detector:LocalWakeDetector?=null
        try{
            if(speechOnly){
                speechTestRequest.set(false)
                transcriptionTest()
                if(alive.get())Thread.sleep(2600)
                return
            }
            if(once&&!kwsOnly){
                val route=!test&&PhotoFrameController.enabled(this)
                if(route)FrameService.voiceBegin()
                speechBusy=true
                try{handleCommand(test)}finally{speechBusy=false;if(route)FrameService.voiceFinish()}
                if(alive.get())Thread.sleep(4100);return
            }
            var loaded=-1
            var nabu=false
            var callName=WakeTuning.DEFAULT_PHRASE
            var gain=1f
            var wasTesting=false
            var nextMeter=0L
            while(alive.get()){
                if(speechTestRequest.getAndSet(false)){transcriptionTest();detector?.reset()}
                if(kwsOnly&&SystemClock.elapsedRealtime()>=wakeTestEnd)break
                val revision=tuningRevision.get()
                if(detector==null||loaded!=revision){
                    detector?.close();detector=null
                    val p=prefs(this)
                    nabu=p.getString(WakeTuning.MODE,WakeTuning.SHERPA)==WakeTuning.NABU
                    callName=if(nabu)"오케이 나부" else p.getString(WakeTuning.PHRASE,WakeTuning.DEFAULT_PHRASE)?:WakeTuning.DEFAULT_PHRASE
                    val sensitivity=p.getInt(WakeTuning.SENSITIVITY,50)
                    gain=WakeTuning.gain(p.getInt(WakeTuning.GAIN,0))
                    report("호출어 준비 · "+callName)
                    detector=if(nabu){
                        val raw=assets.open("okay_nabu.tflite").use{it.readBytes()}
                        val model=ByteBuffer.allocateDirect(raw.size).order(ByteOrder.nativeOrder()).apply{put(raw);rewind()}
                        val wake=MicroWakeWord(model,10,WakeTuning.nabuThreshold(sensitivity),5)
                        try{val noise=Random(42);repeat(400){wake.processAudio(ShortArray(160){(noise.nextGaussian()*25).toInt().toShort()})}}
                        catch(e:Throwable){wake.close();throw e}
                        object:LocalWakeDetector{
                            override fun detect(pcm:ShortArray)=wake.processAudio(pcm)
                            override fun reset(){wake.reset()}
                            override fun close(){wake.close()}
                        }
                    }else {
                        val primary=SherpaWakeDetector(this,callName,sensitivity)
                        val enabled=WakeTuning.useAriyaHelper(
                            p.getString(WakeTuning.MODE,WakeTuning.SHERPA),callName,
                            p.getBoolean(WakeTuning.ARIYA_HELPER,true)
                        )
                        val trained=if(enabled)runCatching{AriyaEmbeddedDetector.create(this,sensitivity)}
                            .onSuccess{Log.i("Y700Ariya","Local supplement ready; primary Sherpa unchanged")}
                            .onFailure{Log.w("Y700Ariya","Helper unavailable; primary Sherpa remains active ("+it.javaClass.simpleName+")")}
                            .getOrNull() else null
                        if(trained!=null)AriyaWakeDetector(primary,trained) else primary
                    }
                    loaded=revision
                }
                val activeDetector=requireNotNull(detector)
                val chunk=ShortArray(if(nabu)160 else 320)
                var normalHit=false
                val r=openRecorder()
                report(callName+(if(prefs(this).getBoolean("wake_test_only",true))" 대기 · 시험 모드" else " 대기 중"))
                try{
                    while(alive.get()&&loaded==tuningRevision.get()&&!speechTestRequest.get()){
                        readFull(r,chunk)
                        if(!alive.get())break
                        val now=SystemClock.elapsedRealtime()
                        val testing=now<wakeTestEnd
                        if(testing&&!wasTesting){activeDetector.reset();nextMeter=0L}
                        if(!testing&&wasTesting){
                            testStatus="호출어 시험 종료 · "+testHits+"회 감지"
                            testMicPercent=0
                            activeDetector.reset()
                        }
                        wasTesting=testing
                        if(kwsOnly&&!testing)break
                        var peak=0
                        for(i in chunk.indices){
                            chunk[i]=WakeTuning.sample(chunk[i],gain)
                            if(testing)peak=maxOf(peak,kotlin.math.abs(chunk[i].toInt()))
                        }
                        val hit=activeDetector.detect(chunk)
                        if(testing){
                            if(hit){testHits++;activeDetector.reset()}
                            if(hit||now>=nextMeter){
                                testStatus="‘"+callName+"’ 시험 중 · "+testHits+"회 감지 · "+((wakeTestEnd-now+999)/1000)+"초 남음"
                                testMicPercent=(peak*100/32768).coerceIn(0,100)
                                nextMeter=now+120
                            }
                        }else if(hit&&wakeTestEnd<=now){normalHit=true;break}
                    }
                }finally{releaseRecorder()}
                if(!alive.get()||kwsOnly)break
                if(!normalHit){activeDetector.reset();continue}
                activeDetector.reset()
                // Release our recorder before the Google service opens its microphone.
                FrameService.voiceBegin()
                speechBusy=true
                try{handleCommand(prefs(this).getBoolean("wake_test_only",true))}finally{speechBusy=false;FrameService.voiceFinish()}
                if(!alive.get())break
                Thread.sleep(250)
                activeDetector.reset()
            }
            if(kwsOnly){testStatus="호출어 시험 종료 · "+testHits+"회 감지";testMicPercent=0}
        }catch(e:Exception){if(alive.get()){failed=true;report("호출어 오류: "+(e.message?:"실행 실패"));if(kwsOnly||wakeTestEnd>0L)testStatus=status}}
        catch(e:LinkageError){failed=true;report("호출어 라이브러리 오류");if(kwsOnly||wakeTestEnd>0L)testStatus=status}
        finally{
            runCatching{detector?.close()}
            alive.set(false);running=false
            releaseRecorder()
            if(!failed)status="중지"
            stopSelf()
        }
    }
    private fun readFull(r:AudioRecord,b:ShortArray){
        var used=0
        while(used<b.size&&alive.get()){
            val n=r.read(b,used,b.size-used)
            check(n>0){"마이크 입력 중단"};used+=n
        }
        check(alive.get()){"중지"}
    }
    private fun sendAreaLights(area:NamedTarget,ids:List<String>,on:Boolean):AssistOutcome=
        sendGroup(HaGroup(area.name+" 조명",ids,ids.toSet(),on))
    private fun sendGroup(group:HaGroup):AssistOutcome{
        check(alive.get())
        val url=remoteUrl(prefs(this).getString("remote_url",DEFAULT_HA_URL)?:"")?:error("HA 주소 없음")
        val token=AuthVault.get(this,url)?:error("HA 인증 필요")
        voiceWindow.stage(group.label+" 순차 제어 중…")
        val result=HaTransport(client,url,token,{alive.get()}){request=it}.power(group)
        return AssistOutcome(result.reply(group.label,group.on),result.confirmed?.size==group.ids.size,false)
    }
    private fun send(text:String,targetName:String?):AssistOutcome{
        check(alive.get())
        val url=remoteUrl(prefs(this).getString("remote_url",DEFAULT_HA_URL)?:"")?:error("HA 주소 없음")
        val token=AuthVault.get(this,url)?:error("HA 인증 필요")
        val body=JSONObject().put("text",text).put("language","ko").put("agent_id","conversation.home_assistant").toString()
        val call=client.newCall(Request.Builder().url(url+"/api/conversation/process").header("Authorization","Bearer "+token)
            .post(body.toRequestBody("application/json".toMediaType())).build())
        request=call
        try{
            check(alive.get())
            call.execute().use{res->
                check(res.isSuccessful){"HA HTTP "+res.code}
                val obj=JSONObject(res.body?.string()?:"{}").optJSONObject("response")?:error("HA 응답 오류")
                val result=VoiceRetry.outcome(obj)
                // Only explicitly rejected intents may restart listening. Never retry a possibly executed command.
                return if(targetName!=null&&result.success)result.copy(reply=NameMatcher.canonicalReply(result.reply,targetName)) else result
            }
        }catch(e:Exception){
            if(!alive.get())throw e
            throw UncertainCommand()
        }finally{request=null}
    }
    private fun speak(text:String,infoError:Boolean?=null){
        var display=text
        if(infoError!=null)voiceWindow.answer(display,infoError,information=true)
        if(!ttsReady||!alive.get()){report("응답 완료 · 한국어 오프라인 TTS 없음");return}
        val temp=java.io.File.createTempFile("voice-reply-",".wav",cacheDir)
        try{
            val attempts=if(infoError==null)1 else 3
            repeat(attempts){attempt->
                if(!alive.get())return
                val task=Synthesis(java.util.UUID.randomUUID().toString())
                synthesis=task
                val code=tts?.synthesizeToFile(display.take(400),Bundle(),temp,task.id)
                if(code!=TextToSpeech.SUCCESS||!task.done.await(15,TimeUnit.SECONDS)||!task.ok||!alive.get()){
                    if(alive.get())report("한국어 음성 합성 실패")
                    return
                }
                if(temp.length() !in 44L..16000000L){report("음성 합성 파일 오류");return}
                val pcm=VoicePcmCodec.wave(temp.readBytes())
                val duration=(pcm.frames*1000L+pcm.rate-1)/pcm.rate
                if(infoError!=null&&duration>InfoAnswerLimit.TTS_MS&&attempt+1<attempts){
                    display=InfoAnswerLimit.forAudio(display,duration)
                    voiceWindow.answer(display,infoError,information=true)
                    return@repeat
                }
                val output=if(infoError!=null)pcm.limitedToMillis(InfoAnswerLimit.TTS_MS) else pcm
                if(!cues.speak(output){alive.get()}&&alive.get())report(RoutedVoiceAudio.lastRoute)
                return
            }
        }catch(e:InterruptedException){Thread.currentThread().interrupt()}
        catch(_:Exception){if(alive.get())report("음성 합성 또는 재생 실패")}
        finally{synthesis=null;tts?.stop();temp.delete()}
    }
    override fun onDestroy(){
        alive.set(false);running=false;request?.cancel();catalog.cancel();synthesis?.done?.countDown()
        if(::google.isInitialized)google.cancel()
        MelonThemeQueue.clear()
        if(::melon.isInitialized)melon.close()
        if(::youtube.isInitialized)youtube.close()
        if(::information.isInitialized)information.close()
        if(::cues.isInitialized)cues.close()
        if(::screenWake.isInitialized)screenWake.close()
        if(::voiceWindow.isInitialized)voiceWindow.close()
        try{recorder?.stop()}catch(_:Exception){}
        thread?.interrupt();tts?.stop();tts?.shutdown();tts=null
        lock?.let{if(it.isHeld)it.release()};lock=null
        catalogWorker.shutdownNow();client.dispatcher.executorService.shutdown();client.connectionPool.evictAll()
        super.onDestroy()
    }
}
