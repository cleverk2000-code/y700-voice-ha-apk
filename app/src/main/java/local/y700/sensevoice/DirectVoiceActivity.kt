package local.y700.sensevoice

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.InputType
import android.widget.*
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.Gravity

class DirectVoiceActivity:Activity(){
    private val handler=Handler(Looper.getMainLooper())
    private lateinit var status:TextView
    private lateinit var origin:EditText
    private lateinit var auth:TextView
    private lateinit var frameStatus:TextView
    private lateinit var micStatus:TextView
    private lateinit var voiceStatus:TextView
    private lateinit var motionStatus:TextView
    private val bg=Color.rgb(12,19,30)
    private val panel=Color.rgb(24,35,51)
    private val fg=Color.rgb(231,239,250)
    private val muted=Color.rgb(156,177,201)
    private val accent=Color.rgb(115,195,255)
    private var restarting=false
    private var motionRestoreAttempted=false
    private fun dp(n:Int)=(n*resources.displayMetrics.density+0.5f).toInt()
    private fun rounded(color:Int,r:Int=16)=GradientDrawable().apply{setColor(color);cornerRadius=dp(r).toFloat()}
    private fun stateColor(on:Boolean)=if(on)Color.rgb(121,223,172) else muted
    private lateinit var testMode:CheckBox
    private lateinit var voiceTestStatus:TextView
    private lateinit var voiceStats:TextView
    private lateinit var voiceTestMeter:ProgressBar
    private lateinit var voiceTestSecondMeter:ProgressBar
    private var preview:VoiceWindow?=null
    private var cameraPreview:MotionPreview?=null
    private val refresh=object:Runnable{override fun run(){
        if(isFinishing||isDestroyed)return
        val url=remoteUrl(prefs(this@DirectVoiceActivity).getString("remote_url",DEFAULT_HA_URL)?:DEFAULT_HA_URL)
        val provider=GoogleSpeech.component(this@DirectVoiceActivity)
        status.text="상태: "+WakeService.status+"\n구글 인식 서비스: "+(provider?.packageName?:"없음 · Google 앱 설치/활성화 확인")
        hasAuth=url!=null&&AuthVault.get(this@DirectVoiceActivity,url)!=null
        auth.text="HA 인증: "+(if(hasAuth)"등록됨" else "미등록")+"\n팝업 권한: "+(if(Settings.canDrawOverlays(this@DirectVoiceActivity))"허용" else "미허용")
        frameStatus.text=if(FrameService.running)"●  "+FrameService.status else "○  "+FrameService.status
        frameStatus.setTextColor(stateColor(FrameService.running))
        voiceStatus.text=if(restarting)"◌  재시작 중" else if(WakeService.running)"●  "+WakeService.status else "○  "+WakeService.status
        micStatus.text=if(WakeService.running)WakeService.micStatus else "음성 대기 중지됨"
        voiceStatus.setTextColor(stateColor(WakeService.running))
        motionStatus.text=(if(MotionService.running)"●  " else "○  ")+MotionService.status+
            (if(MotionService.running&&MotionService.status=="움직임 감지 중")" · 변화량 "+MotionService.scorePercent+"%" else "")+
            (if(!MotionService.running&&prefs(this@DirectVoiceActivity).getBoolean(MotionLogic.ENABLED,false))" · 모션 켜짐, 대기 안 됨" else "")
        motionStatus.setTextColor(stateColor(MotionService.running&&MotionService.status=="움직임 감지 중"))
        voiceTestStatus.text=WakeService.testStatus
        voiceStats.text=if(prefs(this@DirectVoiceActivity).getBoolean(WakeFeatures.STATS,true))WakeLocalStats.summary else "통계 기록 꺼짐"
        voiceTestMeter.progress=WakeService.testMicPercent
        val second=WakeService.testMicSecondPercent
        voiceTestSecondMeter.visibility=if(second==null)View.GONE else View.VISIBLE
        voiceTestSecondMeter.progress=second?:0
        updateDashboard()
        handler.postDelayed(this,800)
    }}
        
    private enum class Page(val title:String,val hint:String,val tint:Int,val icon:Int){
        VOICE("음성","호출어 · 마이크 · 목소리",0x81CAFF,android.R.drawable.ic_btn_speak_now),
        MUSIC("음악","멜론 · 유튜브 · 가사",0x81E0BC,android.R.drawable.ic_media_play),
        FRAME("Fotoo","액자 · 날씨 · 촬영 장소",0xFFD299,android.R.drawable.ic_menu_gallery),
        MOTION("화면과 감지","카메라 · 야간 · 화면 전환",0xC5B1FF,android.R.drawable.ic_menu_camera),
        HOME("스마트홈","Home Assistant · 권한",0x91E2EB,android.R.drawable.ic_menu_manage),
        INFO("일반 질문","Groq · 날씨 · 단어 뜻",0xFFAAB7,android.R.drawable.ic_menu_help)
    }
    private var page:Page?=null
    private lateinit var navigate:(Page?)->Unit
    private val summaries=mutableMapOf<Page,TextView>()
    private val sectionViews=mutableMapOf<String,View>()
    private var dashboardY=0

    private var hasAuth=false
    private fun updateDashboard(){
        if(page!=null)return
        val p=prefs(this)
        fun show(key:Page,value:String,active:Boolean){
            summaries[key]?.apply{
                if(text.toString()!=value)text=value
                setTextColor(if(active)key.tint or Color.BLACK else muted)
            }
        }
        val side=p.getBoolean("side_key_mode",false)
        val melon=p.getBoolean(MelonController.ENABLED,false)
        val registered=hasAuth
        show(Page.VOICE,when{
            restarting->"재시작 중"
            side->"측면 버튼 전용"
            WakeService.running->"실행 중"
            else->"중지"
        },side||WakeService.running)
        show(Page.MUSIC,if(melon)"멜론 제어 켜짐" else "멜론 제어 꺼짐",melon)
        show(Page.FRAME,if(FrameService.running)"실행 중" else "중지",FrameService.running)
        show(Page.MOTION,if(MotionService.running)MotionService.status else "감지 중지",MotionService.running)
        show(Page.HOME,if(registered)"인증 등록됨" else "인증 미등록",registered)
        val groq=p.getBoolean("voice_groq_enabled",true)
        show(Page.INFO,if(groq)"질문 켜짐" else "질문 꺼짐",groq)
    }

    private fun dashboardGrid():LinearLayout{
        val grid=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        val width=resources.configuration.screenWidthDp
        val columns=when{
            width>=780 && resources.configuration.fontScale<=1.2f->3
            width>=480->2
            else->1
        }
        for(group in Page.values().toList().chunked(columns)){
            val row=LinearLayout(this).apply{isBaselineAligned=false}
            grid.addView(row,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(12)})
            for((index,key) in group.withIndex()){
                val color=key.tint or Color.BLACK
                val tile=LinearLayout(this).apply{
                    orientation=LinearLayout.VERTICAL
                    background=android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x26FFFFFF),rounded(panel,20),null)
                    setPadding(dp(16),dp(16),dp(16),dp(16))
                    isFocusable=true
                    setOnClickListener{navigate(key)}
                }
                row.addView(tile,LinearLayout.LayoutParams(0,-1,1f).apply{if(index>0)marginStart=dp(12)})
                val line=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
                tile.addView(line)
                line.addView(ImageView(this).apply{
                    setImageResource(key.icon);setColorFilter(color)
                    background=rounded(key.tint or 0x1C000000,12)
                    setPadding(dp(7),dp(7),dp(7),dp(7))
                },dp(36),dp(36))
                val summary=TextView(this).apply{
                    textSize=13f;gravity=Gravity.END
                    setPadding(dp(6),0,0,0)
                }
                summaries[key]=summary
                line.addView(summary,LinearLayout.LayoutParams(0,-2,1f))
                tile.addView(TextView(this).apply{
                    text=key.title;textSize=21f;setTextColor(fg)
                    setTypeface(Typeface.DEFAULT,Typeface.BOLD)
                    setPadding(0,dp(12),0,dp(3))
                })
                tile.addView(TextView(this).apply{text=key.hint;textSize=14f;setTextColor(muted)})
            }
        }
        return grid
    }

    @Deprecated("Activity back navigation")
    override fun onBackPressed(){
        if(page!=null)navigate(null) else super.onBackPressed()
    }

    override fun onSaveInstanceState(outState:Bundle){
        outState.putString("settingsPage",page?.name)
        sectionViews.forEach{(key,view)->outState.putBoolean("section:"+key,view.visibility==View.VISIBLE)}
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(b:Bundle?){
        super.onCreate(b)
        val p=prefs(this)
        window.statusBarColor=bg;window.navigationBarColor=bg
        val root=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL;setBackgroundColor(bg);gravity=Gravity.CENTER_HORIZONTAL
        }
        val width=minOf(resources.displayMetrics.widthPixels,dp(960))
        val header=LinearLayout(this).apply{
            gravity=Gravity.CENTER_VERTICAL;setPadding(dp(18),dp(10),dp(18),dp(6))
        }
        root.addView(header,width,-2)
        val scroll=ScrollView(this).apply{isFillViewport=true}
        root.addView(scroll,LinearLayout.LayoutParams(width,0,1f))
        val body=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL;setPadding(dp(18),0,dp(18),dp(28))
        }
        scroll.addView(body);setContentView(root)
        val overview=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        body.addView(overview)
        val pages=Page.values().associateWith{
            LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;visibility=View.GONE;body.addView(this)}
        }
        var category=Page.VOICE
        var target=overview

        fun label(s:String,size:Float=15f)=TextView(this).apply{
            text=s;textSize=size;setTextColor(if(size>=18f)fg else muted)
            if(size>=18f)setTypeface(Typeface.DEFAULT,Typeface.BOLD)
            setPadding(0,dp(6),0,dp(6));target.addView(this)
        }
        fun section(s:String,open:Boolean=false){
            val block=LinearLayout(this).apply{
                orientation=LinearLayout.VERTICAL;background=rounded(panel)
            }
            pages.getValue(category).addView(block,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(10)})
            val heading=TextView(this).apply{
                textSize=18f;setTextColor(fg);setTypeface(Typeface.DEFAULT,Typeface.BOLD)
                setPadding(dp(16),dp(16),dp(16),dp(16));isFocusable=true
            }
            block.addView(heading)
            val content=LinearLayout(this).apply{
                orientation=LinearLayout.VERTICAL;setPadding(dp(16),0,dp(16),dp(16))
            }
            block.addView(content)
            fun expand(visible:Boolean){
                content.visibility=if(visible)View.VISIBLE else View.GONE
                heading.text=(if(visible)"−    " else "+    ")+s
                heading.contentDescription=s+if(visible)" 접기" else " 펼치기"
            }
            expand(b?.getBoolean("section:"+s,open)?:open)
            heading.setOnClickListener{
                val visible=content.visibility!=View.VISIBLE
                expand(visible)
                if(visible)scroll.post{scroll.smoothScrollTo(0,block.top)}
            }
            sectionViews[s]=content
            target=content
        }

        fun styledButton(s:String,primary:Boolean=false,fn:()->Unit)=Button(this).apply{
            text=s;isAllCaps=false;textSize=14f;minHeight=dp(46);minimumHeight=dp(46)
            setTextColor(if(primary)Color.rgb(9,24,38) else fg)
            background=rounded(if(primary)accent else Color.rgb(40,55,76),12)
            setPadding(dp(10),dp(6),dp(10),dp(6));setOnClickListener{fn()}
        }
        fun button(s:String,fn:()->Unit){target.addView(styledButton(s,false,fn),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(7)})}
        fun controls(stop:()->Unit,restart:()->Unit){
            val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
            row.addView(styledButton("중지",false,stop),LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(5)})
            row.addView(styledButton("시작 / 재시작",true,restart),LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=dp(5)})
            target.addView(row,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        }
        val back=styledButton("‹  설정",false){navigate(null)}
        header.addView(back)
        val title=TextView(this).apply{
            textSize=24f;setTypeface(Typeface.DEFAULT,Typeface.BOLD);setTextColor(fg)
        }
        header.addView(title,LinearLayout.LayoutParams(0,-2,1f))
        val masterLabel=label("",14f)

        fun pauseTitle()=if(MasterPause.paused(this))"전체 일시중지 해제" else "전체 일시중지"
        val master=styledButton(pauseTitle(),true){}
        fun reflectPause(){
            master.text=pauseTitle()
            masterLabel.text=if(MasterPause.paused(this))"일시중지 중 · 개별 설정은 유지됩니다." else
                "전체 일시중지 시 서비스와 위치 DB 동기화를 멈춥니다."
        }
        master.setOnClickListener {
            val pause=!MasterPause.paused(this)
            if(pause){
                handler.removeCallbacks(restartTask);restarting=false
                preview?.close();preview=null
            }
            MasterPause.setFromSettings(this,pause)
            reflectPause()
            updateDashboard()
        }
        header.addView(master)
        val version=packageManager.getPackageInfo(packageName,0).versionName
        overview.addView(dashboardGrid())
        navigate={next->
            if(page==null && next!=null)dashboardY=scroll.scrollY
            currentFocus?.clearFocus()
            val ime=getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            ime.hideSoftInputFromWindow(root.windowToken,0)
            page=next
            overview.visibility=if(next==null)View.VISIBLE else View.GONE
            master.visibility=overview.visibility
            back.visibility=if(next==null)View.GONE else View.VISIBLE
            title.text=next?.title?:"Y700 Voice"
            title.setPadding(if(next==null)0 else dp(14),0,0,0)
            pages.forEach{(key,view)->view.visibility=if(key==next)View.VISIBLE else View.GONE}
            reflectPause()
            updateDashboard()
            scroll.post{scroll.scrollTo(0,if(next==null)dashboardY else 0)}
        }
        section("호출과 대기",true)

        voiceStatus=label("○  준비",16f)
        label("호출어 감지 후 Google이 한국어 명령을 인식합니다.")
        target.addView(Switch(this).apply{
            text="측면 버튼 호출 전용 (상시 대기 끄기)"
            setTextColor(fg)
            isChecked=p.getBoolean("side_key_mode",false)
            setOnCheckedChangeListener{_,on->
                p.edit().putBoolean("side_key_mode",on).apply()
                if(on)stopVoice()
            }
        })
        label("측면 버튼 전용 모드에서는 대기 마이크와 알림이 꺼지고, 기본 디지털 어시스턴트 호출 시 음성 명령을 한 번 실행합니다.")
        button("통합 기능 및 권한 진단"){
            val state=android.os.Bundle()
            Voice84.diagnostics(this,state,true)
            val keys=Voice84.keys.toList()
            val titles=arrayOf("답변 중 에코 제거","피치 선변환 (시험)","복합 명령","Groq 보조 분석","국내 행정경계","권한 연결 복구")
            val items=titles.mapIndexed{i,t->t+if(Voice84.on(this,keys[i]))" · 켜짐" else " · 꺼짐"}+
                listOf("접근성","알림 접근","사용량 접근","오버레이","배터리 최적화")
            val actions=listOf(Settings.ACTION_ACCESSIBILITY_SETTINGS,Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS,
                Settings.ACTION_USAGE_ACCESS_SETTINGS,Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            android.app.AlertDialog.Builder(this).setTitle("항목을 눌러 전환 또는 설정 열기")
                .setItems(items.toTypedArray()){_,i->
                    if(i<keys.size){val k=keys[i];prefs(this).edit().putBoolean(k,!Voice84.on(this,k)).apply();toast("다음 요청부터 적용됩니다.")}
                    else runCatching{startActivity(Intent(actions[i-keys.size]))}
                }.setNeutralButton("진단"){_,_->android.app.AlertDialog.Builder(this).setMessage(state.keySet().sorted().joinToString("\n"){k->k+" "+state.get(k)}).show()}.show()
        }
        button("기본 디지털 어시스턴트 설정"){
            try{startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))}catch(_:Exception){startActivity(Intent(Settings.ACTION_SETTINGS))}
        }
        controls({stopVoice()},{restartVoice()})
        label("기존 SenseVoice 앱과 HA Companion 호출어 감지는 먼저 중지하세요. 기본 디지털 어시스턴트 지정 시 재부팅 후 서비스 복구를 시도합니다.")
        section("마이크 수음 방식")
        val afeProfiles=WakeFrontEndProfile.options(Build.MODEL)
        val saved=WakeFrontEndProfile.preference(p.getString(WakeFrontEndProfile.KEY,null),Build.MODEL)
        val modes=RadioGroup(this).apply{orientation=RadioGroup.VERTICAL}
        val choicesById=afeProfiles.associateBy { profile->
            val option=RadioButton(this).apply{
                id=View.generateViewId()
                text=profile.label
                textSize=16f
                setTextColor(fg)
                minimumHeight=dp(48)
                buttonTintList=ColorStateList.valueOf(accent)
            }
            modes.addView(option,RadioGroup.LayoutParams(-1,-2))
            if(profile==saved)modes.check(option.id)
            option.id
        }
        target.addView(modes)
        val savedMode=label("저장됨 · "+saved.label)
        micStatus=label("",15f).apply{setTextColor(accent)}
        target.addView(styledButton("적용",true){
            val pick=choicesById[modes.checkedRadioButtonId]?:return@styledButton
            p.edit().putString(WakeFrontEndProfile.KEY,pick.id).apply()
            savedMode.text="저장됨 · "+pick.label
            WakeService.reloadTuning()
            toast(if(p.getString(WakeTuning.MODE,WakeTuning.SHERPA)==WakeTuning.NABU)"저장 완료 · Sherpa 사용 시 반영됩니다."
                else if(WakeService.running)"마이크 설정을 적용합니다." else "저장 완료 · 다음 음성 대기부터 적용됩니다.")
        },LinearLayout.LayoutParams(-1,-2))
        label("Sherpa 호출어 감지에 적용됩니다. 두 채널을 쓸 수 없을 때는 모노로 대기하며 자동으로 재시도합니다.")

        section("호출어와 마이크")
        val engines=listOf(WakeTuning.SHERPA,WakeTuning.NABU)
        val engine=Spinner(this).apply{
            adapter=ArrayAdapter(this@DirectVoiceActivity,android.R.layout.simple_spinner_dropdown_item,listOf("Sherpa 한국어 · 직접 입력","기존 오케이 나부"))
            setSelection(engines.indexOf(p.getString(WakeTuning.MODE,WakeTuning.SHERPA)).coerceAtLeast(0))
        }
        target.addView(engine)
        val phrase=EditText(this).apply{
            setSingleLine(true);hint="아리야";setTextColor(fg);setHintTextColor(muted)
            setText(p.getString(WakeTuning.PHRASE,WakeTuning.DEFAULT_PHRASE))
            filters=arrayOf(android.text.InputFilter.LengthFilter(24))
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        target.addView(phrase)
        val phraseStatus=label("현재 호출어: "+(if(p.getString(WakeTuning.MODE,WakeTuning.SHERPA)==WakeTuning.NABU)"오케이 나부" else p.getString(WakeTuning.PHRASE,WakeTuning.DEFAULT_PHRASE)))
        fun canUseAriyaHelper()=WakeTuning.useAriyaHelper(
            p.getString(WakeTuning.MODE,WakeTuning.SHERPA),
            p.getString(WakeTuning.PHRASE,WakeTuning.DEFAULT_PHRASE)?:WakeTuning.DEFAULT_PHRASE,
            true
        )
        val ariyaHelper=Switch(this).apply{
            text="아리야 보강 감지"
            setTextColor(fg)
            isChecked=p.getBoolean(WakeTuning.ARIYA_HELPER,true)
            isEnabled=canUseAriyaHelper()
            setOnCheckedChangeListener{_,on->
                p.edit().putBoolean(WakeTuning.ARIYA_HELPER,on).apply()
                WakeService.reloadTuning()
            }
        }
        button("호출어 설정 저장"){
            val selected=engines[engine.selectedItemPosition.coerceIn(0,engines.lastIndex)]
            val normalized=WakeTuning.phrase(phrase.text.toString())
            if(selected==WakeTuning.SHERPA&&(normalized==null||runCatching{SherpaWakeDetector.tokens(this,normalized)}.getOrNull()==null)){
                phrase.error="한국어 3~24자로 입력하세요. 발음이 분명한 호출어를 권장합니다.";return@button
            }
            val edit=p.edit().putString(WakeTuning.MODE,selected)
            if(normalized!=null)edit.putString(WakeTuning.PHRASE,normalized)
            edit.apply();WakeService.reloadTuning()
            phraseStatus.text="현재 호출어: "+(if(selected==WakeTuning.NABU)"오케이 나부" else normalized)
            ariyaHelper.isEnabled=canUseAriyaHelper()
        }
        target.addView(ariyaHelper)
        label("정확히 ‘아리야’를 쓸 때만 적용합니다. 끄면 기존 한국어 인식만 사용합니다.")
        fun tune(key:String,title:String,min:Int,max:Int,default:Int,unit:String){
            fun caption(v:Int)=title+" · "+(if(unit==" dB"&&v>0)"+" else "")+v+unit
            val value=p.getInt(key,default).coerceIn(min,max)
            val amount=label(caption(value))
            target.addView(SeekBar(this).apply{
                this.max=max-min;progress=value-min
                progressTintList=ColorStateList.valueOf(accent);thumbTintList=ColorStateList.valueOf(accent)
                setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                    override fun onProgressChanged(s:SeekBar?,v:Int,fromUser:Boolean){
                        amount.text=caption(v+min)
                        if(fromUser)p.edit().putInt(key,v+min).apply()
                    }
                    override fun onStartTrackingTouch(s:SeekBar?){}
                    override fun onStopTrackingTouch(s:SeekBar?){WakeService.reloadTuning()}
                })
            })
        }
        tune(WakeTuning.SENSITIVITY,"호출어 민감도",0,100,50,"%")
        tune(WakeTuning.GAIN,"호출어 마이크 게인",-6,12,0," dB")
        label("민감도가 높으면 더 쉽게 반응하지만 오감지가 늘 수 있습니다. 스테레오 빔포밍 사용 시 Google 명령에도 같은 전처리 PCM을 전달합니다.")
        section("이어 말하기와 응답")
        fun voiceOption(key:String,title:String){
            target.addView(Switch(this).apply{
                text=title;setTextColor(fg);isChecked=p.getBoolean(key,true)
                setOnCheckedChangeListener{_,on->
                    p.edit().putBoolean(key,on).apply()
                    if(key==WakeFeatures.STATS&&!on)WakeLocalStats.clear()
                }
            })
        }
        voiceOption(WakeFeatures.SEAMLESS,"호출어에 바로 이어 말하기")
        label("‘아리야, 거실 불 켜 줘’는 끝 알림음만, 호출어 뒤 잠깐 기다리면 기존 준비 알림음도 나옵니다. 지원되는 스테레오 Google 입력에서 작동합니다.")
        voiceOption(WakeFeatures.ADAPTIVE,"주변 소음에 맞춰 호출 감도 보정")
        voiceOption(WakeFeatures.BARGE,"응답 중 호출어로 끼어들기")
        voiceOption(WakeFeatures.FOLLOW,"방 조명 짧은 추가 명령 받기")
        label("‘거실 조명 켜 줘’가 성공한 뒤 잠깐 ‘안방도’, ‘다시 꺼 줘’를 받습니다. 두 번까지만, 정확한 구역에 적용합니다.")
        voiceOption(WakeFeatures.VOICE_VOLUME,"야간·주변 소음에 맞춰 응답 음량 조절")
        voiceOption(WakeFeatures.MEDIA_DUCK,"음악은 멈추기보다 잠시 소리 줄이기")
        label("음원이 앱의 오디오 포커스에 응답할 때만 소리가 줄어듭니다. 멜론 원음을 녹음하지 않습니다.")
        voiceOption(WakeFeatures.SIMPLE_CUE,"확인된 조명 제어는 짧은 효과음")
        voiceOption(VoiceUpgrade.NOISE,"명령 음성의 배경 소음과 잔향 줄이기")
        voiceOption(VoiceUpgrade.ECHO,"답변 중 아리야 목소리의 에코 줄이기")
        voiceOption(VoiceUpgrade.LIGHTS,"조명 명령의 표현과 인식 후보 함께 확인")
        label("세 항목은 각각 끌 수 있습니다. 에코 보정은 앱이 직접 합성한 음성에만 적용합니다.")
        voiceOption(WakeFeatures.STATS,"로컬 호출 통계")
        voiceStats=label(WakeLocalStats.summary)
        label("현재 실행 중에만 개수와 신호 세기를 표시합니다. 거리는 측정하지 않으며 음성이나 대화를 저장하지 않습니다.")
        section("음성 인식 시험")
        label("시험용 입력은 위에서 적용한 수음 방식을 변경하지 않습니다.")
        voiceTestStatus=label(WakeService.testStatus,16f)
        voiceTestMeter=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=100;progress=0;progressTintList=ColorStateList.valueOf(accent)}
        target.addView(voiceTestMeter,LinearLayout.LayoutParams(-1,dp(10)))
        voiceTestSecondMeter=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{
            max=100;progress=0;progressTintList=ColorStateList.valueOf(accent);visibility=View.GONE
        }
        target.addView(voiceTestSecondMeter,LinearLayout.LayoutParams(-1,dp(10)))
        label("입력 레벨 · 스테레오 시험에서는 위가 채널 1, 아래가 채널 2")
        val micTrialRoutes=WakeMicTrialRoute.entries.filter{it!=WakeMicTrialRoute.BEAMFORM||WakeFrontEndProfile.BEAMFORM in afeProfiles}
        val micTrialInput=Spinner(this).apply{
            adapter=ArrayAdapter(this@DirectVoiceActivity,android.R.layout.simple_spinner_dropdown_item,micTrialRoutes.map{it.label})
            setSelection(0)
        }
        target.addView(micTrialInput)
        label("같은 자리에서 호출어를 1초 이상 간격으로 5번씩 말하며 ‘모노 잡음 억제’와 ‘정면 빔포밍’을 비교하세요. 시험 후에는 선택해 둔 전처리로 돌아갑니다.")
        button("호출어 시험 · 20초"){
            val route=micTrialRoutes[micTrialInput.selectedItemPosition.coerceIn(0,micTrialRoutes.lastIndex)]
            launchVoiceDiagnostic(WakeTuning.LISTEN_TEST,route)
        }
        button("Google 음성인식 시험 · 결과만 표시"){launchVoiceDiagnostic(WakeTuning.SPEECH_TEST)}
        label("두 시험 모두 기기를 제어하지 않습니다. 호출어 시험은 로컬에서만 진행하며, Google 시험은 시험 문장을 Google 음성 서비스에서 인식합니다.")
        testMode=CheckBox(this).apply{text="호출어 시험 모드 (HA 명령 전송 안 함)";setTextColor(fg);buttonTintList=ColorStateList.valueOf(accent);isChecked=p.getBoolean("wake_test_only",true);setOnCheckedChangeListener{_,on->p.edit().putBoolean("wake_test_only",on).apply()};target.addView(this)}
        section("음성 출력 · 알림음")
        label("음성 출력 장치 · HA 응답 및 인식 알림음")
        val outputModes=listOf(RoutedVoiceAudio.INTERNAL,RoutedVoiceAudio.BLUETOOTH,RoutedVoiceAudio.SYSTEM)
        target.addView(Spinner(this).apply{
            adapter=ArrayAdapter(this@DirectVoiceActivity,android.R.layout.simple_spinner_dropdown_item,
                listOf("Y700 내장 스피커 (기본)","블루투스 스피커","시스템 기본 출력"))
            setSelection(outputModes.indexOf(RoutedVoiceAudio.mode(this@DirectVoiceActivity)).coerceAtLeast(0))
            onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener{
                override fun onItemSelected(parent:android.widget.AdapterView<*>?,view:android.view.View?,position:Int,id:Long){
                    p.edit().putString(RoutedVoiceAudio.KEY,outputModes[position]).apply()
                }
                override fun onNothingSelected(parent:android.widget.AdapterView<*>?){}
            }
        })
        val routeStatus=label(RoutedVoiceAudio.lastRoute)
        button("음성 출력 시험 · 알림음"){
            routeStatus.text="출력 장치 확인 중…"
            val app=applicationContext
            Thread({
                val out=RoutedVoiceAudio(app)
                try{out.playCue(VoicePcmCodec.cue(true,120))}finally{out.close()}
                handler.post{if(!isFinishing&&!isDestroyed)routeStatus.text=RoutedVoiceAudio.lastRoute}
            },"voice-route-test").start()
        }
        label("Slideshow 안내음과 음성 응답은 미디어 음량을 따릅니다. 멜론·유튜브의 출력 장치는 변경하지 않습니다. 지정 경로를 확인하지 못하면 다른 스피커로 음성을 보내지 않습니다. Google 인식 서비스 자체의 시스템 소리는 별도입니다.")
        section("목소리와 읽기 속도 · TTS")
        label("TTS 엔진")
        val ttsEngines=listOf(VoiceTtsOptions.SUPER,VoiceTtsOptions.GOOGLE)
        target.addView(Spinner(this).apply{
            adapter=ArrayAdapter(this@DirectVoiceActivity,android.R.layout.simple_spinner_dropdown_item,
                listOf("Supertonic 3 · 로컬 신경망 (기본)","Google TTS · 기존 오프라인"))
            setSelection(ttsEngines.indexOf(VoiceTtsOptions.engine(this@DirectVoiceActivity)).coerceAtLeast(0))
            onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
                override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){
                    p.edit().putString(VoiceTtsOptions.ENGINE,ttsEngines[position]).apply()
                }
                override fun onNothingSelected(parent:AdapterView<*>?){}
            }
        })
        label("Supertonic 음성 · Google TTS에는 적용되지 않음")
        val ttsSpeakers=VoiceTtsOptions.speakers
        target.addView(Spinner(this).apply{
            adapter=ArrayAdapter(this@DirectVoiceActivity,android.R.layout.simple_spinner_dropdown_item,
                ttsSpeakers.map{if(it.startsWith("F"))"여성 "+it.substring(1) else "남성 "+it.substring(1)})
            setSelection(ttsSpeakers.indexOf(VoiceTtsOptions.speaker(this@DirectVoiceActivity)).coerceAtLeast(0))
            onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
                override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){
                    p.edit().putString(VoiceTtsOptions.SPEAKER,ttsSpeakers[position]).apply()
                }
                override fun onNothingSelected(parent:AdapterView<*>?){}
            }
        })
        val ttsSpeed=label("읽기 속도 · "+VoiceTtsOptions.rate(this)+"%")
        target.addView(SeekBar(this).apply{
            max=50;progress=VoiceTtsOptions.rate(this@DirectVoiceActivity)-75
            progressTintList=ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                override fun onProgressChanged(s:SeekBar?,v:Int,fromUser:Boolean){
                    ttsSpeed.text="읽기 속도 · "+(v+75)+"%";if(fromUser)p.edit().putInt(VoiceTtsOptions.RATE,v+75).apply()
                }
                override fun onStartTrackingTouch(s:SeekBar?){}
                override fun onStopTrackingTouch(s:SeekBar?){}
            })
        })
        val ttsPitch=label("음높이(피치) · "+VoiceTtsOptions.pitch(this)+"%")
        target.addView(SeekBar(this).apply{
            max=40;progress=VoiceTtsOptions.pitch(this@DirectVoiceActivity)-85
            progressTintList=ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                override fun onProgressChanged(s:SeekBar?,v:Int,fromUser:Boolean){
                    ttsPitch.text="음높이(피치) · "+(v+85)+"%";if(fromUser)p.edit().putInt(VoiceTtsOptions.PITCH,v+85).apply()
                }
                override fun onStartTrackingTouch(s:SeekBar?){}
                override fun onStopTrackingTouch(s:SeekBar?){}
            })
        })
        label("피치는 읽기 속도를 바꾸지 않습니다. 100%가 원래 음높이입니다.")
        button("Supertonic 음성팩 설정 열기"){
            val launch=packageManager.getLaunchIntentForPackage(VoiceTtsOptions.SUPER_PACKAGE)
            if(launch!=null)startActivity(launch) else toast("Ko TTS 엔진을 먼저 설치하세요.")
        }
        val ttsTestStatus=label("합성 시험 대기")
        var ttsTrialBusy=false
        fun runTtsTrial(audible:Boolean){
            if(ttsTrialBusy){toast("합성 시험 중입니다.");return}
            ttsTrialBusy=true;ttsTestStatus.text="음성 합성 중…"
            val app=applicationContext
            Thread({
                val router=VoiceTtsRouter(app)
                val tmp=java.io.File.createTempFile("tts-trial-",".wav",app.cacheDir)
                val results=mutableListOf<String>()
                val out=if(audible)RoutedVoiceAudio(app) else null
                try{
                    router.awaitReady(5000)
                    for(text in listOf("Glimmer.","희미하게 반짝이는 빛이라는 뜻이에요.")){
                        if(!router.synthesize(text,tmp)){results.add(router.lastResult);break}
                        results.add(router.lastResult)
                        if(audible)out?.play(VoicePcmCodec.wave(tmp.readBytes())){!isDestroyed}
                    }
                }catch(_:Exception){results.add("합성 시험 실패")}
                finally{out?.close();router.close();tmp.delete()}
                handler.post{
                    ttsTrialBusy=false
                    if(!isDestroyed)ttsTestStatus.text=results.joinToString("\n").ifBlank{"합성 시험 결과 없음"}
                }
            },"tts-settings-trial").start()
        }
        button("TTS 무음 합성 시험"){runTtsTrial(false)}
        button("TTS 예시 듣기"){runTtsTrial(true)}
        label("Supertonic 음성팩이 준비되지 않으면 Google 오프라인 음성으로 자동 대체합니다. 설정 변경은 다음 응답부터 반영됩니다. 음성 예시 듣기 외에는 스피커가 재생되지 않습니다.")
        category=Page.HOME
        section("Home Assistant 연결",true)
        button("음성 명령 1회 실행"){launch("send_once")}
        status=label("준비",15f);auth=label("")
        label("HA HTTPS 주소")
        origin=EditText(this).apply{setSingleLine(true);inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI;setText(p.getString("remote_url",DEFAULT_HA_URL));target.addView(this)}
        button("HA 주소 저장"){saveOrigin()}
        button("HA 명령 전송 인증 설정"){
            if(!saveOrigin())return@button
            val url=remoteUrl(origin.text.toString())?:return@button
            val input=EditText(this).apply{hint="장기 액세스 토큰";inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD;setSingleLine(true)}
            AlertDialog.Builder(this).setTitle("HA 인증").setMessage("HA에서 발급한 토큰을 이 기기에만 입력하세요. Android Keystore로 암호화합니다.")
                .setView(input).setNegativeButton("취소",null).setPositiveButton("저장"){_,_->
                    try{val token=input.text.toString().trim();require(token.length>=40&&token.none{it.isWhitespace()});AuthVault.save(this,url,token);toast("인증 저장 완료")}catch(_:Exception){toast("인증 저장 실패")}
                    input.text.clear()
                }.show()
        }
        button("HA 인증 삭제"){AuthVault.clear(this);toast("인증 삭제됨")}
        section("팝업과 기기 제어")
        button("음성제어 창 표시 권한 설정"){
            try{startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+packageName)))}catch(_:Exception){toast("설정에서 다른 앱 위에 표시 허용")}
        }
        button("음성제어 창 미리보기 · 기기 제어 없음"){
            if(!Settings.canDrawOverlays(this)){toast("팝업 표시 권한을 먼저 허용하세요.");return@button}
            if(WakeService.running){toast("먼저 대기를 중지하세요.");return@button}
            preview?.close();preview=VoiceWindow(this).also{it.begin(true);it.partial("거실 불");it.recognized("거실 불 켜 줘",0,true);it.answer("미리보기 · 기기 제어 없음");it.finish()}
        }
        target.addView(Switch(this).apply{
            text="음성인식창 HA 구역 목록 표시";setTextColor(fg);isChecked=p.getBoolean("voice_show_areas",true)
            setOnCheckedChangeListener{_,on->p.edit().putBoolean("voice_show_areas",on).apply()}
        })
        label("구역 전체 전등 명령은 Assist에 노출된 해당 구역의 사용 가능한 light만 제어합니다. 번호가 붙은 개별 전등 명령은 기존 방식으로 처리합니다.")
        label("엔티티 이름 유사도 기준 (공백 차이는 항상 보정)")
        val thresholds=listOf(70,80,90,95)
        val thresholdGroup=RadioGroup(this).apply{orientation=RadioGroup.HORIZONTAL}
        thresholds.forEach{v->thresholdGroup.addView(RadioButton(this).apply{id=1000+v;text=v.toString()+"%";setTextColor(fg);buttonTintList=ColorStateList.valueOf(accent)})}
        thresholdGroup.check(1000+p.getInt("name_similarity",80).takeIf{it in thresholds}.let{it?:80})
        thresholdGroup.setOnCheckedChangeListener{_,id->if(id-1000 in thresholds)p.edit().putInt("name_similarity",id-1000).apply()}
        target.addView(thresholdGroup)
        category=Page.INFO
        section("Groq 정보 질문",true)
        val groqEnabled=Switch(this).apply{
            text="Groq 정보 질문 사용";setTextColor(fg)
            isChecked=p.getBoolean("voice_groq_enabled",true)
            setOnCheckedChangeListener{_,on->p.edit().putBoolean("voice_groq_enabled",on).apply()}
        }
        target.addView(groqEnabled)
        button("아리야 BOX 연결 설정"){
            val fields=android.widget.LinearLayout(this).apply{orientation=1; setPadding(36,16,36,8)}
            val address=EditText(this).apply{hint="wss://호스트:8765/box";setSingleLine(true);setText(p.getString("box_url",""))}
            val secret=EditText(this).apply{
                hint="연결 암호 (32자 이상)"
                inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setSaveEnabled(false);importantForAutofill=android.view.View.IMPORTANT_FOR_AUTOFILL_NO
            }
            fields.addView(address);fields.addView(secret)
            AlertDialog.Builder(this).setTitle("Waveshare 1.85C BOX")
                .setMessage("듣기를 켜면 집 안에서 마이크 소리가 HA를 거쳐 태블릿으로 전달됩니다. 호출 뒤 질문은 Google 음성인식으로 처리하며 일반 질문 텍스트는 Groq로 전송됩니다. Android 13 이상이 필요합니다.")
                .setView(fields).setPositiveButton("연결"){_,_->
                    val url=address.text.toString().trim()
                    val key=secret.text.toString().trim()
                    if(url.startsWith("wss://") && key.length>=32)
                        p.edit().putString("box_url",url).putString("box_token",key).apply()
                    else android.widget.Toast.makeText(this,"주소와 암호를 확인해 주세요.",0).show()
                }.setNeutralButton("연결 해제"){_,_->p.edit().remove("box_url").remove("box_token").apply()}
                .setNegativeButton("취소",null).show()
        }
        val groqState=label(if(GroqKeyVault.configured(this))"API 키 저장됨" else "API 키 미등록")
        label("호출어를 말한 뒤 단어 뜻, 일반 질문, 집 기준 오늘·내일 날씨와 뉴스 헤드라인을 물어보세요. 정보 질문 텍스트는 Groq로 전송합니다. 집 제어·멜론·유튜브는 기존 경로를 사용합니다.")
        button("Groq API 키 등록 · 변경"){
            val input=EditText(this).apply{
                hint="Groq API 키 (gsk_)";inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setSingleLine(true);setSaveEnabled(false)
                if(android.os.Build.VERSION.SDK_INT>=26)importantForAutofill=android.view.View.IMPORTANT_FOR_AUTOFILL_NO
            }
            val dialog=AlertDialog.Builder(this).setTitle("Groq API 키")
                .setMessage("키는 이 기기의 Android Keystore로 암호화합니다.")
                .setView(input).setNegativeButton("취소",null).setPositiveButton("저장",null).create()
            dialog.show()
            dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                try{
                    GroqKeyVault.save(this,input.text.toString().trim())
                    groqState.text="API 키 저장됨";input.text.clear();dialog.dismiss();toast("Groq API 키 저장 완료")
                }catch(_:Exception){input.error="Groq 키 형식이나 기기 보안 저장소를 확인해 주세요."}
            }
            dialog.setOnDismissListener{input.text.clear()}
        }
        button("Groq API 키 삭제"){
            AlertDialog.Builder(this).setTitle("Groq API 키 삭제").setMessage("이 태블릿에 저장된 키만 삭제합니다.")
                .setNegativeButton("취소",null).setPositiveButton("삭제"){_,_->
                    try{GroqKeyVault.clear(this);groqState.text="API 키 미등록";toast("Groq API 키 삭제됨")}
                    catch(_:Exception){toast("Groq API 키를 삭제하지 못했습니다.")}
                }.show()
        }
        category=Page.FRAME
        section("디지털 액자",true)
        frameStatus=label("○  준비",16f)
        label("화면 켜짐 → Fotoo  ·  음성 호출 → HA")
        controls({stopFrame()},{restartFrame()})
        target.addView(Switch(this).apply {
            text="Fotoo를 직접 열 때도 오버레이 표시";setTextColor(fg)
            isChecked=p.getBoolean(FotooOverlayPolicy.DIRECT_KEY,true)
            setOnCheckedChangeListener{_,on->p.edit().putBoolean(FotooOverlayPolicy.DIRECT_KEY,on).apply();FrameOverlayHost.refresh()}
        })
        label("직접 실행 연동은 기존 ‘Slideshow 촬영 장소’ 접근성이 필요합니다. 액자·음성·카메라 서비스는 별개입니다.")
        target.addView(styledButton("Fotoo 바로 실행",true){openFotoo()},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        label("두 모드는 독립 실행됩니다. 액자 모드를 중지해도 음성 감지는 유지되며, 음성 감지를 중지해도 액자는 유지됩니다.")
        section("액자 앱과 자동 복귀")
        val launcher=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val installed=packageManager.queryIntentActivities(launcher,0)
            .filter{it.activityInfo.packageName!=packageName}
            .distinctBy{it.activityInfo.packageName}
            .sortedBy{it.loadLabel(packageManager).toString()}
        val selectedPackage=p.getString("frame_package",PhotoFrameController.DEFAULT_FRAME)?:PhotoFrameController.DEFAULT_FRAME
        val packages=(listOf(PhotoFrameController.DEFAULT_FRAME,selectedPackage)+installed.map{it.activityInfo.packageName}).distinct()
        val names=packages.map{pkg->if(pkg==PhotoFrameController.DEFAULT_FRAME)"Fotoo" else installed.firstOrNull{it.activityInfo.packageName==pkg}?.loadLabel(packageManager)?.toString()?:pkg}
        label("사진 액자 앱")
        val frameApps=Spinner(this).apply{
            adapter=ArrayAdapter(this@DirectVoiceActivity,android.R.layout.simple_spinner_dropdown_item,names)
            setSelection(packages.indexOf(selectedPackage).coerceAtLeast(0))
            onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener{
                override fun onItemSelected(parent:android.widget.AdapterView<*>?,view:android.view.View?,position:Int,id:Long){p.edit().putString("frame_package",packages[position]).apply()}
                override fun onNothingSelected(parent:android.widget.AdapterView<*>?){}
            }
        };target.addView(frameApps)
        target.addView(Switch(this).apply{
            text="Fotoo 전체화면 슬라이드쇼 우선 실행";setTextColor(fg)
            isChecked=p.getBoolean(PhotoFrameController.FOTOO_AUTO_PLAY,true)
            setOnCheckedChangeListener{_,on->p.edit().putBoolean(PhotoFrameController.FOTOO_AUTO_PLAY,on).apply()}
        })
        label("Fotoo에 사진 스트림을 먼저 설정해야 합니다. 앱 자체의 예약 시작 경로를 사용하며, Fotoo 버전과 기존 실행 상태에 따라 메뉴가 표시될 수 있습니다.")
        label("음성 응답 완료 후 액자 복귀 (HA 사용 이벤트가 있으면 연장)")
        val delays=listOf(15,30,60,120,300,0)
        val returnSpinner=Spinner(this).apply{
            adapter=ArrayAdapter(this@DirectVoiceActivity,android.R.layout.simple_spinner_dropdown_item,listOf("15초","30초","60초","2분","5분","사용 안 함"))
            setSelection(delays.indexOf(p.getInt("frame_return",60)).takeIf{it>=0}?:2)
            onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener{
                override fun onItemSelected(parent:android.widget.AdapterView<*>?,view:android.view.View?,position:Int,id:Long){p.edit().putInt("frame_return",delays[position]).apply()}
                override fun onNothingSelected(parent:android.widget.AdapterView<*>?){}
            }
        };target.addView(returnSpinner)
        button("사용 정보 접근 허용 · HA 자동 복귀용"){
            try{startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))}catch(_:Exception){toast("설정에서 사용 정보 접근을 허용하세요.")}
        }
        label("터치 전환 없음. 액자 시작 후 다음 화면 켜짐부터 적용됩니다. 자동 복귀는 사용 정보 접근 허용 및 HA 전면 표시가 필요합니다. 일반 전원 버튼 화면 켜짐도 액자로 전환됩니다.")
        section("날씨와 달력 표시")
        fun toggle(key:String,title:String){
            target.addView(Switch(this).apply{
                text=title;setTextColor(fg);isChecked=p.getBoolean(key,true)
                setOnCheckedChangeListener{_,on->p.edit().putBoolean(key,on).apply()}
            })
        }
        fun transparency(key:String,title:String){
            val amount=label(title+" · "+p.getInt(key,84)+"%")
            target.addView(SeekBar(this).apply{
                max=100;progress=p.getInt(key,84);progressTintList=ColorStateList.valueOf(accent);thumbTintList=ColorStateList.valueOf(accent)
                setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                    override fun onProgressChanged(s:SeekBar?,v:Int,fromUser:Boolean){amount.text=title+" · "+v+"%";if(fromUser)p.edit().putInt(key,v).apply()}
                    override fun onStartTrackingTouch(s:SeekBar?){}
                    override fun onStopTrackingTouch(s:SeekBar?){}
                })
            })
        }
        toggle(FrameInfoOverlay.WEATHER_KEY,"날씨 · 6일 예보 · 시계 · 날짜 표시")
        transparency(FrameInfoOverlay.WEATHER_TRANSPARENCY,"날씨 바 배경 투명도")
        toggle(FrameInfoOverlay.CALENDAR_KEY,"월간 달력 표시")
        transparency(FrameInfoOverlay.CALENDAR_TRANSPARENCY,"달력 배경 투명도")
        section("촬영 장소와 위치 DB")
        toggle(FotooDateService.SHOW_KEY,"Fotoo 촬영 장소 표시")
        label("촬영 시각 매칭 범위")
        val matchWindows=FotooLocationDb.MATCH_MINUTES
        val matchRange=Spinner(this).apply{
            contentDescription="촬영 시각 매칭 범위"
            adapter=ArrayAdapter(this@DirectVoiceActivity,android.R.layout.simple_spinner_item,
                matchWindows.map { if(it==0)"정확히 같은 분" else "±"+it+"분" })
                    .apply{setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)}
            setSelection(matchWindows.indexOf(FotooLocationDb.matchMinutes(this@DirectVoiceActivity)))
            onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
                override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){
                    (view as? TextView)?.setTextColor(fg)
                    p.edit().putInt(FotooLocationDb.MATCH_MINUTES_KEY,matchWindows[position]).apply()
                }
                override fun onNothingSelected(parent:AdapterView<*>?){}
            }
        };target.addView(matchRange)
        label("정확히 같은 분을 우선합니다. 없으면 지정 범위에서 가장 가까운 장소를 표시하며, 후보가 충돌하면 비워둡니다.")
        button("촬영 장소 접근 권한 설정"){
            try{startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))}
            catch(_:Exception){toast("접근성 설정을 열 수 없습니다.")}
        }
        label("촬영 장소는 Fotoo의 Time Taken 표시가 켜져 있고 ‘Slideshow 촬영 장소’ 접근성을 허용했을 때, Y700 DB와 일치하면 표시됩니다.")
        target.addView(styledButton("HA 백업 파일에서 위치 DB 복원",false){
            val picker=Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type="*/*"
            }
            runCatching { startActivityForResult(picker, 267) }.onFailure { toast("파일 선택기를 열 수 없습니다.") }
        })
        target.addView(styledButton("오프라인 장소 범위 추가",false){ addFotooGeofence() })
        label("새 GPS 사진은 등록된 장소의 반경 내에서만 이름을 붙입니다. 일치하지 않거나 후보가 겹치면 표시하지 않습니다.")
        section("날씨 데이터")
        target.addView(Switch(this).apply{
            text="Open-Meteo 날씨 사용 (강수확률 포함)";setTextColor(fg)
            isChecked=p.getBoolean("frame_open_meteo",true)
            setOnCheckedChangeListener{_,on->p.edit().putBoolean("frame_open_meteo",on).apply()}
        })
        label("HA 집 위치를 약 1km 단위로 반올림해 Open-Meteo에 요청합니다. HA 토큰은 외부로 전송하지 않습니다. 강수확률은 오늘 시간별 확률의 최댓값이며 연결 실패 시 HA 날씨를 사용합니다.")
        button("날씨 데이터 출처 · Open-Meteo (CC BY 4.0)"){
            try{startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://open-meteo.com/")))}catch(_:Exception){toast("open-meteo.com")}
        }
        label("HA 대체 날씨 엔티티 (비워두면 자동 선택)")
        val weatherEntity=EditText(this).apply{
            setSingleLine(true);hint="weather.home";setText(p.getString("frame_weather_entity",""));setTextColor(fg);setHintTextColor(muted)
        };target.addView(weatherEntity)
        button("날씨 엔티티 저장"){
            val id=weatherEntity.text.toString().trim()
            if(id.isNotEmpty()&&!Regex("weather\\.[a-z0-9_]+").matches(id)){toast("weather. 형식의 엔티티를 입력하세요.");return@button}
            p.edit().putString("frame_weather_entity",id).apply();toast("날씨 설정 저장")
        }
        label("Fotoo 전면에서만 표시됩니다. 사용 기록 접근 권한이 없으면 표시하지 않습니다. 날씨는 화면 표시 중 15분마다 갱신하며 화면이 꺼지면 갱신을 중단합니다.")
        category=Page.MOTION
        section("움직임 감지",true)
        motionStatus=label("○  중지",16f)
        controls({stopMotion()},{startMotion()})
        label("카메라 화면은 저장·전송하지 않습니다. 움직임이 감지되면 화면을 켭니다.")
        section("야간 일정")
        fun motionSwitch(key:String,title:String,default:Boolean){
            target.addView(Switch(this).apply{
                text=title;setTextColor(fg);isChecked=p.getBoolean(key,default)
                setOnCheckedChangeListener{_,on->p.edit().putBoolean(key,on).apply();MotionService.settingsChanged()}
            })
        }
        motionSwitch(MotionLogic.NIGHT,"야간 화면 끄기 · 카메라 중지",true)
        fun timeSetting(key:String,title:String,default:Int){
            val timeButton=styledButton(title+"  "+MotionLogic.minuteText(p.getInt(key,default)),false){}
            timeButton.setOnClickListener{
                val minute=p.getInt(key,default).coerceIn(0,1439)
                android.app.TimePickerDialog(this,{_,h,m->
                    p.edit().putInt(key,h*60+m).apply()
                    timeButton.text=title+"  "+MotionLogic.minuteText(h*60+m)
                    MotionService.settingsChanged()
                },minute/60,minute%60,true).show()
            }
            target.addView(timeButton,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(7)})
        }
        timeSetting(MotionLogic.START,"중지 시작",MotionLogic.DEFAULT_START)
        timeSetting(MotionLogic.END,"감지 재개",MotionLogic.DEFAULT_END)
        label("야간 시작 3초 뒤 그날 한 번 화면을 끕니다. 카메라 감지가 중지되어 있어도 작동합니다. Slideshow 촬영 장소 접근성이 필요하며, 보안 잠금이 있는 경우는 제외합니다.")
        label("자정을 넘는 시간대도 지원합니다. 시작과 종료가 같으면 예약 중지를 적용하지 않습니다. 절전 상태에서는 재개가 지연될 수 있습니다.")
        section("카메라와 감도")
        motionSwitch(MotionLogic.BACK,"후면 카메라 사용 (OFF: 전면)",false)
        motionSwitch(PersonPresenceLogic.ENABLED,"Google 사람 감지로 화면 유지",PersonPresenceLogic.DEFAULT_ENABLED)
        label("켜짐: 화면이 켜져 있을 때 보이는 사람을 4초마다 확인합니다. 꺼짐: 기존 움직임 감지로 화면을 유지합니다.")
        target.addView(styledButton("실시간 카메라 테스트 · 움직임 / 사람",true){
            if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){
                requestPermissions(arrayOf(Manifest.permission.CAMERA),104)
            }else openMotionPreview()
        },LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        val sensitivity=label("감도 · "+p.getInt(MotionLogic.SENSITIVITY,60)+"%")
        target.addView(SeekBar(this).apply{
            max=99;progress=p.getInt(MotionLogic.SENSITIVITY,60).coerceIn(1,100)-1
            progressTintList=ColorStateList.valueOf(accent);thumbTintList=ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                override fun onProgressChanged(s:SeekBar?,v:Int,fromUser:Boolean){
                    sensitivity.text="감도 · "+(v+1)+"%"
                    if(fromUser)p.edit().putInt(MotionLogic.SENSITIVITY,v+1).apply()
                }
                override fun onStartTrackingTouch(s:SeekBar?){}
                override fun onStopTrackingTouch(s:SeekBar?){}
            })
        })
        fun choices(key:String,title:String,values:List<Int>,names:List<String>,default:Int){
            label(title)
            target.addView(Spinner(this).apply{
                adapter=ArrayAdapter(this@DirectVoiceActivity,android.R.layout.simple_spinner_dropdown_item,names)
                setSelection(values.indexOf(p.getInt(key,default)).takeIf{it>=0}?:values.indexOf(default))
                onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener{
                    override fun onItemSelected(parent:android.widget.AdapterView<*>?,view:android.view.View?,position:Int,id:Long){
                        p.edit().putInt(key,values[position]).apply()
                    }
                    override fun onNothingSelected(parent:android.widget.AdapterView<*>?){}
                }
            })
        }
        choices(MotionLogic.INTERVAL,"분석 간격",listOf(200,300,500,1000,1500,2000),listOf("0.2초","0.3초","0.5초","1초","1.5초","2초"),500)
        choices(MotionLogic.CONFIRM,"연속 감지 횟수 (오인식 방지)",listOf(1,2,3,4,5),listOf("1회","2회","3회","4회","5회"),2)
        section("화면 유지와 전환 속도")
        choices(MotionLogic.HOLD,"움직임 후 화면 유지",listOf(15,30,60,120,180,300),listOf("15초","30초","60초","2분","3분","5분"),60)
        choices(FadeTiming.KEY,"화면 전환 속도 · 켜짐 / 꺼짐",listOf(300,500,700),
            listOf("빠름 · 0.3초 / 0.5초","중간 · 0.5초 / 0.7초","느림 · 0.7초 / 0.9초"),FadeTiming.DEFAULT)
        label("감도가 높을수록 작은 움직임에 반응합니다. Fotoo가 켜져 있거나 화면이 어두워진 상태에서도 움직임으로 정상 밝기와 유지 시간을 갱신합니다. Fotoo에서 접근성 서비스가 연결되고 보안 잠금이 없으면 유지 시간 끝에 부드럽게 소등합니다. 그 외에는 Android 화면 꺼짐 설정을 따릅니다. 음성 호출 및 HA 이용 중에는 카메라 화면 유지 잠금을 해제합니다.")
        category=Page.MUSIC
        section("멜론과 유튜브",true)
        label("유튜브에서 곡명 틀어줘 · Morphe 우선 재생 / 검색 · 유튜브 꺼줘로 이전 화면 복귀")

        target.addView(Switch(this).apply{
            text="멜론 음성 제어";setTextColor(fg);isChecked=p.getBoolean(MelonController.ENABLED,false)
            setOnCheckedChangeListener{_,on->p.edit().putBoolean(MelonController.ENABLED,on).apply()}
        })
        val melonState=label("")
        fun refreshMelon(){melonState.text="멜론 앱: "+(if(MelonController.installed(this))"설치됨" else "미설치")+" · 알림 접근: "+(if(MelonController.access(this))"허용" else "미허용")}
        refreshMelon()
        button("멜론 연결 상태 확인"){refreshMelon()}
        button("알림 접근 권한 허용 · 멜론 미디어 세션"){
            try{startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))}catch(_:Exception){toast("알림 접근 설정을 열 수 없습니다.")}
        }
        toggle(MelonController.DUCK,"음성 인식 및 응답 중 음악 소리 줄이기 또는 일시정지")
        section("곡 정보와 가사")
        toggle(MelonController.OVERLAY,"재생 중 우측 상단 앨범 · 곡명 · 가수 표시")
        transparency(MelonController.TRANSPARENCY,"음악 · 외부 가사 공통 배경 투명도")
        toggle(LyricLogic.SHOW,"재생 중 LRC 가사 표시")
        label("가사 표시 방식")
        val lyricModes=listOf(LyricLogic.HYBRID,LyricLogic.EXTERNAL,LyricLogic.NATIVE)
        target.addView(Spinner(this).apply{
            adapter=ArrayAdapter(this@DirectVoiceActivity,android.R.layout.simple_spinner_dropdown_item,
                listOf("자동 · LRC 5줄 우선 / 기존 멜론 플로팅 유지","LRCLIB 외부 서버 · 5줄","멜론 자체 플로팅 가사"))
            setSelection(lyricModes.indexOf(LyricLogic.mode(p)).coerceAtLeast(0))
            onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener{
                override fun onItemSelected(parent:android.widget.AdapterView<*>?,view:android.view.View?,position:Int,id:Long){
                    p.edit().putString(LyricLogic.MODE,lyricModes[position]).apply()
                }
                override fun onNothingSelected(parent:android.widget.AdapterView<*>?){}
            }
        })
        val syncLabel=label("외부 가사 싱크 보정 · "+p.getInt(LyricLogic.OFFSET,0)+"ms")
        target.addView(SeekBar(this).apply{
            max=20;progress=(p.getInt(LyricLogic.OFFSET,0)/500+10).coerceIn(0,20)
            progressTintList=ColorStateList.valueOf(accent);thumbTintList=ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                override fun onProgressChanged(s:SeekBar?,v:Int,fromUser:Boolean){
                    val offset=(v-10)*500;syncLabel.text="외부 가사 싱크 보정 · "+offset+"ms"
                    if(fromUser)p.edit().putInt(LyricLogic.OFFSET,offset).apply()
                }
                override fun onStartTrackingTouch(s:SeekBar?){}
                override fun onStopTrackingTouch(s:SeekBar?){}
            })
        })
        button("멜론 열기 · 자체 플로팅 가사 설정"){
            try{startActivity(packageManager.getLaunchIntentForPackage(MelonController.PACKAGE)?:throw IllegalStateException())}
            catch(_:Exception){toast("멜론 앱을 먼저 설치하세요.")}
        }
        label("자동 모드에서는 Fotoo 위에 싱크 가사를 5줄로 표시합니다. 가사를 찾지 못하거나 조회에 실패하면 멜론을 열지 않고 사진과 음악 정보를 유지합니다. 이미 켜 둔 멜론 플로팅 가사는 그대로 표시됩니다.")

        label("멜론 앱 설치 및 로그인 후 사용하세요. 가사 보여 줘 / 가사 꺼 명령은 LRC 가사 표시를 제어합니다. 멜론 자체 플로팅은 멜론 앱 설정을 사용합니다.")
        section("곡 검색 보정")
        button("웹 검색 보정 API 키 설정"){musicSearchKeyDialog()}
        label("키가 없어도 멜론 자체 검색과 일부 표기 보정은 작동합니다. 등록하면 멜론 곡을 찾지 못할 때만 곡명·가수 검색어를 카카오(다음)에 보냅니다.")
        target=overview
        label("Slideshow   ·   v$version",13f)
        navigate(Page.values().firstOrNull{it.name==b?.getString("settingsPage")})
    }
    private val restartTask=Runnable{
        restarting=false
        if(!isFinishing&&!isDestroyed)launch("wake")
    }
    private fun stopVoice(){
        handler.removeCallbacks(restartTask);restarting=false
        prefs(this).edit().putBoolean("wake_enabled",false).apply()
        stopService(Intent(this,WakeService::class.java))
        toast("음성 감지 중지 요청")
    }
    private fun restartVoice(){
        if(MasterPause.paused(this)){toast("먼저 전체 일시중지를 해제하세요.");return}
        if(prefs(this).getBoolean("side_key_mode",false)){toast("상시 대기를 시작하려면 측면 버튼 전용 모드를 끄세요.");return}
        handler.removeCallbacks(restartTask)
        if(WakeService.running){
            restarting=true
            prefs(this).edit().putBoolean("wake_enabled",false).apply()
            stopService(Intent(this,WakeService::class.java))
            handler.postDelayed(restartTask,1000)
        }else{restarting=false;launch("wake")}
    }
    private fun startMotion(){
        if(MasterPause.paused(this)){toast("먼저 전체 일시중지를 해제하세요.");return}
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(arrayOf(Manifest.permission.CAMERA),103);return
        }
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),102);toast("알림 허용 후 다시 시작하세요.");return
        }
        if(!Settings.canDrawOverlays(this)){toast("다른 앱 위에 표시 권한을 먼저 허용하세요.");return}
        val p=prefs(this)
        p.edit().putBoolean(MotionLogic.ENABLED,true).apply()
        try{startForegroundService(Intent(this,MotionService::class.java).setAction("restart"))}
        catch(e:Exception){p.edit().putString(MotionLogic.LAST_FAULT,"start: "+e.javaClass.simpleName).apply();toast("카메라 시작 실패 · 설정 유지")}
    }
    private fun stopMotion(){
        prefs(this).edit().putBoolean(MotionLogic.ENABLED,false).apply()
        stopService(Intent(this,MotionService::class.java))
        toast("카메라 감지 중지")
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==103&&grantResults.firstOrNull()==PackageManager.PERMISSION_GRANTED)startMotion()
        if(requestCode==104&&grantResults.firstOrNull()==PackageManager.PERMISSION_GRANTED)openMotionPreview()
    }
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=267||resultCode!=RESULT_OK)return
        val uri=data?.data ?: return
        val ctx=applicationContext
        Thread {
            val ok=runCatching{ctx.contentResolver.openInputStream(uri)?.let { FotooLocationDb.stageImport(ctx,it) }==true}.getOrDefault(false)
            if(ok)FotooLocationDb.ensureScheduled(ctx)
            handler.post { if(!isDestroyed)toast(if(ok)"백업 검사를 통과했습니다. 위치 DB에 합치는 중입니다." else "Y700 위치 DB 백업 파일인지 확인해 주세요.") }
        }.start()
    }

    private fun addFotooGeofence(){
        val fields=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(20),dp(8),dp(20),0)}
        fun field(hintValue:String,type:Int)=EditText(this).apply{
            hint=hintValue;inputType=type
            fields.addView(this,LinearLayout.LayoutParams(-1,-2))
        }
        val n=field("화면에 표시할 장소 이름",InputType.TYPE_CLASS_TEXT)
        val coordType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        val a=field("위도",coordType)
        val b=field("경도",coordType)
        val r=field("반경(m), 1–1000",InputType.TYPE_CLASS_NUMBER).apply{setText("100")}
        val dialog=AlertDialog.Builder(this).setTitle("오프라인 장소 범위 추가").setView(fields)
            .setNegativeButton("취소",null).setPositiveButton("추가",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name=n.text.toString().trim()
                val lat=a.text.toString().toDoubleOrNull()
                val lon=b.text.toString().toDoubleOrNull()
                val radius=r.text.toString().toIntOrNull()
                if(name.isEmpty()||lat==null||lon==null||radius==null){
                    toast("장소 이름, 좌표와 반경을 확인해 주세요.");return@setOnClickListener
                }
                if(!FotooLocationDb.addGeofence(this,name,lat,lon,radius) { ok ->
                    if(!isDestroyed)toast(if(ok)"장소 범위를 저장했습니다." else "장소 범위를 저장하지 못했습니다.")
                }){
                    toast("입력 범위를 확인해 주세요.");return@setOnClickListener
                }
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun musicSearchKeyDialog(){
        val current=MusicSearchKeys.read(this)
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(20),dp(6),dp(20),dp(6))}
        fun field(name:String,registered:Boolean)=EditText(this).apply{
            hint=if(registered)"$name · 등록됨 (공란이면 유지)" else name
            setSingleLine(true)
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSaveEnabled(false)
            if(Build.VERSION.SDK_INT>=26)importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
            box.addView(this,LinearLayout.LayoutParams(-1,-2))
        }
        val kakao=field("카카오 REST API 키",current.kakao.isNotEmpty())
        val d=AlertDialog.Builder(this).setTitle("웹 검색 보정 API 키").setView(box)
            .setNegativeButton("닫기",null).setPositiveButton("저장",null)
            .setNeutralButton("카카오 키 지우기"){_,_->MusicSearchKeys.clear(this);toast("웹 검색 키 삭제")}
            .create()
        d.setOnShowListener{
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val ok=MusicSearchKeys.save(this,kakao.text.toString())
                if(ok){toast("웹 검색 키 저장");d.dismiss()}else toast("카카오 REST API 키 형식을 확인해 주세요.")
            }
        }
        d.show()
    }

    private fun openFotoo(){
        if(MasterPause.paused(this)){toast("먼저 전체 일시중지를 해제하세요.");return}
        val intent=PhotoFrameController.launchIntent(this,PhotoFrameController.DEFAULT_FRAME)
        if(intent==null){toast("Fotoo를 먼저 설치하세요.");return}
        val p=prefs(this)
        p.edit().putString("frame_package",PhotoFrameController.DEFAULT_FRAME).apply()
        restartFrame()
        if(p.getBoolean("frame_enabled",false))try{startActivity(intent)}catch(_:Exception){toast("Fotoo 실행 실패")}
    }
    private fun stopFrame(){
        prefs(this).edit().putBoolean("frame_enabled",false).apply()
        stopService(Intent(this,FrameService::class.java))
        toast("액자 모드 중지 요청")
    }
    private fun restartFrame(){
        if(MasterPause.paused(this)){toast("먼저 전체 일시중지를 해제하세요.");return}
        if(!Settings.canDrawOverlays(this)){toast("먼저 음성제어 창 표시 권한을 허용하세요.");return}
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),102);toast("알림 허용 후 다시 시작하세요.");return
        }
        val pkg=prefs(this).getString("frame_package",PhotoFrameController.DEFAULT_FRAME)?:PhotoFrameController.DEFAULT_FRAME
        if(packageManager.getLaunchIntentForPackage(pkg)==null){toast("사진 액자 앱을 설치하거나 선택하세요.");return}
        prefs(this).edit().putBoolean("frame_enabled",true).apply()
        try{startForegroundService(Intent(this,FrameService::class.java).setAction("restart"))}catch(_:Exception){
            prefs(this).edit().putBoolean("frame_enabled",false).apply();toast("액자 서비스 시작 실패")
        }
    }
    private fun toast(s:String){Toast.makeText(this,s,Toast.LENGTH_LONG).show()}
    private fun saveOrigin():Boolean{
        if(WakeService.running){toast("먼저 음성 대기를 중지하세요.");return false}
        val url=remoteUrl(origin.text.toString())?:run{toast("HTTPS 주소를 확인하세요.");return false}
        val old=prefs(this).getString("remote_url",DEFAULT_HA_URL)
        if(old!=url)AuthVault.clear(this)
        prefs(this).edit().putString("remote_url",url).apply()
        return true
    }
    private fun launchVoiceDiagnostic(action:String,capture:WakeMicTrialRoute?=null){
        if(MasterPause.paused(this)){toast("먼저 전체 일시중지를 해제하세요.");return}
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),101);toast("마이크 허용 후 시험을 눌러 주세요.");return
        }
        if(action==WakeTuning.SPEECH_TEST&&GoogleSpeech.component(this)==null){toast("Google 음성인식 서비스를 찾지 못했습니다.");return}
        if(action==WakeTuning.SPEECH_TEST&&!Settings.canDrawOverlays(this)){toast("먼저 음성제어 창 표시 권한을 허용하세요.");return}
        voiceTestStatus.text="시험 준비 중…"
        val intent=Intent(this,WakeService::class.java).setAction(action)
        if(action==WakeTuning.LISTEN_TEST&&capture!=null)intent.putExtra(WakeMicTrialRoute.EXTRA,capture.id)
        try{startForegroundService(intent)}
        catch(_:Exception){voiceTestStatus.text="음성 시험을 시작하지 못했습니다."}
    }
    private fun launch(action:String){
        if(MasterPause.paused(this)){toast("먼저 전체 일시중지를 해제하세요.");return}
        if(action=="wake"&&prefs(this).getBoolean("side_key_mode",false)){toast("측면 버튼 전용 모드입니다.");return}
        if(WakeService.running){toast("먼저 대기를 중지하세요.");return}
        if(!saveOrigin())return
        if(GoogleSpeech.component(this)==null){toast("Google 음성인식 서비스를 찾지 못했습니다.");return}
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),101);toast("마이크 허용 후 다시 시작하세요.");return
        }
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),102);toast("알림 허용 후 다시 시작하세요.");return
        }
        if(!Settings.canDrawOverlays(this)){toast("먼저 음성제어 창 표시 권한을 허용하세요.");return}
        val test=action=="test_once"||(action=="wake"&&testMode.isChecked)
        val url=remoteUrl(origin.text.toString())?:return
        if(!test&&AuthVault.get(this,url)==null){toast("HA 인증을 먼저 등록하세요.");return}
        if(action=="wake")prefs(this).edit().putBoolean("wake_enabled",true).apply()
        try{startForegroundService(Intent(this,WakeService::class.java).setAction(action))}catch(_:Exception){toast("음성 서비스 시작 실패")}
    }
    override fun onResume(){super.onResume();NightScreenSchedule.rearm(this);motionRestoreAttempted=false;handler.removeCallbacks(refresh);handler.post(refresh)}
    override fun onWindowFocusChanged(hasFocus:Boolean){
        super.onWindowFocusChanged(hasFocus)
        if(!hasFocus||motionRestoreAttempted||isFinishing||isDestroyed||MasterPause.paused(this))return
        motionRestoreAttempted=true
        // Restore only previously opted-in monitoring from a genuinely visible activity.
        if(prefs(this).getBoolean(MotionLogic.ENABLED,false)&&!MotionService.running&&
            checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED&&Settings.canDrawOverlays(this)){
            try{startForegroundService(Intent(this,MotionService::class.java).setAction("restore"))}
            catch(e:Exception){prefs(this).edit().putString(MotionLogic.LAST_FAULT,"restore: "+e.javaClass.simpleName).apply()}
        }
    }
    private fun openMotionPreview(){
        if(isFinishing||isDestroyed)return
        cameraPreview?.close()
        cameraPreview=MotionPreview(this).also{it.open()}
    }
    override fun onPause(){cameraPreview?.close();cameraPreview=null;handler.removeCallbacks(refresh);super.onPause()}
    override fun onDestroy(){handler.removeCallbacks(refresh);handler.removeCallbacks(restartTask);preview?.close();super.onDestroy()}
}
