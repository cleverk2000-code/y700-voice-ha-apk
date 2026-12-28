package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class FrameFadeTest {
    @Test fun speedsAndFallback(){
        assertEquals(500,FadeTiming.DEFAULT)
        for(ms in listOf(300,500,700)){
            assertEquals(ms.toLong(),FadeTiming.duration(ms,true))
            assertEquals(ms+200L,FadeTiming.duration(ms,false))
        }
        assertEquals(500L,FadeTiming.duration(-1,true))
    }
    @Test fun reversingStartsAtRenderedLevel(){
        for(i in 0..100){
            val x=1f-FadeTiming.curve(i/100f)
            assertEquals(x,x+(1f-x)*FadeTiming.curve(0f),0f)
            assertEquals(1f,x+(1f-x)*FadeTiming.curve(1f),0.00001f)
            assertTrue(FadeTiming.duration(500,true,x) in 0L..500L)
        }
        assertEquals(250L,FadeTiming.duration(500,true,0.5f))
    }
}
