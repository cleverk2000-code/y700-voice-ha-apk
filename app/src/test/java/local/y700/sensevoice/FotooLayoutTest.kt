package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class FotooLayoutTest {
    @Test fun flatMediaRailFollowsCalendarExactly() {
        for ((w,h) in listOf(1280 to 800,1600 to 1000,2400 to 1500,2560 to 1600,2560 to 1440)) {
            val active = FotooLayout.rail(w,h,true)
            val hidden = FotooLayout.rail(w,h,false)
            assertEquals((FotooLayout.CALENDAR_LEFT*w/FotooLayout.BASE).roundToInt(),active.left)
            assertEquals((FotooLayout.CALENDAR_RIGHT*w/FotooLayout.BASE).roundToInt(),active.left+active.width)
            assertEquals(active.width,hidden.width)
            assertEquals(active.left,hidden.left)
            assertEquals(active.top,hidden.lyricsTop)
            assertTrue(active.lyricsTop>active.top+active.musicHeight)
            assertTrue(active.lyricsHeight>0)
            assertTrue(active.lyricsTop+active.lyricsHeight<h-(324*w/1600))
        }
    }

    @Test fun fiveRowsFitTheTallerRailAndKeepTheCurrentLineCentered() {
        val rail=FotooLayout.rail(1600,1000,true)
        assertEquals(350,rail.lyricsHeight)
        assertEquals(5,FotooLayout.LYRIC_SLOTS)
        val w=FotooLayout.lyricSlotWeights
        assertEquals(5,w.size)
        assertEquals(w,w.reversed())
        assertEquals(1f,w.sum(),0.001f)
        assertTrue(w[FotooLayout.CURRENT_LYRIC_SLOT]>w[0])
        assertTrue(rail.lyricsTop+rail.lyricsHeight<=1000-324-18)
        val responsive=FotooLayout.rail(2560,1280,true)
        assertTrue(responsive.lyricsHeight in 1 until 560)
        assertTrue(responsive.lyricsTop+responsive.lyricsHeight<=1280-((324+18)*2560f/1600f).roundToInt())
    }

    @Test fun shortViewportNeverUsesCalendarSpace() {
        assertEquals(0, FotooLayout.rail(1600,470,true).lyricsHeight)
    }

    @Test fun dateCaptionStaysJustAboveDateWithoutOverlappingIt() {
        assertEquals(24f, FotooLayout.placeSizePx(36f),0.001f)
        assertEquals(68,FotooLayout.placeTopPx(100,29,3))
        assertNull(FotooLayout.placeTopPx(12,29,3))
    }
}
