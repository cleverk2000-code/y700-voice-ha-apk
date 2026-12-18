package local.y700.sensevoice

import org.junit.Assert.assertEquals
import org.junit.Test

class MasterPauseTest {
    @Test fun resumeDoesNotTurnOnFeaturesThatWereDisabled() {
        assertEquals(MasterPause.Features(false,false,false),MasterPause.resumePlan(false,false,false,false))
        assertEquals(MasterPause.Features(true,false,false),MasterPause.resumePlan(true,false,false,false))
        assertEquals(MasterPause.Features(false,true,false),MasterPause.resumePlan(false,true,false,false))
        assertEquals(MasterPause.Features(false,false,true),MasterPause.resumePlan(false,false,true,false))
    }
    @Test fun aPreviouslySelectedSideKeyNeverStartsTheAlwaysListeningMicrophone() {
        assertEquals(MasterPause.Features(true,true,false),MasterPause.resumePlan(true,true,true,true))
        assertEquals(MasterPause.Features(true,true,true),MasterPause.resumePlan(true,true,true,false))
    }
}
