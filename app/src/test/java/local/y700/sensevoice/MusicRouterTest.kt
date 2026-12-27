package local.y700.sensevoice
import org.junit.Assert.*
import org.junit.Test
class MusicRouterTest{
    @Test fun previewIsExplicitAndReadOnly(){
        assertNull(MusicRouter.previewQuery("거실 전등 틀어줘",emptyList()))
        assertNull(MusicRouter.previewQuery("아이유 좋은 날 틀어줘",emptyList()))
        assertNull(MusicRouter.previewQuery("멜론 꺼",emptyList()))
        assertEquals("아이유 좋은 날",MusicRouter.previewQuery("멜론에서 아이유 좋은 날",emptyList()))
    }
    @Test fun themeRouting(){
        assertEquals(MusicCommand(MusicAction.THEME,"분위기 좋은 음악"),MusicRouter.parse("분위기 좋은 음악 틀어줘"))
        assertEquals(MusicAction.THEME,MusicRouter.parse("재즈 틀어줘")?.action)
        assertEquals(MusicAction.THEME,MusicRouter.parse("카페 음악 틀어줘")?.action)
        assertEquals(MusicAction.THEME,MusicRouter.parse("크리스마스 음악 틀어줘")?.action)
        assertEquals(MusicAction.THEME,MusicRouter.parse("잔잔한 피아노곡 틀어줘")?.action)
        assertEquals(MusicAction.ARTIST,MusicRouter.parse("아이유 노래 틀어줘")?.action)
        assertEquals(MusicAction.SEARCH,MusicRouter.parse("아이유 밤편지 틀어줘")?.action)
        assertEquals(MusicAction.SEARCH,MusicRouter.parse("아이유 겨울잠 틀어줘")?.action)
        assertEquals(MusicAction.SEARCH,MusicRouter.parse("멜론 아이유 사랑이 잘 틀어줘")?.action)
        assertTrue(ThemeSearchLogic.isStandaloneTheme("잔잔한 피아노"))
        assertFalse(ThemeSearchLogic.isStandaloneTheme("아이유 겨울잠"))
        assertNull(MusicRouter.parse("거실 에어컨 틀어줘"))
        assertEquals(listOf("분위기 좋은 음악","분위기 좋은","분위기"),ThemeSearchLogic.queries("분위기 좋은 음악"))
        assertTrue(ThemeSearchLogic.relevant("분위기 좋은 음악","분위기 있는 카페 음악"))
        assertFalse(ThemeSearchLogic.relevant("카페 재즈","카페 발라드"))
        assertTrue(ThemeSearchLogic.relevant("잔잔한 피아노곡","잔잔한 피아노 연주"))
        assertTrue(ThemeSearchLogic.naturalEnd(179000,180000,700,true,false,0,true,false))
        assertFalse(ThemeSearchLogic.naturalEnd(30000,180000,700,true,false,0,true,false))
        assertFalse(ThemeSearchLogic.naturalEnd(179000,180000,700,false,false,0,true,false))
        val html="<a href=\"javascript:melon.link.goDjPlaylistDetail('0','Y','N','100121242');\" title=\"카페 음악 - 페이지 이동\">카페 음악</a>"
        assertEquals("100121242",MelonThemeCatalog.candidates(html).single().id)
        val row="<table><tr><td><input name='input_check' value='123456' title='곡 제목 곡 선택'></td><td><a href=\"javascript:melon.link.goSongDetail('123456');\">곡 제목</a><a href=\"javascript:melon.link.goArtistDetail('23456');\">가수</a></td></tr></table>"
        assertEquals(ThemeTrack("123456","곡 제목","가수"),MelonThemeCatalog.tracks(row).single())
    }
    @Test fun commandRouting(){
        assertEquals(MusicAction.STOP,MusicRouter.parse("노래 꺼 줘")?.action)
        assertEquals(MusicAction.PAUSE,MusicRouter.parse("노래 멈춰")?.action)
        assertEquals(MusicAction.PLAY,MusicRouter.parse("노래 다시 틀어")?.action)
        assertEquals(MusicAction.LYRICS,MusicRouter.parse("가사 보여 줘")?.action)
        assertEquals(MusicAction.LYRICS_OFF,MusicRouter.parse("가사 꺼")?.action)
        assertEquals(MusicCommand(MusicAction.SEARCH,"아이유의 좋은 날"),MusicRouter.parse("아이유의 좋은 날 틀어 줘"))
        assertEquals(MusicCommand(MusicAction.SEARCH,"아이유 밤편지"),MusicRouter.parse("아이유 밤편지 틀어 줘"))
        assertEquals(MusicCommand(MusicAction.ARTIST,"임영웅"),MusicRouter.parse("임영웅 노래 틀어 줘"))
        assertEquals(MusicAction.CHART,MusicRouter.parse("최신 인기곡 틀어 줘")?.action)
        assertNull(MusicRouter.parse("거실 불 켜"))
        assertNull(MusicRouter.parse("거실 에어컨 틀어"))
        assertNull(MusicRouter.parse("안방 난방 틀어"))
        assertNull(MusicRouter.parse("주방 환기 틀어"))
        assertNull(MusicRouter.parse("아이방 전기장판 틀어"))
        assertNull(MusicRouter.parse("연구실 조작 틀어줘",listOf("연구실")))
        assertEquals(MusicAction.STOP,MusicRouter.parse("노래 꺼 줘요")?.action)
        assertTrue(MusicRouter.isPlaying(3))
        assertFalse(MusicRouter.isPlaying(2))
        assertFalse(MusicRouter.restoresPaused(MusicAction.STOP))
        assertTrue(MusicRouter.restoresPaused(MusicAction.INFO))
    }
}
