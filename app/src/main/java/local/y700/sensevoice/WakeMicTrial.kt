package local.y700.sensevoice

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

/** Stereo numbers are AudioRecord channels, never physical microphone labels. */
internal enum class WakeMicTrialRoute(val id:String,val label:String,val channels:Int,
    val frontEnd:WakeFrontEndProfile=WakeFrontEndProfile.LEGACY) {
    ORIGINAL("vr_mono","기본 음성인식 모노",1),
    STEREO("vr_stereo","스테레오 두 채널 동시 비교",2),
    VERIFIED("verify","채널 검증 · 소음 억제 끔",2,WakeFrontEndProfile.VERIFIED),
    MONO_NS("ns_mono","모노 잡음 억제 · 시험",1,WakeFrontEndProfile.MONO_NS),
    STEREO_NS("ns_stereo","채널 검증 + 잡음 억제 · 시험",2,WakeFrontEndProfile.STEREO_NS),
    COMMUNICATION("vc_mono","통화용 모노 · 실험",1),
    BEAMFORM("beamform_raw","정면 빔포밍 · 시험",2,WakeFrontEndProfile.BEAMFORM);
    val sampleRate get()=frontEnd.captureRate
    val reportChannels get()=if(frontEnd==WakeFrontEndProfile.LEGACY)channels else 1

    fun copyMono(input:ShortArray,output:ShortArray,channel:Int=0){
        require(channel in 0 until channels&&input.size==output.size*channels)
        if(channels==1){if(input!==output)input.copyInto(output);return}
        require(input!==output)
        for(i in output.indices)output[i]=input[2*i+channel]
    }
    companion object {
        const val EXTRA="mic_trial_route"
        fun decode(id:String?)=entries.firstOrNull{it.id==id}?:ORIGINAL
        fun forFrontEnd(profile:WakeFrontEndProfile)=entries.first{it.frontEnd==profile}
    }
}

internal data class WakeMicLevel(val level:Int,val label:String)

/** Uses only live counts and peak values; stores no PCM. */
internal class WakeMicChannel {
    var hits=0
        private set
    var nonzeroSamples=0
        private set
    private var lastHitAt:Long?=null
    private var peakNow=0
    private var peakAll=0
    fun observe(pcm:ShortArray){
        for(sample in pcm){
            if(sample.toInt()!=0)nonzeroSamples++
            peakNow=maxOf(peakNow,abs(sample.toInt()))
        }
        peakAll=maxOf(peakAll,peakNow)
    }
    fun hit(at:Long){
        if(lastHitAt?.let{at-it<650L}==true)return
        hits++
        lastHitAt=at
    }
    fun live():WakeMicLevel {
        val result=level(peakNow)
        peakNow=0
        return result
    }
    fun result()=level(peakAll)
    private fun level(peak:Int):WakeMicLevel {
        if(peak==0)return WakeMicLevel(0,"입력 0")
        val db=(20.0*log10(peak/32768.0)).roundToInt()
        return WakeMicLevel(((db+75)*100/75).coerceIn(1,100),"${db} dBFS")
    }
}

/** Preparation and recording windows are separate. All progress is aggregate. */
internal class WakeMicTrial(val route:WakeMicTrialRoute,val requestedAt:Long) {
    var startedAt:Long?=null
        private set
    var frames=0
        private set
    val channel=List(route.reportChannels){WakeMicChannel()}
    val endsAt:Long get()=startedAt?.plus(WakeTuning.TEST_MS)?:requestedAt+12_000L
    fun start(now:Long){check(startedAt==null);startedAt=now}
    fun inTime(now:Long)=now<endsAt
    fun addFrames(n:Int){frames+=n}
    fun enoughFrames()=frames>=(16_000L*WakeTuning.TEST_MS*9/10_000)
}
