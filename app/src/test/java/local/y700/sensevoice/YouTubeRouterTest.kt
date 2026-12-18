package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class YouTubeRouterTest {
    @Test fun explicitlyRoutesVideoAndKeepsOtherCommands(){
        assertEquals(YouTubeCommand(YouTubeAction.PLAY,"캐치캐치"),YouTubeRouter.parse("유튜브에서 캐치캐치 틀어줘"))
        assertEquals(YouTubeCommand(YouTubeAction.SEARCH,"고양이 영상"),YouTubeRouter.parse("유튜브에서 고양이 영상 검색해 주세요"))
        assertEquals(YouTubeCommand(YouTubeAction.PLAY,"캐치캐치"),YouTubeRouter.parse("Morphe에서 캐치캐치 재생해"))
        assertEquals(YouTubeCommand(YouTubeAction.STOP),YouTubeRouter.parse("유튜브 꺼줘"))
        assertEquals(YouTubeCommand(YouTubeAction.PAUSE),YouTubeRouter.parse("유튜브 일시정지"))
        assertEquals(YouTubeCommand(YouTubeAction.RESUME),YouTubeRouter.parse("유튜브 다시 틀어줘"))
        assertNull(YouTubeRouter.parse("멜론에서 캐치캐치 틀어줘"))
        assertNull(YouTubeRouter.parse("거실 전등 꺼줘"))
        assertNull(YouTubeRouter.parse("캐치캐치 틀어줘"))
        assertEquals(YouTubeCommand(YouTubeAction.OPEN),YouTubeRouter.parse("유튜브에서"))
    }
    @Test fun returnOnlyWhenVideoWasStartedFromFrame(){
        assertTrue(VideoReturn.shouldReturn(true,true,true))
        assertFalse(VideoReturn.shouldReturn(true,false,true))
        assertFalse(VideoReturn.shouldReturn(false,true,true))
        assertFalse(VideoReturn.shouldReturn(true,true,false))
    }
    @Test fun titleMatchRequiresActualText(){
        assertTrue(YouTubeRouter.matches("캐치캐치","캐치 캐치 (Official MV)"))
        assertFalse(YouTubeRouter.matches("캐치캐치","완전히 다른 제목"))
        assertFalse(YouTubeRouter.matches("","캐치캐치"))
    }
}
