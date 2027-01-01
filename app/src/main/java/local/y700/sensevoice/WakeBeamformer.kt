package local.y700.sensevoice

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Broadside beam for the Y700 TB320FC's two microphones approximately 5 cm apart.
 * Keep broadside at unity. For coherent arrivals blend in a delayed copy
 * of the earlier channel to reduce off-axis comb cancellation. The pair
 * measures one axis only. Front/back is not separable.
 * 61-tap anti-alias filter (0.625 ms group delay), then 48 kHz -> 16 kHz.
 * No recorded audio, FFT, per-frame allocation, or extra detector confirmation.
 */
internal class WakeBeamformer {
    companion object {
        const val CAPTURE_RATE=48_000
        const val CAPTURE_FRAMES=960
        const val OUTPUT_FRAMES=320
        private const val MAX_LAG=7 // 0.05 m / 343 m/s * 48000 ~= 7 samples.
        private const val TAPS=61
        private const val HISTORY=TAPS-1
        private val filter=DoubleArray(TAPS){ i->
            val x=i-HISTORY/2
            val w=0.54-0.46*cos(2*PI*i/HISTORY)
            val fc=6750.0/CAPTURE_RATE
            w*(if(x==0)2*fc else sin(2*PI*fc*x)/(PI*x))
        }.also{ a->val dc=a.sum();for(i in a.indices)a[i]/=dc }
    }
    private val mixed=DoubleArray(CAPTURE_FRAMES+HISTORY)
    private val diffL=IntArray(CAPTURE_FRAMES)
    private val diffR=IntArray(CAPTURE_FRAMES)
    private val previousStereo=ShortArray(MAX_LAG*2)
    private var previousLag=0
    private var alignment=0.0
    private val speechDelay=SpeechDelay()
    var assisted=false
        private set
    private var spatialGain=1.0
    private var degenerateFrames=0
    var health=StereoHealth()
        private set
    var hasReport=false
        private set
    /** Evidence of two non-collinear PCM signals, not a physical mic mapping or a directional SNR test. */
    val pairEvidence get()=health.confirmed
    var lag=0
        private set
    var attenuation=1.0
        private set
    val degraded get()=degenerateFrames>=125||health.repeatedCopy // 2.5 s of active, flat/duplicated input.

    @JvmOverloads
    fun process(input:ShortArray,output:ShortArray,probe:Boolean=false){
        require(input.size==CAPTURE_FRAMES*2&&output.size==OUTPUT_FRAMES)
        var peakL=0
        var peakR=0
        var identical=0
        var sumL=0L;var sumR=0L;var ll=0L;var rr=0L;var lr=0L
        var previousL=input[0].toInt()
        var previousR=input[1].toInt()
        for(i in 0 until CAPTURE_FRAMES){
            val l=input[2*i].toInt()
            val r=input[2*i+1].toInt()
            diffL[i]=l-previousL
            diffR[i]=r-previousR
            previousL=l;previousR=r
            peakL=maxOf(peakL,abs(l));peakR=maxOf(peakR,abs(r))
            if(l==r)identical++
            sumL+=l;sumR+=r;ll+=l.toLong()*l;rr+=r.toLong()*r;lr+=l.toLong()*r
            mixed[HISTORY+i]=(l+r)*0.5
        }
        val active=maxOf(peakL,peakR)>=64
        val invalid=active&&(identical==CAPTURE_FRAMES||minOf(peakL,peakR)==0)
        degenerateFrames=if(invalid)(degenerateFrames+1).coerceAtMost(125) else 0

        val n=CAPTURE_FRAMES.toDouble()
        val vl=(ll/n-(sumL/n)*(sumL/n)).coerceAtLeast(0.0)
        val vr=(rr/n-(sumR/n)*(sumR/n)).coerceAtLeast(0.0)
        health.add(vl,vr,lr/n-(sumL/n)*(sumR/n),identical==CAPTURE_FRAMES,active)
        var desired=1.0
        var blend=0.0
        lag=0
        if(active&&!invalid){
            val centered=correlation(0)
            var best=centered
            for(k in -MAX_LAG..MAX_LAG){
                if(k==0)continue
                val c=correlation(k)
                if(c>best+1e-6){best=c;lag=k}
            }
            val shift=abs(lag)
            if(shift>=2 && best>=0.72 && best-centered>=0.055){
                val confidence=((best-centered-0.045)/0.14).coerceIn(0.0,1.0)*
                    ((best-0.72)/0.18).coerceIn(0.0,1.0)
                blend=0.70*confidence
                // 7*sin(60°) ~= 6.06 samples. Interpolate the edge bin
                // so that the gentle 6% side trim is not a hard switch.
                if(shift==MAX_LAG){
                    val inner=correlation(if(lag>0)6 else -6)
                    val edge=((best-inner)/0.055).coerceIn(0.0,1.0)
                    desired=1.0-0.06*edge*confidence
                }
            }
        }
        assisted=false
        if(!invalid && identical<CAPTURE_FRAMES && minOf(vl,vr)>=64.0){
            val weight=speechDelay.estimate(input)
            if(blend==0.0 && weight>0.0){
                lag=speechDelay.accepted
                blend=weight
                assisted=true
            }
            if(probe)health.observeDelay(speechDelay.candidate,speechDelay.peak,speechDelay.improvement,assisted)
        }else speechDelay.reset()
        // Positive lag means the right channel arrived later. Delay left.
        // Crossfade estimates over 5 ms and retain the last 7 stereo pairs.
        if(blend>0.0 || alignment>0.0){
            for(i in 0 until CAPTURE_FRAMES){
                val k=HISTORY+i
                val base=mixed[k]
                val mix=((i+1)/240.0).coerceAtMost(1.0)
                val priorDelta=if(mix<1 && alignment>0)aligned(input,i,previousLag)-base else 0.0
                val nextDelta=if(blend>0)aligned(input,i,lag)-base else 0.0
                mixed[k]=base+(1.0-mix)*alignment*priorDelta+mix*blend*nextDelta
            }
        }
        hasReport=health.finishFrame(blend>0,lag,probe)
        previousLag=lag
        alignment=blend
        input.copyInto(previousStereo,0,input.size-previousStereo.size)
        val prior=spatialGain
        spatialGain+=(desired-spatialGain)*(if(desired<spatialGain)0.23 else 0.48)
        attenuation=spatialGain
        for(i in output.indices){
            val cursor=HISTORY+i*3
            var y=0.0
            for(k in filter.indices)y+=mixed[cursor-k]*filter[k]
            val gain=prior+(spatialGain-prior)*(i+1)/OUTPUT_FRAMES
            output[i]=(y*gain).roundToInt().coerceIn(-32768,32767).toShort()
        }
        // Retain only the FIR's 1.25 ms of history, never whole recordings.
        mixed.copyInto(mixed,0,CAPTURE_FRAMES,CAPTURE_FRAMES+HISTORY)
        mixed.fill(0.0,HISTORY)
        diffL.fill(0);diffR.fill(0)
    }

    private fun aligned(input:ShortArray,i:Int,delay:Int):Double{
        val early=if(delay>0)0 else 1
        val idx=(i-abs(delay))*2+early
        val a=if(idx<0)previousStereo[previousStereo.size+idx] else input[idx]
        return (a+input[2*i+1-early])*0.5
    }
    private fun correlation(delay:Int):Double{
        var xy=0.0
        var xx=0.0
        var yy=0.0
        var i=MAX_LAG+1
        while(i<CAPTURE_FRAMES-MAX_LAG){
            val x=diffL[i].toDouble()
            val y=diffR[i+delay].toDouble()
            xy+=x*y;xx+=x*x;yy+=y*y
            i+=2
        }
        return if(xx>1.0&&yy>1.0)(xy/sqrt(xx*yy)).coerceIn(-1.0,1.0) else 0.0
    }
    fun close(){
        speechDelay.reset();assisted=false
        previousStereo.fill(0);previousLag=0;alignment=0.0
        mixed.fill(0.0);diffL.fill(0);diffR.fill(0)
        spatialGain=1.0;attenuation=1.0;lag=0;degenerateFrames=0;health=StereoHealth();hasReport=false
    }
}
