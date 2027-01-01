package local.y700.sensevoice

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.*
import android.os.*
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Wake audio stays local. Google receives only the wake-activated utterance. */
class WakeService:Service(){
    companion object{
        @Volatile var status="중지"
        @Volatile var running=false
        @Volatile var micPath="idle"
        @Volatile var micFrames=0
        @Volatile var micPairEvidence=false
        @Volatile var micStatus="입력 준비 중"
        @Volatile var testStatus="시험 대기"
        @Volatile var testMicPercent=0
        @Volatile var testMicSecondPercent:Int?=null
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
    private val micTrial=AtomicReference<WakeMicTrial?>(null)
    private val wakeActionLock=Any()
    @Volatile private var speechBusy=false
    private val speechTestRequest=AtomicBoolean(false)
    @Volatile private var request:Call?=null
    private var tts:VoiceTtsRouter?=null
    private val ttsReady get() = tts?.ready() == true
    private var lock:PowerManager.WakeLock?=null
    private val client=OkHttpClient.Builder().connectTimeout(8,TimeUnit.SECONDS).readTimeout(20,TimeUnit.SECONDS)
        .writeTimeout(10,TimeUnit.SECONDS).retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
    private val recentLight=RecentLight()
    private val catalog=HaNameCatalog(client)
    private val catalogWorker=java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var cachedAreas:List<NamedTarget> = emptyList()
    @Volatile private var cachedOrigin:String?=null
    @Volatile private var cachedAuth:String?=null
    override fun onBind(i:Intent?)=null
    private var box:BoxBridge?=null
    @Volatile private var roomNoiseDb=-56
    private data class ReplyWake(val detector:LocalWakeDetector,val phrase:String,val manual:Float)
    private data class WakeInterrupt(val start:WakePcmStart?)
    @Volatile private var replyWake:ReplyWake?=null
    private val spokenInterrupt=AtomicReference<WakeInterrupt?>(null)
    private val replyCapture=AtomicReference<Thread?>(null)
    private fun replyCaptureIdle():Boolean{
        val deadline=SystemClock.elapsedRealtime()+1050L
        while(alive.get()&&replyCapture.get()!=null&&SystemClock.elapsedRealtime()<deadline)Thread.sleep(20)
        return alive.get()&&replyCapture.get()==null
    }
    private fun feature(key:String)=prefs(this).getBoolean(key,true)
    private fun aliveReply()=alive.get()&&spokenInterrupt.get()==null
    private fun roomPrefixes()=cachedAreas.flatMap{listOf(it.name)+it.aliases}.map{it.trim()}.filter{it.isNotEmpty()}.distinct().take(80)
    override fun onCreate(){
        super.onCreate()
        // During the supervised cold probe do not initialize speech/TTS/Box at all.
        if(MicIsolationGate.active(this))return
        voiceWindow=VoiceWindow(this)
        information=GroqInformation(this)
        cues=VoiceCues(this)
        google=GoogleSpeech(this,voiceWindow,cues)
        screenWake=ScreenWake(this)
        melon=MelonController(this)
        youtube=YouTubeController(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("wake_local","음성 호출 대기",NotificationManager.IMPORTANCE_LOW))
        tts=VoiceTtsRouter(this)
        box=BoxBridge(this)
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
        if(MasterPause.paused(this)||MicIsolationGate.active(this)){stopSelf();return START_NOT_STICKY}
        val p=prefs(this)
        if(i?.action=="stop"){p.edit().putBoolean("wake_enabled",false).apply();stopSelf();return START_NOT_STICKY}
        val kwsTest=i?.action==WakeTuning.LISTEN_TEST
        val speechTest=i?.action==WakeTuning.SPEECH_TEST
        val once=i?.action in listOf("test_once","send_once")||speechTest||kwsTest
        if((!once&&(!p.getBoolean("wake_enabled",false)||p.getBoolean("side_key_mode",false)))||checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){stopSelf();return START_NOT_STICKY}
        if(kwsTest||speechTest)synchronized(wakeActionLock){
            if(speechBusy){testStatus="음성 처리 중입니다. 잠시 뒤 다시 시험하세요.";return if(p.getBoolean("wake_enabled",false))START_STICKY else START_NOT_STICKY}
            if(kwsTest){
                val selected=WakeMicTrialRoute.decode(i?.getStringExtra(WakeMicTrialRoute.EXTRA))
                speechTestRequest.set(false)
                testMicPercent=0
                testMicSecondPercent=if(selected.reportChannels==2)0 else null
                testStatus=selected.label+" 시험 준비 중…"
                micTrial.set(WakeMicTrial(selected,SystemClock.elapsedRealtime()))
            }else{
                micTrial.set(null)
                testMicPercent=0;testMicSecondPercent=null
                speechTestRequest.set(true);testStatus="Google 음성인식 준비 중…"
            }
        }
        if(alive.get())return if(p.getBoolean("side_key_mode",false)||!p.getBoolean("wake_enabled",false))START_NOT_STICKY else START_STICKY
        try{
            status="준비 중"
            if(Build.VERSION.SDK_INT>=34)startForeground(10302,note(),ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(10302,note())
        }catch(_:Exception){
            status="Android 마이크 권한 제한 · 앱에서 시작"
            micTrial.get()?.let{finishMicTrial(it,status)}
            stopSelf();return START_NOT_STICKY
        }
        if(!alive.compareAndSet(false,true))return if(once||p.getBoolean("side_key_mode",false))START_NOT_STICKY else START_STICKY
        running=true
        if(p.getBoolean("awake",true))lock=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Y700GoogleVoice:wake").apply{setReferenceCounted(false);acquire()}
        val test=i?.action=="test_once"
        thread=Thread({loop(once,test,kwsTest,speechTest)},"local-wake-word").apply{start()}
        return if(once)START_NOT_STICKY else START_STICKY
    }
    private fun micTrialSource(route:WakeMicTrialRoute)=when(route){
        WakeMicTrialRoute.COMMUNICATION->MediaRecorder.AudioSource.VOICE_COMMUNICATION
        WakeMicTrialRoute.BEAMFORM->MediaRecorder.AudioSource.UNPROCESSED
        else->MediaRecorder.AudioSource.VOICE_RECOGNITION
    }
    private fun openRecorder(trial:WakeMicTrial?):AudioRecord{
        val route=trial?.route?:WakeMicTrialRoute.ORIGINAL
        val source=micTrialSource(route)
        val mask=if(route.channels==2)AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val min=AudioRecord.getMinBufferSize(16000,mask,AudioFormat.ENCODING_PCM_16BIT)
        require(min>0){"마이크 형식 오류"}
        val r=AudioRecord(source,16000,mask,AudioFormat.ENCODING_PCM_16BIT,maxOf(min*2,4096))
        try{
            check(r.state==AudioRecord.STATE_INITIALIZED){"마이크 초기화 실패"}
            if(trial!=null)check(r.channelCount==route.channels&&r.sampleRate==16000){"요청한 입력 형식을 열지 못했습니다."}
            r.startRecording()
            check(r.recordingState==AudioRecord.RECORDSTATE_RECORDING){"마이크 시작 실패"}
            recorder=r;return r
        }catch(e:Exception){r.release();throw e}
    }
    private fun readMicTrialMetadata(r:AudioRecord,t:WakeMicTrial,log:Boolean)=readMicRouteMetadata(r,t.route,log)
    private fun readMicRouteMetadata(r:AudioRecord,route:WakeMicTrialRoute,log:Boolean):Boolean{
        if(Build.VERSION.SDK_INT<29){
            check(route==WakeMicTrialRoute.ORIGINAL){"다른 입력 경로 시험은 Android 10 이상이 필요합니다."}
            return true
        }
        val conf=r.activeRecordingConfiguration?:return false
        val source=micTrialSource(route)
        check(!conf.isClientSilenced){"Android에서 마이크 입력이 차단됐습니다."}
        check(conf.clientAudioSource==source&&conf.audioSource==source){"다른 Android 녹음 소스가 사용 중입니다."}
        check(conf.clientFormat.channelCount==route.channels&&conf.clientFormat.sampleRate==16000){"요청한 앱 입력 형식을 받지 못했습니다."}
        if(route.channels==2)check(conf.format.channelCount==2){"기기가 스테레오 입력을 제공하지 않습니다."}
        val inputType=r.routedDevice?.type?:return false
        check(inputType==AudioDeviceInfo.TYPE_BUILTIN_MIC){"내장 마이크가 아닌 오디오 입력이 연결됐습니다."}
        if(log)Log.i("Y700MicTrial","route="+route.id+" client_channels="+r.channelCount+
            " device_channels="+conf.format.channelCount+" device_rate="+conf.format.sampleRate+
            " source="+conf.audioSource+" device_type="+inputType)
        return true
    }
    private fun updateMicTrialDisplay(t:WakeMicTrial,callName:String,now:Long,selected:Int?=null){
        if(micTrial.get()!==t)return
        val levels=t.channel.map{it.live()}
        testMicPercent=levels[0].level
        testMicSecondPercent=levels.getOrNull(1)?.level
        val results=t.channel.indices.joinToString("\n"){i->
            val prefix=if(t.route.reportChannels==2)"채널 ${i+1} · "
                else if(selected!=null&&t.route.channels==2)"선택 채널 ${selected+1} · " else ""
            prefix+"${t.channel[i].hits}회 감지 · "+levels[i].label
        }
        testStatus=t.route.label+" · ‘"+callName+"’ · "+((t.endsAt-now+999)/1000)+"초 남음\n"+results
    }
    private fun finishMicTrial(t:WakeMicTrial,reason:String?=null){
        if(!micTrial.compareAndSet(t,null))return
        val failure=reason?:when{
            t.startedAt==null->"입력 준비 시간을 초과했습니다."
            !t.enoughFrames()->"입력 처리량이 부족해 비교할 수 없습니다."
            else->null
        }
        val results=t.channel.indices.joinToString("\n"){i->
            val pref=if(t.route.reportChannels==2)"채널 ${i+1} · " else ""
            pref+"${t.channel[i].hits}회 감지 · 최고 "+t.channel[i].result().label
        }
        testStatus=t.route.label+(if(failure!=null)" 시험 중단 · "+failure
            else " 시험 종료\n"+results+(if(t.channel.any{it.nonzeroSamples==0})"\n입력 신호 없는 경로는 인식률 비교 불가" else ""))
        testMicPercent=0
        testMicSecondPercent=if(t.route.reportChannels==2)0 else null
        Log.i("Y700MicTrial","finished route="+t.route.id+" hits="+t.channel.joinToString(","){it.hits.toString()}+
            " frames="+t.frames+" nonzero_samples="+t.channel.joinToString(","){it.nonzeroSamples.toString()}+
            " completed="+(failure==null)+" signal_observed="+t.channel.any{it.nonzeroSamples>0})
    }
    private fun releaseRecorder(){
        micPath="idle";micFrames=0;micPairEvidence=false
        val r=recorder;recorder=null
        try{r?.stop()}catch(_:Exception){}
        try{r?.release()}catch(_:Exception){}
    }
    private val lookahead=java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
    private fun initialListen(retries:Int,test:Boolean,start:WakePcmStart?=null):String{
        if(test)return listen(retries,start,recovery=FinalRecoveryMode.COMMAND)
        melon.clearPreview()
        val areas=cachedAreas.flatMap{listOf(it.name)+it.aliases}
        val musicEnabled=MelonController.enabled(this)
        val infoEnabled=prefs(this).getBoolean("voice_groq_enabled",true)&&GroqKeyVault.configured(this)
        val open=AtomicBoolean(true)
        val used=AtomicBoolean(false)
        var pending:java.util.concurrent.Future<*>?=null
        try{
            return listen(retries,start,recovery=FinalRecoveryMode.COMMAND){raw->
                if(!open.get()||used.get()||!alive.get())return@listen
                pending?.cancel(false)
                pending=lookahead.schedule(Runnable{
                    if(!open.get()||!alive.get())return@Runnable
                    val query=if(musicEnabled)MusicRouter.previewQuery(raw,areas)else null
                    if(query!=null){
                        synchronized(open){if(open.get()&&used.compareAndSet(false,true))melon.preview(query)}
                    }else if(infoEnabled){
                        val q=InfoQuestionRouter.parse(raw){MusicRouter.areaPrefix(it,areas)}
                        if(q!=null&&q.kind!=InfoKind.GENERAL&&open.get()&&used.compareAndSet(false,true))
                            runCatching{information.prefetch(q,raw)}
                    }
                },180,TimeUnit.MILLISECONDS)
            }
        }finally{synchronized(open){open.set(false)};pending?.cancel(false)}
    }
    private fun listen(retries:Int,start:WakePcmStart?=null,recovery:FinalRecoveryMode=FinalRecoveryMode.NONE,partial:((String)->Unit)?=null):String{
        if(!replyCaptureIdle())throw SilentCancelVoice()
        check(alive.get()){"취소됨"}
        screenWake.begin()
        val text=try{google.recognize(VoiceRetry.silenceTimeout(retries),partial,start,recovery=recovery){alive.get()}.trim()}catch(e:NoSpeechVoice){
            if(VoiceRetry.cancelOnSilence(retries))throw SilentCancelVoice()
            throw e
        }
        check(alive.get()){"취소됨"}
        if(VoiceRetry.cancelled(text))throw CancelVoice()
        if(!text.any{it.isLetterOrDigit()})throw RetryableVoice("음성을 인식하지 못했습니다.")
        return text
    }
    private fun handleCommand(test:Boolean,start:WakePcmStart?=null,managedMedia:Boolean=false){
        val videoOrigin=if(!test)VideoReturn.foreground(this) else null
        val origin=remoteUrl(prefs(this).getString("remote_url",DEFAULT_HA_URL)?:"")
        val token=origin?.let{AuthVault.get(this,it)}
        if(origin!=cachedOrigin||token!=cachedAuth){recentLight.take(0L);cachedAreas=emptyList();cachedOrigin=origin;cachedAuth=token}
        val showAreas=prefs(this).getBoolean("voice_show_areas",true)
        val session=voiceWindow.begin(test,if(showAreas)cachedAreas else emptyList(),showAreas)
        fun fetchCatalog()=if(origin!=null&&token!=null)catalogWorker.submit<List<NamedTarget>>{
            val targets=catalog.fetch(origin,token)
            cachedAreas=AreaControl.sorted(targets)
            if(showAreas)voiceWindow.areas(session,cachedAreas)
            targets
        }else null
        var future=fetchCatalog()
        report("구글 음성인식 시작")
        var retries=0
        var silentCancel=false
        if(!test&&!managedMedia)melon.beginVoice()
        var opening=start
        var nextFollow:LightFollowUp?=null
        var followTurns=0
        fun visibleReply(outcome:AssistOutcome,lightOnly:Boolean){
            voiceWindow.answer(outcome.reply,!outcome.success)
            if(!test&&outcome.success&&lightOnly&&feature(WakeFeatures.SIMPLE_CUE)&&
                android.provider.Settings.canDrawOverlays(this))cues.success{alive.get()}
            else speak(outcome.reply,allowBarge=!test)
        }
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
                    val follow=nextFollow.also{nextFollow=null}
                    val recognized=if(follow!=null){
                        if(!replyCaptureIdle())return
                        val targets=runCatching{future?.get(2,TimeUnit.SECONDS)}.getOrNull()?:return
                        screenWake.begin()
                        val w=prefs(this)
                        val phrase=if(w.getString(WakeTuning.MODE,WakeTuning.SHERPA)==WakeTuning.NABU)"오케이 나부"
                            else w.getString(WakeTuning.PHRASE,WakeTuning.DEFAULT_PHRASE)?:WakeTuning.DEFAULT_PHRASE
                        val result=try{google.recognize(LightFollowUpGrammar.WAIT_MS,follow={raw->
                            WakeTranscript.explicit(raw,phrase,targets.filter{it.domain=="area"}.map{it.name})?:LightFollowUpGrammar.resolve(raw,follow,targets)
                        }){aliveReply()}}catch(_:RetryableVoice){return}
                        if(result==WakeTranscript.FOLLOW_READY)initialListen(0,test) else {
                            if(VoiceRetry.cancelled(result))throw CancelVoice()
                            result
                        }
                    }else{
                        val captured=opening.also{opening=null}
                        var seamless=captured!=null&&!captured.readyCue
                        val spoken=try{initialListen(retries,test,captured)}
                        catch(e:NoSpeechVoice){
                            if(captured==null)throw e
                            // No action was dispatched. This is a fresh ready-chime
                            // turn, not a retry of the captured PCM or an API command.
                            seamless=false
                            initialListen(retries,test)
                        }
                        if(!test&&feature(WakeFeatures.STATS))WakeLocalStats.command(seamless)
                        spoken
                    }
                    val settings=prefs(this)
                    val wakeName=if(settings.getString(WakeTuning.MODE,WakeTuning.SHERPA)==WakeTuning.NABU)"오케이 나부"
                        else settings.getString(WakeTuning.PHRASE,WakeTuning.DEFAULT_PHRASE)?:WakeTuning.DEFAULT_PHRASE
                    val useLights=feature(VoiceUpgrade.LIGHTS)&&follow==null&&!google.lastMusicOnly
                    val previous=if(test)null else recentLight.take(SystemClock.elapsedRealtime())
                    val contextOn=if(useLights&&!google.lastRecovered&&previous!=null)RecentLight.action(recognized) else null
                    val regular=HaIntent.lightCommand(recognized,wakeName)
                    val natural=if(useLights&&regular==null&&!google.lastRecovered)
                        VoiceUpgrade.naturalLight(recognized,wakeName) else null
                    val lightText=regular?:natural?:contextOn?.let{recognized}
                    val roomNames=cachedAreas.flatMap{listOf(it.name)+it.aliases}
                    val multi84=follow==null&&!google.lastMusicOnly&&!google.lastRecovered&&Voice84.on(this,"compound_commands")
                    val media84=if(multi84&&MelonController.enabled(this))CompoundCommandPlanner.positiveMedia(recognized,roomNames) else null
                    val text=media84?:lightText?:recognized
                    Log.i("Y700HaRoute","final light="+(lightText!=null)+" alternatives="+google.lastAlternatives.size)
                    voiceWindow.recognized(text,SystemClock.elapsedRealtime()-t,test)
                    // A completed recovered final is delivered through the same
                    // command pipeline as the provider's ordinary final. Existing
                    // target and music disambiguation below remain authoritative.
                    // A recovered song must never fall through to HA, video or Groq.
                    if(google.lastMusicOnly && (!MelonController.enabled(this) ||
                        !FinalRecoveryPolicy.songRequest(text,roomNames)))
                        throw RetryableVoice("멜론 재생 요청을 확인하지 못했습니다.")
                    if(multi84&&media84==null&&CompoundCommandSplitter.candidate(text)){
                        val needsHome=Regex("불|조명|전등|온도|난방|[0-9]도|싱크대|씽크대|식탁|인덕션|무드등|스탠드|간접등").containsMatchIn(text)||
                            (Regex("켜|꺼|끄|밝혀").containsMatchIn(text)&&!Regex("^(?:음악|노래|멜론|유튜브|가사)").containsMatchIn(text.trim()))
                        val list84=if(needsHome)runCatching{future?.get(9,TimeUnit.SECONDS)}.getOrNull().orEmpty() else emptyList()
                        val skipGroq=InfoQuestionRouter.parse(text){MusicRouter.areaPrefix(it,roomNames)}!=null||YouTubeRouter.parse(text)!=null
                        val steps=CompoundCommandPlanner.plan(text,list84)?:if(!skipGroq)runCatching{GroqIntentPlanner.plan(this,client,text,list84)}.getOrNull() else null
                        if(steps!=null){
                            if(steps.any{it.group!=null||it.temperature!=null}&&google.lastAlternatives.any{alt->
                                val other=CompoundCommandPlanner.plan(alt,list84)
                                other!=null&&other.map{it.group?.ids to it.group?.on}!=steps.map{it.group?.ids to it.group?.on}
                            })throw RetryableVoice("조명 위치와 동작을 다시 말씀해 주세요.")
                            if(test){voiceWindow.answer("복합 명령 "+steps.size+"개 · 시험 모드");return}
                            if(steps.any{it.music!=null}&&!MelonController.enabled(this))throw RetryableVoice("멜론을 사용할 수 없습니다.")
                            if(steps.any{it.info!=null}&&(!prefs(this).getBoolean("voice_groq_enabled",true)||!GroqKeyVault.configured(this)))
                                throw RetryableVoice("정보 답변을 사용할 수 없습니다.")
                            val combined=CommandExecutor.run(steps,::aliveReply){step->
                                when{
                                    step.group!=null->sendGroup(step.group).let{MusicReply(it.reply,it.success,"ha")}
                                    step.temperature!=null->send(step.temperature,null).let{MusicReply(it.reply,it.success,"ha")}
                                    step.music!=null->{
                                        val m=step.music
                                        if(!prefs(this).getString("box_url","").isNullOrBlank()&&!BoxBridge.selectSpeaker(this,false))
                                            MusicReply("멜론의 외부 스피커 연결을 먼저 해제해 주세요.",false)
                                        else melon.execute(m){aliveReply()}.also{if(it.ok&&!MusicRouter.restoresPaused(m.action))melon.preventResume84()}
                                    }
                                    step.video!=null->{
                                        val v=step.video
                                        val response=youtube.execute(v){aliveReply()}
                                        if(response.ok&&v.action in setOf(YouTubeAction.PLAY,YouTubeAction.SEARCH,YouTubeAction.OPEN,YouTubeAction.RESUME)){
                                            VideoReturn.started(videoOrigin,VideoReturn.framePackage(this))
                                            melon.yieldToVideo()
                                        }
                                        MusicReply(response.text,response.ok,response.destination)
                                    }
                                    else->{
                                        val answer=information.answer(requireNotNull(step.info),step.text,{_,_->}){aliveReply()}
                                        if(aliveReply())speak(answer.text,infoError=!answer.ok,allowBarge=answer.ok)
                                        MusicReply(answer.text,answer.ok)
                                    }
                                }
                            }
                            if(aliveReply()){
                                FrameService.voiceDestination(combined.destination)
                                voiceWindow.answer(combined.text,!combined.ok)
                                if(!combined.ok&&steps.none{it.info!=null})speak(combined.text)
                                else if(combined.ok&&steps.all{it.group!=null||it.temperature!=null})
                                    visibleReply(AssistOutcome(combined.text,true,false),steps.all{it.group!=null})
                                else if(combined.ok&&steps.none{it.info!=null}&&!test&&feature(WakeFeatures.SIMPLE_CUE))
                                    cues.success{alive.get()}
                            }
                            return
                        }
                        if(needsHome&&CompoundCommandSplitter.split(text).size>1&&Regex("(불|조명|전등)(은|을|만)?(끄|꺼|켜)").containsMatchIn(NameMatcher.norm(text)))
                            throw RetryableVoice("조명과 다른 명령을 나눠 말씀해 주세요.")
                    }
                    val musicEnabledNow=contextOn==null&&MelonController.enabled(this)
                    val musicTask=if(musicEnabledNow)java.util.concurrent.FutureTask(java.util.concurrent.Callable{MusicRouter.parse(text,roomNames)}) else null
                    if(musicTask!=null)lookahead.execute(musicTask)
                    val video=if(contextOn!=null)null else YouTubeRouter.parse(text)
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
                        if(alive.get()){voiceWindow.answer(reply.text,!reply.ok);speak(reply.text,allowBarge=!test&&reply.ok)}
                        return
                    }
                    val music=if(musicTask==null)null else try{musicTask.get(40,TimeUnit.MILLISECONDS)}catch(_:Exception){musicTask.cancel(false);MusicRouter.parse(text,roomNames)}
                    if(google.lastMusicOnly && music==null)throw RetryableVoice("멜론을 사용할 수 없습니다.")
                    if(music!=null){
                        if(test){voiceWindow.answer("음악 명령 시험 성공 · 실제 실행 없음");speak("음악 명령 인식에 성공했습니다.");return}
                        voiceWindow.stage("멜론 명령 처리 중…")
                        val alternates=if(music.action==MusicAction.SEARCH)google.lastAlternatives.mapNotNull{MusicRouter.parse(it,roomNames)}.filter{it.action==MusicAction.SEARCH&&MelonSearchLogic.alternateCompatible(music.query,it.query)}.map{it.query}.distinct().take(2)else emptyList()
                        var choiceEnded=false
                        val reply=if(!prefs(this).getString("box_url","").isNullOrBlank() && !BoxBridge.selectSpeaker(this,false)) MusicReply("멜론의 외부 스피커 연결을 먼저 해제해 주세요.",false) else melon.execute(music,alternateQueries=alternates,choose=choose@{ options->
                            val menu=options.mapIndexed{i,label->(i+1).toString()+"번. "+label}.joinToString("\n")
                            fun show(){voiceWindow.candidates(text,menu+"\n곡 번호를 말씀하세요.")}
                            show()
                            speak("어느 곡인가요? "+menu.replace(" · ", " ").replace("\n", ". ")+". 번호를 말씀하세요.")
                            while(alive.get()){
                                try{
                                    val selected=MelonVoiceChoice.index(listen(maxOf(1,retries),recovery=FinalRecoveryMode.REPLY),options.size)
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
                        if(alive.get()){voiceWindow.answer(reply.text,!reply.ok);speak(reply.text,allowBarge=!test&&reply.ok)}
                        return
                    }
                    val info=if(lightText==null&&prefs(this).getBoolean("voice_groq_enabled",true)&&GroqKeyVault.configured(this))
                        InfoQuestionRouter.parse(text){MusicRouter.areaPrefix(it,roomNames)} else null
                    if(info!=null){
                        if(test){
                            val reply="정보 질문 인식 성공 · 외부 조회 없음"
                            voiceWindow.answer(reply);speak(reply);return
                        }
                        FrameService.voiceDestination("keep")
                        voiceWindow.stage("정보 확인 중…")
                        streamReply(info,text)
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
                            Log.w("Y700HaRoute","catalog failed "+e.javaClass.simpleName)
                            if(future?.isDone==true)future=fetchCatalog()
                            throw RetryableVoice("HA 기기 목록을 확인하지 못했습니다.")
                        }
                        val threshold=prefs(this).getInt("name_similarity",80)
                        val decision=if(useLights) VoiceUpgrade.decide(text,google.lastAlternatives,wakeName,targets,natural!=null)
                            else VoiceUpgrade.Decision()
                        if(decision.conflict)throw RetryableVoice("조명 위치와 켜기 또는 끄기를 다시 말씀해 주세요.")
                        if(decision.plan!=null)Log.i("Y700HaRoute","light resolution count="+decision.plan.ids.size)
                        val plan=if(contextOn!=null) RecentLight.resolve(previous,contextOn,targets,google.lastAlternatives)
                            ?:throw RetryableVoice("조명 위치를 말씀해 주세요.")
                            else decision.plan?:HaIntent.group(text,targets)
                        if(plan!=null){
                            if(plan.ids.isEmpty())throw RetryableVoice("해당 구역에 제어할 기기가 없습니다.")
                            val reply=if(test) AssistOutcome(plan.label+" "+plan.ids.size+"개 · 시험 모드",true,false) else sendGroup(plan)
                            if(alive.get())visibleReply(reply,plan.ids.isNotEmpty()&&plan.ids.all{it.startsWith("light.")})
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
                                            val answer=listen(retries,recovery=FinalRecoveryMode.REPLY)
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
                                if(alive.get())visibleReply(outcome,true)
                                if(outcome.success&&aliveReply()&&feature(WakeFeatures.FOLLOW)&&followTurns<LightFollowUpGrammar.MAX_TURNS){
                                    followTurns++
                                    retries=0
                                    nextFollow=LightFollowUp(selected.name,areaCommand.turnOn)
                                    continue
                                }
                                return
                            }
                        }
                        val roomChoices=HaIntent.scoped(text,targets,threshold)
                        Log.i("Y700HaRoute","scoped candidates="+(roomChoices?.size?:-1))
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
                                        val answer=listen(retries,recovery=FinalRecoveryMode.REPLY)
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
                    if(!test&&direct==null)Log.i("Y700HaRoute","conversation fallback")
                    val result=direct?.let{sendGroup(it)}?:send(corrected,targetName)
                    if(!alive.get())return
                    if(result.retry){
                        if(!retry(result.reply))return
                        continue
                    }
                    visibleReply(result,direct?.ids?.all{it.startsWith("light.")}==true)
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
        }finally{
            opening?.close()
            melon.clearPreview()
            if(future?.isDone==false){catalog.cancel();future?.cancel(true)}
            if(!test&&!managedMedia)melon.finishVoice()
            voiceWindow.finish(immediate=silentCancel);screenWake.finish()
        }
    }
    private fun beginSpeechAction():Boolean=synchronized(wakeActionLock){
        if(micTrial.get()!=null||speechBusy)false else {speechBusy=true;true}
    }
    private fun transcriptionTest(){
        if(!beginSpeechAction())return
        try{
            testStatus="알림음 뒤에 시험 문장을 말씀하세요."
            voiceWindow.begin(true)
            try{
                val started=SystemClock.elapsedRealtime()
                val text=google.recognize(2500L,recovery=FinalRecoveryMode.COMMAND){alive.get()}.trim()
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

    private fun openWakeDetector(nabu:Boolean,phrase:String,sensitivity:Int,helper:Boolean,strict:Boolean=false):LocalWakeDetector{
        if(nabu){
            val raw=assets.open("okay_nabu.tflite").use{it.readBytes()}
            val model=ByteBuffer.allocateDirect(raw.size).order(ByteOrder.nativeOrder()).apply{put(raw);rewind()}
            val wake=MicroWakeWord(model,10,WakeTuning.nabuThreshold(sensitivity),5)
            try{val noise=Random(42);repeat(400){wake.processAudio(ShortArray(160){(noise.nextGaussian()*25).toInt().toShort()})}}
            catch(e:Throwable){wake.close();throw e}
            return object:LocalWakeDetector{
                override fun detect(pcm:ShortArray)=wake.processAudio(pcm)
                override fun reset(){wake.reset()}
                override fun close(){wake.close()}
            }
        }
        val primary=SherpaWakeDetector(this,phrase,sensitivity)
        if(!helper)return primary
        val trained=runCatching{AriyaEmbeddedDetector.create(this,sensitivity)}
            .onSuccess{if(!strict)Log.i("Y700Ariya","Local supplement ready; primary Sherpa unchanged")}
            .onFailure{if(!strict)Log.w("Y700Ariya","Helper unavailable; primary Sherpa remains active ("+it.javaClass.simpleName+")")}
            .getOrNull()
        if(strict&&trained==null){
            runCatching{primary.close()}
            error("두 채널을 같은 호출어 모델로 준비하지 못했습니다.")
        }
        return if(trained!=null)AriyaWakeDetector(primary,trained) else primary
    }
    private val recovery=WakeRecovery()
    private var beamSource=MediaRecorder.AudioSource.UNPROCESSED
    private var lastRoute=0
    private var beamVariant=3
    private fun captureSource(route:WakeMicTrialRoute)=
        if(route==WakeMicTrialRoute.BEAMFORM)beamSource else micTrialSource(route)

    private fun activeInput(profile:WakeFrontEndProfile,trial:WakeMicTrial?):String{
        if(trial!=null)return "시험 중 · "+trial.route.label
        val actual=profile.label+" · "+profile.captureRate/1000+" kHz · "+profile.channels+"채널"
        return if(recovery.reason.isEmpty())"동작 중 · "+actual
            else "임시 사용 · "+actual+"\n"+recovery.reason+" 자동 재시도 예정"
    }
    /** Mono Speex uses exactly the original Y700 VOICE_RECOGNITION capture.
     * Builder/context is reserved for a separately validated stereo route. */
    private fun buildFrontEndRecorder(route:WakeMicTrialRoute,variant:Int):AudioRecord{
        if(Build.VERSION.SDK_INT<29)throw WakeRouteFailure(WakeRouteIssue.PLATFORM)
        if(route==WakeMicTrialRoute.MONO_NS){
            val original=try{openRecorder(null)}
                catch(_:Exception){throw WakeRouteFailure(WakeRouteIssue.BUILD_RECORD)}
            if(original.channelCount!=1||original.sampleRate!=16000||original.audioFormat!=AudioFormat.ENCODING_PCM_16BIT)
                throw WakeRouteFailure(WakeRouteIssue.CLIENT_FORMAT)
            return original
        }
        val beam=route==WakeMicTrialRoute.BEAMFORM
        if(beam){
            beamVariant=variant
            beamSource=when(variant){
                2,5,10->MediaRecorder.AudioSource.VOICE_RECOGNITION
                6,7,11->MediaRecorder.AudioSource.CAMCORDER
                8->MediaRecorder.AudioSource.MIC
                else->MediaRecorder.AudioSource.UNPROCESSED
            }
        }
        val source=captureSource(route)
        val mask=when{
            beam&&(variant==7||variant==9||variant==10)->(AudioFormat.CHANNEL_IN_FRONT or AudioFormat.CHANNEL_IN_BACK)
            route.channels==2->AudioFormat.CHANNEL_IN_STEREO
            else->AudioFormat.CHANNEL_IN_MONO
        }
        val rate=route.sampleRate
        val min=AudioRecord.getMinBufferSize(rate,mask,AudioFormat.ENCODING_PCM_16BIT)
        if(min<=0)throw WakeRouteFailure(WakeRouteIssue.BUFFER_FORMAT)
        val r=try{
            val builder=AudioRecord.Builder().setAudioSource(source)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).apply{
                        if(beam&&variant==3)setChannelIndexMask(3) else setChannelMask(mask)
                    }.build())
                .setBufferSizeInBytes(if(beam&&variant in 0..2)48000 else maxOf(min*2,if(beam)48000 else 4096))
            // A normal Android shared source, never request exclusive capture or
            // modify system mode, assistant role, Bluetooth, microphone privacy or FX.
            if(beam&&source==MediaRecorder.AudioSource.CAMCORDER&&Build.VERSION.SDK_INT>=30)builder.setPrivacySensitive(false)
            if((!beam||variant>=6)&&Build.VERSION.SDK_INT>=31)builder.setContext(this)
            builder.build()
        }catch(_:Exception){throw WakeRouteFailure(WakeRouteIssue.BUILD_RECORD)}
        try{
            if(r.state!=AudioRecord.STATE_INITIALIZED)throw WakeRouteFailure(WakeRouteIssue.BUILD_RECORD)
            if(r.channelCount!=route.channels||r.sampleRate!=rate||r.audioFormat!=AudioFormat.ENCODING_PCM_16BIT)
                throw WakeRouteFailure(WakeRouteIssue.CLIENT_FORMAT)
            if(beam&&(variant in 1..2||variant in 4..6||variant==11)){
                val mics=getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS)
                    .filter{it.type==AudioDeviceInfo.TYPE_BUILTIN_MIC&&2 in it.channelCounts}.sortedBy{it.id}
                val mic=mics.getOrNull(if(variant==4||variant==5||variant==11)1 else 0)?:throw WakeRouteFailure(WakeRouteIssue.DEVICE_PENDING)
                if(!r.setPreferredDevice(mic))throw WakeRouteFailure(WakeRouteIssue.DEVICE_PENDING)
            }
            try{r.startRecording()}catch(_:Exception){throw WakeRouteFailure(WakeRouteIssue.START_RECORD)}
            if(r.recordingState!=AudioRecord.RECORDSTATE_RECORDING)throw WakeRouteFailure(WakeRouteIssue.START_RECORD)
            recorder=r
            return r
        }catch(e:Exception){r.release();throw e}
    }
    /** Never use an anonymous session, wrong source, downmixed stereo or external mic. */
    private fun frontEndRouteIssue(r:AudioRecord,route:WakeMicTrialRoute):WakeRouteIssue?{
        if(Build.VERSION.SDK_INT<29)return WakeRouteIssue.PLATFORM
        return try{
            val conf=r.activeRecordingConfiguration?:return WakeRouteIssue.CONFIG_PENDING
            val input=r.routedDevice?:conf.audioDevice?:return WakeRouteIssue.DEVICE_PENDING
            val source=captureSource(route)
            val cf=conf.clientFormat
            val clientChannelsOkay=if(route==WakeMicTrialRoute.BEAMFORM)WakeStereoFormat.clientOkay(
                beamVariant==3,r.channelCount,cf.channelCount,cf.channelMask,cf.channelIndexMask)
                else cf.channelCount==route.channels
            when{
                conf.clientAudioSessionId!=r.audioSessionId->WakeRouteIssue.SESSION
                conf.isClientSilenced->WakeRouteIssue.SILENCED
                conf.clientAudioSource!=source||conf.audioSource!=source->WakeRouteIssue.SOURCE
                !clientChannelsOkay||conf.clientFormat.sampleRate!=route.sampleRate||
                    conf.clientFormat.encoding!=AudioFormat.ENCODING_PCM_16BIT->WakeRouteIssue.CLIENT_FORMAT
                conf.format.channelCount!=route.channels->WakeRouteIssue.DEVICE_CHANNELS
                route==WakeMicTrialRoute.BEAMFORM&&(conf.format.sampleRate!=route.sampleRate||
                    conf.format.encoding!=AudioFormat.ENCODING_PCM_16BIT)->WakeRouteIssue.DEVICE_FORMAT
                input.type!=AudioDeviceInfo.TYPE_BUILTIN_MIC->WakeRouteIssue.OTHER_DEVICE
                else->null
            }
        }catch(_:Exception){WakeRouteIssue.CONFIG_QUERY}
    }
    private fun openReadyFrontEndRecorder(route:WakeMicTrialRoute,input:ShortArray,
        isCurrent:()->Boolean):AudioRecord?{
        var last=WakeRouteIssue.CONFIG_PENDING
        val beam=route==WakeMicTrialRoute.BEAMFORM
        // The raw positional and indexed layouts remain options; also probe
        // independent Android stereo layouts observed in this tablet's audio policy.
        val routes=if(beam)listOf(lastRoute,0,1,2).distinct() else listOf(0,0)
        for((idx,variant) in routes.withIndex()){
            val attempt=idx+1
            if(!isCurrent())return null
            var keep=false
            try{
                val r=buildFrontEndRecorder(route,variant)
                val deadline=SystemClock.elapsedRealtime()+if(beam)1050L else 1600L
                var received=0
                // Exact successful Activity probe: eight blocking reads of 1,920
                // PCM16 samples on the 48,000-byte positional capture, no test sound.
                if(beam&&variant in 0..2){
                    repeat(8){
                        if(!isCurrent())return null
                        val n=r.read(input,0,input.size,AudioRecord.READ_BLOCKING)
                        if(n<=0)throw WakeRouteFailure(WakeRouteIssue.READ_FAILURE)
                        received+=n
                    }
                }
                var traceLast:WakeRouteIssue?=null
                while(isCurrent()&&SystemClock.elapsedRealtime()<deadline){
                    val n=r.read(input,0,input.size,AudioRecord.READ_NON_BLOCKING)
                    if(n<0)throw WakeRouteFailure(WakeRouteIssue.READ_FAILURE)
                    received+=n
                    if(beam&&received<input.size*8){
                        SystemClock.sleep(10)
                        continue
                    }
                    val problem=frontEndRouteIssue(r,route)
                    if(problem==null){
                        if(beam)lastRoute=variant
                        keep=true
                        input.fill(0)
                        Log.i("Y700AFE","AFE_ROUTE_READY route="+route.id+" attempt="+attempt+
                            " variant="+variant+" source="+captureSource(route)+" channels="+route.channels+" rate="+route.sampleRate)
                        return r
                    }
                    if(beam&&problem!=traceLast){
                        traceLast=problem
                        runCatching{r.activeRecordingConfiguration?.let{c->
                            Log.i("Y700AFE","AFE_GEOMETRY variant="+variant+" issue="+problem.name+
                                " recorderCh="+r.channelCount+" clientCh="+c.clientFormat.channelCount+
                                " clientMask="+c.clientFormat.channelMask.toUInt().toString(16)+
                                " deviceCh="+c.format.channelCount+" deviceMask="+c.format.channelMask.toUInt().toString(16)+
                                " deviceHz="+c.format.sampleRate+" devType="+(r.routedDevice?.type?:0)+
                                " requested="+captureSource(route)+" actualSrc="+c.audioSource+" mode="+getSystemService(AudioManager::class.java).mode+
                                " deviceId="+(r.routedDevice?.id?:0)+" mask="+c.format.channelMask.toUInt().toString(16))
                        }}
                    }
                    last=problem
                    SystemClock.sleep(35)
                }
            }catch(e:WakeRouteFailure){last=e.issue}
            catch(_:IllegalStateException){last=WakeRouteIssue.START_RECORD}
            catch(_:IllegalArgumentException){last=WakeRouteIssue.BUFFER_FORMAT}
            finally{if(!keep)releaseRecorder()}
            if(!isCurrent())return null
            Log.i("Y700AFE","AFE_START_RETRY route="+route.id+" attempt="+attempt+" reason="+last.name)
            if(last==WakeRouteIssue.PLATFORM||(!beam&&last==WakeRouteIssue.BUFFER_FORMAT)||last==WakeRouteIssue.SILENCED)break
            if(idx<routes.lastIndex)SystemClock.sleep(150)
        }
        throw WakeRouteFailure(last)
    }
    /** Synchronized capture -> frontend -> candidate -> input verification. */
    private fun runFrontEnd(
        profile:WakeFrontEndProfile,trial:WakeMicTrial?,detector:LocalWakeDetector,
        phrase:String,gain:Float,revision:Int,selected:WakeFrontEndProfile
    ):Boolean{
        val route=WakeMicTrialRoute.forFrontEnd(profile)
        fun current()=alive.get()&&revision==tuningRevision.get()&&!speechTestRequest.get()&&micTrial.get()===trial
        val level=FarFieldGain()
        val frontend=try{WakeFrontEnd(profile)}catch(_:Exception){throw WakeRouteFailure(WakeRouteIssue.NATIVE_INITIALIZE)}
        frontend.use{front->
            var stereo:StereoInput?=null
            try{
                micStatus=profile.label+" 입력 확인 중"
                report(phrase+" · "+profile.label+" 준비 중")
                if(profile==WakeFrontEndProfile.BEAMFORM && current()) stereo=StereoInput.open(this)
                val input=stereo
                val record=if(input==null){
                    openReadyFrontEndRecorder(route,front.input,::current)?:return false
                }else{
                    beamVariant=12
                    beamSource=MediaRecorder.AudioSource.UNPROCESSED
                    Log.i("Y700AFE","AFE_STEREO_BOUND hal=2 rate=48000 agc=on ns="+profile.suppression)
                    null
                }
                trial?.start(SystemClock.elapsedRealtime())
                if(trial==null&&profile==selected)recovery.clear()
                micPath=if(trial==null)profile.id else "trial"
                micStatus=activeInput(profile,trial)+(if(profile==WakeFrontEndProfile.BEAMFORM)" · 좌우 신호 차이 확인 대기" else "")
                report(phrase+" 대기 · "+profile.label)
                val presence=WakeInputPresence()
                var stableFrames=0
                var stableReported=false
                var quietReported=false
                var resumedReported=false
                var nextCheck=0L
                var nextMeter=0L
                var routeBlockedAt:Long?=null
                val ambient=WakeAmbient()
                val adaptive=trial==null&&feature(WakeFeatures.ADAPTIVE)
                val lead=if(trial==null&&input!=null&&feature(WakeFeatures.SEAMLESS)&&google.canAcceptHandoff())WakeLead() else null
                try{while(current()){
                    try{if(input!=null)input.read(front.input) else readFull(requireNotNull(record),front.input)}catch(_:Exception){
                        if(!current())return false
                        throw WakeRouteFailure(WakeRouteIssue.READ_FAILURE)
                    }
                    val now=SystemClock.elapsedRealtime()
                    if(!current())break
                    if(trial==null&&recovery.due(now))return false
                    if(trial!=null&&!trial.inTime(now)){
                        finishMicTrial(trial);break
                    }
                    if(record!=null&&now>=nextCheck){
                        val issue=frontEndRouteIssue(record,route)
                        if(issue!=null){
                            if(routeBlockedAt==null){
                                micPath="checking";micFrames=0
                                micStatus="입력 재확인 · "+issue.label
                                routeBlockedAt=now
                                stableFrames=0
                                stableReported=false
                                detector.reset()
                            }
                            if(now-requireNotNull(routeBlockedAt)>=650L)throw WakeRouteFailure(issue)
                            // Do not run detection while the route is unverified.
                            continue
                        }
                        if(routeBlockedAt!=null){micPath=if(trial==null)profile.id else "trial";micStatus=activeInput(profile,trial)}
                        routeBlockedAt=null
                        nextCheck=now+1200L
                    }
                    val event=presence.observe(front.input)
                    if(trial==null)front.reply84=Probe84.ref
                    try{front.advance(StereoCheckReceiver.busy.get())}catch(_:Exception){throw WakeRouteFailure(WakeRouteIssue.NATIVE_PROCESS)}
                    if(micFrames<Int.MAX_VALUE)micFrames++
                    if(profile==WakeFrontEndProfile.BEAMFORM&&front.pairEvidence&&!micPairEvidence){
                        micPairEvidence=true
                        micStatus=activeInput(profile,trial)+" · 좌우 PCM 차이 확인"
                        Log.i("Y700AFE","AFE_PAIR_DIFFERENT route="+route.id+" variant="+beamVariant)
                    }
                    if(trial==null&&profile==WakeFrontEndProfile.BEAMFORM){
                        front.pairReport?.let{sample->
                            val stage=StereoCheckReceiver.phase
                            if(stage!="idle"||micFrames<=300)
                                Log.i("Y700AFE","AFE_PAIR_STATS stage="+stage+" "+sample.report)
                            if(!micPairEvidence)micStatus=activeInput(profile,trial)+" · "+sample.state
                        }
                    }
                    if(front.spatialDegraded)throw WakeRouteFailure(WakeRouteIssue.STEREO_DEGENERATE)
                    when(event){
                        WakeInputPresence.Event.FIRST_SIGNAL->Log.i("Y700AFE","AFE_ACTIVE route="+route.id+
                            " source="+captureSource(route)+" channels="+route.channels+" pcm_hz=16000 input_hz="+route.sampleRate)
                        WakeInputPresence.Event.QUIET->if(!quietReported){
                            quietReported=true
                            Log.i("Y700AFE","AFE_QUIET_VALID route="+route.id)
                        }
                        WakeInputPresence.Event.RESUMED->if(!resumedReported){
                            resumedReported=true
                            Log.i("Y700AFE","AFE_SIGNAL_RESUMED route="+route.id)
                        }
                        WakeInputPresence.Event.CONTINUE->Unit
                    }
                    if(!stableReported&&++stableFrames>=600){
                        stableReported=true
                        Log.i("Y700AFE","AFE_STREAM_STABLE route="+route.id+
                            " valid_frames="+stableFrames+" signal_seen="+presence.signalSeen+" input_hz="+route.sampleRate)
                    }
                    if(trial!=null){trial.channel[0].observe(front.output);trial.addFrames(front.output.size)}
                    val rms=ambient.rms(front.output)
                    val voiced=level.apply(front.output,gain,front.speechProb,front.snrTenths)
                    ambient.observe(rms,voiced)
                    lead?.append(front.output)
                    if(adaptive)ambient.adapt(front.output,voiced)
                    val candidate=detector.detect(front.output) ||
                        (trial==null && front.rawBeam?.let{detector.supplement(it,front.output,front.speechProb,front.snrTenths)}==true)
                    if(Probe84.ref!=null){if(candidate)Probe84.hits++;continue}
                    if(front.decide(candidate)){
                        if(trial==null&&current()){
                            roomNoiseDb=ambient.noiseDb()
                            if(feature(WakeFeatures.STATS))WakeLocalStats.wake(ambient.signalDb(),roomNoiseDb,false)
                            if(lead!=null&&input!=null){
                                val seed=runCatching{captureSuffix(input,front,level,gain,ambient,lead,::current)}.getOrNull()
                                if(seed!=null&&current()){
                                    // Hand ownership of the existing native capture to the first command;
                                    // no close/rebind gap and only one microphone consumer.
                                    stereo=null
                                    val start=WakePcmStart(input,front,level,{input.close()},phrase,seed.frames,roomPrefixes(),seed.readyCue)
                                    dispatchConfirmedWake(detector,phrase,start,true)
                                    return false
                                }
                                seed?.clear()
                            }
                            return true
                        }
                        trial?.channel?.get(0)?.hit(now)
                        detector.reset()
                    }
                    if(trial!=null&&now>=nextMeter){updateMicTrialDisplay(trial,phrase,now,front.channel);nextMeter=now+600L}
                }}finally{lead?.clear()}
                return false
            }finally{stereo?.close();releaseRecorder()}
        }
    }
    private fun captureSuffix(input:StereoInput,front:WakeFrontEnd,level:FarFieldGain,manual:Float,
        ambient:WakeAmbient,lead:WakeLead,active:()->Boolean):WakeSeed?{
        val seed=lead.take().toMutableList()
        val gate=WakeSuffixGate()
        var keep=false
        try{
            repeat(WakeSuffixGate.MAX_FRAMES){
                if(!active())return null
                input.read(front.input)
                front.advance()
                if(front.spatialDegraded)return null
                val rms=ambient.rms(front.output)
                val voiced=level.apply(front.output,manual,front.speechProb,front.snrTenths)
                seed.add(front.output.copyOf())
                if(gate.push(ambient.vad(voiced,rms,front.speechProb,front.snrTenths))){
                    return gate.handoff(seed,true).also{keep=true}
                }
            }
            return gate.handoff(seed,false).also{keep=true}
        }finally{if(!keep)seed.forEach{it.fill(0)}}
    }
    private fun dispatchConfirmedWake(detector:LocalWakeDetector,phrase:String,start:WakePcmStart?=null,beam:Boolean=false){
        detector.reset()
        if(!alive.get()||speechTestRequest.get()||!beginSpeechAction()){start?.close();return}
        val test=prefs(this).getBoolean("wake_test_only",true)
        micStatus="명령 처리 중"
        FrameService.voiceBegin()
        var next=start
        try{
            if(!test)melon.beginVoice()
            repeat(3){
                if(!alive.get())return@repeat
                replyWake=if(!test&&beam&&feature(WakeFeatures.BARGE))
                    ReplyWake(detector,phrase,WakeTuning.gain(prefs(this).getInt(WakeTuning.GAIN,0))) else null
                spokenInterrupt.set(null)
                val used=next.also{next=null}
                try{handleCommand(test,used,true)}finally{used?.close();replyWake=null}
                val interruption=spokenInterrupt.getAndSet(null)?:return
                next=interruption.start
                detector.reset()
            }
        }finally{
            next?.close()
            spokenInterrupt.getAndSet(null)?.start?.close()
            replyWake=null
            try{if(!test)melon.finishVoice()}
            finally{
                speechBusy=false;FrameService.voiceFinish()
                if(alive.get()){Thread.sleep(250);detector.reset()}
            }
        }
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
                if(!beginSpeechAction())return
                val route=!test&&PhotoFrameController.enabled(this)
                if(route)FrameService.voiceBegin()
                try{handleCommand(test)}finally{speechBusy=false;if(route)FrameService.voiceFinish()}
                if(alive.get())Thread.sleep(4100);return
            }
            var loaded=-1
            var nabu=false
            var callName=WakeTuning.DEFAULT_PHRASE
            var sensitivity=50
            var gain=1f
            var frontEndProfile=WakeFrontEndProfile.LEGACY
            var liveFrontEndProfile=WakeFrontEndProfile.LEGACY
            while(alive.get()){
                // A timed-out reply reader must release its capture before even a fallback mic opens.
                if(replyCapture.get()!=null){Thread.sleep(25);continue}
                if(speechTestRequest.getAndSet(false)){transcriptionTest();detector?.reset()}
                val openedTrial=micTrial.get()
                if(openedTrial!=null&&!openedTrial.inTime(SystemClock.elapsedRealtime())){
                    finishMicTrial(openedTrial)
                    if(kwsOnly)break
                    continue
                }
                if(kwsOnly&&openedTrial==null)break
                val revision=tuningRevision.get()
                if(detector==null||loaded!=revision){
                    if(openedTrial?.startedAt!=null){
                        finishMicTrial(openedTrial,"음성 설정이 변경됐습니다. 다시 시험해 주세요.")
                        if(kwsOnly)break
                        continue
                    }
                    detector?.close();detector=null
                    val p=prefs(this)
                    nabu=p.getString(WakeTuning.MODE,WakeTuning.SHERPA)==WakeTuning.NABU
                    callName=if(nabu)"오케이 나부" else p.getString(WakeTuning.PHRASE,WakeTuning.DEFAULT_PHRASE)?:WakeTuning.DEFAULT_PHRASE
                    sensitivity=p.getInt(WakeTuning.SENSITIVITY,50)
                    frontEndProfile=if(nabu)WakeFrontEndProfile.LEGACY
                        else WakeFrontEndProfile.preference(p.getString(WakeFrontEndProfile.KEY,null),Build.MODEL)
                    recovery.clear()
                    lastRoute=0
                    liveFrontEndProfile=frontEndProfile
                    gain=WakeTuning.gain(p.getInt(WakeTuning.GAIN,0))
                    report("호출어 준비 · "+callName)
                    detector=openWakeDetector(nabu,callName,sensitivity,
                        WakeTuning.useAriyaHelper(
                            p.getString(WakeTuning.MODE,WakeTuning.SHERPA),callName,
                            p.getBoolean(WakeTuning.ARIYA_HELPER,true)
                        ))
                    loaded=revision
                }
                val activeDetector=requireNotNull(detector)
                if(openedTrial==null&&recovery.due(SystemClock.elapsedRealtime())){
                    recovery.retry()
                    liveFrontEndProfile=frontEndProfile
                    Log.i("Y700AFE","AFE_RECOVERY route="+frontEndProfile.id)
                }
                val requestedFrontEnd=openedTrial?.route?.frontEnd?:liveFrontEndProfile
                if(requestedFrontEnd!=WakeFrontEndProfile.LEGACY){
                    if(nabu&&openedTrial!=null){
                        finishMicTrial(openedTrial,"전처리 시험은 Sherpa 호출어에서만 지원합니다.")
                        if(kwsOnly)break
                        continue
                    }
                    val hadHelper=(activeDetector as? AriyaWakeDetector)?.hasHelper==true
                    activeDetector.reset()
                    var hit=false
                    try{
                        hit=runFrontEnd(requestedFrontEnd,openedTrial,activeDetector,callName,gain,loaded,frontEndProfile)
                    }catch(e:Exception){
                        if(alive.get()){
                            val issue=(e as? WakeRouteFailure)?.issue?:WakeRouteIssue.DETECTOR
                            if(openedTrial!=null)finishMicTrial(openedTrial,issue.label)
                            else{
                                // A/B only when the main process actually rejected a stereo device.
                                // runFrontEnd's finally released its recorder; never race a second one.
                                if(requestedFrontEnd==WakeFrontEndProfile.BEAMFORM&&issue==WakeRouteIssue.DEVICE_CHANNELS&&
                                    recorder==null&&Build.MODEL.equals("TB320FC",true)){
                                    val pr=prefs(this)
                                    if(!pr.contains(SideProcessMicCheck.PREF)){
                                        pr.edit().putString(SideProcessMicCheck.PREF,"started").apply()
                                        micStatus="별도 프로세스 실제 마이크 경로 확인 중"
                                        val observation=runCatching{SideProcessMicCheck.measure(this){
                                            alive.get()&&tuningRevision.get()==revision&&micTrial.get()==null&&!speechTestRequest.get()
                                        }}.getOrElse{"error="+it.javaClass.simpleName}
                                        pr.edit().putString(SideProcessMicCheck.PREF,observation).apply()
                                        Log.i("Y700AFE","AFE_SAME_UID_PROBE "+observation)
                                    }
                                }
                                recovery.failed(SystemClock.elapsedRealtime(),issue)
                                liveFrontEndProfile=WakeFrontEndProfile.recover(requestedFrontEnd)
                                Log.w("Y700AFE","AFE_FALLBACK from="+requestedFrontEnd.id+
                                    " to="+liveFrontEndProfile.id+" reason="+issue.name)
                            }
                        }
                    }catch(e:LinkageError){
                        if(openedTrial!=null)finishMicTrial(openedTrial,WakeRouteIssue.NATIVE_LINK.label)
                        else{
                            recovery.failed(SystemClock.elapsedRealtime(),WakeRouteIssue.NATIVE_LINK)
                            liveFrontEndProfile=WakeFrontEndProfile.LEGACY
                            Log.w("Y700AFE","AFE_FALLBACK from="+requestedFrontEnd.id+" to=legacy reason=NATIVE_LINK")
                        }
                    }
                    if(!alive.get())break
                    if(openedTrial!=null){
                        if(((activeDetector as? AriyaWakeDetector)?.hasHelper==true)!=hadHelper){
                            runCatching{activeDetector.close()};detector=null;loaded=-1
                        }else activeDetector.reset()
                        if(kwsOnly&&micTrial.get()==null)break
                    }else if(hit)dispatchConfirmedWake(activeDetector,callName,beam=requestedFrontEnd==WakeFrontEndProfile.BEAMFORM)
                    continue
                }
                val chunk=ShortArray(if(nabu)160 else 320)
                val stereo=openedTrial?.route==WakeMicTrialRoute.STEREO
                val interleaved=if(stereo)ShortArray(chunk.size*2) else chunk
                val second=if(stereo)ShortArray(chunk.size) else null
                val hadHelper=(activeDetector as? AriyaWakeDetector)?.hasHelper==true
                var normalHit=false
                var diagnosticWarmup=0
                var nextMeter=0L
                var nextRouteCheck=0L
                var otherDetector:LocalWakeDetector?=null
                val ambient=WakeAmbient()
                try{
                    if(stereo)otherDetector=openWakeDetector(nabu,callName,sensitivity,hadHelper,strict=true)
                    if(openedTrial!=null)activeDetector.reset()
                    val r=openRecorder(openedTrial)
                    micPath=if(openedTrial==null)"legacy" else "trial"
                    micStatus=activeInput(WakeFrontEndProfile.LEGACY,openedTrial)
                    report(callName+(if(openedTrial==null&&liveFrontEndProfile!=frontEndProfile)" 대기 · 기존 입력으로 복귀"
                        else if(prefs(this).getBoolean("wake_test_only",true))" 대기 · 시험 모드" else " 대기 중"))
                    while(alive.get()&&loaded==tuningRevision.get()&&!speechTestRequest.get()&&micTrial.get()===openedTrial){
                        if(openedTrial==null&&recovery.due(SystemClock.elapsedRealtime()))break
                        readFull(r,interleaved)
                        if(!alive.get()||micTrial.get()!==openedTrial)break
                        val now=SystemClock.elapsedRealtime()
                        if(openedTrial!=null){
                            if(!openedTrial.inTime(now)){
                                finishMicTrial(openedTrial)
                                break
                            }
                            if(openedTrial.startedAt==null){
                                diagnosticWarmup+=chunk.size
                                if(diagnosticWarmup<3200)continue
                                if(!readMicTrialMetadata(r,openedTrial,true))continue
                                openedTrial.start(now)
                                nextRouteCheck=now+1000
                            }else if(now>=nextRouteCheck){
                                check(readMicTrialMetadata(r,openedTrial,false)){"마이크 입력 정보가 사라졌습니다."}
                                nextRouteCheck=now+1000
                            }
                            if(second!=null){
                                openedTrial.route.copyMono(interleaved,chunk,0)
                                openedTrial.route.copyMono(interleaved,second,1)
                                openedTrial.channel[1].observe(second)
                            }
                            openedTrial.channel[0].observe(chunk)
                            openedTrial.addFrames(chunk.size)
                        }
                        val rms=if(openedTrial==null)ambient.rms(chunk) else 0.0
                        for(i in chunk.indices)chunk[i]=WakeTuning.sample(chunk[i],gain)
                        val hit=activeDetector.detect(chunk)
                        if(openedTrial==null)ambient.observe(rms,hit||rms>130.0)
                        if(micTrial.get()!==openedTrial)break
                        if(openedTrial!=null){
                            if(hit){openedTrial.channel[0].hit(now);activeDetector.reset()}
                            if(second!=null){
                                val detector2=requireNotNull(otherDetector)
                                for(i in second.indices)second[i]=WakeTuning.sample(second[i],gain)
                                if(detector2.detect(second)){openedTrial.channel[1].hit(now);detector2.reset()}
                                check(((activeDetector as? AriyaWakeDetector)?.hasHelper==true)==hadHelper&&
                                    ((detector2 as? AriyaWakeDetector)?.hasHelper==true)==hadHelper){"채널 간 호출어 모델 상태가 달라졌습니다."}
                            }
                            if(now>=nextMeter){updateMicTrialDisplay(openedTrial,callName,now);nextMeter=now+600}
                        }else if(hit){
                            roomNoiseDb=ambient.noiseDb()
                            if(feature(WakeFeatures.STATS))WakeLocalStats.wake(ambient.signalDb(),roomNoiseDb,false)
                            normalHit=true;break
                        }
                    }
                }catch(e:Exception){
                    if(openedTrial==null)throw e
                    if(alive.get())finishMicTrial(openedTrial,e.message?:"마이크 시험을 마치지 못했습니다.")
                }catch(e:LinkageError){
                    if(openedTrial==null)throw e
                    if(alive.get())finishMicTrial(openedTrial,"시험용 호출어 모델을 열 수 없습니다.")
                }finally{
                    if(openedTrial!=null){interleaved.fill(0);chunk.fill(0);second?.fill(0)}
                    releaseRecorder()
                    runCatching{otherDetector?.close()}
                }
                if(!alive.get())break
                if(kwsOnly&&micTrial.get()==null)break
                if(openedTrial!=null&&((activeDetector as? AriyaWakeDetector)?.hasHelper==true)!=hadHelper){
                    runCatching{activeDetector.close()}
                    detector=null
                    loaded=-1
                    continue
                }
                if(!normalHit||kwsOnly||micTrial.get()!=null){activeDetector.reset();continue}
                dispatchConfirmedWake(activeDetector,callName)
            }
            if(kwsOnly)testMicPercent=0
        }catch(e:Exception){if(alive.get()){failed=true;report("호출어 오류: "+(e.message?:"실행 실패"));if(kwsOnly||micTrial.get()!=null)testStatus=status}}
        catch(e:LinkageError){failed=true;report("호출어 라이브러리 오류");if(kwsOnly||micTrial.get()!=null)testStatus=status}
        finally{
            micTrial.get()?.let{finishMicTrial(it,if(failed)"호출어 모델 준비 실패" else "마이크 시험이 종료됐습니다.")}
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
        Log.i("Y700HaRoute","direct count="+group.ids.size+" available="+group.available.size)
        val result=HaTransport(client,url,token,{alive.get()}){request=it}.power(group)
        Log.i("Y700HaRoute","confirmed="+(result.confirmed?.size?:-1)+" retried="+result.retried.size)
        if(result.confirmed?.size==group.ids.size)recentLight.remember(group,SystemClock.elapsedRealtime())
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
    private fun streamReply(info:InfoQuestion,text:String){
        val start=SystemClock.elapsedRealtime()
        val synth=java.util.concurrent.Executors.newSingleThreadExecutor()
        val player=java.util.concurrent.Executors.newSingleThreadExecutor()
        var remaining=InfoAnswerLimit.TTS_MS
        var sent=false
        val first=AtomicBoolean(true)
        val failed=AtomicBoolean(false)
        try{
            val reply=information.answer(info,text,{part,display->
                if(aliveReply()){
                    sent=true
                    voiceWindow.answer(display,false,information=true)
                    if(ttsReady)synth.execute {
                        try{
                            if(remaining>0&&aliveReply()&&!failed.get()){
                                val pcm=synthesizePart(part).limitedToMillis(remaining)
                                remaining-=(pcm.frames*1000L+pcm.rate-1)/pcm.rate
                                player.execute {
                                    if(aliveReply()&&!failed.get()){
                                        if(first.getAndSet(false))android.util.Log.i("Y700Info","first_pcm_ms="+(SystemClock.elapsedRealtime()-start))
                                        if(!runCatching{playReply(pcm,part,true)}.getOrDefault(false))failed.set(true)
                                    }
                                }
                            }
                        }catch(_:Exception){failed.set(true)}
                    }
                }
            }){aliveReply()}
            if(!aliveReply())return
            if(!sent){speak(reply.text,infoError=!reply.ok,allowBarge=reply.ok);return}
            voiceWindow.answer(reply.text,!reply.ok,information=true)
            fun drain(pool:java.util.concurrent.ExecutorService,timeout:Long){
                val until=SystemClock.elapsedRealtime()+timeout
                while(aliveReply()&&!pool.awaitTermination(100,TimeUnit.MILLISECONDS)){
                    if(SystemClock.elapsedRealtime()>=until){failed.set(true);return}
                }
            }
            synth.shutdown()
            drain(synth,34000)
            if(!aliveReply())return
            player.shutdown()
            drain(player,35000)
            if(failed.get()&&aliveReply())report("음성 합성 또는 재생 실패")
        }finally{
            synth.shutdownNow();player.shutdownNow()
        }
    }
    private fun synthesizePart(part:String):VoicePcm{
        val temp=java.io.File.createTempFile("voice-part-",".wav",cacheDir)
        try{
            check(tts?.synthesize(part,temp)==true && alive.get())
            return VoicePcmCodec.wave(temp.readBytes())
        }finally{temp.delete()}
    }
    private fun playReply(pcm:VoicePcm,text:String,allowBarge:Boolean):Boolean{
        val volume=WakeReplyVolume.level(feature(WakeFeatures.VOICE_VOLUME),
            java.time.LocalTime.now().hour,roomNoiseDb)
        val wake=replyWake
        val phrase=wake?.phrase?.let{NameMatcher.norm(it)}.orEmpty()
        if(!allowBarge||wake==null||phrase.isEmpty()||NameMatcher.norm(text).contains(phrase)||
            pcm.frames*1000L/pcm.rate<720||!aliveReply())return cues.speak(pcm,volume){aliveReply()}
        // Local-only monitoring. Never start a SpeechRecognizer while speaking;
        // it starts only after the local detector confirms another explicit wake.
        // Suppress monitoring if the response itself contains the wake phrase.
        cues.awaitQuiet()
        val aec=if(feature(VoiceUpgrade.ECHO)&&Voice84.on(this,"aec_enabled")&&
            (VoiceTtsOptions.pitch(this)==100||Voice84.on(this,"pitch_preprocess"))) Reply84() else null
        val state=java.util.concurrent.atomic.AtomicInteger(0)  // listen, wake hit, closed
        val worker=Thread({
            var input:StereoInput?=null
            var front:WakeFrontEnd?=null
            val lead=WakeLead()
            try{
                val capture=StereoInput.open(this)?:return@Thread
                input=capture
                val afe=WakeFrontEnd(WakeFrontEndProfile.BEAMFORM)
                afe.reply84=aec
                front=afe
                val gain=FarFieldGain()
                val echo=if(feature(VoiceUpgrade.ECHO)) VoiceEnhancer(pcm.data,pcm.rate,pcm.channels,pcm.bits,VoiceTtsOptions.pitch(this)) else null
                val ambient=WakeAmbient()
                synchronized(wake.detector){if(state.get()==0)wake.detector.reset()}
                var warmup=4
                while(alive.get()&&state.get()==0){
                    capture.read(afe.input)
                    if(!alive.get()||state.get()!=0)break
                    afe.advance()
                    if(afe.spatialDegraded)break
                    if(!afe.cancelling)echo?.apply(afe.output,afe.speechProb,false)?.let{if(it!==afe.output)it.copyInto(afe.output)}
                    val rms=ambient.rms(afe.output)
                    val voice=gain.apply(afe.output,wake.manual,afe.speechProb,afe.snrTenths)
                    ambient.observe(rms,voice)
                    lead.append(afe.output)
                    if(warmup>0){warmup--;continue}
                    val hit=synchronized(wake.detector){
                        state.get()==0&&afe.decide(wake.detector.detect(afe.output))
                    }
                    if(!hit||!state.compareAndSet(0,1))continue
                    afe.reply84=null
                    roomNoiseDb=ambient.noiseDb()
                    if(feature(WakeFeatures.STATS))WakeLocalStats.wake(ambient.signalDb(),roomNoiseDb,true)
                    val seed=if(feature(WakeFeatures.SEAMLESS)&&google.canAcceptHandoff())
                        runCatching{captureSuffix(capture,afe,gain,wake.manual,ambient,lead){alive.get()&&state.get()==1}}.getOrNull()
                        else null
                    val handoff=if(seed==null)null else WakePcmStart(capture,afe,gain,
                        {try{capture.close()}finally{afe.close()}},wake.phrase,seed.frames,roomPrefixes(),seed.readyCue)
                    if(handoff!=null){input=null;front=null}
                    if(alive.get()&&state.get()==1&&spokenInterrupt.compareAndSet(null,WakeInterrupt(handoff))){
                        voiceWindow.stage("호출어 다시 감지")
                        information.cancelAnswer()
                    }else handoff?.close()
                    return@Thread
                }
            }catch(_:Exception){}catch(_:LinkageError){}
            finally{
                lead.clear();runCatching{input?.close()};runCatching{front?.close()}
                replyCapture.compareAndSet(Thread.currentThread(),null)
            }
        },"reply-wake-only")
        worker.isDaemon=true
        if(!replyCapture.compareAndSet(null,worker))return cues.speak(pcm,volume){aliveReply()}
        try{worker.start()}catch(_:Exception){
            replyCapture.compareAndSet(worker,null)
            return cues.speak(pcm,volume){aliveReply()}
        }
        val played:Boolean
        Reply84.playing.set(aec)
        try{
            played=cues.speak(pcm,volume){aliveReply()&&state.get()==0}
            if(played&&aec!=null&&state.get()==0&&aliveReply())Thread.sleep(240)
        }finally{
            Reply84.playing.remove()
            aec?.stop()
            if(state.compareAndSet(0,2))worker.interrupt()
            worker.join(if(state.get()==1)1250 else 700)
            if(worker.isAlive){state.set(2);worker.interrupt()}
        }
        return played||state.get()==1||spokenInterrupt.get()!=null
    }
    private fun speak(text:String,infoError:Boolean?=null,allowBarge:Boolean=false){
        var display=text
        if(infoError!=null)voiceWindow.answer(display,infoError,information=true)
        if(!ttsReady||!alive.get()){report("응답 완료 · 한국어 오프라인 TTS 없음");return}
        val temp=java.io.File.createTempFile("voice-reply-",".wav",cacheDir)
        try{
            val attempts=if(infoError==null)1 else 3
            repeat(attempts){attempt->
                if(!alive.get())return
                if(tts?.synthesize(display.take(400),temp)!=true || !alive.get()){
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
                if(!playReply(output,display,allowBarge)&&aliveReply())report(RoutedVoiceAudio.lastRoute)
                return
            }
        }catch(e:InterruptedException){Thread.currentThread().interrupt()}
        catch(_:Exception){if(alive.get())report("음성 합성 또는 재생 실패")}
        finally{temp.delete()}
    }
    override fun onDestroy(){
        box?.close();box=null
        alive.set(false);running=false;request?.cancel();catalog.cancel()
        spokenInterrupt.getAndSet(null)?.start?.close()
        replyCapture.get()?.interrupt()
        if(::google.isInitialized)google.cancel()
        MelonThemeQueue.clear()
        if(::melon.isInitialized)melon.close()
        if(::youtube.isInitialized)youtube.close()
        if(::information.isInitialized)information.close()
        if(::cues.isInitialized)cues.close()
        if(::screenWake.isInitialized)screenWake.close()
        if(::voiceWindow.isInitialized)voiceWindow.close()
        try{recorder?.stop()}catch(_:Exception){}
        thread?.interrupt();tts?.close();tts=null
        lock?.let{if(it.isHeld)it.release()};lock=null
        lookahead.shutdownNow();catalogWorker.shutdownNow();client.dispatcher.executorService.shutdown();client.connectionPool.evictAll()
        super.onDestroy()
    }
}
