package local.y700.sensevoice
import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime
class MotionLogicTest{
    @Test fun frameWatchdogIgnoresIdleAndRecoversStalledSession(){
        assertFalse(MotionLogic.stalled(20000,0,true))
        assertFalse(MotionLogic.stalled(20000,1000,false))
        assertFalse(MotionLogic.stalled(10999,1000,true))
        assertTrue(MotionLogic.stalled(11000,1000,true))
        assertFalse(MotionLogic.stalled(11000,10999,true))
    }
    @Test fun overnightAndDaytimeWindows(){
        assertTrue(MotionLogic.quiet(23*60,23*60,7*60))
        assertTrue(MotionLogic.quiet(0,23*60,7*60))
        assertFalse(MotionLogic.quiet(7*60,23*60,7*60))
        assertFalse(MotionLogic.quiet(12*60,23*60,7*60))
        assertTrue(MotionLogic.quiet(10*60,9*60,11*60))
        assertFalse(MotionLogic.quiet(11*60,9*60,11*60))
        assertFalse(MotionLogic.quiet(0,0,0))
    }
    @Test fun refreshWhenAlreadyOnAndFrameVisible(){
        assertTrue(MotionLogic.canRefresh(true,true,1000,0))
        assertFalse(MotionLogic.canRefresh(true,false,5000,5000))
        assertFalse(MotionLogic.canRefresh(true,true,999,5000))
        assertTrue(MotionLogic.canRefresh(false,false,0,3000))
        assertFalse(MotionLogic.canRefresh(false,false,0,2999))
    }
    @Test fun exposureAndLocalMovement(){
        val old=IntArray(768){80}
        assertEquals(0.0,MotionLogic.score(old,IntArray(768){100},60),0.0001)
        val moving=IntArray(768){if(it<190)140 else 80}
        assertTrue(MotionLogic.score(old,moving,60)>=MotionLogic.cutoff(60))
        assertTrue(MotionLogic.cutoff(100)<MotionLogic.cutoff(1))
        assertEquals(0.0,MotionLogic.score(old,old,100),0.0001)
    }
    @Test fun foregroundPatchCannotInflateStaticBackground(){
        val old=IntArray(768){60}
        val new=IntArray(768){if(it<76)235 else 60}
        val score=MotionLogic.score(old,new,60)
        assertEquals(76.0/768,score,0.0001)
        assertTrue(score<MotionLogic.cutoff(60))
    }
    @Test fun globalExposureGainAndIsolatedFlickerDoNotWake(){
        val texture=IntArray(768){40+it%140}
        val exposed=IntArray(768){(texture[it]*1.45+16).toInt().coerceAtMost(255)}
        assertTrue(MotionLogic.score(texture,exposed,100)<MotionLogic.cutoff(100))
        val gray=IntArray(768){100}
        val flicker=IntArray(768){if((it/32+it%32)%2==0)160 else 40}
        assertEquals(0.0,MotionLogic.score(gray,flicker,100),0.0001)
        val moving=IntArray(768){if(it/32 in 8..19&&it%32 in 8..19)10 else exposed[it]}
        assertTrue(MotionLogic.score(texture,moving,60)>=MotionLogic.cutoff(60))
    }
    @Test fun comparisonRequiresFreshSamplesAndExposureRecovery(){
        assertFalse(MotionLogic.canCompare(0,2700,500,2500))
        assertFalse(MotionLogic.canCompare(2100,2400,500,2500))
        assertTrue(MotionLogic.canCompare(2100,2600,500,2500))
        assertFalse(MotionLogic.canCompare(2100,4101,500,2500))
        assertTrue(MotionLogic.canCompare(2100,4100,1500,2500))
    }
    private val evening=ZonedDateTime.parse("2026-12-18T23:00:00+09:00[Asia/Seoul]")
    private fun observe(gate:MotionLogic.NightOffGate, time:ZonedDateTime, elapsed:Long,
        enabled:Boolean=true, start:Int=23*60, end:Int=7*60)=gate.observe(time,elapsed,enabled,start,end)

    @Test fun nightOffOnlyAtLiveBoundaryPlusThreeSeconds(){
        val g=MotionLogic.NightOffGate()
        assertNull(observe(g,evening.minusSeconds(1),9000))
        val plan=observe(g,evening.plusNanos(400_000_000),10400)!!
        assertEquals("2026-12-18",plan.date)
        assertEquals(evening.toInstant().toEpochMilli()+3000,plan.at)
        assertEquals(plan,observe(g,evening.plusSeconds(3),13000))
        g.finish()
        assertNull(observe(g,evening.plusSeconds(4),14000))
        assertNull(observe(g,evening.plusHours(1),3610000))
        assertNull(observe(g,evening.plusDays(1).minusSeconds(1),86409000))
        val tomorrow=observe(g,evening.plusDays(1),86410000)!!
        assertEquals("2026-12-19",tomorrow.date)
        assertEquals(evening.plusDays(1).plusSeconds(3).toInstant().toEpochMilli(),tomorrow.at)
    }
    @Test fun noLockOnInstallStaleBoundaryOrClockAndConfigChanges(){
        val g=MotionLogic.NightOffGate()
        assertNull(observe(g,evening.plusSeconds(1),10000))
        assertNull(observe(g,evening.plusSeconds(3),12000))
        g.reset()
        assertNull(observe(g,evening.minusSeconds(1),10000))
        assertNull(observe(g,evening.plusSeconds(5),16000))
        g.reset()
        observe(g,evening.minusSeconds(1),10000)
        assertNotNull(observe(g,evening,11000))
        assertNull(observe(g,evening.plusSeconds(3),11200)) // wall-clock jump, not elapsed time
        g.reset()
        observe(g,evening.minusSeconds(1),10000)
        assertNotNull(observe(g,evening,11000))
        assertNull(observe(g,evening.plusSeconds(2),13000,enabled=false))
        assertNull(observe(g,evening.plusSeconds(3),14000,enabled=true))
        g.reset()
        observe(g,evening.minusSeconds(1),10000)
        assertNotNull(observe(g,evening,11000))
        assertNull(observe(g,evening.plusSeconds(2),13000,start=22*60))
        g.reset()
        observe(g,evening.minusSeconds(1),10000)
        assertNotNull(observe(g,evening,11000))
        assertNull(g.observe(evening.plusSeconds(3),14000,true,23*60,7*60,revision=2))
        g.reset()
        observe(g,evening.minusSeconds(1),10000)
        assertNotNull(observe(g,evening,11000))
        assertNull(observe(g,evening.plusSeconds(6),17000))
    }
    @Test fun midnightBoundaryAndEqualTimes(){
        val midnight=evening.plusHours(1)
        val g=MotionLogic.NightOffGate()
        assertNull(observe(g,midnight.minusSeconds(1),10000,start=0))
        val plan=observe(g,midnight,11000,start=0)!!
        assertEquals("2026-12-19",plan.date)
        assertEquals(midnight.plusSeconds(3).toInstant().toEpochMilli(),plan.at)
        g.reset()
        assertNull(observe(g,midnight.minusSeconds(1),10000,start=0,end=0))
        assertNull(observe(g,midnight,11000,start=0,end=0))
    }
}
