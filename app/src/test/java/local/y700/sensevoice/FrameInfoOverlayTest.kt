package local.y700.sensevoice
import org.junit.Assert.*
import org.junit.Test
class FrameInfoOverlayTest{
    @Test fun onlyFotooAndUnlockedInteractiveScreen(){
        assertTrue(FrameInfoOverlay.shouldShow(true,false,true,false,true,"com.bo.fotoo"))
        assertFalse(FrameInfoOverlay.shouldShow(true,true,true,false,true,"com.bo.fotoo"))
        assertFalse(FrameInfoOverlay.shouldShow(true,false,true,false,true,"io.homeassistant.companion.android"))
        assertFalse(FrameInfoOverlay.shouldShow(true,false,true,false,false,"com.bo.fotoo"))
        assertFalse(FrameInfoOverlay.shouldShow(true,false,false,false,true,"com.bo.fotoo"))
        assertFalse(FrameInfoOverlay.shouldShow(true,false,true,true,true,"com.bo.fotoo"))
        assertFalse(FrameInfoOverlay.shouldShow(false,false,true,false,true,"com.bo.fotoo"))
        assertFalse(FrameInfoOverlay.shouldShow(true,false,true,false,true,null))
    }
    @Test fun focusedAppOutranksStaleUsageEvent(){
        assertEquals("com.bo.fotoo",FrameInfoOverlay.overlayForeground("com.bo.fotoo","com.iloen.melon"))
        assertEquals("com.iloen.melon",FrameInfoOverlay.overlayForeground("com.iloen.melon","com.bo.fotoo"))
        assertEquals("com.bo.fotoo",FrameInfoOverlay.overlayForeground(null,"com.bo.fotoo"))
        assertNull(FrameInfoOverlay.overlayForeground(null,null))
    }
    @Test fun calendarCentersFourFiveAndSixWeekMonths(){
        for(rows in 4..6){
            val dy=FrameInfoOverlay.calendarOffset(rows)
            val top=14f+dy-FrameInfoOverlay.calendarTop(rows)
            val bottom=FrameInfoOverlay.CALENDAR_BOTTOM-(FrameInfoOverlay.calendarContentBottom(rows)+dy)
            assertEquals(18f,top,0.01f)
            assertEquals(top,bottom,0.01f)
            assertTrue(FrameInfoOverlay.calendarTop(rows)>=0f)
        }
    }
    @Test fun compactCalendarAndWeatherCenter(){
        assertEquals(273f,FrameInfoOverlay.calendarHeight(5),0.01f)
        assertEquals(240f,FrameInfoOverlay.calendarHeight(4),0.01f)
        assertEquals(296f,FrameInfoOverlay.calendarHeight(6),0.01f)
        assertEquals(227f,(165f+275f)/2+FrameInfoOverlay.currentWeatherOffset(false),0.01f)
        assertEquals(0f,FrameInfoOverlay.currentWeatherOffset(true),0.01f)
    }
    @Test fun overlayWaitsForForegroundTransition(){
        assertFalse(FrameInfoOverlay.readyToAttach(1199))
        assertTrue(FrameInfoOverlay.readyToAttach(1200))
    }
    @Test fun settingsGearIsSmallerAndAboveWeatherCard(){
        assertEquals(78,FrameInfoOverlay.gearSize(3f))
        assertEquals(19,FrameInfoOverlay.gearPadding(3f))
        for(density in listOf(1f,1.5f,2f,2.5f,3f,4f)){
            val size=FrameInfoOverlay.gearSize(density)
            val inner=size-2*FrameInfoOverlay.gearPadding(density)
            assertTrue(inner>0 && inner*Math.sqrt(2.0)<size)
        }
        for(width in listOf(1600,2400,2560)){
            val size=FrameInfoOverlay.gearSize(2f)
            val right=(width-FrameInfoOverlay.gearRightOffset(width,size))*1600f/width
            val bottom=FrameInfoOverlay.gearBottomOffset(width,size)*1600f/width
            assertEquals(1170f,right,1.1f)
            assertEquals(174f,bottom,1.1f)
        }
    }
    @Test fun transparencyClamps(){
        assertEquals(0,FrameInfoOverlay.cardAlpha(100))
        assertEquals(255,FrameInfoOverlay.cardAlpha(0))
        assertEquals(40,FrameInfoOverlay.cardAlpha(84))
        assertEquals(0,FrameInfoOverlay.cardAlpha(150))
    }
}
