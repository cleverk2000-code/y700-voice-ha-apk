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

    @Test fun ariyaHelperIsExactlyPhraseScopedAndReversible(){
        assertTrue(WakeTuning.useAriyaHelper(WakeTuning.SHERPA," 아리야 ",true))
        assertFalse(WakeTuning.useAriyaHelper(WakeTuning.SHERPA,"아리야",false))
        assertFalse(WakeTuning.useAriyaHelper(WakeTuning.NABU,"아리야",true))
        assertFalse(WakeTuning.useAriyaHelper(WakeTuning.SHERPA,"아리야 안녕",true))
    }

    @Test fun ariyaHelperRequiresTwoTicksAndClearRecentSpeech(){
        val g=AriyaWakeGate(100)
        repeat(32){g.feedEnergy(.001f)}
        repeat(5){assertFalse(g.accept(20f))}
        g.reset()
        repeat(32){g.feedEnergy(.000001f)}
        repeat(19){g.feedEnergy(.001f)}
        repeat(3){assertFalse(g.accept(8f))}
        assertTrue(g.accept(8f))
        g.reset()
        assertFalse(g.accept(8f))
        assertTrue(runCatching{AriyaWakeNetwork.decode(ByteArray(100))}.isFailure)
    }

    @Test fun ariyaHelperNeverVetoesSherpaAndFallsBackOnError(){
        class Stub(private val detectBlock:()->Boolean):LocalWakeDetector {
            var reads=0
            var resets=0
            var closed=false
            override fun detect(pcm:ShortArray):Boolean{reads++;return detectBlock()}
            override fun reset(){resets++}
            override fun close(){closed=true}
        }
        val primary=Stub{true}
        val helper=Stub{error("supplemental inference error")}
        AriyaWakeDetector(primary,helper).use{
            assertTrue(it.detect(ShortArray(320)))
            assertEquals(0,helper.reads)
            assertEquals(1,helper.resets)
        }
        val primaryOnly=Stub{false}
        val broken=Stub{error("supplemental inference error")}
        AriyaWakeDetector(primaryOnly,broken).use{
            assertFalse(it.detect(ShortArray(320)))
            assertTrue(broken.closed)
            assertFalse(it.detect(ShortArray(320)))
            assertEquals(1,broken.reads)
            assertEquals(2,primaryOnly.reads)
        }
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
