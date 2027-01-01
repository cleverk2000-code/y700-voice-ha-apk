package local.y700.sensevoice

import kotlin.math.*

/** One instance per 16 kHz stream. Never gate out onset or trailing vowels. */
internal class FarFieldGain {
    private var noise=55.0
    private var boost=1.0
    private var previous=1.0
    private var tail=0
    fun apply(frame:ShortArray,manual:Float,probability:Int,snrTenths:Int):Boolean {
        var energy=0.0
        var peak=1
        for(x in frame){
            energy+=x.toDouble()*x
            peak=max(peak,abs(x.toInt()))
        }
        val rms=sqrt(energy/frame.size)
        val voiced=rms>=14 && ((probability>=40 && snrTenths>=15) ||
            (rms>noise*1.65 && (probability>=20 || snrTenths>=28)))
        if(!voiced)noise+=(rms.coerceIn(10.0,1800.0)-noise)*(if(rms<noise)0.12 else 0.025)
        if(voiced)tail=10 else if(tail>0)tail--
        // Only lift quiet, speech-like frames. Preserve the manual setting
        // and the per-frame peak limit on a sudden close voice.
        val clear=voiced && probability>=50 && snrTenths>=25
        val limit=if(clear)12.0 else 10.0
        val want=if(voiced)(1500.0/(rms*manual)).coerceIn(1.0,4.0)
            else if(tail>0)boost else 1.0
        boost+=(want-boost)*(if(want>boost && clear)0.62 else if(want>boost)0.48 else if(tail>0)0.32 else 0.18)
        val ceiling=30000.0/peak
        val goal=minOf(limit,manual*boost,ceiling)
        val start=min(previous,ceiling)
        for(i in frame.indices){
            val scale=start+(goal-start)*(i+1)/frame.size
            frame[i]=(frame[i]*scale).roundToInt().coerceIn(-30000,30000).toShort()
        }
        previous=goal
        return voiced
    }
}
