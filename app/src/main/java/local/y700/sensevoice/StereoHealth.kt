package local.y700.sensevoice

import kotlin.math.sqrt

/** Statistics from the current stream only. No PCM or transcript retention. */
internal class StereoHealth {
    var contrast=0
        private set
    private var frames=0
    private var enough=0
    private var flat=0
    private var same=0
    private var left=0.0
    private var right=0.0
    private var residualPeak=0.0
    private var shifted=0
    private var scaledCopies=0
    val confirmed get()=contrast>=12
    val repeatedCopy get()=scaledCopies>=125
    var report=""
        private set
    var state=""
        private set
    fun add(vl:Double,vr:Double,cross:Double,identical:Boolean,active:Boolean){
        val small=minOf(vl,vr)
        val residual=if(small>=16.0)small*(1.0-(cross*cross/(vl*vr)).coerceIn(0.0,1.0)) else 0.0
        // Preserve the original power, decorrelation and 12-frame requirements.
        if(small>=16.0){
            enough++
            if(!confirmed&&residual>maxOf(9.0,small*0.01))contrast++
        }
        // Only digital copies, including gain or DC changes. Correlated sound
        // alone, silence, and quiet frames never force an input restart.
        scaledCopies=if(active&&small>=64.0&&residual<1e-7)(scaledCopies+1).coerceAtMost(125) else 0
        if(identical)same++
        if(small==0.0&&maxOf(vl,vr)>=16.0)flat++
        left+=vl;right+=vr;residualPeak=maxOf(residualPeak,residual)
        frames++
    }
    private var lagTotal=0
    fun finishFrame(aligned:Boolean,lag:Int=0,probe:Boolean=false):Boolean{
        if(aligned){shifted++;lagTotal+=lag}
        if(frames<(if(probe)20 else 100))return false
        state=when{
            flat*10>=frames*9->"한쪽 채널 무신호"
            same*10>=frames*9&&enough*10>=frames*9->"좌우 동일 신호"
            confirmed->"좌우 PCM 차이 확인"
            enough<12->"입력 미약 · 좌우 판정 보류"
            else->"좌우 유사 · 차이 확인 대기"
        }
        report="L10="+(10*sqrt(left/frames)).toInt()+" R10="+(10*sqrt(right/frames)).toInt()+
            " usable="+enough+" same="+same+" flat="+flat+" residual10="+(10*sqrt(residualPeak)).toInt()+
            " contrast="+contrast+" aligned="+shifted+" lagSum="+lagTotal+" frames="+frames
        lagTotal=0
        frames=0;enough=0;same=0;flat=0;shifted=0;left=0.0;right=0.0;residualPeak=0.0
        return true
    }
}
