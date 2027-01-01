package local.y700.sensevoice

import android.content.Context
import android.media.MediaRouter
import android.media.session.MediaController
import android.os.SystemClock
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

// Opt-in client only. No listening port or Groq credentials on the box.
// Shares WakeDetectorFactory, WakeFrontEnd, FarFieldGain, WakeAmbient, WakeLead,
// WakeSuffixGate, WakeTranscript, FinalRecognition, MusicRouter, MelonController,
// InfoQuestionRouter, GroqInformation and VoiceTtsRouter with Y700 Voice.
internal class BoxBridge(private val c: Context) {
    private val pool = Executors.newSingleThreadScheduledExecutor()
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private val lookahead = Executors.newSingleThreadScheduledExecutor()
    private var retryAt = 0L
    private var retrySeconds = 1
    private val http = OkHttpClient.Builder().pingInterval(5, TimeUnit.SECONDS)
        .connectTimeout(4, TimeUnit.SECONDS).readTimeout(7, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    private val settings = prefs(c)
    private var infoInstance: GroqInformation? = null
    private fun info(): GroqInformation = infoInstance ?: GroqInformation(c, child = true).also { infoInstance = it }
    private var detector: LocalWakeDetector? = null
    private var wakeFront: WakeFrontEnd? = null
    private var wakeEngine: BoxWakeEngine? = null
    private var wakeConfig: WakeConfig? = null
    private var loadedRevision = -1
    private var voice: VoiceTtsRouter? = null
    private var player: MelonController? = null
    @Volatile private var socket: WebSocket? = null
    @Volatile private var closed = false
    private var config = ""
    private val lyrics = BoxLyrics(c) { socket }
    private var speech: BoxSpeech? = null
    private var previewTask: Future<*>? = null
    private var cooldown = 0L
    private var turnEnded = false
    private val idlePending = ByteArray(640)
    private var idleLen = 0
    private val idleRaw = ShortArray(320)

    init { watchdog.scheduleWithFixedDelay({ runCatching { maintain() } }, 0, 1, TimeUnit.SECONDS) }

    @Synchronized private fun disconnected(ws: WebSocket) {
        if (socket !== ws || closed) return
        socket = null
        connected = false
        retryAt = SystemClock.elapsedRealtime() + retrySeconds * 1000L
        retrySeconds = (retrySeconds * 2).coerceAtMost(15)
        pool.execute {
            cancelPreview()
            speech?.close()
            speech = null
            turnEnded = false
            idleLen = 0
            wakeEngine?.reset()
        }
    }

    @Synchronized private fun opened(ws: WebSocket) {
        if (closed || socket !== ws) ws.cancel() else { connected = true; retrySeconds = 1 }
    }

    private fun ensureWakeEngine(): Pair<WakeConfig, BoxWakeEngine> {
        val rev = WakeService.tuningRevision()
        val existingEngine = wakeEngine
        val existingCfg = wakeConfig
        if (existingEngine != null && existingCfg != null && loadedRevision == rev) {
            return existingCfg to existingEngine
        }
        runCatching { detector?.close() }
        detector = null
        wakeEngine = null
        val (cfg, det) = WakeDetectorFactory.openBox(c)
        detector = det
        wakeConfig = cfg
        loadedRevision = rev
        val engine = BoxWakeEngine(
            detector = det,
            manualGain = cfg.gain,
            adaptive = cfg.adaptive,
            seamlessEnabled = cfg.seamless,
        )
        wakeEngine = engine
        return cfg to engine
    }

    private fun cancelPreview() {
        previewTask?.cancel(false)
        previewTask = null
        player?.clearPreview()
    }

    private fun openSpeech(
        ws: WebSocket,
        phrase: String,
        seamless: Boolean,
        seed: List<ShortArray>,
        gain: Float,
    ): BoxSpeech {
        cancelPreview()
        var handle: BoxSpeech? = null
        val created = BoxSpeech(
            c = c,
            phrase = phrase,
            seamless = seamless,
            seed = seed,
            manualGain = gain,
            partial = { words ->
                if (socket === ws && !closed) {
                    ws.send(JSONObject().put("partial", words).toString())
                    scheduleLookahead(ws, words)
                }
            },
            onEndpoint = {
                pool.execute {
                    val active = handle
                    if (socket === ws && !closed && active != null && speech === active && !turnEnded) {
                        turnEnded = true
                        ws.send(JSONObject().put("stage", "think").toString())
                        finishAndRespond(ws, active)
                    }
                }
            },
        )
        handle = created
        speech = created
        return created
    }

    private fun scheduleLookahead(ws: WebSocket, raw: String) {
        previewTask?.cancel(false)
        val musicEnabled = MelonController.enabled(c)
        val infoEnabled = settings.getBoolean("voice_groq_enabled", true) && GroqKeyVault.configured(c)
        if (!musicEnabled && !infoEnabled) return
        previewTask = lookahead.schedule({
            if (socket !== ws || closed) return@schedule
            val query = if (musicEnabled) MusicRouter.previewQuery(raw, emptyList()) else null
            if (query != null) {
                val m = player ?: MelonController(c).also { player = it }
                runCatching { m.preview(query) }
            } else if (infoEnabled) {
                val q = InfoQuestionRouter.parse(raw) { false }
                if (q != null && q.kind != InfoKind.GENERAL) {
                    runCatching { info().prefetch(q, raw) }
                }
            }
        }, 180, TimeUnit.MILLISECONDS)
    }

    private fun feedIdle(ws: WebSocket, data: ByteArray, received: Long) {
        if (received < cooldown || SystemClock.elapsedRealtime() - received >= 600) {
            idleLen = 0
            return
        }
        val (cfg, engine) = ensureWakeEngine()
        var offset = 1
        while (offset < data.size) {
            val take = minOf(640 - idleLen, data.size - offset)
            System.arraycopy(data, offset, idlePending, idleLen, take)
            idleLen += take
            offset += take
            if (idleLen < 640) break
            idleLen = 0

            val bb = ByteBuffer.wrap(idlePending).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until 320) idleRaw[i] = bb.short

            if (wakeFront == null) {
                wakeFront = runCatching { WakeFrontEnd(WakeFrontEndProfile.MONO_NS) }.getOrNull()
            }
            var prob = 50
            var snr = 30
            val processed = wakeFront?.let { afe ->
                idleRaw.copyInto(afe.input)
                if (runCatching { afe.advance() }.isSuccess) {
                    prob = afe.speechProb
                    snr = afe.snrTenths
                    afe.output.copyOf()
                } else null
            } ?: idleRaw.copyOf()

            when (val event = engine.feed(idleRaw, processed, prob, snr)) {
                BoxWakeEvent.None -> Unit
                BoxWakeEvent.Greeting -> {
                    cooldown = received + 2400
                    idleLen = 0
                    ws.send("wake")
                    return
                }
                is BoxWakeEvent.Seamless -> {
                    cooldown = received + 2400
                    idleLen = 0
                    turnEnded = false
                    speech?.close()
                    speech = null
                    openSpeech(ws, cfg.phrase, seamless = true, seed = event.frames, gain = cfg.gain)
                    ws.send("wake_seamless")
                    return
                }
            }
        }
    }

    @Synchronized
    private fun maintain() {
        val url = settings.getString("box_url", "").orEmpty()
        val token = settings.getString("box_token", "").orEmpty()
        if (config != url + token) {
            config = url + token
            retryAt = 0L
            retrySeconds = 1
            socket?.cancel()
            socket = null
            connected = false
        }
        if (closed || socket != null || !url.startsWith("wss://") || token.length < 32) return
        if (SystemClock.elapsedRealtime() < retryAt) return
        val req = Request.Builder().url(url).header("Authorization", "Bearer " + token).build()
        socket = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) { opened(ws) }
            override fun onClosed(ws: WebSocket, code: Int, reason: String) { disconnected(ws) }
            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) { disconnected(ws) }
            override fun onClosing(ws: WebSocket, code: Int, reason: String) { ws.close(1000, null); disconnected(ws) }
            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                if (closed || bytes.size !in 1..400001) return
                val received = SystemClock.elapsedRealtime()
                pool.execute {
                    if (socket !== ws || closed) return@execute
                    runCatching {
                        val data = bytes.toByteArray()
                        when (data[0].toInt()) {
                            0 -> {
                                turnEnded = false
                                feedIdle(ws, data, received)
                            }
                            1 -> {
                                turnEnded = false
                                idleLen = 0
                                cancelPreview()
                                speech?.close()
                                speech = null
                                wakeEngine?.reset()
                                say(ws, "네, 무엇을 도와드릴까요?")
                            }
                            3 -> {
                                if (turnEnded) return@runCatching
                                val cfg = wakeConfig ?: WakeDetectorFactory.config(c)
                                val mic = speech ?: openSpeech(ws, cfg.phrase, seamless = false, seed = emptyList(), gain = cfg.gain)
                                mic.feed(data)
                            }
                            4 -> {
                                turnEnded = false
                                idleLen = 0
                                cancelPreview()
                                speech?.close()
                                speech = null
                                wakeEngine?.reset()
                            }
                            2 -> {
                                if (turnEnded) return@runCatching
                                val active = speech ?: return@runCatching
                                turnEnded = true
                                finishAndRespond(ws, active)
                            }
                        }
                    }.onFailure { ws.send("error") }
                }
            }
        })
    }

    private fun finishAndRespond(ws: WebSocket, mic: BoxSpeech) {
        if (speech === mic) speech = null
        cancelPreview()
        val res = runCatching { mic.finish() }.getOrElse {
            BoxSpeechResult("", emptyList(), heard = true, musicOnly = false)
        }
        if (socket !== ws || closed) return
        if (res.text.isBlank()) {
            if (!res.heard) {
                ws.send(JSONObject().put("stage", "idle").toString())
                return
            }
            val retry = "잘 듣지 못했어요. 한 번 더 말해 줄래요?"
            ws.send(JSONObject().put("answer", retry).toString())
            say(ws, retry)
            return
        }
        ws.send(JSONObject().put("question", res.text).toString())
        val answer = runCatching { dispatch(ws, res) }
            .getOrDefault("잠시 문제가 생겼어요. 한 번 더 말해 줄래요?")
        if (socket !== ws || closed) return
        if (answer == null) {
            ws.send(JSONObject().put("stage", "idle").toString())
            return
        }
        ws.send(JSONObject().put("answer", answer).toString())
        say(ws, answer)
    }

    private fun dispatch(ws: WebSocket, res: BoxSpeechResult): String? {
        return when (val intent = BoxAssistantRouter.route(res.text, res.alternatives, res.musicOnly)) {
            BoxIntent.SilentIdle -> null
            is BoxIntent.Volume -> {
                ws.send(JSONObject().put("volume", intent.query).toString())
                intent.reply
            }
            is BoxIntent.Reply -> intent.text
            is BoxIntent.Music -> handleMusic(ws, intent)
            is BoxIntent.Info -> {
                if (!settings.getBoolean("voice_groq_enabled", true)) return "태블릿에서 일반 질문을 켜 주세요."
                info().answer(intent.question, intent.text, { _, _ -> }, { socket === ws }).text
            }
        }
    }

    private fun handleMusic(ws: WebSocket, intent: BoxIntent.Music): String {
        if (!MelonController.enabled(c)) return "태블릿에서 멜론을 켜 주세요."
        val m = player ?: MelonController(c).also { player = it }
        val cmd = intent.command
        if (!intent.needsSpeakerSwitch) {
            val result = m.execute(cmd) { socket === ws }
            return result.text.ifBlank { if (result.ok) "알겠어요." else "곡 정보를 확인하지 못했어요." }
        }
        var hit: JSONObject? = null
        if (cmd.action == MusicAction.SEARCH) {
            val queries = listOf(cmd.query) + intent.alternates
            for (q in queries) {
                if (socket !== ws) break
                hit = m.boxMatch(q) { socket === ws }
                if (hit != null) break
            }
            ws.send(JSONObject().put("action", cmd.action.name).put("track", hit ?: JSONObject.NULL).toString())
            if (hit == null) return "가수와 제목을 같이 말해 줄래요?"
        } else {
            ws.send(JSONObject().put("action", cmd.action.name).put("track", JSONObject.NULL).toString())
        }
        check(socket === ws)
        if (!selectSpeaker(c, true)) return "멜론에서 아리야 박스 스피커를 먼저 선택해 주세요."
        val alive = { socket === ws && boxSelected(c) }
        check(alive())
        val result = if (hit != null) {
            m.playBoxMatch(hit, alive)
        } else {
            m.execute(cmd, alternateQueries = intent.alternates, alive = alive)
        }
        return result.text.ifBlank { if (result.ok) "알겠어요." else "재생하지 못했어요." }
    }

    private fun say(ws: WebSocket, text: String) {
        val engine = voice ?: VoiceTtsRouter(c).also { voice = it }
        val file = File.createTempFile("box-", ".wav", c.cacheDir)
        try {
            check(engine.awaitReady(5000) && engine.synthesize(text, file))
            check(file.length() in 44L..8000000L)
            check(ws.send(file.readBytes().toByteString()))
        } finally { file.delete() }
    }

    @Synchronized fun close() {
        closed = true
        watchdog.shutdownNow()
        lookahead.shutdownNow()
        socket?.cancel()
        socket = null
        connected = false
        lyrics.close()
        http.dispatcher.cancelAll()
        pool.execute {
            cancelPreview()
            speech?.close()
            wakeFront?.close()
            detector?.close()
            voice?.close()
            player?.close()
            runCatching { infoInstance?.close() }
            infoInstance = null
        }
        pool.shutdown()
    }

    companion object {
        @Volatile var connected = false
            private set

        // Only use an exact, enabled Android route. A DLNA-only controller may not
        // publish one; in that case do not silently play on the local speaker.
        fun selectSpeaker(c: Context, box: Boolean): Boolean {
            if (!box && !boxSelected(c)) return true
            if (box && boxSelected(c)) return true
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return false
            val selected = java.util.concurrent.FutureTask<Boolean> {
                val router = c.getSystemService(MediaRouter::class.java) ?: return@FutureTask false
                val type = MediaRouter.ROUTE_TYPE_LIVE_AUDIO
                val route = (0 until router.routeCount).map { router.getRouteAt(it) }.singleOrNull {
                    it.isEnabled && (it.supportedTypes and type) != 0 &&
                        (if (box) it.name.toString() == "Ariya BOX" else it.name.toString().contains("Edifier", true))
                } ?: return@FutureTask false
                router.selectRoute(type, route)
                true
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post(selected)
            if (!runCatching { selected.get(1, TimeUnit.SECONDS) }.getOrDefault(false)) {
                selected.cancel(false)
                return false
            }
            repeat(15) {
                val current = c.getSystemService(MediaRouter::class.java)?.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO)
                if (box && boxSelected(c)) return true
                if (!box && current?.name.toString().contains("Edifier", true) &&
                    MelonController.session(c)?.playbackInfo?.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL) return true
                Thread.sleep(100)
            }
            return false
        }

        fun boxSelected(c: Context): Boolean {
            val active = MelonController.session(c)?.playbackInfo ?: return false
            if (active.playbackType != MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) return false
            val route = c.getSystemService(MediaRouter::class.java)?.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO)
            return route?.name?.toString() == "Ariya BOX"
        }
    }
}
