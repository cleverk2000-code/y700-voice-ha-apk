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

    @Test fun hybridCoverKeepsRailWhenNativeAlreadyFits() {
        val rail=FotooLayout.rail(1600,1000,true)
        val normal=FotooLayout.coverRail(1600,1000,rail,null)
        val n=FotooLayout.Box(normal.left+10,normal.top+10,normal.right-10,normal.bottom-10)
        assertEquals(normal,FotooLayout.coverRail(1600,1000,rail,n))
    }
    @Test fun movedNativeWindowIsFullyCoveredAndNeverExceedsDisplay() {
        val r=FotooLayout.rail(2560,1600,true)
        val n=FotooLayout.Box(4,5,500,330)
        val mask=FotooLayout.coverRail(2560,1600,r,n)
        assertTrue(mask.contains(n))
        assertTrue(mask.width>=r.width&&mask.height>=r.lyricsHeight)
        assertTrue(mask.left>=0&&mask.top>=0&&mask.right<=2560&&mask.bottom<=1600)
    }
    @Test fun doesNotMaskFullScreenMelonActivity() {
        val r=FotooLayout.rail(1600,1000,true)
        assertEquals(FotooLayout.coverRail(1600,1000,r,null),FotooLayout.coverRail(1600,1000,r,FotooLayout.Box(0,0,1600,1000)))
    }
    @Test fun dateCaptionStaysJustAboveDateWithoutOverlappingIt() {
        assertEquals(24f, FotooLayout.placeSizePx(36f),0.001f)
        assertEquals(68,FotooLayout.placeTopPx(100,29,3))
        assertNull(FotooLayout.placeTopPx(12,29,3))

        val measure:(Float)->Int = { sz -> (sz * 1.2f).roundToInt() }
        val normal = FotooLayout.fitAboveDate(100, 36f, measure)!!
        assertEquals(24f, normal.sizePx, 0.001f)
        assertEquals(3, normal.gapPx)
        assertEquals(68, normal.topPx)
        assertTrue(normal.topPx + normal.heightPx + normal.gapPx <= 100)

        val tightGap = FotooLayout.fitAboveDate(30, 36f, measure)!!
        assertEquals(24f, tightGap.sizePx, 0.001f)
        assertEquals(1, tightGap.gapPx)
        assertEquals(0, tightGap.topPx)
        assertTrue(tightGap.topPx + tightGap.heightPx + tightGap.gapPx <= 30)

        val tightScale = FotooLayout.fitAboveDate(24, 36f, measure)!!
        assertTrue(tightScale.sizePx < 24f && tightScale.sizePx >= 36f * 0.42f)
        assertTrue(tightScale.topPx >= 0)
        assertTrue(tightScale.topPx + tightScale.heightPx + tightScale.gapPx <= 24)

        assertNull(FotooLayout.fitAboveDate(10, 36f, measure))
    }
    @Test fun validatesSmallNativeWindowAndClipsScreenEdges(){
        val outside=FotooLayout.Box(1450,41,1650,215)
        assertEquals(FotooLayout.Box(1450,41,1600,215),FotooLayout.nativeLyricBox(1600,1000,outside))
        assertNull(FotooLayout.nativeLyricBox(1600,1000,FotooLayout.Box(0,0,1600,1000)))
        assertNull(FotooLayout.nativeLyricBox(1600,1000,FotooLayout.Box(1599,0,1800,200)))
    }
}
