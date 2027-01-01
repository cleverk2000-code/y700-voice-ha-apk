package local.y700.sensevoice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal object VoiceTtsOptions {
    const val ENGINE = "voice_tts_engine"
    const val SPEAKER = "voice_tts_speaker"
    const val RATE = "voice_tts_rate"
    const val PITCH = "voice_tts_pitch"
    const val SUPER = "supertonic"
    const val GOOGLE = "google"
    const val SUPER_PACKAGE = "org.robbiemed.kotts"
    const val GOOGLE_PACKAGE = "com.google.android.tts"
    val speakers = (1..5).map { "F$it" } + (1..5).map { "M$it" }
    fun engine(c: Context) = prefs(c).getString(ENGINE, SUPER).let { if (it == GOOGLE) GOOGLE else SUPER }
    fun speaker(c: Context) = prefs(c).getString(SPEAKER, "F1")?.takeIf { it in speakers } ?: "F1"
    fun rate(c: Context) = prefs(c).getInt(RATE, 96).coerceIn(75, 125)
    fun pitch(c: Context) = prefs(c).getInt(PITCH, 100).coerceIn(85, 125)
    fun installed(c: Context, pkg: String): Boolean =
        runCatching { c.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage(pkg), 0).isNotEmpty() }.getOrDefault(false)
    fun language(text: String): String {
        val hasHangul = text.any { it in '\uac00'..'\ud7a3' || it in '\u1100'..'\u11ff' || it in '\u3130'..'\u318f' }
        val hasEnglish = text.any { it in 'a'..'z' || it in 'A'..'Z' }
        return if (!hasHangul && hasEnglish) "en" else "ko"
    }
}

/** Select an explicit, offline engine. Keep the original Google voice as rollback/fallback.
 * All generation stays in the app's private temporary file; this class never plays audio. */
internal class VoiceTtsRouter(context: Context) {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val active = AtomicBoolean(true)
    private class Slot(val name: String, val packageName: String?) {
        @Volatile var tts: TextToSpeech? = null
        @Volatile var ready = false
        val init = CountDownLatch(1)
    }
    private class Job(val id: String, val done: CountDownLatch = CountDownLatch(1)) {
        @Volatile var ok = false
    }
    private val supertonic = Slot(VoiceTtsOptions.SUPER, VoiceTtsOptions.SUPER_PACKAGE)
    private val google = Slot(VoiceTtsOptions.GOOGLE,
        if (VoiceTtsOptions.installed(app, VoiceTtsOptions.GOOGLE_PACKAGE)) VoiceTtsOptions.GOOGLE_PACKAGE else null)
    @Volatile private var job: Job? = null
    @Volatile var lastResult = "음성 엔진 준비 중"
        private set
    init {
        // Construct on main, and post the callback so the instance has been assigned first.
        if (Looper.myLooper() == Looper.getMainLooper()) prepare() else handler.post { prepare() }
    }
    private fun prepare() {
        if (!active.get()) return
        start(google)
        if (VoiceTtsOptions.installed(app, VoiceTtsOptions.SUPER_PACKAGE)) start(supertonic)
        else supertonic.init.countDown()
    }
    private fun start(slot: Slot) {
        try {
            val listener = TextToSpeech.OnInitListener { code ->
                handler.post {
                    val e = slot.tts
                    if (active.get() && code == TextToSpeech.SUCCESS && e != null) {
                        e.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(id: String?) {}
                            override fun onDone(id: String?) {
                                job?.takeIf { it.id == id }?.let { it.ok = true; it.done.countDown() }
                            }
                            @Deprecated("Deprecated in Java")
                            override fun onError(id: String?) { job?.takeIf { it.id == id }?.done?.countDown() }
                        })
                        slot.ready = true
                    }
                    slot.init.countDown()
                }
            }
            slot.tts = if (slot.packageName == null) TextToSpeech(app, listener) else TextToSpeech(app, listener, slot.packageName)
        } catch (_: Exception) { slot.init.countDown() }
    }
    fun ready(): Boolean = active.get() && (google.ready || supertonic.ready)
    fun awaitReady(milliseconds: Long): Boolean {
        (if (VoiceTtsOptions.engine(app) == VoiceTtsOptions.SUPER) supertonic else google)
            .init.await(milliseconds, TimeUnit.MILLISECONDS)
        if (!ready()) google.init.await(1000, TimeUnit.MILLISECONDS)
        return ready()
    }
    private fun choose(e: TextToSpeech, slot: Slot, lang: String): Voice? {
        val voices = e.voices.orEmpty().filter {
            it.locale.language == lang && !it.isNetworkConnectionRequired &&
                !(it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) ?: false)
        }
        if (slot.name == VoiceTtsOptions.SUPER) {
            // Reject a selected online provider and any default-engine substitution.
            val desired = "$lang-supertonic-" + VoiceTtsOptions.speaker(app)
            return voices.firstOrNull { it.name == desired }
                ?: voices.firstOrNull { it.name.startsWith("$lang-supertonic-") && it.name.endsWith("-F1") }
        }
        return voices.maxWithOrNull(compareBy<Voice> {
            if (lang == "en" && it.locale.country == "US") 1 else 0
        }.thenBy { it.quality })
    }
    internal var probePitch:Float?=null
    @Synchronized fun synthesize(text: String, target: File): Boolean {
        if (!active.get() || text.isBlank()) return false
        val parts = SpeechParts.split(text)
        if (parts.isEmpty()) return false
        if (parts.size == 1) return synthesizeRun(text, target, parts.first().lang)
        val joined = SpeechParts.Wave()
        val temp = File.createTempFile("bilingual-", ".wav", app.cacheDir)
        try {
            val used = linkedSetOf<String>()
            for (part in parts) {
                if (!active.get() || !synthesizeRun(part.text, temp, part.lang)) return false
                val pcm = VoicePcmCodec.wave(temp.readBytes())
                require(pcm.bits == 16)
                joined.append(pcm.data, pcm.rate, pcm.channels)
                used.add(lastResult.substringBeforeLast(" · "))
            }
            if (!active.get()) return false
            target.writeBytes(joined.finish())
            lastResult = used.joinToString(" / ")
            return true
        } catch (e: InterruptedException) {
            throw e
        } catch (_: Exception) {
            lastResult = "한영 혼합 음성 연결 실패"
            return false
        } finally { temp.delete() }
    }
    private fun synthesizeRun(text: String, target: File, lang: String): Boolean {
        val preferred = VoiceTtsOptions.engine(app)
        val candidates = when {
            lang == "en" -> listOf(google, supertonic)
            preferred == VoiceTtsOptions.SUPER -> listOf(supertonic, google)
            else -> listOf(google)
        }
        for (slot in candidates) {
            if (!active.get()) return false
            if (!slot.ready) slot.init.await(1500, TimeUnit.MILLISECONDS)
            val e = slot.tts ?: continue
            if (!slot.ready) continue
            val v = runCatching { choose(e, slot, lang) }.getOrNull() ?: continue
            val task = Job(UUID.randomUUID().toString())
            val started = SystemClock.elapsedRealtime()
            try {
                if (e.setVoice(v) != TextToSpeech.SUCCESS) continue
                probePitch?.let{e.setPitch(it)}
                e.setSpeechRate(VoiceTtsOptions.rate(app) / 100f)
                target.writeBytes(byteArrayOf())
                job = task
                val code = e.synthesizeToFile(text, Bundle(), target, task.id)
                if (code != TextToSpeech.SUCCESS ||
                    !task.done.await(if (slot.name == VoiceTtsOptions.SUPER) 18 else 12, TimeUnit.SECONDS) || !task.ok || !active.get()) continue
                if (target.length() !in 44L..16000000L || runCatching { VoicePcmCodec.wave(target.readBytes()).frames <= 0 }.getOrDefault(true)) continue
                val ms = SystemClock.elapsedRealtime() - started
                lastResult = (if (slot.name == VoiceTtsOptions.SUPER) "Supertonic 3" else "Google TTS") + " · " + v.name + " · ${ms}ms"
                Log.i("Y700TTS", "engine=${slot.name} voice=${v.name} language=$lang synthesis_ms=$ms")
                return true
            } catch (e: InterruptedException) { throw e }
            catch (_: Exception) { }
            finally { job = null; runCatching { e.stop() } }
        }
        lastResult = if (lang == "en") "오프라인 영어 음성을 확인해 주세요." else "사용 가능한 오프라인 TTS 합성 실패"
        return false
    }
    fun close() {
        if (!active.compareAndSet(true, false)) return
        job?.done?.countDown()
        for (slot in listOf(supertonic, google)) {
            slot.ready = false
            slot.init.countDown()
            slot.tts?.let { runCatching { it.stop(); it.shutdown() } }
            slot.tts = null
        }
    }
}
