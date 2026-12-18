package local.y700.sensevoice

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.ViewGroup
import android.widget.*
import okhttp3.OkHttpClient
import java.net.URI
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal fun prefs(context:Context)=context.getSharedPreferences("voice",Context.MODE_PRIVATE)
private fun origin(input:String):String?=runCatching{
    val u=URI(input.trim())
    require(u.scheme=="https"&&u.host!=null&&u.userInfo==null&&u.query==null&&u.fragment==null&&u.path in listOf("", "/"))
    input.trim().trimEnd('/')
}.getOrNull()

open class HaVoiceActivity:Activity(),RecognitionListener{
    private val worker=Executors.newSingleThreadExecutor()
    private val client=OkHttpClient.Builder().connectTimeout(8,TimeUnit.SECONDS).readTimeout(20,TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
    private val catalog=HaNameCatalog(client)
    private var recognizer:SpeechRecognizer?=null
    private var speaker:TextToSpeech?=null
    private var speechReady=false
    private lateinit var output:TextView
    private lateinit var mic:Button
    private lateinit var settings:Button
    private lateinit var urlField:EditText
    private lateinit var keyField:EditText
    private var listening=false
    private var processing=false
    private var selection:List<NameChoice> = emptyList()
    private var original=""
    @Volatile private var closed=false
    private val ink=Color.rgb(24,40,53)
    private val muted=Color.rgb(77,98,113)
    private val primary=Color.rgb(5,106,132)
    private val pale=Color.rgb(226,245,249)
    private val line=Color.rgb(214,229,235)
    private lateinit var assistantState:TextView
    private lateinit var connectionState:TextView
    protected open val sideKeyEntry=false
    private var assistantDispatched=false
    private val uiHandler=Handler(Looper.getMainLooper())
    private var phoneSurface:HaPhoneVoiceSurface?=null
    private var recognized=""
    @Volatile private var knownAreas:List<NamedTarget> = emptyList()
    private var automaticPrompt=0
    private val closePanel=Runnable{if(sideKeyEntry&&!listening&&!processing&&selection.isEmpty())finish()}
    private val listenChoice=Runnable{if(sideKeyEntry&&!closed&&!listening&&!processing&&selection.isNotEmpty())listen()}
    private fun sideFrame(stage:String,reply:String="",error:Boolean=false,choosing:Boolean=false){
        phoneSurface?.show(VoiceFrame(stage,recognized,reply,error=error,choosing=choosing,areas=knownAreas,showAreas=true))
    }
    private fun dp(n:Int)=(n*resources.displayMetrics.density+0.5f).toInt()
    private fun shape(color:Int,radius:Int,stroke:Int?=null)=GradientDrawable().apply{
        setColor(color);cornerRadius=dp(radius).toFloat();stroke?.let{setStroke(dp(1),it)}
    }
    private fun stack()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    private fun label(value:String,size:Float,color:Int=ink,bold:Boolean=false)=TextView(this).apply{
        text=value;textSize=size;setTextColor(color);if(bold)setTypeface(null,Typeface.BOLD)
    }
    private fun LinearLayout.item(view:View,top:Int=0,width:Int=-1){
        addView(view,LinearLayout.LayoutParams(width,-2).apply{topMargin=dp(top)})
    }
    private fun card(parent:LinearLayout)=stack().also{
        it.background=shape(Color.WHITE,22,line)
        it.setPadding(dp(18),dp(16),dp(18),dp(18))
        parent.item(it,12)
    }
    private fun button(value:String,filled:Boolean,onClick:()->Unit)=Button(this).apply{
        text=value;isAllCaps=false;textSize=15f;minimumHeight=dp(48);minHeight=dp(48)
        setTextColor(if(filled)Color.WHITE else primary);setTypeface(null,Typeface.BOLD)
        background=RippleDrawable(ColorStateList.valueOf(if(filled)0x36ffffff else 0x22056a84),shape(if(filled)primary else pale,14),null)
        setPadding(dp(12),dp(8),dp(12),dp(8));setOnClickListener{onClick()}
    }
    private fun field(placeholder:String,kind:Int)=EditText(this).apply{
        hint=placeholder;isSingleLine=true;inputType=kind;minimumHeight=dp(52)
        setPadding(dp(12),dp(10),dp(12),dp(10));setTextColor(ink);setHintTextColor(muted)
        background=shape(Color.rgb(247,251,252),12,line)
        if((kind and InputType.TYPE_TEXT_VARIATION_PASSWORD)==InputType.TYPE_TEXT_VARIATION_PASSWORD)
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val bg=Color.rgb(240,247,250)
        window.statusBarColor=bg;window.navigationBarColor=bg
        window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val page=stack().apply{setPadding(dp(16),dp(20),dp(16),dp(22));isFocusableInTouchMode=true}
        val root=ScrollView(this).apply{setBackgroundColor(bg);isFillViewport=true;addView(page)}
        val header=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        val logo=ImageView(this).apply{setImageResource(R.mipmap.ic_ha_voice);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
        header.addView(logo,LinearLayout.LayoutParams(dp(52),dp(52)).apply{marginEnd=dp(10)})
        val headings=stack().apply{item(label("HA Voice",26f,ink,true));item(label("Home Assistant 음성 제어",14f,muted),2)}
        header.addView(headings,LinearLayout.LayoutParams(0,-2,1f));page.item(header)
        val voice=card(page)
        voice.item(label("음성 제어",17f,ink,true))
        output=label("예: 안방 전등 꺼 줘",15f,muted).apply{accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE}
        voice.item(output,8)
        mic=button("말하기",true){openVoicePanel()}
        voice.item(mic,12)
        val assistant=card(page)
        assistant.item(label("사이드키로 호출",17f,ink,true))
        assistantState=label("",14f,muted)
        assistant.item(assistantState,6)
        assistant.item(button("기본 디지털 어시스턴트 설정",false){chooseAssistant()},10)
        val connection=card(page)
        connection.item(label("HA 연결",17f,ink,true))
        connectionState=label("",14f,muted)
        connection.item(connectionState,6)
        connection.item(label("HA 주소",13f,ink,true),10)
        urlField=field("https://Home Assistant 주소",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI).apply{
            setText(prefs(this@HaVoiceActivity).getString("remote_url",""))
        }
        connection.item(urlField,4)
        connection.item(label("장기 액세스 토큰",13f,ink,true),10)
        keyField=field("토큰 입력",InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        connection.item(keyField,4)
        settings=button("연결 설정 저장",false){save()}
        connection.item(settings,10)
        if(sideKeyEntry){
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            window.statusBarColor=Color.TRANSPARENT;window.navigationBarColor=Color.TRANSPARENT
            val host=FrameLayout(this).apply{
                val inset=dp(12)
                setPadding(0,inset,0,inset)
                setOnClickListener{if(!processing)finish()}
            }
            setContentView(host)
            phoneSurface=HaPhoneVoiceSurface(host){if(!listening&&!processing)listen()}
            sideFrame("음성 호출 준비 중…")
        }else{
            setContentView(root);page.requestFocus()
        }
        refreshConnection()
        speaker=TextToSpeech(this){code->
            if(code==TextToSpeech.SUCCESS&&!closed){
                speechReady=(speaker?.setLanguage(Locale.KOREAN)?:TextToSpeech.LANG_NOT_SUPPORTED)>=0
                speaker?.setOnUtteranceProgressListener(object:UtteranceProgressListener(){
                    override fun onStart(id:String?){}
                    override fun onDone(id:String?){if(id=="ha-choice")uiHandler.post(listenChoice)}
                    @Deprecated("Deprecated in Android") override fun onError(id:String?){if(id=="ha-choice")uiHandler.post(listenChoice)}
                })
            }
        }
    }
    private fun refreshConnection(){
        val url=prefs(this).getString("remote_url","").orEmpty()
        val saved=origin(url)!=null&&AuthVault.get(this,url)!=null
        connectionState.text=if(saved)"연결 정보 저장됨" else "주소와 토큰을 직접 입력하세요."
        keyField.hint=if(saved)"저장된 토큰 유지 · 변경할 때만 입력" else "토큰 입력"
    }
    protected fun isAssistant():Boolean{
        val role=if(Build.VERSION.SDK_INT>=29)getSystemService(RoleManager::class.java) else null
        if(runCatching{role?.isRoleHeld(RoleManager.ROLE_ASSISTANT)==true}.getOrDefault(false))return true
        return listOf("assistant","voice_interaction_service").any{key->
            runCatching{ComponentName.unflattenFromString(Settings.Secure.getString(contentResolver,key).orEmpty())?.packageName==packageName}.getOrDefault(false)
        }
    }
    private fun chooseAssistant(){
        val actions=listOf(Settings.ACTION_VOICE_INPUT_SETTINGS,Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,Settings.ACTION_SETTINGS)
        for(action in actions){
            if(runCatching{startActivity(Intent(action))}.isSuccess)return
        }
        show("휴대폰 설정에서 기본 디지털 어시스턴트 앱을 선택해 주세요.")
    }
    private fun openVoicePanel(){
        val url=prefs(this).getString("remote_url","").orEmpty()
        if(AuthVault.get(this,url)==null){show("먼저 HA 주소와 토큰을 저장해 주세요.");return}
        startActivity(Intent(this,HaSideKeyActivity::class.java))
    }
    override fun onResume(){
        super.onResume()
        assistantState.text=if(isAssistant())"HA Voice가 기본 앱입니다. 휴대폰에서 사이드키를 디지털 어시스턴트 호출로 지정하세요."
        else "HA Voice를 기본 앱으로 선택한 뒤, 사이드키를 디지털 어시스턴트 호출로 지정하세요."
    }
    override fun onWindowFocusChanged(hasFocus:Boolean){
        super.onWindowFocusChanged(hasFocus)
        if(!sideKeyEntry||!hasFocus||assistantDispatched||closed||isFinishing)return
        assistantDispatched=true
        if(getSystemService(KeyguardManager::class.java)?.isDeviceLocked==true){finish();return}
        val url=prefs(this).getString("remote_url","").orEmpty()
        val token=AuthVault.get(this,url)
        if(token==null){startActivity(Intent(this,HaVoiceActivity::class.java));finish();return}
        listen()
        worker.execute{
            runCatching{AreaControl.sorted(catalog.fetch(url,token))}.getOrNull()?.let{areas->
                runOnUiThread{
                    if(!closed){knownAreas=areas;if(listening&&selection.isEmpty())sideFrame("말씀하세요")}
                }
            }
        }
    }
    private fun newRecognizer():SpeechRecognizer{
        val preferred=runCatching{ComponentName.unflattenFromString(Settings.Secure.getString(contentResolver,"voice_recognition_service").orEmpty())}.getOrNull()
        if(preferred!=null&&preferred.packageName!=packageName)
            return SpeechRecognizer.createSpeechRecognizer(this)
        val options=packageManager.queryIntentServices(Intent("android.speech.RecognitionService"),0)
            .mapNotNull{it.serviceInfo}.filter{it.packageName!=packageName&&it.exported}
        val google=options.firstOrNull{it.packageName=="com.google.android.googlequicksearchbox"}?:options.firstOrNull{it.packageName=="com.google.android.as"}
        val selected=google?:options.firstOrNull{it.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM!=0}
        return if(selected!=null)SpeechRecognizer.createSpeechRecognizer(this,ComponentName(selected.packageName,selected.name))
            else SpeechRecognizer.createSpeechRecognizer(this)
    }
    private fun show(text:String,speak:Boolean=false){
        if(closed)return
        if(sideKeyEntry){
            sideFrame(if(speak)"응답 완료" else text,if(speak)text else "")
        }else output.text=text
        if(speak&&speechReady)speaker?.speak(text,TextToSpeech.QUEUE_FLUSH,null,"ha-reply")
    }
    private fun save(){
        val url=origin(urlField.text.toString())?:return show("HA 주소를 HTTPS로 입력해 주세요.")
        val key=keyField.text.toString().trim()
        if(key.isBlank()&&AuthVault.get(this,url)==null)return show("토큰을 입력해 주세요.")
        runCatching{
            if(key.isNotBlank())AuthVault.save(this,url,key)
            prefs(this).edit().putString("remote_url",url).apply()
        }.onSuccess{
            keyField.text.clear();selection=emptyList();refreshConnection();show("연결 설정을 저장했습니다. 말하기를 눌러 주세요.")
        }.onFailure{show("연결 설정을 저장하지 못했습니다.")}
    }
    private fun listen(){
        if(processing||listening)return
        uiHandler.removeCallbacks(closePanel);uiHandler.removeCallbacks(listenChoice)
        val url=prefs(this).getString("remote_url","").orEmpty()
        if(AuthVault.get(this,url)==null)return show("먼저 HA 주소와 토큰을 저장해 주세요.")
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),1);return
        }
        if(!SpeechRecognizer.isRecognitionAvailable(this))return show("이 기기에 음성인식 서비스가 없습니다.")
        speaker?.stop()
        try{
            if(recognizer==null)recognizer=newRecognizer().also{it.setRecognitionListener(this)}
            val intent=Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply{
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE,"ko-KR");putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,3)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true)
            }
            listening=true;mic.isEnabled=false
            recognizer?.startListening(intent)
            show(if(selection.isEmpty())"듣고 있습니다…" else "선택 번호를 말씀해 주세요.")
        }catch(_:Exception){onError(SpeechRecognizer.ERROR_CLIENT)}
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,results:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,results)
        if(requestCode==1&&results.firstOrNull()==PackageManager.PERMISSION_GRANTED)listen()
        else if(requestCode==1)show("음성인식에는 마이크 권한이 필요합니다.")
    }
    private fun finishResult(reply:String,next:List<NameChoice> = emptyList()){
        runOnUiThread{
            if(closed)return@runOnUiThread
            selection=next;processing=false;mic.isEnabled=true;settings.isEnabled=true
            mic.text=if(selection.isEmpty())"말하기" else "번호 말하기"
            if(sideKeyEntry){
                if(next.isEmpty()){
                    show(reply,true)
                    uiHandler.postDelayed(closePanel,5000)
                }else{
                    sideFrame("어느 기기인가요? · 음성으로 선택",reply,choosing=true)
                    if(automaticPrompt<3){
                        automaticPrompt++
                        if(!speechReady||speaker?.speak(reply,TextToSpeech.QUEUE_FLUSH,null,"ha-choice")!=TextToSpeech.SUCCESS)
                            uiHandler.postDelayed(listenChoice,650)
                    }
                }
            }else show(reply,true)
        }
    }
    override fun onResults(results:Bundle?){
        listening=false
        val text=results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
        if(text.isBlank()){onError(SpeechRecognizer.ERROR_NO_MATCH);return}
        if(VoiceRetry.cancelled(text)){finishResult("취소했습니다.");return}
        val waiting=selection
        if(waiting.isEmpty()){original=text;recognized=text;automaticPrompt=0}
        val command=original
        val url=prefs(this).getString("remote_url","").orEmpty()
        val token=AuthVault.get(this,url)
        if(token==null){finishResult("HA 인증이 필요합니다.");return}
        mic.isEnabled=false;settings.isEnabled=false;processing=true
        if(sideKeyEntry)sideFrame("HA 응답 대기 중…") else show(text+"\nHA 제어 확인 중…")
        worker.execute{
            try{
                val ha=HaTransport(client,url,token,{!closed})
                fun run(g:HaGroup){
                    if(g.ids.isEmpty()){finishResult("해당 구역에 제어할 기기가 없습니다.");return}
                    finishResult(ha.power(g).reply(g.label,g.on))
                }
                val choice:NameChoice?
                if(waiting.isNotEmpty()){
                    val index=NameMatcher.selection(text,waiting)
                    if(index==null){finishResult("번호를 확인하지 못했습니다. 다시 말씀해 주세요.",waiting);return@execute}
                    choice=waiting[index]
                }else{
                    val targets=catalog.fetch(url,token)
                    HaIntent.group(command,targets)?.let{run(it);return@execute}
                    val room=HaIntent.scoped(command,targets,80)
                    if(room!=null&&room.isEmpty()&&HaIntent.power(command)!=null){
                        finishResult("해당 구역에서 기기를 찾지 못했습니다.");return@execute
                    }
                    val options=room?.takeIf{it.isNotEmpty()}?:NameMatcher.choices(command,targets,80)
                    if(options.size>5){finishResult("기기 이름을 더 구체적으로 말씀해 주세요.");return@execute}
                    if(options.size>1){
                        finishResult("어느 기기인가요? "+options.mapIndexed{i,c->"${i+1}번 ${c.target.name}"}.joinToString(". "),options)
                        return@execute
                    }
                    choice=options.singleOrNull()
                }
                val power=HaIntent.power(command)
                if(choice!=null&&power!=null&&choice.target.domain in HaIntent.safeDomains){
                    val t=choice.target
                    run(HaGroup(t.name,listOf(t.id),if(t.available)setOf(t.id) else emptySet(),power.on));return@execute
                }
                val outcome=VoiceRetry.outcome(ha.converse(choice?.command?:command))
                finishResult(outcome.reply)
            }catch(_:Exception){
                finishResult("HA 응답을 확인하지 못했습니다.")
            }
        }
    }
    override fun onError(error:Int){
        listening=false
        if(closed)return
        mic.isEnabled=true
        val message=if(error==SpeechRecognizer.ERROR_NO_MATCH||error==SpeechRecognizer.ERROR_SPEECH_TIMEOUT)"음성을 인식하지 못했습니다." else "음성인식을 시작하지 못했습니다."
        if(sideKeyEntry){sideFrame("음성인식 종료",message,true);uiHandler.postDelayed(closePanel,3000)}
        else show(message+" 다시 눌러 말씀해 주세요.")
    }
    override fun onReadyForSpeech(params:Bundle?){}
    override fun onBeginningOfSpeech(){}
    override fun onRmsChanged(rmsdB:Float){}
    override fun onBufferReceived(buffer:ByteArray?){}
    override fun onEndOfSpeech(){}
    override fun onPartialResults(partialResults:Bundle?){
        if(sideKeyEntry&&selection.isEmpty()){
            partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let{recognized=it}
            sideFrame("음성인식 중…")
        }
    }
    override fun onEvent(eventType:Int,params:Bundle?){}
    override fun onDestroy(){
        closed=true
        uiHandler.removeCallbacksAndMessages(null);phoneSurface?.hide()
        recognizer?.destroy();speaker?.shutdown();catalog.cancel();client.dispatcher.cancelAll();worker.shutdownNow()
        super.onDestroy()
    }
}
