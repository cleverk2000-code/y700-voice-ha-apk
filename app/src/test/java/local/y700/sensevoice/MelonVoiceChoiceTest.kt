package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class MelonVoiceChoiceTest {
    @Test fun numericAndOrdinalSelection(){
        assertEquals(0,MelonVoiceChoice.index("1번!",3))
        assertEquals(0,MelonVoiceChoice.index("첫 번째",3))
        assertEquals(1,MelonVoiceChoice.index("두 번째요",3))
        assertEquals(2,MelonVoiceChoice.index("3번으로 선택해 주세요",3))
    }
    @Test fun rejectOutOfRangeAndUnrelatedCommands(){
        for (value in listOf("0","3번","취소","1 아니면 2","2번 조명 켜","22","멜론 꺼"))
            assertNull(value,MelonVoiceChoice.index(value,2))
    }
    @Test fun ambiguousCandidatesAreVerifiedDistinctAndCapped(){
        val rows=listOf("A","B","C","D").flatMapIndexed{i,artist->
            listOf(MelonWebLogic.Track("100"+i,"Blue",artist),
                   MelonWebLogic.Track("200"+i,"Blue",artist))
        }
        val result=MelonConsensus.choose("Blue",rows)
        assertTrue(result.ambiguous)
        assertNull(result.track)
        assertEquals(listOf("1000","1001","1002"),result.choices.map{it.id})
    }
}
