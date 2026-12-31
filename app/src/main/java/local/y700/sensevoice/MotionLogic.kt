package local.y700.sensevoice

import kotlin.math.abs

internal object MotionLogic{
    const val FRAME_TIMEOUT_MS=10000L
    const val LAST_STATUS="motion_last_status"
    const val LAST_FAULT="motion_last_fault"
    const val LAST_NIGHT_OFF="motion_last_night_off"
    private const val GRID_WIDTH=32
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
    // Use immediately adjacent, current-scene evidence only. Do not stitch
    // together evidence across camera pauses, cadence changes or stale images.
    fun canCompare(previousAt:Long, now:Long, interval:Int, warmUntil:Long)=
        previousAt>0L && now>=warmUntil && now-previousAt in 1L..(interval*3L).coerceAtLeast(2000L)

    private fun median(values:IntArray):Int {
        values.sort()
        return values[values.size/2]
    }
    // Use a robust additive offset before optionally fitting a frame-wide
    // gain change. A bright moving subject must not make the static background
    // look like motion, and exposure gain can change a textured frame evenly.
    fun score(previous:IntArray,current:IntArray,sensitivity:Int):Double {
        val n=current.size
        if(previous.size!=n||n==0)return 0.0
        val s=sensitivity.coerceIn(1,100)
        val threshold=26.0-17.0*s/100.0
        val offset=median(IntArray(n){current[it]-previous[it]})
        val ordered=previous.sortedArray()
        val dark=ordered[n/3];val light=ordered[n*2/3]
        var modelDark=0
        var valueDark=0
        var slope=0.0
        var affine=false
        if(light-dark>=24){
            val low=current.indices.filter{previous[it]<=dark}
            val high=current.indices.filter{previous[it]>=light}
            val ld=median(IntArray(low.size){previous[low[it]]})
            val lh=median(IntArray(high.size){previous[high[it]]})
            val dd=median(IntArray(low.size){current[low[it]]-previous[low[it]]})
            val dh=median(IntArray(high.size){current[high[it]]-previous[high[it]]})
            slope=((dh-dd).toDouble()/(lh-ld)).coerceIn(-0.6,1.0)
            modelDark=dd;valueDark=ld
            var additiveMatches=0;var affineMatches=0
            for(i in current.indices){
                val base=previous[i]
                if(abs(current[i]-(base+offset).coerceIn(0,255))<=6)additiveMatches++
                if(abs(current[i]-(base+dd+slope*(base-ld)).coerceIn(0.0,255.0))<=6.0)affineMatches++
            }
            affine=affineMatches*4>=n*3 && affineMatches-additiveMatches>=maxOf(1,n/20)
        }
        val changes=IntArray(n){i->
            val base=previous[i]
            val expected=if(affine)(base+modelDark+slope*(base-valueDark)).coerceIn(0.0,255.0)
                else (base+offset).coerceIn(0,255).toDouble()
            val residual=current[i]-expected
            when{
                residual>=threshold->1
                residual<=-threshold->-1
                else->0
            }
        }
        // Single-cell noise from a dark camera or high-frequency flicker
        // is not a local change. Keep coherent adjacent changes of each sign.
        val width=if(n%GRID_WIDTH==0)GRID_WIDTH else n
        var changed=0
        for(i in changes.indices){
            val a=changes[i]
            if(a!=0&&((i%width>0&&changes[i-1]==a)||
                (i%width<width-1&&changes[i+1]==a)||
                (i>=width&&changes[i-width]==a)||
                (i+width<n&&changes[i+width]==a)))changed++
        }
        return changed.toDouble()/n
    }

    fun canRefresh(interactive:Boolean,frameForeground:Boolean,sinceRenew:Long,sinceWake:Long)=
        if(interactive)frameForeground&&sinceRenew>=1000L else sinceWake>=3000L
    enum class Wake { NONE, HOLD_FRAME, WAKE_FRAME }
    /** Camera wake is independent of any running frame service or launcher task. */
    fun decide(optedIn:Boolean,quiet:Boolean,voiceBusy:Boolean,interactive:Boolean,frameForeground:Boolean,
               sinceRenew:Long,sinceWake:Long):Wake {
        if(!optedIn||quiet||(voiceBusy&&!interactive)||!canRefresh(interactive,frameForeground,sinceRenew,sinceWake))return Wake.NONE
        return if(interactive)Wake.HOLD_FRAME else Wake.WAKE_FRAME
    }
    fun cutoff(sensitivity:Int)=0.23-0.19*sensitivity.coerceIn(1,100)/100.0
}
