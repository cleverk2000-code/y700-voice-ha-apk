package local.y700.sensevoice

/** Android AFE analysis only; no audio output, persistence or echo reference. */
internal enum class WakeFrontEndProfile(val id:String,val label:String,val channels:Int,val suppression:Int){
    LEGACY("legacy","기본 모노",1,0),
    VERIFIED("verified","채널 검증 · 소음 억제 끔",2,0),
    MONO_NS("mono_ns","모노 + 소음 제거",1,-8),
    STEREO_NS("stereo_ns","스테레오 채널 검증 + 잡음 억제 · 선택",2,-15),
    BEAMFORM("beamform","스테레오 빔포밍 + 소음 제거",2,-8);
    val captureRate get()=if(this==BEAMFORM)WakeBeamformer.CAPTURE_RATE else 16_000
    companion object{
        const val KEY="wake_frontend_profile"
        fun recover(profile:WakeFrontEndProfile)=if(profile==STEREO_NS||profile==BEAMFORM)MONO_NS else LEGACY
        val production=listOf(LEGACY,MONO_NS,BEAMFORM)
        fun options(model:String)=if(model.equals("TB320FC",ignoreCase=true))production else production.filterNot{it==BEAMFORM}
        fun preference(id:String?,model:String)=
            if(id==STEREO_NS.id&&model.equals("TB320FC",ignoreCase=true))BEAMFORM
            else if(id==null&&model.equals("TB320FC",ignoreCase=true))MONO_NS
            else options(model).firstOrNull{it.id==id}?:LEGACY
    }
}

/** Some TB320FC builds expose native INDEX(0,1) as a Java position mask:
 * 0x80000003 has three set bits, but bit 31 is the representation tag.
 * Only the exact measured quirk is allowed on an explicitly indexed two-channel
 * recorder. Device-side count/rate, source, input and session still must match. */
internal object WakeStereoFormat {
    fun clientOkay(indexed:Boolean, recorderChannels:Int, cfgChannels:Int,
        cfgMask:Int, cfgIndex:Int):Boolean {
        if(recorderChannels!=2)return false
        if(cfgChannels==2)return true
        return indexed&&cfgChannels==3&&cfgMask==(Int.MIN_VALUE or 3)&&cfgIndex==0
    }
}

internal enum class WakeRouteIssue(val label:String){
    PLATFORM("지원하지 않는 Android 버전"),
    BUFFER_FORMAT("요청한 마이크 형식을 지원하지 않습니다."),
    BUILD_RECORD("마이크 입력을 열지 못했습니다."),
    CLIENT_FORMAT("요청한 앱 입력 형식을 받지 못했습니다."),
    START_RECORD("마이크 녹음 시작에 실패했습니다."),
    CONFIG_PENDING("Android 입력 경로 정보를 아직 받지 못했습니다."),
    CONFIG_QUERY("Android 입력 경로 정보를 확인하지 못했습니다."),
    SESSION("녹음 세션이 변경됐습니다."),
    SILENCED("Android에서 마이크 입력이 차단됐습니다."),
    SOURCE("다른 Android 녹음 소스가 사용 중입니다."),
    DEVICE_CHANNELS("기기가 요청한 수의 입력 채널을 제공하지 않습니다."),
    DEVICE_FORMAT("48kHz 스테레오 장치 입력을 확인하지 못했습니다."),
    STEREO_DEGENERATE("내장 스테레오 신호가 중복되거나 한 채널이 비었습니다."),
    DEVICE_PENDING("입력 장치 정보를 아직 받지 못했습니다."),
    OTHER_DEVICE("내장 마이크가 아닌 장치가 선택됐습니다."),
    READ_FAILURE("마이크 입력을 읽지 못했습니다."),
    NATIVE_INITIALIZE("전처리 초기화에 실패했습니다."),
    NATIVE_PROCESS("전처리 실행이 중단됐습니다."),
    NATIVE_LINK("전처리 라이브러리를 사용할 수 없습니다."),
    DETECTOR("호출어 감지기에 오류가 발생했습니다.")
}

internal class WakeRouteFailure(val issue:WakeRouteIssue):IllegalStateException(issue.label)

/** An intact Android route that returns full, zero-valued frames is quiet,
 * not a capture failure. Observe transitions without changing the profile. */
internal class WakeInputPresence{
    enum class Event{ CONTINUE, FIRST_SIGNAL, QUIET, RESUMED }
    private var zeroFrames=0
    var signalSeen=false
        private set
    fun observe(samples:ShortArray):Event{
        if(samples.any{it.toInt()!=0}){
            val event=when{
                !signalSeen->Event.FIRST_SIGNAL
                zeroFrames>=125->Event.RESUMED
                else->Event.CONTINUE
            }
            zeroFrames=0
            signalSeen=true
            return event
        }
        if(zeroFrames<126)zeroFrames++
        return if(zeroFrames==125)Event.QUIET else Event.CONTINUE
    }
}

internal object WakeFrontEndNative{
    init{System.loadLibrary("y700voiceafe")}
    external fun echo84(handle:Long,mic:ShortArray,reference:ShortArray?):Int
    external fun pitch84(data:ByteArray,rate:Int,pitch:Int):ByteArray?
    external fun create(channels:Int,suppression:Int):Long
    external fun process(handle:Long,input:ShortArray,output:ShortArray,stats:IntArray):Boolean
    external fun destroy(handle:Long)
}

/** Keep detection and verification separate, like the Waveshare example.
 * This verifier checks the selected input, not a second independent KWS hit. */
internal class WakeChannelVerifier(private val channels:Int){
    private var pending=-1
    private var remaining=0
    fun feed(channel:Int,voiceEvidence:Boolean,keyword:Boolean):Boolean{
        if(channels==1)return keyword
        if(channel !in 0 until channels){reset();return false}
        if(pending>=0){
            if(pending!=channel){reset();return false}
            if(--remaining==0){reset();return voiceEvidence}
            return false
        }
        if(keyword){pending=channel;remaining=5}
        return false
    }
    fun reset(){pending=-1;remaining=0}
}

internal class WakeFrontEnd(val profile:WakeFrontEndProfile):AutoCloseable{
    private var handle:Long
    val input=ShortArray((profile.captureRate/50)*profile.channels)
    val output=ShortArray(320)
    private val beam=if(profile==WakeFrontEndProfile.BEAMFORM)WakeBeamformer() else null
    private val beamOutput=if(beam!=null)ShortArray(320) else null
    private val info=IntArray(4)
    private val verify=WakeChannelVerifier(if(beam!=null)1 else profile.channels)
    var reply84:Reply84?=null
    var cancelling=false
        private set
    val rawBeam get()=beamOutput
    val spatialDegraded get()=beam?.degraded==true
    val pairEvidence get()=beam?.pairEvidence==true
    val channel get()=info[0]
    val speechProb get()=info[1]
    val snrTenths get()=info[2]
    init{
        require(profile!=WakeFrontEndProfile.LEGACY)
        handle=WakeFrontEndNative.create(if(beam!=null)1 else profile.channels,profile.suppression)
        check(handle!=0L){"입력 처리기를 초기화하지 못했습니다."}
    }
    val pairReport get()=beam?.takeIf{it.hasReport}?.health
    @JvmOverloads
    fun advance(probe:Boolean=false){
        val beamPcm=beamOutput
        if(reply84?.bad==true)reply84=null
        beam?.fixed=reply84!=null
        if(beamPcm!=null)requireNotNull(beam).process(input,beamPcm,probe)
        if(beamPcm!=null){
            val session=reply84
            val reference=session?.next()
            if(reference!=null){
                val value=runCatching{WakeFrontEndNative.echo84(handle,beamPcm,reference)}.getOrDefault(-1)
                session.record(value)
                cancelling=true
                if(value<=0)reply84=null
            }
            if(cancelling&&(reference==null||reply84==null)){
                runCatching{WakeFrontEndNative.echo84(handle,beamPcm,null)}
                cancelling=false
            }
        }
        check(handle!=0L&&WakeFrontEndNative.process(handle,beamPcm?:input,output,info)){"입력 처리 중단"}
        beam?.quiet=speechProb<20&&info[3]==0
    }
    fun decide(keyword:Boolean)=verify.feed(channel,info[3]!=0,keyword)
    override fun close(){
        val h=handle
        if(h==0L)return
        handle=0
        try{WakeFrontEndNative.destroy(h)}
        finally{input.fill(0);output.fill(0);beamOutput?.fill(0);beam?.close();info.fill(0);verify.reset()}
    }
}

/** Temporary failures must never overwrite the saved microphone selection. */
internal class WakeRecovery {
    private var next=Long.MAX_VALUE
    private var interval=60_000L
    var reason:String=""
        private set
    fun clear(){
        reason=""
        next=Long.MAX_VALUE
        interval=60_000L
    }
    fun failed(now:Long,issue:WakeRouteIssue){
        reason=issue.label
        next=now+interval
        interval=(interval*2).coerceAtMost(300_000L)
    }
    fun due(now:Long)=now>=next
    fun retry(){next=Long.MAX_VALUE}
}
