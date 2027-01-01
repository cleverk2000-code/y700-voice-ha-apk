package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class WakeTuningTest {
    @Test fun farFieldRespectsQuietAndLimitsSuddenPeaks(){
        val gain=FarFieldGain()
        fun frame(level:Int,prob:Int,snr:Int)=ShortArray(320){if(it%2==0)level.toShort() else (-level).toShort()}
            .also{gain.apply(it,1f,prob,snr)}
        repeat(20){assertEquals(25,frame(25,0,0)[0].toInt())}
        repeat(4){frame(120,75,70)}
        assertTrue(frame(120,75,70)[0]>400)
        assertTrue(frame(32767,99,250).all{it.toInt() in -30000..30000})
        assertEquals(0.30f,WakeTuning.keywordCutoff("아리야",100),0.001f)
        assertEquals(0.35f,WakeTuning.keywordCutoff("다른호출",100),0.001f)
    }
    @Test fun distantSpeechLiftAndCloseSpeechLimit(){
        val gain=FarFieldGain()
        fun step(x:Int,p:Int,s:Int)=ShortArray(320){if(it%2==0)x.toShort() else (-x).toShort()}
            .also{gain.apply(it,WakeTuning.gain(12),p,s)}
        repeat(20){assertTrue(step(25,0,0).last().toInt() in -101..-98)}
        repeat(8){step(80,75,50)}
        assertTrue(step(80,75,50).last().toInt() in -960..-930)
        assertTrue(step(32000,99,200).all{it.toInt() in -30000..30000})
        assertEquals(0.30f,WakeTuning.variantCutoff("아리야",100,false),0.001f)
        assertEquals(0.265f,WakeTuning.variantCutoff("아리야",100,true),0.001f)
        assertEquals(listOf("다른호출"),WakeTuning.variants("다른호출"))
    }
    @Test fun safetyAndSensitivity(){
        assertEquals(1f,WakeTuning.gain(0),0.0001f)
        assertEquals(32767,WakeTuning.sample(20000,WakeTuning.gain(12)).toInt())
        assertEquals(-32768,WakeTuning.sample((-20000).toShort(),WakeTuning.gain(12)).toInt())
        assertNull(WakeTuning.phrase("아리야 #0.01"))
        assertNull(WakeTuning.phrase("아리"))
        assertEquals("아리야 안녕",WakeTuning.phrase(" 아리야  안녕 "))
        assertTrue(WakeTuning.sherpaThreshold(75)<WakeTuning.sherpaThreshold(25))
        assertTrue(WakeTuning.nabuThreshold(75)<WakeTuning.nabuThreshold(25))
        assertEquals(0.60f,WakeTuning.sherpaThreshold(50),0.001f)
    }

    @Test fun ariyaHelperIsExactlyPhraseScopedAndReversible(){
        assertTrue(WakeTuning.useAriyaHelper(WakeTuning.SHERPA," 아리야 ",true))
        assertFalse(WakeTuning.useAriyaHelper(WakeTuning.SHERPA,"아리야",false))
        assertFalse(WakeTuning.useAriyaHelper(WakeTuning.NABU,"아리야",true))
        assertFalse(WakeTuning.useAriyaHelper(WakeTuning.SHERPA,"아리야 안녕",true))
    }

    @Test fun ariyaHelperRequiresTwoTicksAndClearRecentSpeech(){
        val g=AriyaWakeGate(100)
        repeat(32){g.feedEnergy(.001f)}
        repeat(5){assertFalse(g.accept(20f))}
        g.reset()
        repeat(32){g.feedEnergy(.000001f)}
        repeat(19){g.feedEnergy(.001f)}
        repeat(3){assertFalse(g.accept(8f))}
        assertTrue(g.accept(8f))
        g.reset()
        assertFalse(g.accept(8f))
        assertTrue(runCatching{AriyaWakeNetwork.decode(ByteArray(100))}.isFailure)
    }

    @Test fun ariyaHelperNeverVetoesSherpaAndFallsBackOnError(){
        class Stub(private val detectBlock:()->Boolean):LocalWakeDetector {
            var reads=0
            var resets=0
            var closed=false
            override fun detect(pcm:ShortArray):Boolean{reads++;return detectBlock()}
            override fun reset(){resets++}
            override fun close(){closed=true}
        }
        val primary=Stub{true}
        val helper=Stub{error("supplemental inference error")}
        AriyaWakeDetector(primary,helper).use{
            assertTrue(it.detect(ShortArray(320)))
            assertEquals(0,helper.reads)
            assertEquals(1,helper.resets)
        }
        val primaryOnly=Stub{false}
        val broken=Stub{error("supplemental inference error")}
        AriyaWakeDetector(primaryOnly,broken).use{
            assertFalse(it.detect(ShortArray(320)))
            assertTrue(broken.closed)
            assertFalse(it.detect(ShortArray(320)))
            assertEquals(1,broken.reads)
            assertEquals(2,primaryOnly.reads)
        }
    }

    @Test fun testMicProfilesRejectInvalidSelectionAndKeepBaseline() {
        assertEquals(WakeMicTrialRoute.ORIGINAL,WakeMicTrialRoute.decode(null))
        assertEquals(WakeMicTrialRoute.ORIGINAL,WakeMicTrialRoute.decode("unrecognized"))
        assertEquals(1,WakeMicTrialRoute.ORIGINAL.channels)
        assertEquals(1,WakeMicTrialRoute.COMMUNICATION.channels)
        assertEquals(2,WakeMicTrialRoute.decode("vr_stereo").channels)
    }

    @Test fun testMicSeparatesSameStereoFramesExactlyWithoutAveraging() {
        val all=shortArrayOf(10,-10,22,-31,32767,-32768)
        val one=ShortArray(3)
        val two=ShortArray(3)
        WakeMicTrialRoute.STEREO.copyMono(all,one,0)
        WakeMicTrialRoute.STEREO.copyMono(all,two,1)
        assertArrayEquals(shortArrayOf(10,22,32767),one)
        assertArrayEquals(shortArrayOf(-10,-31,-32768),two)
        WakeMicTrialRoute.ORIGINAL.copyMono(two,two)
        assertArrayEquals(shortArrayOf(-10,-31,-32768),two)
        assertTrue(runCatching{WakeMicTrialRoute.STEREO.copyMono(ShortArray(5),two,1)}.isFailure)
        assertTrue(runCatching{WakeMicTrialRoute.STEREO.copyMono(all,two,2)}.isFailure)
    }

    @Test fun micTrialSeparatesPreparationFromFullRecordWindow() {
        val t=WakeMicTrial(WakeMicTrialRoute.STEREO,10000L)
        assertTrue(t.inTime(21999L))
        assertFalse(t.inTime(22000L))
        t.start(15000L)
        assertTrue(t.inTime(34999L))
        assertFalse(t.inTime(35000L))
        t.addFrames(287999)
        assertFalse(t.enoughFrames())
        t.addFrames(1)
        assertTrue(t.enoughFrames())
    }

    @Test fun micTrialMetersShowZeroAndIndependentSignalWithoutStoringPcm() {
        val t=WakeMicTrial(WakeMicTrialRoute.STEREO,0L)
        val first=t.channel[0]
        val second=t.channel[1]
        first.observe(shortArrayOf(0,0,0))
        second.observe(shortArrayOf(0,32,-96))
        assertEquals("입력 0",first.live().label)
        assertTrue(second.live().level>0)
        assertEquals("입력 0",second.live().label)
        assertTrue(second.result().level>0)
        assertEquals(0,first.nonzeroSamples)
        assertEquals(2,second.nonzeroSamples)
        first.hit(1000)
        first.hit(1100)
        first.hit(1900)
        assertEquals(2,first.hits)
        assertEquals(0,second.hits)
    }
    @Test fun productionFrontEndDefaultIsScopedAndReversible(){
        assertEquals(WakeFrontEndProfile.MONO_NS,WakeFrontEndProfile.preference(null,"TB320FC"))
        assertEquals(WakeFrontEndProfile.LEGACY,WakeFrontEndProfile.preference(null,"other tablet"))
        assertEquals(WakeFrontEndProfile.LEGACY,WakeFrontEndProfile.preference("legacy","TB320FC"))
        assertEquals(WakeFrontEndProfile.LEGACY,WakeFrontEndProfile.preference("unknown","TB320FC"))
        assertEquals(WakeFrontEndProfile.LEGACY,WakeFrontEndProfile.preference("verified","TB320FC"))
        assertEquals(WakeFrontEndProfile.MONO_NS,WakeFrontEndProfile.preference("mono_ns","TB320FC"))
        assertEquals(WakeFrontEndProfile.BEAMFORM,WakeFrontEndProfile.preference("stereo_ns","TB320FC"))
        assertEquals(listOf("legacy","mono_ns","beamform"),WakeFrontEndProfile.options("TB320FC").map{it.id})
        for(mode in WakeFrontEndProfile.production) assertEquals(mode,WakeFrontEndProfile.preference(mode.id,"TB320FC"))
        assertFalse(WakeFrontEndProfile.BEAMFORM in WakeFrontEndProfile.options("other tablet"))
        for(p in WakeFrontEndProfile.entries){
            val route=WakeMicTrialRoute.forFrontEnd(p)
            assertEquals(p.channels,route.channels)
            assertEquals(1,route.reportChannels)
            assertEquals(p,route.frontEnd)
        }
    }

    @Test fun fallbackIsTemporaryAndBacksOff(){
        val r=WakeRecovery()
        r.failed(100,WakeRouteIssue.DEVICE_CHANNELS)
        assertFalse(r.due(60_099))
        assertTrue(r.due(60_100))
        r.retry()
        assertFalse(r.due(60_100))
        r.failed(60_100,WakeRouteIssue.READ_FAILURE)
        assertFalse(r.due(180_099))
        assertTrue(r.due(180_100))
        r.clear()
        assertFalse(r.due(900_000))
        assertEquals("",r.reason)
    }

    @Test fun stereoFailurePreferablyKeepsVerifiedNoiseSuppression() {
        assertEquals(WakeFrontEndProfile.MONO_NS,WakeFrontEndProfile.recover(WakeFrontEndProfile.STEREO_NS))
        assertEquals(WakeFrontEndProfile.LEGACY,WakeFrontEndProfile.recover(WakeFrontEndProfile.MONO_NS))
        assertEquals(WakeFrontEndProfile.LEGACY,WakeFrontEndProfile.recover(WakeFrontEndProfile.LEGACY))
    }

    @Test fun validatedQuietFramesCanRemainIdleAndResumeWithNoProfileChange(){
        val presence=WakeInputPresence()
        val noPcm=shortArrayOf(0,0)
        assertEquals(WakeInputPresence.Event.FIRST_SIGNAL,presence.observe(shortArrayOf(0,1)))
        repeat(124){assertEquals(WakeInputPresence.Event.CONTINUE,presence.observe(noPcm))}
        assertEquals(WakeInputPresence.Event.QUIET,presence.observe(noPcm))
        repeat(2000){assertEquals(WakeInputPresence.Event.CONTINUE,presence.observe(noPcm))}
        assertTrue(presence.signalSeen)
        assertEquals(WakeInputPresence.Event.RESUMED,presence.observe(shortArrayOf(-1,0)))
        assertEquals(WakeInputPresence.Event.CONTINUE,presence.observe(shortArrayOf(0,1)))
    }

    @Test fun initialQuietDoesNotFabricateInputSignal(){
        val presence=WakeInputPresence()
        repeat(130){presence.observe(shortArrayOf(0))}
        assertFalse(presence.signalSeen)
        assertEquals(WakeInputPresence.Event.FIRST_SIGNAL,presence.observe(shortArrayOf(1)))
    }

    @Test fun candidateVerificationDoesNotRequireTwoKeywordsAndWaitsFiveFrames(){
        val mono=WakeChannelVerifier(1)
        assertTrue(mono.feed(0,false,true))
        assertFalse(mono.feed(0,true,false))
        val stereo=WakeChannelVerifier(2)
        assertFalse(stereo.feed(1,true,true))
        repeat(4){assertFalse(stereo.feed(1,true,false))}
        assertTrue(stereo.feed(1,true,false))
        assertFalse(stereo.feed(1,true,false))
    }

    @Test fun verifierRejectsChannelChangeAndMissingSpeechEvidence(){
        val v=WakeChannelVerifier(2)
        assertFalse(v.feed(0,true,true))
        repeat(4){assertFalse(v.feed(0,true,false))}
        assertFalse(v.feed(0,false,false))
        assertFalse(v.feed(0,true,true))
        assertFalse(v.feed(1,true,false))
        repeat(6){assertFalse(v.feed(1,true,false))}
    }

    @Test fun generatedModelVocabularyMatchesDefaultPhrase(){
        val files=listOf(File("src/main/assets/wake-ko/pieces.tsv"),File("app/src/main/assets/wake-ko/pieces.tsv"))
        val vocab=files.first{it.isFile}
        vocab.bufferedReader().use{
            val tokenizer=HangulWakeTokens(it.lineSequence())
            assertEquals(listOf("▁아","리","야"),tokenizer.encode("아리야"))
            val entries=WakeTuning.variants("아리야").map{requireNotNull(tokenizer.encode(it))}
            assertEquals(4,entries.distinct().size)
            assertEquals(listOf("▁오","케","이","▁나","부"),tokenizer.encode("오케이 나부"))
        }
    }
}
