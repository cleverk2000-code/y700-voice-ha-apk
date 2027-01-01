package local.y700.sensevoice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

// Keep the tablet's local UI, cue sounds and physical mic out of a BOX session,
// while sharing Y700 Voice's CommandPcm, WakeFrontEnd, FarFieldGain, VoiceEnhancer,
// FinalRecognition, FinalPartialHistory and WakeTranscript pipeline.
@android.annotation.TargetApi(33)
internal class BoxSpeech(
    private val c: Context,
    phrase: String,
    seamless: Boolean,
    private val seed: List<ShortArray> = emptyList(),
    private val manualGain: Float = 1f,
    private val partial: (String) -> Unit,
    private val onEndpoint: () -> Unit = {},
) {
    private val main = Handler(Looper.getMainLooper())
    private val pipe = CommandPcm()
    private val writer = Executors.newSingleThreadExecutor()
    private val started = CountDownLatch(1)
    private val result = CompletableFuture<BoxSpeechResult>()
    private val stopped = AtomicBoolean()
    private val endpointed = AtomicBoolean()
    private val processor = BoxSpeechProcessor(phrase, seamless)
    private val afeLock = Any()
    private var front: WakeFrontEnd? = null
    private val level = FarFieldGain()
    private val enhancer = if (prefs(c).getBoolean(VoiceUpgrade.NOISE, true)) VoiceEnhancer() else null
    private val pending = ByteArray(640)
    private var pendingLen = 0
    private val rawFrame = ShortArray(320)
    private var recognizer: SpeechRecognizer? = null
    private val timeout = Runnable {
        result.complete(processor.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SystemClock.elapsedRealtime()))
        triggerEndpoint()
        close()
    }

    init {
        val intent = runCatching {
            check(Build.VERSION.SDK_INT >= 33)
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
                .also { pipe.attach(it) }
        }.onFailure { close() }.getOrNull()

        if (intent != null) {
            main.post {
                if (stopped.get()) {
                    started.countDown()
                    return@post
                }
                runCatching {
                    val component = checkNotNull(GoogleSpeech.component(c))
                    val r = SpeechRecognizer.createSpeechRecognizer(c, component)
                    recognizer = r
                    r.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {}
                        override fun onBeginningOfSpeech() {
                            if (!stopped.get()) processor.onBeginningOfSpeech()
                        }
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {
                            if (stopped.get()) return
                            processor.onEndOfSpeech()
                            triggerEndpoint()
                        }
                        override fun onError(error: Int) {
                            result.complete(processor.onError(error, SystemClock.elapsedRealtime()))
                            triggerEndpoint()
                            close()
                        }
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                        override fun onPartialResults(b: Bundle?) {
                            if (stopped.get()) return
                            val raw = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                            processor.onPartial(raw, SystemClock.elapsedRealtime())?.let(partial)
                        }
                        override fun onResults(b: Bundle?) {
                            val raw = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                            result.complete(processor.onResults(raw, SystemClock.elapsedRealtime()))
                            triggerEndpoint()
                            close()
                        }
                    })
                    r.startListening(intent)
                    main.postDelayed(timeout, 19000)
                }.onFailure { close() }
                started.countDown()
            }
            if (seed.isNotEmpty()) {
                writer.execute {
                    try {
                        started.await(2, TimeUnit.SECONDS)
                        for (frame in seed) {
                            if (stopped.get()) break
                            pipe.write(frame) { !stopped.get() }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        seed.forEach { it.fill(0) }
                    }
                }
            }
        } else {
            seed.forEach { it.fill(0) }
            started.countDown()
        }
    }

    private fun triggerEndpoint() {
        if (!endpointed.compareAndSet(false, true)) return
        runCatching { writer.execute { pipe.eof() } }
        runCatching { onEndpoint() }
    }

    private fun processFrame(bytes: ByteArray) {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 320) rawFrame[i] = bb.short
        var prob = 50
        var snr = 30
        val working: ShortArray = synchronized(afeLock) {
            if (stopped.get()) return
            if (front == null) {
                front = runCatching { WakeFrontEnd(WakeFrontEndProfile.MONO_NS) }.getOrNull()
            }
            val afe = front
            if (afe != null) {
                rawFrame.copyInto(afe.input)
                val ok = runCatching { afe.advance() }.isSuccess
                if (ok) {
                    prob = afe.speechProb
                    snr = afe.snrTenths
                    afe.output
                } else {
                    rawFrame
                }
            } else {
                rawFrame
            }
        }
        val speaking = level.apply(working, manualGain, prob, snr)
        val out = enhancer?.apply(working, prob, speaking) ?: working
        pipe.write(out) { !stopped.get() }
        if (processor.onFrame(speaking, SystemClock.elapsedRealtime())) {
            triggerEndpoint()
        }
    }

    fun feed(data: ByteArray) {
        if (stopped.get() || endpointed.get() || data.size <= 1) return
        val copy = data.copyOfRange(1, data.size)
        runCatching {
            writer.execute {
                if (stopped.get() || endpointed.get()) return@execute
                runCatching {
                    started.await(2, TimeUnit.SECONDS)
                    var offset = 0
                    while (offset < copy.size && !stopped.get() && !endpointed.get()) {
                        val take = minOf(640 - pendingLen, copy.size - offset)
                        System.arraycopy(copy, offset, pending, pendingLen, take)
                        pendingLen += take
                        offset += take
                        if (pendingLen == 640) {
                            pendingLen = 0
                            processFrame(pending)
                        }
                    }
                }
            }
        }
    }

    fun finish(): BoxSpeechResult {
        endpointed.set(true)
        runCatching { writer.execute { pipe.eof() } }
        return try {
            result.get(6, TimeUnit.SECONDS)
        } catch (_: Exception) {
            processor.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SystemClock.elapsedRealtime())
        } finally {
            close()
        }
    }

    fun close() {
        if (!stopped.compareAndSet(false, true)) return
        result.complete(BoxSpeechResult("", emptyList(), heard = processor.heard, musicOnly = false))
        main.removeCallbacks(timeout)
        main.post {
            runCatching { recognizer?.destroy() }
            recognizer = null
        }
        synchronized(afeLock) {
            runCatching { front?.close() }
            front = null
        }
        pipe.close()
        writer.shutdownNow()
    }
}
