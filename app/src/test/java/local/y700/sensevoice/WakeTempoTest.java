package local.y700.sensevoice;

import org.junit.Test;
import static org.junit.Assert.*;

public class WakeTempoTest {
    @Test public void retainsOnsetAndCompressesSustainedVoicing() {
        for (int hz : new int[]{90,135,190,260,340}) {
            WakeTempo tempo = new WakeTempo();
            float[] pcm = new float[320];
            int count = 0, shortened = 0, starts = 0;
            for (int frame=0; frame<30; frame++) {
                for (int i=0; i<320; i++)
                    pcm[i]=(float)(0.08*Math.sin(2*Math.PI*hz*(frame*320+i)/16000));
                tempo.push(pcm);
                if (tempo.start()) starts++;
                float[] out;
                while ((out=tempo.poll())!=null) {
                    if (count++ < 5) assertEquals(320,out.length);
                    if (out.length<320) shortened++;
                    for (float v:out) assertTrue(Math.abs(v)<=0.081);
                }
            }
            assertEquals(1,starts);
            assertEquals(30,count);
            assertTrue(shortened>=20);
            tempo.reset();
            assertFalse(tempo.active());
            assertNull(tempo.poll());
        }
    }

    @Test public void silenceDcAndWhiteNoiseDoNotStartReplay() {
        WakeTempo tempo = new WakeTempo();
        java.util.Random rng = new java.util.Random(101);
        float[] pcm = new float[320];
        for (int frame=0; frame<300; frame++) {
            for (int i=0; i<320; i++)
                pcm[i]=frame<100 ? 0 : frame<200 ? 0.05f : 0.2f*rng.nextFloat()-0.1f;
            tempo.push(pcm);
            assertFalse(tempo.active());
            assertNull(tempo.poll());
        }
    }
}
