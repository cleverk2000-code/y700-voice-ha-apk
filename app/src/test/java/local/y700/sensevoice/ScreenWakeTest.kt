package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class ScreenWakeTest{
    @Test fun onlyStartWakeActivityIfNeededAndNotSecure(){
        assertTrue(ScreenWake.needsActivity(false,false,false))
        assertTrue(ScreenWake.needsActivity(false,true,false))
        assertTrue(ScreenWake.needsActivity(true,true,false))
        assertFalse(ScreenWake.needsActivity(true,false,false))
        assertFalse(ScreenWake.needsActivity(false,true,true))
        assertFalse(ScreenWake.needsActivity(true,true,true))
    }
    @Test fun boundedWakeDuration(){
        assertEquals(120000L,ScreenWake.MAX_HOLD_MS)
        assertEquals(4500L,ScreenWake.REPLY_HOLD_MS)
    }
}
