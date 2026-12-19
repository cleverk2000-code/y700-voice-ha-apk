package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class LyricLogicTest{
    @Test fun hybridAndExternalUseSyncedLyricsButNativeDoesNot(){
        assertTrue(LyricLogic.usesLrc(LyricLogic.HYBRID))
        assertTrue(LyricLogic.usesLrc(LyricLogic.EXTERNAL))
        assertFalse(LyricLogic.usesLrc(LyricLogic.NATIVE))
        assertTrue(LyricLogic.parse("plain lyrics").isEmpty())
    }
    @Test fun parsingAndWindow(){
        val lines=LyricLogic.parse("[offset:100]\n[00:01.20]one\n[00:02.300][00:03.40]two\n[00:04]three\n[00:05.000]four")
        assertEquals(listOf(1300L,2400L,3500L,4100L,5100L),lines.map{it.time})
        assertEquals(listOf("one","two","two","three","four"),LyricLogic.window(lines,3500))
        assertEquals("",LyricLogic.window(lines,0)[2])
        assertEquals("four",LyricLogic.window(lines,7000)[2])
        assertTrue(LyricLogic.parse("plain lyrics").isEmpty())
    }
    @Test fun normalizesArtistAndTitleSpellingWithoutTrackLists(){
        val t=LyricTrack("캐치 캐치","YENA (최예나)","",180000,"")
        assertTrue(LyricLogic.matches(t,"캐치캐치","YENA",180.0))
        assertFalse(LyricLogic.matches(t,"Catch Catch","YENA",180.0))
        assertTrue(LyricLogic.matches(t,"Catch Catch (캐치 캐치)","YENA",180.0))
    }
    @Test fun metadataAndPlayback(){
        val track=LyricTrack("밤편지","아이유","앨범",240000,"1")
        assertTrue(LyricLogic.matches(track,"밤 편지","아이유",241.0))
        assertFalse(LyricLogic.matches(track,"밤편지","다른 가수",240.0))
        assertFalse(LyricLogic.matches(track,"밤편지","아이유",220.0))
        assertEquals(12000L,LyricLogic.position(10000,1000,3000,1f,240000))
        assertEquals(240000L,LyricLogic.position(239000,1000,3000,1f,240000))
    }
    @Test fun distinguishesMissingFromWaitingAndError(){
        assertEquals("lookup pending; native visible=false",LyricLogic.nativeStatus(LyricLogic.LookupState.WAITING,false))
        assertEquals("no matching synced lyrics; native visible=true",LyricLogic.nativeStatus(LyricLogic.LookupState.NO_SYNCED_LYRICS,true))
        assertEquals("lookup error; native visible=false",LyricLogic.nativeStatus(LyricLogic.LookupState.HTTP_ERROR,false))
    }
    @Test fun acceptsBilingualProviderMetadataWithArtistAndDuration(){
        val night=LyricTrack("밤편지","아이유","Palette",253000,"")
        assertTrue(LyricLogic.matches(night,"Through the Night (밤편지)","IU (아이유)",254.0))
        val day=LyricTrack("좋은 날","아이유","REAL",233000,"")
        assertTrue(LyricLogic.matches(day,"Good day (좋은 날)","IU",235.56))
        val unfamiliar=LyricTrack("별의 정원 (Garden of Stars)","새 가수","",185000,"")
        assertTrue(LyricLogic.matches(unfamiliar,"Garden of Stars","새 가수",185.0))
        assertTrue(LyricLogic.matches(unfamiliar,"별의 정원","새 가수",185.0))
        assertTrue(LyricLogic.searchPairs(unfamiliar).contains("Garden of Stars" to "새 가수"))
        assertTrue(LyricLogic.matches(unfamiliar,"Garden of Stars（별의 정원）","새 가수",185.0))
        assertFalse(LyricLogic.matches(unfamiliar,"Another Garden (별의 정원)","새 가수",185.0))
    }
    @Test fun rejectsDifferentVersionsAndUnverifiedTranslations(){
        val night=LyricTrack("밤편지","아이유","Palette",253000,"")
        assertFalse(LyricLogic.matches(night,"Through the Night","IU",253.0))
        assertFalse(LyricLogic.matches(night,"밤편지 (Live)","IU",253.0))
        assertFalse(LyricLogic.matches(night,"Through the Night (밤편지) - Acoustic","IU",253.0))
        assertFalse(LyricLogic.matches(night,"Through the Night (밤편지)","IU",261.0))
        assertFalse(LyricLogic.matches(night,"Through the Night (밤편지)","IU",Double.NaN))
        assertFalse(LyricLogic.matches(night.copy(duration=0),"Through the Night (밤편지)","IU",253.0))
        assertTrue(LyricLogic.matches(night.copy(duration=0),"밤편지","아이유",0.0))
        assertFalse(LyricLogic.matches(night,"Through the Night (밤편지)","Other Artist",253.0))
        assertFalse(LyricLogic.matches(night.copy(title="밤편지 (Live)"),"Through the Night","IU",253.0))
        assertEquals(2,LyricLogic.matchRank(night,"밤 편지","IU",253.0))
        assertEquals(1,LyricLogic.matchRank(night,"Through the Night (밤편지)","IU",253.0))
    }
    @Test fun melonSmallCardReadsOnlyVerifiedPublicLyricMarkup(){
        val t=LyricTrack("예시곡","예시가수 (Sample)","",180000,"8123456")
        val html="""<div class="d-plyscheme-info" d-title="예시곡 (Narr. 참여자)" d-writer="예시가수"></div>
          <div class="lyrics__content">첫 번째<br>두 번째<span hidden>감춤</span><p>세 번째 &amp; 끝</p>
          <script>ignored</script></div><div>메뉴</div>"""
        assertEquals(listOf("첫 번째","두 번째","세 번째 & 끝"),MelonSmallLyrics.parse(html,t))
        assertTrue(MelonSmallLyrics.parse(html,t.copy(artist="다른가수")).isEmpty())
        assertTrue(MelonSmallLyrics.parse(html,t.copy(title="예시곡 (Live)")).isEmpty())
        assertTrue(MelonSmallLyrics.parse(html.replace("두 번째","등록된 가사가 없습니다"),t).isEmpty())
        assertTrue(MelonSmallLyrics.parse(html.replace("lyrics__content"," 다른요소 "),t).isEmpty())
    }
    @Test fun melonSmallCardUsesNumericMediaIdOrRecentVerifiedTrack(){
        val track=LyricTrack("하나","가수","",180000,"not-an-id")
        MelonSmallLyrics.remember("87654321","하나","가수",10)
        assertEquals("87654321",MelonSmallLyrics.songId(track,11))
        assertEquals("123456",MelonSmallLyrics.songId(track.copy(id="123456"),11))
        assertNull(MelonSmallLyrics.songId(track.copy(title="다른 곡"),11))
        assertNull(MelonSmallLyrics.songId(track,900_011))
    }
}
