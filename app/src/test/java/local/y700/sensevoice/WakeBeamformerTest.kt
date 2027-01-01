package local.y700.sensevoice

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

class WakeBeamformerTest {
    private fun voice(i:Int):Int=(listOf(520.0,1310.0,2970.0,5100.0)
        .sumOf{1000.0*sin(2*PI*it*i/WakeBeamformer.CAPTURE_RATE)}).roundToInt()

    private fun apply(shift:Int,frames:Int=24,signal:(Int)->Int=::voice):Triple<Double,Int,Double>{
        val beam=WakeBeamformer()
        val input=ShortArray(WakeBeamformer.CAPTURE_FRAMES*2)
        val output=ShortArray(WakeBeamformer.OUTPUT_FRAMES)
        repeat(frames){frame->
            for(i in 0 until WakeBeamformer.CAPTURE_FRAMES){
                val t=frame*WakeBeamformer.CAPTURE_FRAMES+i
                input[2*i]=signal(t).toShort()
                input[2*i+1]=signal(t+shift).toShort()
            }
            beam.process(input,output)
        }
        val result=Triple(sqrt(output.sumOf{it.toDouble()*it}/output.size),beam.lag,beam.attenuation)
        beam.close()
        return result
    }

    @Test fun broadsideIsPreservedAndSideVoiceIsReduced(){
        val front=apply(0)
        val slightlyOff=apply(2)
        val sideR=apply(7)
        val sideL=apply(-7)
        assertEquals(1.0,front.third,1e-6)
        assertEquals(1.0,slightlyOff.third,1e-6)
        assertTrue("broadside maintains speech level",front.first>1200)
        assertTrue("near-front stays audible",slightlyOff.first>front.first*0.88)
        assertEquals(7,kotlin.math.abs(sideR.second))
        assertEquals(7,kotlin.math.abs(sideL.second))
        assertTrue("positive side remains audible",sideR.first in front.first*0.72..front.first*0.99)
        assertTrue("negative side remains audible",sideL.first in front.first*0.72..front.first*0.99)
        assertTrue("side attenuation never gates to zero",sideR.third in 0.94..0.999 && sideL.third in 0.94..0.999)
    }

    @Test fun wideFrontAndOffAxisConsonants(){
        val front=apply(0).first
        for(k in -6..6){
            val r=apply(k)
            assertEquals("front trim at "+k,1.0,r.third,1e-6)
            assertTrue("speech "+k,r.first>front*0.77)
        }
        // A 4 kHz tone at 6 samples offset cancels in a simple L+R sum.
        // Use broadband speech components for a unique correlation peak.
        fun mix(i:Int)=voice(i)+(6000*sin(2*PI*4000*i/48000)).roundToInt()
        for(k in listOf(-6,6))assertTrue(apply(k,signal=::mix).first>apply(0,signal=::mix).first*0.65)
    }

    @Test fun decimationSuppressesOutOfBandEnergy(){
        fun tone(f:Double):(Int)->Int={i->(8000*sin(2*PI*f*i/48_000)).roundToInt()}
        val pass=apply(0,signal=tone(1000.0)).first
        val rejected=apply(0,signal=tone(10500.0)).first
        assertTrue("1 kHz retained",pass>5500)
        assertTrue("10.5 kHz not aliased into speech band",rejected<pass*0.012)
    }

    @Test fun silentInputIsValidButSustainedDuplicateOrMissingInputFallsBack(){
        val beam=WakeBeamformer()
        val input=ShortArray(1920)
        val output=ShortArray(320)
        repeat(150){beam.process(input,output)}
        assertFalse(beam.degraded)
        assertTrue(output.all{it.toInt()==0})
        for(i in 0 until 960)input[2*i]=300
        repeat(124){beam.process(input,output)}
        assertFalse(beam.degraded)
        beam.process(input,output)
        assertTrue(beam.degraded)
        beam.close()
        assertFalse(beam.degraded)
        input.fill(200)
        repeat(125){beam.process(input,output)}
        assertTrue(beam.degraded)
        beam.close()
    }

    @Test fun onlyTheMeasuredPackedIndexedClientExceptionIsAccepted(){
        assertTrue(WakeStereoFormat.clientOkay(true,2,3,Int.MIN_VALUE or 3,0))
        assertTrue(WakeStereoFormat.clientOkay(false,2,2,12,0))
        assertFalse(WakeStereoFormat.clientOkay(false,2,3,Int.MIN_VALUE or 3,0))
        assertFalse(WakeStereoFormat.clientOkay(true,1,3,Int.MIN_VALUE or 3,0))
        assertFalse(WakeStereoFormat.clientOkay(true,2,1,16,0))
        assertFalse(WakeStereoFormat.clientOkay(true,2,3,28,0))
        assertFalse(WakeStereoFormat.clientOkay(true,2,3,Int.MIN_VALUE or 7,0))
    }
    @Test fun differentPcmEvidenceRejectsSilenceAndScalarCopies(){
        val beam=WakeBeamformer();val input=ShortArray(1920);val output=ShortArray(320)
        repeat(16){beam.process(input,output)}
        assertFalse(beam.pairEvidence)
        for(i in 0 until 960){
            val wave=(((i*31)%127)-63).toShort()
            input[2*i]=wave;input[2*i+1]=(wave*2+5).toShort()
        }
        repeat(16){beam.process(input,output)};assertFalse(beam.pairEvidence)
        for(i in 0 until 960)input[2*i+1]=(((i*17)%93)-45).toShort()
        repeat(12){beam.process(input,output)};assertTrue(beam.pairEvidence)
        beam.close();assertFalse(beam.pairEvidence)
    }

    @Test fun profileIsExplicitWithVerifiedMonoAsRecovery(){
        assertEquals(WakeFrontEndProfile.BEAMFORM,WakeFrontEndProfile.preference("beamform","TB320FC"))
        assertEquals(WakeFrontEndProfile.LEGACY,WakeFrontEndProfile.preference("beamform","unverified"))
        assertEquals(WakeFrontEndProfile.MONO_NS,WakeFrontEndProfile.preference(null,"TB320FC"))
        assertEquals(WakeFrontEndProfile.MONO_NS,WakeFrontEndProfile.recover(WakeFrontEndProfile.BEAMFORM))
        val route=WakeMicTrialRoute.forFrontEnd(WakeFrontEndProfile.BEAMFORM)
        assertEquals(2,route.channels)
        assertEquals(48_000,route.sampleRate)
        assertEquals(1,route.reportChannels)
    }

    @Test fun quietIsNotDuplicateAndGainCopiesNeverProveStereo(){
        val s=StereoHealth()
        repeat(200){s.add(2.0,2.0,0.0,false,false);s.finishFrame(false)}
        assertFalse(s.confirmed);assertFalse(s.repeatedCopy)
        assertTrue(s.state.contains("입력 미약"))
        repeat(125){s.add(200.0,800.0,400.0,false,true);s.finishFrame(false)}
        assertTrue(s.repeatedCopy);assertFalse(s.confirmed)
        repeat(11){s.add(80.0,80.0,8.0,false,true);s.finishFrame(true,3)}
        assertFalse(s.confirmed);assertFalse(s.repeatedCopy)
        s.add(80.0,80.0,8.0,false,true);s.finishFrame(true,-2)
        assertTrue(s.confirmed)
    }

    @Test fun quietDelayedPairUsesCorrectSignAndRejectsInvalidLags(){
        val random=java.util.Random(42)
        for(d in listOf(-9,-7,-3,-1,0,1,4,7,9,100)){
            val beam=WakeBeamformer()
            val out=ShortArray(320)
            repeat(12){ frame->
                val a=IntArray(980){random.nextInt(49)-24}
                val x=ShortArray(1920)
                for(i in 0 until 960){
                    x[2*i]=a[i+10].toShort()
                    x[2*i+1]=(if(d==100)random.nextInt(49)-24 else a[i+10-d]+random.nextInt(5)-2).toShort()
                }
                beam.process(x,out,true)
                if(d==0||kotlin.math.abs(d)>7||frame<2)assertFalse(beam.assisted)
                else if(frame>=3){assertTrue(beam.assisted);assertEquals(d,beam.lag)}
            }
            beam.process(ShortArray(1920){20},out)
            assertFalse(beam.assisted)
            beam.close()
        }
    }

    @Test fun periodicToneDoesNotTriggerSecondarySteering(){
        for(d in listOf(-1,1)){
            val beam=WakeBeamformer()
            val x=ShortArray(1920){ i->
                (30*sin(2*PI*(i/2-d*(i%2))/12)).roundToInt().toShort()
            }
            repeat(8){beam.process(x,ShortArray(320));assertFalse(beam.assisted)}
        }
    }

    @Test fun boundedSpatialAndAdaptivePaths(){
        val noise=SpatialNoise()
        assertEquals(0.0,SpatialNoise.offset(.6,.8,.6),1e-6)
        assertTrue(SpatialNoise.offset(.55,.81,.77) in 0.1..0.45)
        val p=ShortArray(1920){if(it%2==0) 10 else 30}
        repeat(40){noise.learn(p,100.0,900.0)}
        assertEquals(.66,noise.left(4),1e-5)
        noise.clear()
        assertEquals(.5,noise.left(4),1e-5)
        val field=FarField()
        val frame=ShortArray(320)
        assertFalse(field.prepare(frame,frame,0,0))
        frame.fill(32767)
        assertTrue(field.prepare(frame,frame,60,80))
        assertTrue(field.clean.all{it in -1f..1f})
        field.clear()
        assertTrue(field.raw.all{it==0f})
    }
    @Test fun lightContextAndPhoneticConsensusStayScoped(){
        val t=NamedTarget("light.sink","싱크대","light")
        val area=NamedTarget("area:kitchen","주방","area")
        val targets=listOf(t.copy(areaId="kitchen"),area)
        for(n in listOf("싱크대","주방 싱크대")){
            assertEquals("light.sink",HaIntent.fixture(n+" 불 켜 줘",targets)?.single()?.target?.id)
        }
        assertEquals(listOf(t.id),HaIntent.group("주방 불 켜 줘",targets)?.ids)
        val decision=VoiceUpgrade.decide("싱크데 불 켜줘",listOf("싱크대 불 켜줘"),"아리야",targets,false)
        assertEquals(listOf(t.id),decision.plan?.ids)
        val c=RecentLight()
        val group=requireNotNull(decision.plan)
        c.remember(group,1)
        assertNull(c.take(16000))
        c.remember(group,100)
        assertEquals(false,RecentLight.resolve(c.take(200),false,targets,listOf("그거 꺼 줘"))?.on)
        assertNull(c.take(201))
        assertNull(RecentLight.resolve(group,false,targets,listOf("그거 켜 줘")))
        assertNull(RecentLight.resolve(group,false,emptyList(),emptyList()))
        assertFalse(RecentLight.near("안방1","안방2"))
    }
}