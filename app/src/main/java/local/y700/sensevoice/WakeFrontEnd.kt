package local.y700.sensevoice

/** Android AFE analysis only; no audio output, persistence, AGC or echo reference. */
internal enum class WakeFrontEndProfile(val id:String,val label:String,val channels:Int,val suppression:Int){
    LEGACY("legacy","기존 입력",1,0),
    VERIFIED("verified","채널 검증 · 소음 억제 끔",2,0),
    MONO_NS("mono_ns","모노 잡음 억제 · 비교용",1,-15),
    STEREO_NS("stereo_ns","스테레오 채널 검증 + 잡음 억제",2,-15);
    companion object{
        const val KEY="wake_frontend_profile"
        val production=listOf(STEREO_NS,LEGACY,MONO_NS)
        fun preference(id:String?,model:String)=
            if(id==null&&model.equals("TB320FC",ignoreCase=true))STEREO_NS
            else production.firstOrNull{it.id==id}?:LEGACY
    }
}

/** Catch a stream feeding digital zeros, not normal low-level room noise. */
internal class WakeInputWatchdog{
    private var zeroFrames=0
    fun observe(samples:ShortArray):Boolean{
        if(samples.any{it.toInt()!=0})zeroFrames=0 else zeroFrames++
        return zeroFrames<125
    }
}

internal object WakeFrontEndNative{
    init{System.loadLibrary("y700voiceafe")}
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
    val input=ShortArray(320*profile.channels)
    val output=ShortArray(320)
    private val info=IntArray(4)
    private val verify=WakeChannelVerifier(profile.channels)
    val channel get()=info[0]
    val speechProb get()=info[1]
    val snrTenths get()=info[2]
    init{
        require(profile!=WakeFrontEndProfile.LEGACY)
        handle=WakeFrontEndNative.create(profile.channels,profile.suppression)
        check(handle!=0L){"입력 처리기를 초기화하지 못했습니다."}
    }
    fun advance(){
        check(handle!=0L&&WakeFrontEndNative.process(handle,input,output,info)){"입력 처리 중단"}
    }
    fun decide(keyword:Boolean)=verify.feed(channel,info[3]!=0,keyword)
    override fun close(){
        val h=handle
        if(h==0L)return
        handle=0
        try{WakeFrontEndNative.destroy(h)}
        finally{input.fill(0);output.fill(0);info.fill(0);verify.reset()}
    }
}
