package local.y700.sensevoice

import java.time.LocalDate
import java.time.ZonedDateTime

internal object NightScreenLogic {
    const val DELAY_MS=3_000L
    const val GRACE_MS=120_000L
    data class Occurrence(val day:String,val due:Long)
    data class Plan(val due:Occurrence?,val next:Long?)

    fun plan(now:ZonedDateTime,enabled:Boolean,start:Int,end:Int,doneDay:String?):Plan {
        if(!enabled||start !in 0..1439||end !in 0..1439||start==end)return Plan(null,null)
        fun occurrence(day:LocalDate)=Occurrence(day.toString(),
            day.atTime(start/60,start%60).atZone(now.zone).toInstant().toEpochMilli()+DELAY_MS)
        val today=now.toLocalDate()
        val wall=now.toInstant().toEpochMilli()
        val minute=now.hour*60+now.minute
        val quiet=MotionLogic.quiet(minute,start,end)
        val recent=occurrence(if(start>end&&minute<end)today.minusDays(1) else today)
        if(quiet&&recent.day!=doneDay&&wall in recent.due..(recent.due+GRACE_MS))return Plan(recent,null)
        val t=occurrence(today)
        return Plan(null,if(t.due>wall&&t.day!=doneDay)t.due else occurrence(today.plusDays(1)).due)
    }

    fun canAutoLaunchFrame(quiet:Boolean,alreadyShowing:Boolean)=!quiet&&!alreadyShowing

    enum class Result(val complete:Boolean) {
        ALREADY_OFF(true), SECURE_KEYGUARD(true), VOICE_BUSY(false), REQUEST_ACCEPTED(true), ACCESSIBILITY_UNAVAILABLE(false)
    }

    fun screenOff(interactive:Boolean,secure:Boolean,voiceBusy:Boolean,request:()->Boolean):Result=when {
        !interactive -> Result.ALREADY_OFF
        secure -> Result.SECURE_KEYGUARD
        voiceBusy -> Result.VOICE_BUSY
        request() -> Result.REQUEST_ACCEPTED
        else -> Result.ACCESSIBILITY_UNAVAILABLE
    }
}
