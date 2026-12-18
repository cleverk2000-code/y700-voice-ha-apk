package local.y700.sensevoice

import kotlin.math.abs

internal object MotionLogic{
    const val FRAME_TIMEOUT_MS=10000L
    const val LAST_STATUS="motion_last_status"
    const val LAST_FAULT="motion_last_fault"
    fun stalled(now:Long,lastFrame:Long,active:Boolean)=active&&lastFrame>0L&&now-lastFrame>=FRAME_TIMEOUT_MS
    const val ENABLED="motion_enabled"
    const val NIGHT="motion_night_enabled"
    const val START="motion_night_start"
    const val END="motion_night_end"
    const val SENSITIVITY="motion_sensitivity"
    const val INTERVAL="motion_interval"
    const val CONFIRM="motion_confirm"
    const val HOLD="motion_hold"
    const val BACK="motion_back_camera"
    const val DEFAULT_START=23*60
    const val DEFAULT_END=7*60
    const val DEFAULT_SENSITIVITY=60
    const val DEFAULT_INTERVAL=500
    const val DEFAULT_CONFIRM=2
    const val DEFAULT_HOLD=60
    fun quiet(minute:Int,start:Int,end:Int):Boolean{
        val m=minute.coerceIn(0,1439)
        val a=start.coerceIn(0,1439);val b=end.coerceIn(0,1439)
        // Identical start/end means no scheduled interruption.
        return if(a==b)false else if(a<b)m>=a&&m<b else m>=a||m<b
    }
    fun minuteText(value:Int):String{
        val m=value.coerceIn(0,1439)
        return java.lang.String.format(java.util.Locale.US,"%02d:%02d",m/60,m%60)
    }
    // Mean-compensated change fraction. Global exposure changes are not local motion.
    fun score(previous:IntArray,current:IntArray,sensitivity:Int):Double{
        if(previous.size!=current.size||previous.isEmpty())return 0.0
        val s=sensitivity.coerceIn(1,100)
        var sum=0.0
        for(i in current.indices)sum+=current[i]-previous[i]
        val mean=sum/current.size
        val threshold=26.0-17.0*s/100.0
        var changed=0
        for(i in current.indices)if(abs(current[i]-previous[i]-mean)>=threshold)changed++
        return changed.toDouble()/current.size
    }
    fun canRefresh(interactive:Boolean,frameForeground:Boolean,sinceRenew:Long,sinceWake:Long)=
        if(interactive)frameForeground&&sinceRenew>=1000L else sinceWake>=3000L
    fun cutoff(sensitivity:Int)=0.23-0.19*sensitivity.coerceIn(1,100)/100.0
}
