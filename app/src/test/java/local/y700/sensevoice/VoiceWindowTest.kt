package local.y700.sensevoice

import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@LooperMode(LooperMode.Mode.PAUSED)
class VoiceWindowTest {
    private class Surface:VoiceSurface{
        var current:VoiceFrame?=null
        override fun show(frame:VoiceFrame){current=frame}
        override fun hide(){current=null}
    }
    @Test fun showsTranscriptAndReplyThenDismissesAfterFourSeconds(){
        val s=Surface();val w=VoiceWindow(s);val loop=shadowOf(Looper.getMainLooper())
        w.begin(false);loop.idle();assertEquals("오케이 나부 · 말씀하세요",s.current?.stage)
        w.stage("듣는 중…");loop.idle();assertEquals("듣는 중…",s.current?.stage)
        w.partial("환기");loop.idle();assertEquals("환기",s.current?.transcript)
        w.recognized("환기 켜 줘",180,false);loop.idle();assertEquals("환기 켜 줘",s.current?.transcript)
        w.answer("환기 켰습니다");loop.idle();assertEquals("환기 켰습니다",s.current?.reply)
        loop.idleFor(Duration.ofSeconds(5));assertNotNull(s.current) // while TTS plays
        w.finish();loop.idle()
        loop.idleFor(Duration.ofMillis(3999));assertNotNull(s.current)
        loop.idleFor(Duration.ofMillis(1));assertNull(s.current)
        w.close();loop.idle()
    }
    @Test fun newWakeCancelsPreviousDismissAndClosePreventsFutureDisplay(){
        val s=Surface();val w=VoiceWindow(s);val loop=shadowOf(Looper.getMainLooper())
        w.begin(false);w.answer("완료");w.finish();loop.idle()
        loop.idleFor(Duration.ofSeconds(2))
        w.begin(true);loop.idle();assertEquals("",s.current?.reply);assertTrue(s.current?.test==true)
        loop.idleFor(Duration.ofSeconds(3));assertNotNull(s.current)
        w.close();w.begin(false);loop.idle();assertNull(s.current)
    }
}
