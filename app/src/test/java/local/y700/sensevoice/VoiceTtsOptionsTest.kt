package local.y700.sensevoice

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceTtsOptionsTest {
    @Test fun mixedPronunciationAndWave() { SpeechPartsCheck.main(emptyArray<String>()) }
    @Test fun choosesEnglishOnlyForLatinWithoutHangul() {
        assertEquals("en", VoiceTtsOptions.language("Glimmer."))
        assertEquals("en", VoiceTtsOptions.language("I saw a glimmer of light."))
        assertEquals("ko", VoiceTtsOptions.language("Glimmer는 희미하게 반짝이는 빛이에요."))
        assertEquals("ko", VoiceTtsOptions.language("23도입니다."))
    }
    @Test fun supertonicSpeakerChoicesAreComplete() {
        assertEquals(listOf("F1","F2","F3","F4","F5","M1","M2","M3","M4","M5"),VoiceTtsOptions.speakers)
    }
}
