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
    @Test fun hybridKeepsExistingFloatingLyricsOnMissOrError(){
        for(state in listOf(LyricLogic.LookupState.NO_SYNCED_LYRICS,LyricLogic.LookupState.HTTP_ERROR)){
            for(visible in listOf(false,true)){
                assertTrue(LyricLogic.nativeStatus(state,visible).endsWith("native visible=$visible"))
            }
        }
    }
    @Test fun metadataControlsAliasAndCreditMatching(){
        val t=LyricTrack("새벽 (Narr. 손님)","새이름（New Name）","첫 앨범",195000,"")
        val pairs=LyricLogic.searchPairs(t)
        assertTrue(pairs.contains("새벽" to "새이름"))
        assertTrue(pairs.contains("새벽" to "New Name"))
        assertEquals(2,LyricLogic.matchRank(t,t.title,"New Name",195.0))
        assertEquals(1,LyricLogic.matchRank(t,"새벽","새이름",196.0))
        assertFalse(LyricLogic.matches(t,"새벽","새이름",198.0))
        assertFalse(LyricLogic.matches(t,"새벽 (Narr. 다른사람)","새이름",195.0))
        assertFalse(LyricLogic.matches(t,"새벽 (Live)","새이름",195.0))
        assertFalse(LyricLogic.matches(t,"새벽","다른사람",195.0))
        assertFalse(LyricLogic.matches(t.copy(duration=0),"새벽","새이름",195.0))
        assertFalse(LyricLogic.searchPairs(t.copy(title="빛 (Feat. Guest)")).any{it.first=="Feat. Guest"})
        assertTrue(LyricLogic.artistNames("에이비씨").contains("ABC"))
        assertFalse(LyricLogic.artistNames("가수에이비씨").contains("ABC"))
    }
    @Test fun multiArtistAndBilingualAliasMatching(){
        val nj=LyricTrack("Ditto","뉴진스","",185000,"")
        assertTrue(LyricLogic.matches(nj,"Ditto","NewJeans",185.0))
        val collab=LyricTrack("APT.","로제 (ROSÉ), Bruno Mars","",170000,"")
        assertTrue(LyricLogic.matches(collab,"APT.","ROSÉ",170.0))
        assertTrue(LyricLogic.matches(collab,"APT.","Bruno Mars",170.0))
        assertFalse(LyricLogic.matches(collab,"APT.","Other Singer",170.0))
    }
    @Test fun interludeWindowAndExactTransitionTiming(){
        val lines=listOf(
            LyricLine(1000L,"first"),
            LyricLine(5000L,"before break"),
            LyricLine(20000L,"after break"),
            LyricLine(24000L,"ending")
        )
        assertEquals("before break",LyricLogic.windowWithInterlude(lines,9000L)[2])
        assertEquals("♪",LyricLogic.windowWithInterlude(lines,12000L)[2])
        assertEquals("before break",LyricLogic.windowWithInterlude(lines,19000L)[2])
        assertEquals("after break",LyricLogic.windowWithInterlude(lines,20000L)[2])
        assertEquals(1508L,LyricLogic.nextTransitionDelayMs(lines,9000L,1f))
        assertEquals(6508L,LyricLogic.nextTransitionDelayMs(lines,12000L,1f))
        assertEquals(1008L,LyricLogic.nextTransitionDelayMs(lines,19000L,1f))
        assertEquals(2008L,LyricLogic.nextTransitionDelayMs(lines,20000L,2f))
        assertNull(LyricLogic.nextTransitionDelayMs(lines,25000L,1f))
    }
}
