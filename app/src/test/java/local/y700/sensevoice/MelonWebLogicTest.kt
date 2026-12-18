package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class MelonWebLogicTest {
    @Test fun extractsOnlyOneOfficialMelonSongId(){
        assertEquals("602862199",MelonWebLogic.idFromUrl("https://www.melon.com/song/detail.htm?snsGate=Y&songId=602862199&subType="))
        listOf("https://melon.com.example.org/song/detail.htm?songId=602862199",
            "https://www.melon.com/index.htm?songId=602862199",
            "https://www.melon.com/song/detail.htm?songId=602862199&songId=111",
            "http://www.melon.com/song/detail.htm?songId=602862199",
            "https://other@www.melon.com/song/detail.htm?songId=602862199").forEach{assertNull(MelonWebLogic.idFromUrl(it))}
    }
    @Test fun narrowsToArtistAndCanonicalSpellingRatherThanCover(){
        val q="소연의 퇴사할게요"
        assertEquals("소연 퇴사할게요",MelonWebLogic.lookupText("  소연의   퇴사할게요 "))
        assertEquals("소연 퇴사할게여",MelonWebLogic.lookupText("소연의 퇴사할게여"))
        assertEquals("Coldplay Paradise",MelonWebLogic.lookupText("Coldplay의 Paradise"))
        assertFalse(MelonWebLogic.matches(q,"퇴사할게여 (Narr. 기안84)","소연 (SOYEON)"))
        assertTrue(MelonWebLogic.matches("소연의 퇴사할게여","퇴사할게여 (Narr. 기안84)","소연 (SOYEON)"))
        assertFalse(MelonWebLogic.matches(q,"퇴사할게여","Shin Giwon"))
        assertTrue(MelonWebLogic.matches("Queen Bohemian Rhapsody","Bohemian Rhapsody","Queen"))
    }
    @Test fun requiresCorrectArtistWhenGivenAndAllowsExactUnqualifiedTitle(){
        val q=MusicRouter.parse("멜론에서 소연의 퇴사할게요 틀어 줘")!!
        assertEquals(MusicAction.SEARCH,q.action)
        assertEquals("소연의 퇴사할게요",q.query)
        assertFalse(MelonWebLogic.matchesLookup(q.query,"퇴사할게여 (Narr. 기안84)","소연 (SOYEON)"))
        assertTrue(MelonWebLogic.matchesLookup(q.query,"퇴사할게요 (Narr. 기안84)","소연 (SOYEON)"))
        assertFalse(MelonWebLogic.matchesLookup(q.query,"퇴사할게요 (Narr. 기안84)","다른 가수"))
        val title=MusicRouter.parse("멜론에서 퇴사할게요 틀어 줘")!!.query
        assertEquals("퇴사할게요",title)
        assertFalse(MelonWebLogic.matchesLookup(title,"퇴사할게여 (Narr. 기안84)","소연 (SOYEON)"))
        assertTrue(MelonWebLogic.matchesLookup(title,"퇴사할게요 (Narr. 기안84)","소연 (SOYEON)"))
        assertFalse(MelonWebLogic.matchesLookup(title,"퇴사할게요 리믹스","소연 (SOYEON)"))
    }
    @Test fun kakaoNearRequiresKnownArtistAndAtMostOneTitleEdit(){
        val right=MelonWebLogic.Track("602862199","퇴사할게여 (Narr. 기안84)","소연 (SOYEON)")
        assertEquals(listOf(right),MelonWebLogic.kakaoNearCandidates("소연의 퇴사할게요.",listOf(right)))
        assertEquals(listOf(right),MelonWebLogic.kakaoNearCandidates("소연 퇴사할게요",listOf(right,right)))
        assertTrue(MelonWebLogic.kakaoNearCandidates("퇴사할게요",listOf(right)).isEmpty())
        assertTrue(MelonWebLogic.kakaoNearCandidates("다른 가수의 퇴사할게요",listOf(right)).isEmpty())
        assertTrue(MelonWebLogic.kakaoNearCandidates("소연의 퇴직할래요",listOf(right)).isEmpty())
        assertTrue(MelonWebLogic.kakaoNearCandidates("소연의 좋은사람",listOf(right.copy(title="좋은바람"))).isEmpty())
        assertTrue(MelonWebLogic.kakaoNearCandidates("소연의 퇴사할게여",listOf(right)).isEmpty())
        val competing=right.copy(id="777777",title="퇴근할게요")
        assertEquals(2,MelonWebLogic.kakaoNearCandidates("소연의 퇴사할게요",listOf(right,competing)).size)
    }
    @Test fun kakaoNearAllowsOneInsertionOrDeletionButNotAWordSwap(){
        val song=MelonWebLogic.Track("777777","abcdefgh","Artist")
        val variants=listOf("abcdefg","abcdefghi","abcxefgh")
        for(v in variants)assertEquals(listOf(song),MelonWebLogic.kakaoNearCandidates("Artist의 "+v,listOf(song)))
        assertTrue(MelonWebLogic.kakaoNearCandidates("Artist의 abcdexx",listOf(song)).isEmpty())
    }
    @Test fun pronunciationExceptionStillAllowsKakaoFallback(){
        val events=mutableListOf<String>()
        val result=MelonWebLogic.firstAvailable<String>({stage,error->events.add(stage+":"+error.javaClass.simpleName)},
            "pronunciation" to { events.add("attempt_pronunciation");throw IllegalStateException("test") },
            "kakao" to { events.add("attempt_kakao");"602862199" })
        assertEquals("602862199",result)
        assertEquals(listOf("attempt_pronunciation","pronunciation:IllegalStateException","attempt_kakao"),events)
    }
    @Test fun verifiedPrimaryResultSkipsExternalLookup(){
        val result=MelonWebLogic.firstAvailable<String>({_,_->fail("Unexpected error")},
            "pronunciation" to {"602862199"},"kakao" to {error("Must not run")})
        assertEquals("602862199",result)
    }
    @Test fun rejectsWrongCanonicalPageAndExtractsCleanMetadata(){
        val sample="""<meta property="og:url" content="http://www.melon.com/song/detail.htm?songId=602862199" />
        <div class="entry"><div class="song_name"><strong class="none">곡명</strong>퇴사할게여 (Narr. 기안84)</div>
        <div class="artist"><a>소연 (SOYEON)</a></div></div>"""
        assertNull(MelonWebLogic.metadata("123",sample))
        val m=MelonWebLogic.metadata("602862199",sample)!!
        assertEquals("퇴사할게여 (Narr. 기안84)",m.title)
        assertEquals("소연 (SOYEON)",m.artist)
        assertNotNull(MelonWebLogic.verifiedHint(MelonWebLogic.Hit("https://music.bugs.co.kr/track/6506236","퇴사할게여/소연 - 벅스")))
        assertNull(MelonWebLogic.verifiedHint(MelonWebLogic.Hit("https://evil.example/track/6506236","퇴사할게여/소연 - 벅스")))
    }
}
