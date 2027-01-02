package local.y700.sensevoice
import org.junit.Assert.*
import org.junit.Test
import org.junit.BeforeClass
class MelonSearchLogicTest{
    companion object{ @JvmStatic @BeforeClass fun loadPronunciation(){MusicPhonetics.load{checkNotNull(MelonSearchLogicTest::class.java.getResourceAsStream("/cmudict.dict"))}} }
    @Test fun possessive(){
        assertEquals("아이유 좋은 날",MelonSearchLogic.clean("아이유의 좋은 날"))
        assertTrue(MelonSearchLogic.matches("아이유의 좋은 날","좋은 날","아이유"))
        assertFalse(MelonSearchLogic.matches("아이유의 좋은 날","좋은 날","다른 가수"))
        assertTrue(MelonSearchLogic.queries("아이유의 좋은 날").containsAll(listOf("아이유의 좋은 날","아이유 좋은 날","좋은 날","아이유")))
        assertTrue(MelonSearchLogic.queries("아이유의 좋은 날").contains("IU 좋은 날"))
        assertTrue(MelonSearchLogic.matchRank("사랑의 배터리","사랑의 배터리","홍진영")>MelonSearchLogic.matchRank("사랑의 배터리","배터리","사랑"))
    }
    @Test fun multilingualArtistAndTitle(){
        assertTrue(MelonSearchLogic.artistMatches("악뮤","AKMU (악뮤)"))
        assertTrue(MelonSearchLogic.artistMatches("악동뮤지션","AKMU"))
        assertTrue(MelonSearchLogic.artistMatches("예나","YENA (최예나)"))
        assertTrue(MelonSearchLogic.artistMatches("최예나","YENA"))
        assertFalse(MelonSearchLogic.artistMatches("예나","다른 가수"))
        assertTrue(MelonSearchLogic.matches("악뮤의 다이노소어","DINOSAUR","AKMU (악뮤)"))
        assertTrue(MelonSearchLogic.matches("악동뮤지션다이노사우어","DINOSAUR","AKMU"))
        assertTrue(MelonSearchLogic.matches("최예나 캐치캐치","Catch Catch","YENA (최예나)"))
        assertTrue(MelonSearchLogic.matches("브루노 마스 저스트더웨이유아","Just the Way You Are","Bruno Mars"))
        assertFalse(MelonSearchLogic.matches("악뮤의 다이노소어","DINOSAUR","다른 가수"))
        assertFalse(MelonSearchLogic.matches("최예나 캐치캐치","Catch Catch","다른 가수"))
        assertTrue(MelonSearchLogic.artistLookups("악뮤의 다이노소어").contains("AKMU"))
        assertTrue(MelonSearchLogic.queries("예나").contains("YENA"))
        assertTrue(MelonSearchLogic.exactTrack("DINOSAUR","AKMU (악뮤)","DINOSAUR","악동뮤지션"))
        assertFalse(MelonSearchLogic.exactTrack("DINOSAUR","AKMU","다이노소어","AKMU"))
        assertTrue(MelonSearchLogic.alternateCompatible("악뮤 다이노소어","AKMU DINOSAUR"))
        assertFalse(MelonSearchLogic.alternateCompatible("악뮤 다이노소어","아이유 좋은 날"))
        assertEquals(MusicAction.SEARCH,MusicRouter.parse("악뮤다이노소어 틀어줘")?.action)
        assertEquals(MusicAction.SEARCH,MusicRouter.parse("최예나 캐치캐치 노래 틀어줘")?.action)
        assertNull(MusicRouter.parse("거실 난방 틀어줘"))
    }
    @Test fun generalPronunciationWithoutSongList(){
        val pairs=listOf("다이노소어" to "DINOSAUR","캐치캐치" to "Catch Catch","스카이폴" to "Skyfall","유니버스" to "Universe","미드나이트" to "Midnight","파라다이스" to "Paradise")
        for((ko,en) in pairs)assertTrue("$ko / $en: "+MusicPhonetics.score(ko,en),MusicPhonetics.score(ko,en)>=76)
        assertTrue(MelonSearchLogic.matches("콜드플레이 파라다이스","Paradise","Coldplay"))
        assertTrue(MusicPhonetics.score("스카이폴","Skyfall")>=90)
        assertTrue(MusicPhonetics.score("문라이트","Moonlight")>=76)
        assertTrue(MelonSearchLogic.matchRank("악뮤 다이노소어","DINOSAUR","AKMU")>=72)
        assertTrue(MelonSearchLogic.matchRank("스팅 필즈 오브 골드","Fields of Gold","Sting")>=72)
        assertFalse(MelonSearchLogic.matches("콜드플레이 파라다이스","Paradise","다른 가수"))
        assertTrue(MusicPhonetics.score("다이노소어","Banana")<70)
        assertTrue(MelonSearchLogic.matches("스팅 필즈 오브 골드","Fields of Gold","Sting"))
        assertFalse(MelonSearchLogic.matches("스팅 필즈 오브 골드","Fields of Gold","Unrelated Artist"))
        assertEquals(0,MusicPhonetics.score("파라다이스 2","Paradise 3"))
    }
    @Test fun themeEndAcrossAlbumOrTransientState(){
        val changed=ThemeSearchLogic.trackChanged(true,"one|Album A|Song|Artist","two|Album B|Song|Artist")
        assertTrue(changed)
        assertTrue(ThemeSearchLogic.naturalEnd(177500L,180000L,2500L,true,!changed,900L,true,false))
        assertFalse(ThemeSearchLogic.naturalEnd(60000L,180000L,700L,true,!changed,900L,true,false))
        assertFalse(ThemeSearchLogic.naturalEnd(179800L,180000L,700L,true,true,179900L,false,false))
        assertFalse(ThemeSearchLogic.naturalEnd(179800L,180000L,9000L,true,false,900L,true,false))
        assertTrue(ThemeSearchLogic.naturalEnd(179800L,180000L,700L,true,true,900L,true,false))
        assertFalse(ThemeSearchLogic.trackChanged(true,"","two|Album B|Song|Artist"))
    }
    @Test fun exactPlayback(){
        assertTrue(MelonSearchLogic.exactTrack("좋은 날","아이유","좋은날","아이유"))
        assertFalse(MelonSearchLogic.exactTrack("좋은 날","아이유","좋은 날","다른 가수"))
        assertTrue(MelonSearchLogic.exactTrack("APT.","ROSÉ, Bruno Mars","APT.","로제 (ROSÉ), Bruno Mars"))
        assertTrue(MelonSearchLogic.exactTrack("APT.","ROSÉ, Bruno Mars","APT.","로제 (ROSÉ)"))
        assertTrue(MelonSearchLogic.exactTrack("에잇 (Prod.&Feat. SUGA of BTS)","아이유","에잇","IU"))
        assertFalse(MelonSearchLogic.exactTrack("에잇","아이유","에잇 (Live)","아이유"))
        assertFalse(MelonSearchLogic.exactTrack("APT.","ROSÉ, Bruno Mars","APT.","다른 가수"))
    }
    @Test fun koreanObjectParticle(){
        assertEquals("을",MelonSearchLogic.objectParticle("좋은 날"))
        assertEquals("을",MelonSearchLogic.objectParticle("밤양갱"))
        assertEquals("를",MelonSearchLogic.objectParticle("하입보이"))
        assertEquals("를",MelonSearchLogic.objectParticle("라일락 (LILAC)"))
        assertEquals("을",MelonSearchLogic.objectParticle("Seven"))
        assertEquals("를",MelonSearchLogic.objectParticle("Dynamite"))
    }
}
