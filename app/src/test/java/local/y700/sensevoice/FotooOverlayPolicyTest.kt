package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class FotooOverlayPolicyTest {
    private val fotoo="com.bo.fotoo"
    @Test fun directOptInDoesNotRequireTheAutomaticFrameService() {
        assertTrue(FotooOverlayPolicy.enabled(false,false,true))
        assertTrue(FotooOverlayPolicy.hasOwner(false,true))
        assertFalse(FotooOverlayPolicy.hasOwner(false,false))
        assertTrue(FotooOverlayPolicy.enabled(false,true,false))
        assertFalse(FotooOverlayPolicy.enabled(false,false,false))
        assertFalse(FotooOverlayPolicy.enabled(true,true,true))
    }
    @Test fun aRealFocusedNonFrameWinsOverStaleFotooState() {
        assertEquals("com.iloen.melon",FotooOverlayPolicy.foreground("com.iloen.melon",true,fotoo,fotoo))
        assertEquals(fotoo,FotooOverlayPolicy.foreground(fotoo,false,"com.iloen.melon",fotoo))
    }
    @Test fun manualLaunchCanAttachEvenWhenUsageStatsIsMissingOrLate() {
        assertEquals(fotoo,FotooOverlayPolicy.foreground(null,true,null,fotoo))
        assertEquals(fotoo,FotooOverlayPolicy.foreground(null,true,"com.zui.launcher",fotoo))
        assertEquals(fotoo,FotooOverlayPolicy.foreground(null,false,fotoo,fotoo))
        assertNull(FotooOverlayPolicy.foreground(null,false,null,fotoo))
    }
}
