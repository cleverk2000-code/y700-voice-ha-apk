package local.y700.sensevoice

import android.speech.SpeechRecognizer
import org.junit.Assert.*
import org.junit.Test

class BoxPipelineTest {
    private class FakeWakeDetector(
        private val hitOnFrame: Int = -1,
        private val supplementOnFrame: Int = -1,
    ) : LocalWakeDetector {
        var frames = 0
        var resets = 0
        override fun detect(pcm: ShortArray): Boolean {
            frames++
            return frames == hitOnFrame
        }
        override fun supplement(raw: ShortArray, processed: ShortArray, prob: Int, snr: Int): Boolean {
            return frames == supplementOnFrame
        }
        override fun reset() { resets++ }
        override fun close() {}
    }

    private fun speechFrame(amp: Short = 2200) = ShortArray(320) { if (it % 2 == 0) amp else (-amp).toShort() }
    private fun quietFrame() = ShortArray(320)

    @Test fun seamlessWakeCapturesContinuousChildQuestion() {
        val det = FakeWakeDetector(hitOnFrame = 3)
        val engine = BoxWakeEngine(det, manualGain = 1f, adaptive = true, seamlessEnabled = true)
        repeat(2) {
            assertSame(BoxWakeEvent.None, engine.feed(quietFrame(), quietFrame(), 5, 0))
        }
        // Frame 3 triggers wake -> enters suffix window, does not greet immediately.
        assertSame(BoxWakeEvent.None, engine.feed(speechFrame(), speechFrame(), 80, 60))
        var seamless: BoxWakeEvent.Seamless? = null
        repeat(WakeSuffixGate.MAX_FRAMES) {
            val ev = engine.feed(speechFrame(), speechFrame(), 85, 70)
            if (ev is BoxWakeEvent.Seamless) {
                seamless = ev
                return@repeat
            }
        }
        assertNotNull(seamless)
        assertTrue(requireNotNull(seamless).frames.size >= 9)
        assertEquals(1, det.resets)
    }

    @Test fun wakeFollowedBySilenceTriggersGreeting() {
        val det = FakeWakeDetector(hitOnFrame = 2)
        val engine = BoxWakeEngine(det, manualGain = 1f, adaptive = true, seamlessEnabled = true)
        assertSame(BoxWakeEvent.None, engine.feed(quietFrame(), quietFrame(), 5, 0))
        assertSame(BoxWakeEvent.None, engine.feed(speechFrame(), speechFrame(), 80, 60))
        var greeted = false
        repeat(WakeSuffixGate.MAX_FRAMES) {
            if (engine.feed(quietFrame(), quietFrame(), 5, 0) === BoxWakeEvent.Greeting) greeted = true
        }
        assertTrue(greeted)
    }

    @Test fun supplementFarFieldWakeTriggersBox() {
        val det = FakeWakeDetector(supplementOnFrame = 2)
        val engine = BoxWakeEngine(det, manualGain = 1f, adaptive = false, seamlessEnabled = false)
        assertSame(BoxWakeEvent.None, engine.feed(quietFrame(), quietFrame(), 10, 10))
        assertSame(BoxWakeEvent.Greeting, engine.feed(speechFrame(900), speechFrame(900), 60, 75))
    }

    @Test fun speechProcessorStripsWakePrefixAndKeepsAlternatives() {
        val p = BoxSpeechProcessor("아리야", seamless = true)
        assertEquals("apple 뜻이 뭐야", p.onPartial(listOf("아리야 apple 뜻이 뭐야"), 100L))
        val res = p.onResults(listOf("아리야 apple 뜻이 뭐야", "아리야 애플 뜻이 뭐야"), 500L)
        assertEquals("apple 뜻이 뭐야", res.text)
        assertEquals(listOf("애플 뜻이 뭐야"), res.alternatives)
        assertTrue(res.heard)
        assertFalse(res.musicOnly)
    }

    @Test fun speechProcessorLocalEndpointAndPartialRecovery() {
        val p = BoxSpeechProcessor("아리야", seamless = false, endpointSilenceMs = 1200L)
        p.onBeginningOfSpeech()
        repeat(6) { i ->
            assertFalse(p.onFrame(speaking = true, nowMs = 100L + i * 20L))
        }
        assertEquals("멜론에서 아이유 밤편지 틀어줘", p.onPartial(listOf("멜론에서 아이유 밤편지 틀어줘"), 300L))
        assertEquals("멜론에서 아이유 밤편지 틀어줘", p.onPartial(listOf("멜론에서 아이유 밤편지 틀어줘"), 500L))
        assertFalse(p.onFrame(speaking = false, nowMs = 1000L))
        assertTrue(p.onFrame(speaking = false, nowMs = 1500L))
        val recovered = p.onError(SpeechRecognizer.ERROR_NO_MATCH, 1600L)
        assertEquals("멜론에서 아이유 밤편지 틀어줘", recovered.text)
        assertTrue(recovered.musicOnly)
        assertTrue(recovered.heard)
    }

    @Test fun speechProcessorSilentTimeoutMarksNotHeard() {
        val p = BoxSpeechProcessor("아리야", seamless = false)
        val res = p.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, 3000L)
        assertEquals("", res.text)
        assertFalse(res.heard)
    }

    @Test fun routerHandlesStudyEnglishScienceMelonVolumeAndCancel() {
        // English vocabulary & science questions
        val eng = BoxAssistantRouter.route("apple 뜻이 뭐야?")
        assertTrue(eng is BoxIntent.Info && eng.question.kind == InfoKind.GENERAL)
        val phonetic = BoxAssistantRouter.route("딜리셔스 무슨 뜻이야")
        assertTrue(phonetic is BoxIntent.Info && phonetic.question.kind == InfoKind.GENERAL)
        val sci = BoxAssistantRouter.route("광합성이 뭐야?")
        assertTrue(sci is BoxIntent.Info && sci.question.kind == InfoKind.GENERAL)
        val weather = BoxAssistantRouter.route("오늘 날씨 알려줘")
        assertTrue(weather is BoxIntent.Info && weather.question.kind == InfoKind.WEATHER)

        // Expanded Melon commands (artist, theme, chart, info, search with alternates)
        val artist = BoxAssistantRouter.route("아이유 노래 틀어줘")
        assertTrue(artist is BoxIntent.Music && artist.command.action == MusicAction.ARTIST && artist.needsSpeakerSwitch)
        val theme = BoxAssistantRouter.route("잔잔한 피아노 음악 틀어줘")
        assertTrue(theme is BoxIntent.Music && theme.command.action == MusicAction.THEME && theme.needsSpeakerSwitch)
        val chart = BoxAssistantRouter.route("인기곡 틀어줘")
        assertTrue(chart is BoxIntent.Music && chart.command.action == MusicAction.CHART && chart.needsSpeakerSwitch)
        val info = BoxAssistantRouter.route("지금 무슨 노래야")
        assertTrue(info is BoxIntent.Music && info.command.action == MusicAction.INFO && !info.needsSpeakerSwitch)
        val search = BoxAssistantRouter.route(
            "멜론에서 아이유 밤편지 틀어줘",
            alternatives = listOf("멜론에서 아이유 밤 편지 틀어줘", "멜론에서 전혀 다른 노래 틀어줘"),
        )
        assertTrue(search is BoxIntent.Music && search.command.action == MusicAction.SEARCH)

        // BOX volume control
        val volUp = BoxAssistantRouter.route("볼륨 높여줘")
        assertTrue(volUp is BoxIntent.Volume && volUp.query == "up")
        val volPct = BoxAssistantRouter.route("볼륨 50퍼센트로 맞춰줘")
        assertTrue(volPct is BoxIntent.Volume && volPct.query == "50")

        // Cancellation returns silent idle
        for (cancel in listOf("취소", "그만해줘", "아니야", "됐어요")) {
            assertSame(cancel, BoxIntent.SilentIdle, BoxAssistantRouter.route(cancel))
        }

        // Recovered musicOnly text never falls through to Groq
        val musicOnly = BoxAssistantRouter.route("구름은 왜 생겨?", musicOnly = true)
        assertTrue(musicOnly is BoxIntent.Reply)
    }
}
