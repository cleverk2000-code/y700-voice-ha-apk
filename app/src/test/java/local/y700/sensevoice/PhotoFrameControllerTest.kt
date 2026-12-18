package local.y700.sensevoice
import org.junit.Assert.*
import org.junit.Test
import android.content.Intent
import android.content.ComponentName
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class PhotoFrameControllerTest{
    @Test fun onlyIdleUnlockedInteractiveScreenShowsFrame(){
        assertTrue(PhotoFrameController.mayShowFrame(true,false,true,false))
        assertFalse(PhotoFrameController.mayShowFrame(false,false,true,false))
        assertFalse(PhotoFrameController.mayShowFrame(true,true,true,false))
        assertFalse(PhotoFrameController.mayShowFrame(true,false,false,false))
        assertFalse(PhotoFrameController.mayShowFrame(true,false,true,true))
    }
    @Test fun onlyFotooNativeSplashGetsPlaybackExtras(){
        val pkg=PhotoFrameController.DEFAULT_FRAME
        val entry=ComponentName(pkg,"com.bo.fotoo.ui.splash.FTSplashActivity")
        val native=PhotoFrameController.prepareLaunch(Intent().setComponent(entry),pkg,true)
        assertTrue(native.getBooleanExtra("EXTRA_ALARM_START",false))
        assertEquals(5,native.getIntExtra("EXTRA_SRC",-1))
        assertEquals(0,native.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val disabled=PhotoFrameController.prepareLaunch(Intent().setComponent(entry),pkg,false)
        assertFalse(disabled.hasExtra("EXTRA_ALARM_START"))
        val other=PhotoFrameController.prepareLaunch(Intent().setComponent(ComponentName("other.app","other.app.Main")),"other.app",true)
        assertFalse(other.hasExtra("EXTRA_ALARM_START"))
    }
    @Test fun returnDelayRespectsLastActivity(){
        assertEquals(60000L,PhotoFrameController.returnDelay(60,0))
        assertEquals(10000L,PhotoFrameController.returnDelay(60,50000))
        assertEquals(0L,PhotoFrameController.returnDelay(60,61000))
    }
}
