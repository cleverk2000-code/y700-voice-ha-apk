package local.y700.sensevoice

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class FotooCountryTest {
    @Test fun realBoundaries() {
        val f=File("src/main/assets/"+FotooCountry.ASSET)
        val map=f.inputStream().use { FotooCountry.read(it) }
        assertEquals("KR",map.codeAt(37.5665,126.9780))
        assertEquals("KR",map.codeAt(35.1796,129.0756))
        assertEquals("VN",map.codeAt(12.2388,109.1730))
        assertEquals("JP",map.codeAt(35.6762,139.6503))
        assertEquals("FR",map.codeAt(48.8566,2.3522))
        assertNull(map.codeAt(0.0,-140.0))
    }
    @Test fun displayPreservesDomesticAndExistingCountry() {
        assertEquals("예시지역",FotooCountry.display("예시지역","KR"))
        assertEquals("나트랑 · 베트남",FotooCountry.display("나트랑","VN"))
        assertEquals("도쿄, 일본",FotooCountry.display("도쿄, 일본","JP"))
        assertEquals("Tokyo, Japan",FotooCountry.display("Tokyo, Japan","JP"))
        assertEquals("베트남",FotooCountry.display(null,"VN"))
        assertEquals("기존 장소",FotooCountry.display("기존 장소",null))
        assertNull(FotooCountry.display(null,"KR"))
    }
}
