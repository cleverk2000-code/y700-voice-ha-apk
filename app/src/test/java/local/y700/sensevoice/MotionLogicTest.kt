package local.y700.sensevoice
import org.junit.Assert.*
import org.junit.Test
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
    @Test fun motionWakeDoesNotDependOnFotooOrAFrameService(){
        assertEquals(MotionLogic.Wake.WAKE_FRAME,MotionLogic.decide(true,false,false,false,false,0,3000))
        assertEquals(MotionLogic.Wake.WAKE_FRAME,MotionLogic.decide(true,false,false,false,true,0,3000))
        assertEquals(MotionLogic.Wake.NONE,MotionLogic.decide(true,false,false,true,false,1000,9000))
        assertEquals(MotionLogic.Wake.HOLD_FRAME,MotionLogic.decide(true,false,false,true,true,1000,9000))
    }
    @Test fun voiceDoesNotInterruptAnActiveFrame(){
        assertEquals(MotionLogic.Wake.HOLD_FRAME,MotionLogic.decide(true,false,true,true,true,1200,6000))
        assertEquals(MotionLogic.Wake.NONE,MotionLogic.decide(true,false,true,true,false,1200,6000))
        assertEquals(MotionLogic.Wake.NONE,MotionLogic.decide(true,true,true,true,true,1200,6000))
    }
    @Test fun nightPausesUntilMorningButManualOffAndVoiceRemainBlocked(){
        val night=MotionLogic.quiet(6*60+59,23*60,7*60)
        val morning=MotionLogic.quiet(7*60,23*60,7*60)
        assertEquals(MotionLogic.Wake.NONE,MotionLogic.decide(true,night,false,false,false,0,9000))
        assertEquals(MotionLogic.Wake.WAKE_FRAME,MotionLogic.decide(true,morning,false,false,false,0,9000))
        assertEquals(MotionLogic.Wake.NONE,MotionLogic.decide(false,morning,false,false,false,0,9000))
        assertEquals(MotionLogic.Wake.NONE,MotionLogic.decide(true,morning,true,false,false,0,9000))
        assertEquals(MotionLogic.Wake.NONE,MotionLogic.decide(true,morning,false,false,false,0,2999))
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
}
