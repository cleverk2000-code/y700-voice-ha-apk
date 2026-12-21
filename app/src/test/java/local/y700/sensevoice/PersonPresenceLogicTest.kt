package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class PersonPresenceLogicTest {
    @Test fun existingRulesStillHandleScreenOffAndOptOut(){
        assertTrue(PersonPresenceLogic.legacyHandlesMotion(true,false))
        assertTrue(PersonPresenceLogic.legacyHandlesMotion(false,true))
        assertFalse(PersonPresenceLogic.legacyHandlesMotion(true,true))
        assertTrue(PersonPresenceLogic.DEFAULT_ENABLED)
    }
    @Test fun personCanOnlyRenewExistingFrame(){
        fun hold(score:Float=.85f, age:Long=50, enabled:Boolean=true, on:Boolean=true, frame:Boolean=true,
                 quiet:Boolean=false,busy:Boolean=false)=PersonPresenceLogic.mayHold(score,age,enabled,on,frame,quiet,busy)
        assertTrue(hold())
        assertFalse(hold(on=false))
        assertFalse(hold(frame=false))
        assertFalse(hold(enabled=false))
        assertFalse(hold(quiet=true))
        assertFalse(hold(busy=true))
        assertFalse(hold(score=.5f))
        assertFalse(hold(score=Float.NaN))
        assertFalse(hold(age=2500))
    }
    @Test fun greyRotationMapsCorners(){
        assertEquals(0,PersonPresenceLogic.grayIndex(.05,.05,4,3,0))
        assertEquals(8,PersonPresenceLogic.grayIndex(.05,.05,4,3,90))
        assertEquals(11,PersonPresenceLogic.grayIndex(.05,.05,4,3,180))
        assertEquals(3,PersonPresenceLogic.grayIndex(.05,.05,4,3,270))
        assertEquals(0,PersonPresenceLogic.uprightRotation(90,90,false))
        assertEquals(180,PersonPresenceLogic.uprightRotation(90,90,true))
    }
}
