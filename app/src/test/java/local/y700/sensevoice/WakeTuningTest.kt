package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class WakeTuningTest {
    @Test fun safetyAndSensitivity(){
        assertEquals(1f,WakeTuning.gain(0),0.0001f)
        assertEquals(32767,WakeTuning.sample(20000,WakeTuning.gain(12)).toInt())
        assertEquals(-32768,WakeTuning.sample((-20000).toShort(),WakeTuning.gain(12)).toInt())
        assertNull(WakeTuning.phrase("아리야 #0.01"))
        assertNull(WakeTuning.phrase("아리"))
        assertEquals("아리야 안녕",WakeTuning.phrase(" 아리야  안녕 "))
        assertTrue(WakeTuning.sherpaThreshold(75)<WakeTuning.sherpaThreshold(25))
        assertTrue(WakeTuning.nabuThreshold(75)<WakeTuning.nabuThreshold(25))
        assertEquals(0.60f,WakeTuning.sherpaThreshold(50),0.001f)
    }

    @Test fun generatedModelVocabularyMatchesDefaultPhrase(){
        val files=listOf(File("src/main/assets/wake-ko/pieces.tsv"),File("app/src/main/assets/wake-ko/pieces.tsv"))
        val vocab=files.first{it.isFile}
        vocab.bufferedReader().use{
            val tokenizer=HangulWakeTokens(it.lineSequence())
            assertEquals(listOf("▁아","리","야"),tokenizer.encode("아리야"))
            assertEquals(listOf("▁오","케","이","▁나","부"),tokenizer.encode("오케이 나부"))
        }
    }
}
