package local.y700.sensevoice

/**
 * Pure, testable 16 kHz mono wake, speech-recovery, and study-helper routing pipeline for Ariya BOX.
 * Composes Y700 Voice's core classes directly so future Y700 upgrades flow into BOX automatically.
 */
internal sealed class BoxWakeEvent {
    object None : BoxWakeEvent()
    object Greeting : BoxWakeEvent()
    class Seamless(val frames: List<ShortArray>) : BoxWakeEvent()
}

internal class BoxWakeEngine(
    private val detector: LocalWakeDetector,
    private val manualGain: Float = 1f,
    private val adaptive: Boolean = true,
    private val seamlessEnabled: Boolean = true,
) {
    private val level = FarFieldGain()
    private val ambient = WakeAmbient()
    private val lead = WakeLead()
    private var suffixGate: WakeSuffixGate? = null
    private var suffixFrames: MutableList<ShortArray>? = null
    private var suffixCount = 0

    fun feed(raw: ShortArray, processed: ShortArray, speechProb: Int, snrTenths: Int): BoxWakeEvent {
        require(raw.size == 320 && processed.size == 320)
        val gate = suffixGate
        val pending = suffixFrames
        if (gate != null && pending != null) {
            val rms = ambient.rms(processed)
            val voiced = level.apply(processed, manualGain, speechProb, snrTenths)
            pending.add(processed.copyOf())
            suffixCount++
            if (gate.push(ambient.vad(voiced, rms, speechProb, snrTenths))) {
                val seed = gate.handoff(pending, true)
                clearSuffix(keepFrames = true)
                return BoxWakeEvent.Seamless(seed.frames)
            }
            if (suffixCount >= WakeSuffixGate.MAX_FRAMES) {
                val seed = gate.handoff(pending, false)
                seed.clear()
                clearSuffix(keepFrames = false)
                return BoxWakeEvent.Greeting
            }
            return BoxWakeEvent.None
        }

        val rms = ambient.rms(processed)
        val voiced = level.apply(processed, manualGain, speechProb, snrTenths)
        ambient.observe(rms, voiced)
        if (seamlessEnabled) lead.append(processed)
        if (adaptive) ambient.adapt(processed, voiced)

        val hit = detector.detect(processed) || detector.supplement(raw, processed, speechProb, snrTenths)
        if (!hit) return BoxWakeEvent.None

        detector.reset()
        if (!seamlessEnabled) {
            lead.clear()
            return BoxWakeEvent.Greeting
        }
        suffixFrames = lead.take().toMutableList()
        suffixGate = WakeSuffixGate()
        suffixCount = 0
        return BoxWakeEvent.None
    }

    private fun clearSuffix(keepFrames: Boolean) {
        if (!keepFrames) suffixFrames?.forEach { it.fill(0) }
        suffixFrames = null
        suffixGate = null
        suffixCount = 0
    }

    fun reset() {
        clearSuffix(keepFrames = false)
        lead.clear()
        detector.reset()
    }
}

internal data class BoxSpeechResult(
    val text: String,
    val alternatives: List<String>,
    val heard: Boolean,
    val musicOnly: Boolean,
)

/** Mirrors GoogleSpeech's final selection, partial recovery, wake-prefix stripping, and local endpointing. */
internal class BoxSpeechProcessor(
    private val phrase: String,
    private val seamless: Boolean,
    private val endpointSilenceMs: Long = 1200L,
) {
    private val history = FinalPartialHistory()
    var heard = false
        private set
    var providerEnded = false
        private set
    var localEndpoint = false
        private set
    private var voiced = 0
    private var lastVoiceMs = 0L

    fun transform(raw: String): String? =
        if (seamless) WakeTranscript.command(raw, phrase)
        else raw.trim().takeIf { it.isNotEmpty() }

    @Synchronized fun onBeginningOfSpeech() {
        heard = true
    }

    @Synchronized fun onEndOfSpeech() {
        providerEnded = true
    }

    @Synchronized fun onFrame(speaking: Boolean, nowMs: Long): Boolean {
        if (speaking) {
            voiced++
            lastVoiceMs = nowMs
            return false
        }
        if (!localEndpoint && voiced >= 6 && heard && lastVoiceMs > 0L && nowMs - lastVoiceMs >= endpointSilenceMs) {
            localEndpoint = true
            return true
        }
        return false
    }

    @Synchronized fun onPartial(rawList: List<String?>, nowMs: Long): String? {
        val raw = rawList.firstOrNull { !it.isNullOrBlank() } ?: return null
        heard = true
        val value = transform(raw)?.take(300)
        history.observe(value, nowMs)
        return value?.takeIf { it.isNotBlank() && it != WakeTranscript.FOLLOW_READY }
    }

    @Synchronized fun onResults(rawList: List<String?>, nowMs: Long): BoxSpeechResult {
        val choices = FinalRecognition.choices(rawList, ::transform).map { it.take(300) }
        if (choices.isNotEmpty()) {
            return BoxSpeechResult(choices.first(), choices.drop(1), heard = true, musicOnly = false)
        }
        val recovered = history.recover(rawList, providerEnded || localEndpoint, nowMs, FinalRecoveryMode.COMMAND)
        return if (recovered != null) {
            BoxSpeechResult(recovered.text.take(300), emptyList(), heard = true, musicOnly = recovered.musicOnly)
        } else {
            BoxSpeechResult("", emptyList(), heard = heard, musicOnly = false)
        }
    }

    @Synchronized fun onError(code: Int, nowMs: Long): BoxSpeechResult {
        val recovered = if (heard) {
            history.recover(emptyList(), providerEnded || localEndpoint, nowMs, FinalRecoveryMode.COMMAND, code)
        } else null
        return if (recovered != null) {
            BoxSpeechResult(recovered.text.take(300), emptyList(), heard = true, musicOnly = recovered.musicOnly)
        } else {
            BoxSpeechResult("", emptyList(), heard = heard, musicOnly = false)
        }
    }
}

internal sealed class BoxIntent {
    object SilentIdle : BoxIntent()
    data class Volume(val query: String, val reply: String) : BoxIntent()
    data class Music(val command: MusicCommand, val alternates: List<String>, val needsSpeakerSwitch: Boolean) : BoxIntent()
    data class Info(val question: InfoQuestion, val text: String) : BoxIntent()
    data class Reply(val text: String) : BoxIntent()
}

/** Child study-helper & expanded Melon intent router for Ariya BOX. Never routes HA home-control commands. */
internal object BoxAssistantRouter {
    private val extraCancel = setOf("아니야", "아니에요", "됐어", "됐어요", "아무것도아니야", "아무것도아니에요")
    private val speakerActions = setOf(
        MusicAction.SEARCH,
        MusicAction.ARTIST,
        MusicAction.THEME,
        MusicAction.CHART,
        MusicAction.PLAYLIST,
        MusicAction.PLAY,
        MusicAction.PAUSE,
        MusicAction.STOP,
        MusicAction.NEXT,
        MusicAction.PREVIOUS,
    )

    fun isCancelled(text: String): Boolean {
        if (VoiceRetry.cancelled(text)) return true
        val n = NameMatcher.norm(text).trim('.', '!', '?', '…')
        return n in extraCancel
    }

    private fun volumeReply(query: String): String = when (query) {
        "up" -> "소리를 조금 키웠어요."
        "down" -> "소리를 조금 줄였어요."
        else -> {
            val pct = (query.toIntOrNull() ?: 32).coerceIn(0, 85)
            "소리를 ${pct}퍼센트로 맞췄어요."
        }
    }

    fun route(text: String, alternatives: List<String> = emptyList(), musicOnly: Boolean = false): BoxIntent {
        val cleaned = text.trim()
        if (cleaned.isBlank() || isCancelled(cleaned)) return BoxIntent.SilentIdle
        val music = MusicRouter.parse(cleaned)
        if (music != null) {
            if (music.action == MusicAction.VOLUME) {
                return BoxIntent.Volume(music.query, volumeReply(music.query))
            }
            if (music.action == MusicAction.INFO) {
                return BoxIntent.Music(music, emptyList(), needsSpeakerSwitch = false)
            }
            if (music.action in speakerActions) {
                val alternates = if (music.action == MusicAction.SEARCH) {
                    alternatives.mapNotNull { MusicRouter.parse(it) }
                        .filter { it.action == MusicAction.SEARCH && MelonSearchLogic.alternateCompatible(music.query, it.query) }
                        .map { it.query }
                        .distinct()
                        .take(2)
                } else emptyList()
                return BoxIntent.Music(music, alternates, needsSpeakerSwitch = true)
            }
            return BoxIntent.Reply("노래 제목이나 가수를 말해 줄래요?")
        }
        if (musicOnly) return BoxIntent.Reply("재생할 노래 제목을 다시 말해 줄래요?")
        val q = InfoQuestionRouter.parse(cleaned) { false } ?: InfoQuestion(InfoKind.GENERAL)
        return BoxIntent.Info(q, cleaned)
    }
}
