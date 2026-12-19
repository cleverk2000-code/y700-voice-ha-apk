package local.y700.sensevoice

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class NightScreenLogicTest {
    private val evening=ZonedDateTime.parse("2026-12-19T22:00:00+09:00[Asia/Seoul]")
    private fun plan(t:ZonedDateTime,done:String?=null,enabled:Boolean=true,start:Int=22*60,end:Int=7*60)=
        NightScreenLogic.plan(t,enabled,start,end,done)
    private fun millis(t:ZonedDateTime)=t.toInstant().toEpochMilli()

    @Test fun freshProcessWithNoCameraHistorySchedulesAndRunsAtPlusThreeSeconds() {
        val due=millis(evening.plusSeconds(3))
        assertEquals(due,plan(evening.minusHours(2)).next)
        assertEquals(due,plan(evening.plusSeconds(2)).next)
        assertNull(plan(evening.plusSeconds(2)).due)
        assertEquals("2026-12-19",plan(evening.plusSeconds(3)).due?.day)
        assertEquals("2026-12-19",plan(evening.plusSeconds(17)).due?.day)
    }

    @Test fun completedDateSurvivesRestartAndDoesNotRelockManualWake() {
        for(second in 3L..123L)assertNull(plan(evening.plusSeconds(second),done="2026-12-19").due)
        assertEquals(millis(evening.plusDays(1).plusSeconds(3)),plan(evening.plusSeconds(15),done="2026-12-19").next)
        assertEquals("2026-12-20",plan(evening.plusDays(1).plusSeconds(3),done="2026-12-19").due?.day)
    }

    @Test fun staleStartupAndMidnightDoNotLock() {
        assertNotNull(plan(evening.plusSeconds(123)).due)
        assertNull(plan(evening.plusSeconds(124)).due)
        assertNull(plan(evening.plusHours(3)).due)
        assertNull(plan(evening.plusSeconds(3),enabled=false).next)
        assertNull(plan(evening.plusSeconds(3),end=22*60).next)
    }

    @Test fun midnightAndOneMinuteSchedules() {
        val midnight=evening.plusHours(2)
        assertEquals("2026-12-20",plan(midnight.plusSeconds(3),start=0).due?.day)
        assertNull(plan(midnight.plusMinutes(1),start=0,end=1).due)
        val dst=ZonedDateTime.parse("2026-03-08T01:55:00-08:00[America/Los_Angeles]")
        val due=millis(dst.withHour(3).withMinute(30).plusSeconds(3))
        assertEquals(due,plan(dst,start=150,end=420).next)
    }

    @Test fun automaticLaunchDoesNotRelaunchFotooOrStartDuringQuietHours() {
        for(quiet in listOf(false,true))for(showing in listOf(false,true)) {
            assertEquals(!quiet&&!showing,NightScreenLogic.canAutoLaunchFrame(quiet,showing))
        }
    }

    @Test fun onlyAnEligibleScreenInvokesLockAndOnlyDeferralsRetry() {
        var calls=0
        fun run(interactive:Boolean=true,secure:Boolean=false,voice:Boolean=false,success:Boolean=true)=
            NightScreenLogic.screenOff(interactive,secure,voice){calls++;success}
        assertEquals(NightScreenLogic.Result.ALREADY_OFF,run(interactive=false))
        assertEquals(NightScreenLogic.Result.SECURE_KEYGUARD,run(secure=true))
        assertEquals(NightScreenLogic.Result.VOICE_BUSY,run(voice=true))
        assertEquals(0,calls)
        assertFalse(run(success=false).complete)
        assertTrue(run().complete)
        assertEquals(2,calls)
    }
}
