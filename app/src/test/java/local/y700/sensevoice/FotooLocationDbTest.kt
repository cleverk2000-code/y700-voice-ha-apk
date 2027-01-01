package local.y700.sensevoice

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FotooLocationDbTest {
    @Test fun recognizesActualKoreanFormatsAndKeepsExactMinute() {
        assertEquals(Instant.parse("2018-06-30T04:15:00Z").epochSecond, FotooLocationDb.minuteOf("2018. 6. 30. (토), 1:15 PM"))
        assertEquals(Instant.parse("2022-06-12T04:43:00Z").epochSecond, FotooLocationDb.minuteOf("2022. 6. 12. 일요일, 1:43 PM"))
        assertEquals(Instant.parse("2026-12-13T04:50:00Z").epochSecond, FotooLocationDb.minuteOf("2026년 12월 13일 (일), 1:50 PM"))
    }
    @Test fun midnightAndNoonRemainDifferent() {
        assertEquals(Instant.parse("2026-12-12T15:01:00Z").epochSecond, FotooLocationDb.minuteOf("2026년 12월 13일 (일) 오전 12:01"))
        assertEquals(Instant.parse("2026-12-13T03:01:00Z").epochSecond, FotooLocationDb.minuteOf("2026년 12월 13일 (일) 오후 12:01"))
        assertEquals(Instant.parse("2026-12-13T11:00:00Z").epochSecond, FotooLocationDb.minuteOf("2026-12-13 20:00"))
    }
    @Test fun refusesUnknownOrMisleadingStrings() {
        assertNull(FotooLocationDb.minuteOf("2026. 12. 13."))
        assertNull(FotooLocationDb.minuteOf("2026. 2. 30., 1:05 PM"))
        assertNull(FotooLocationDb.minuteOf("2026. 12. 13., 13:05 PM"))
        assertNull(FotooLocationDb.minuteOf("now 2026. 12. 13., 1:05 PM"))
    }
    @Test fun findsClosestNamedMinuteWithinSelectedRange() {
        val t=1700000040L
        fun point(delta:Int,name:String?,n:Int=1)=FotooLocationDb.MinutePlace(t+delta*60L,name,n)
        fun match(m:Int,vararg rows:FotooLocationDb.MinutePlace)=FotooLocationDb.choosePlace(t,m,rows.toList())
        assertEquals("정확",match(10,point(-1,"왼쪽"),point(0,"정확"),point(1,"오른쪽")))
        assertNull(match(0,point(1,"인근")))
        assertEquals("10분",match(10,point(10,"10분"),point(-11,"범위밖")))
        assertNull(match(10,point(11,"범위밖")))
        assertEquals("30분",match(30,point(-30,"30분")))
        assertEquals("더 가까움",match(30,point(-20,"먼곳"),point(2,"더 가까움")))
        assertEquals("같은곳",match(10,point(-4,"같은곳"),point(4,"같은곳")))
        assertNull(match(10,point(-4,"다른곳A"),point(4,"다른곳B")))
        assertNull(match(10,point(0,null,2),point(2,"다른곳")))
        assertNull(match(10,point(-4,null,2),point(4,"단일")))
    }
    @Test fun localGeofencesHandleLongitudeWrapAndMeterDistance() {
        assertEquals(0.0,FotooLocationDb.distance(0,0,0,0),0.0)
        assertTrue(FotooLocationDb.distance(0,179999990,0,-179999990)<3)
        assertTrue(FotooLocationDb.distance(37000000,127000000,37003000,127000000)>300)
        assertEquals(1000,FotooLocationDb.MAX_RADIUS_M)
        assertTrue(FotooLocationDb.distance(37000000,127000000,37000000+FotooLocationDb.LAT_WINDOW_E6,127000000)>FotooLocationDb.MAX_RADIUS_M)
    }
    @Test fun overseasTimezoneOffsetChecksLongitudeAndShift() {
        val kst = FotooLocationDb.minuteOf("2024. 7. 15. (월), 2:00 PM")!!
        // Vietnam UTC+7 local 14:00 is 07:00 UTC (+2h from KST-interpreted 05:00 UTC).
        assertEquals(Instant.parse("2024-07-15T07:00:00Z").epochSecond, FotooLocationDb.shiftedMinuteForOffset(kst, 420))
        assertTrue(FotooLocationDb.longitudeMatchesOffset(109.1730, 420)) // Vietnam UTC+7
        assertTrue(FotooLocationDb.longitudeMatchesOffset(2.3522, 120))   // Paris CEST UTC+2
        assertTrue(FotooLocationDb.longitudeMatchesOffset(-122.4194, -420)) // San Francisco PDT UTC-7
        assertTrue(FotooLocationDb.longitudeMatchesOffset(174.7633, 780)) // New Zealand NZDT UTC+13 wrap
        assertTrue(!FotooLocationDb.longitudeMatchesOffset(109.1730, 60)) // Vietnam does not match UTC+1
        assertTrue(!FotooLocationDb.longitudeMatchesOffset(127.0, -480))  // Korea does not match UTC-8
    }
    @Test fun offlineKoreaPlaceResolvesUnlabeledCoordinatesAndDistrictBorders() {
        assertEquals("서울 강남구", FotooKoreaPlace.nameAt(37.5172, 127.0473))
        assertEquals("경기 성남시", FotooKoreaPlace.nameAt(37.4200, 127.1267))
        assertEquals("부산 해운대구", FotooKoreaPlace.nameAt(35.1631, 129.1636))
        assertEquals("제주 제주시", FotooKoreaPlace.nameAt(33.4996, 126.5312))
        // Two points straddling a Seoul district border fall back to shared province instead of hiding.
        assertEquals("서울특별시", FotooKoreaPlace.resolve(listOf(37517200L to 127047300L, 37483700L to 127032400L)))
        // Conflicting provinces remain suppressed.
        assertNull(FotooKoreaPlace.resolve(listOf(37517200L to 127047300L, 35163100L to 129163600L)))
        // Overseas coordinates are never labeled as Korea.
        assertNull(FotooKoreaPlace.nameAt(35.6762, 139.6503))
        assertNull(FotooKoreaPlace.nameAt(12.2388, 109.1730))
    }
}
