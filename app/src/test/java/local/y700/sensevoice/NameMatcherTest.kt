package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class NameMatcherTest{
    private val targets=listOf(NamedTarget("climate.a","가온이방 난방","climate"),NamedTarget("climate.b","다온이방 난방","climate"),NamedTarget("climate.c","메인 침실 난방","climate"),NamedTarget("fan.a","거실 공기청정기","fan"),NamedTarget("area:a","가온이방","area"),NamedTarget("area:b","다온이방","area"),NamedTarget("light.1","주방 전등 1","light"),NamedTarget("light.2","주방 전등 2","light"))
    @Test fun spacingPreserved(){
        assertEquals("가온이방 난방 켜",NameMatcher.choices("가온이 방 난방 켜",targets,95).single().command)
        assertEquals("메인 침실 난방 꺼",NameMatcher.choices("메인침실 난방 꺼",targets,95).single().command)
        assertEquals("거실 공기청정기 켜",NameMatcher.choices("거실 공기 청정기 켜",targets,95).single().command)
        assertEquals("다온이방 불 꺼",NameMatcher.choices("다온이 방 불 꺼",targets,95).single().command)
    }
    @Test fun thresholdAndNumbers(){
        assertEquals("가온이방 난방 켜",NameMatcher.choices("가온이빵 난방 켜",targets,80).single().command)
        assertTrue(NameMatcher.choices("가온이빵 난방 켜",targets,90).isEmpty())
        assertEquals("가온이방 난방 23.5도로 설정해 줘",NameMatcher.choices("가온이 방 난방 23.5도로 설정해 줘",targets,95).single().command)
        assertTrue(NameMatcher.choices("주방 전등 3 켜",targets,70).isEmpty())
        assertTrue(NameMatcher.choices("모든 조명 꺼",targets,95).isEmpty())
    }
    @Test fun numberedSiblingsAndReply(){
        val c=NameMatcher.choices("주방 전등 켜",targets,95)
        assertEquals(listOf("주방 전등 1","주방 전등 2"),c.map{it.target.name})
        assertEquals("가온이방 난방을 켰습니다.",NameMatcher.canonicalReply("가온이 방 난방을 켰습니다.","가온이방 난방"))
        assertEquals("메인 침실 난방을 켰습니다.",NameMatcher.canonicalReply("메인침실난방을 켰습니다.","메인 침실 난방"))
    }
    @Test fun disambiguation(){
        val c=NameMatcher.choices("안방 조명 켜",listOf(NamedTarget("light.a","안방 조명","light"),NamedTarget("light.b","안방조명","light")),95)
        assertEquals(2,c.size)
        assertEquals(0,NameMatcher.selection("에이 번",c))
        assertEquals(1,NameMatcher.selection("두 번째",c))
        assertNull(NameMatcher.selection("아무거나",c))
        assertNull(NameMatcher.selection("취소",c))
    }
}
