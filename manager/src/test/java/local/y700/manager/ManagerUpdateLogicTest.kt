package local.y700.manager

import org.junit.Assert.*
import org.junit.Test

class ManagerUpdateLogicTest {
    @Test fun installModePrefersDeviceOwnerThenStoreSilentThenManual() {
        assertEquals("device_owner", ManagerUpdateLogic.installMode(deviceOwner = true, sdkInt = 28, installerMatches = false))
        assertEquals("device_owner", ManagerUpdateLogic.installMode(deviceOwner = true, sdkInt = 34, installerMatches = true))
        assertEquals("store_silent", ManagerUpdateLogic.installMode(deviceOwner = false, sdkInt = 31, installerMatches = true))
        assertEquals("manual", ManagerUpdateLogic.installMode(deviceOwner = false, sdkInt = 30, installerMatches = true))
        assertEquals("manual", ManagerUpdateLogic.installMode(deviceOwner = false, sdkInt = 35, installerMatches = false))
        assertTrue(ManagerUpdateLogic.shouldAutoCommit(true, 29, false))
        assertTrue(ManagerUpdateLogic.shouldAutoCommit(false, 34, true))
        assertFalse(ManagerUpdateLogic.shouldAutoCommit(false, 34, false))
    }

    @Test fun accessibilityGuardMergesSafelyWithoutDuplicatingOrCorrupting() {
        val fotoo = ManagerUpdateLogic.FOTOO_COMPONENT
        assertFalse(ManagerUpdateLogic.hasAccessibilityComponent(null))
        assertFalse(ManagerUpdateLogic.hasAccessibilityComponent("null"))
        assertFalse(ManagerUpdateLogic.hasAccessibilityComponent(""))
        assertTrue(ManagerUpdateLogic.hasAccessibilityComponent(fotoo))
        assertTrue(ManagerUpdateLogic.hasAccessibilityComponent("com.other/.Svc:$fotoo"))

        assertEquals(fotoo, ManagerUpdateLogic.mergeAccessibilityService(null))
        assertEquals(fotoo, ManagerUpdateLogic.mergeAccessibilityService("null"))
        assertEquals("com.other/.Svc:$fotoo", ManagerUpdateLogic.mergeAccessibilityService("com.other/.Svc"))
        assertNull(ManagerUpdateLogic.mergeAccessibilityService(fotoo))
        assertNull(ManagerUpdateLogic.mergeAccessibilityService("com.other/.Svc:$fotoo"))
        assertNull(ManagerUpdateLogic.mergeAccessibilityService("bad;injection"))
    }
}
