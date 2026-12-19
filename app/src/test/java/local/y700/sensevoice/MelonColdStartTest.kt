package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class MelonColdStartTest {
    @Test fun acceptsOnlyPositiveNumericTrackIds(){
        assertEquals("melonapp://play?ctype=1&menuid=0&cid=3051244",MelonColdStart.trackUri("3051244"))
        listOf("", "0", "0001", "1&unsafe=true", "-1", " 1", "๑", "1234567890123").forEach{
            assertNull(MelonColdStart.trackUri(it))
        }
    }
    @Test fun restoresOnlyWhenColdRequestStartedInFotooAndMelonStillOwnsScreen(){
        assertTrue(MelonColdStart.shouldRestoreFrame(true,true))
        assertFalse(MelonColdStart.shouldRestoreFrame(false,true))
        assertFalse(MelonColdStart.shouldRestoreFrame(true,false))
    }
    @Test fun waitsForConfirmedMatchingPlayingSessionAndAdvancingPosition(){
        val proof=MelonColdStart.Proof()
        assertFalse(proof.observe("one",true,0,1f,1000,1000,1000))
        assertFalse(proof.observe("one",true,0,1f,1000,1000,1250))
        assertTrue(proof.observe("one",true,0,1f,1000,1000,1400))
    }
    @Test fun pausesUnmatchedOldAndReplacedSessionsDoNotConfirm(){
        val proof=MelonColdStart.Proof()
        assertFalse(proof.observe("one",true,0,1f,500,1000,1000))
        assertFalse(proof.observe("one",true,0,1f,1000,1000,1050))
        assertFalse(proof.observe("one",false,0,1f,1000,1000,1500))
        assertFalse(proof.observe("one",true,20,0f,1000,1000,1550))
        assertFalse(proof.observe("two",true,20,1f,1500,1000,1600))
        assertFalse(proof.observe("three",true,20,1f,1700,1000,1900))
    }
}
