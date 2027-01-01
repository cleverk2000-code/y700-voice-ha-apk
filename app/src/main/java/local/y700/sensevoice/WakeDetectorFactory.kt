package local.y700.sensevoice

import android.content.Context
import android.util.Log
import io.homeassistant.companion.android.microwakeword.MicroWakeWord
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

internal data class WakeConfig(
    val nabu: Boolean,
    val phrase: String,
    val sensitivity: Int,
    val helper: Boolean,
    val gain: Float,
    val adaptive: Boolean,
    val seamless: Boolean,
)

/** Single source of truth for wake-word detector creation shared by WakeService and BoxBridge. */
internal object WakeDetectorFactory {
    fun config(context: Context): WakeConfig {
        val p = prefs(context)
        val mode = p.getString(WakeTuning.MODE, WakeTuning.SHERPA)
        val nabu = mode == WakeTuning.NABU
        val phrase = if (nabu) "오케이 나부" else p.getString(WakeTuning.PHRASE, WakeTuning.DEFAULT_PHRASE) ?: WakeTuning.DEFAULT_PHRASE
        val sensitivity = p.getInt(WakeTuning.SENSITIVITY, 50)
        val helper = WakeTuning.useAriyaHelper(mode, phrase, p.getBoolean(WakeTuning.ARIYA_HELPER, true))
        val gain = WakeTuning.gain(p.getInt(WakeTuning.GAIN, 0))
        val adaptive = p.getBoolean(WakeFeatures.ADAPTIVE, true)
        val seamless = p.getBoolean(WakeFeatures.SEAMLESS, true)
        return WakeConfig(nabu, phrase, sensitivity, helper, gain, adaptive, seamless)
    }

    fun open(
        context: Context,
        nabu: Boolean,
        phrase: String,
        sensitivity: Int,
        helper: Boolean,
        strict: Boolean = false,
    ): LocalWakeDetector {
        if (nabu) {
            val raw = context.assets.open("okay_nabu.tflite").use { it.readBytes() }
            val model = ByteBuffer.allocateDirect(raw.size).order(ByteOrder.nativeOrder()).apply { put(raw); rewind() }
            val wake = MicroWakeWord(model, 10, WakeTuning.nabuThreshold(sensitivity), 5)
            try {
                val noise = Random(42)
                repeat(400) { wake.processAudio(ShortArray(160) { (noise.nextGaussian() * 25).toInt().toShort() }) }
            } catch (e: Throwable) {
                wake.close()
                throw e
            }
            return object : LocalWakeDetector {
                override fun detect(pcm: ShortArray): Boolean {
                    if (pcm.size == 160) return wake.processAudio(pcm)
                    if (pcm.size == 320) {
                        val first = wake.processAudio(pcm.copyOfRange(0, 160))
                        return first || wake.processAudio(pcm.copyOfRange(160, 320))
                    }
                    return false
                }
                override fun reset() { wake.reset() }
                override fun close() { wake.close() }
            }
        }
        val primary = SherpaWakeDetector(context, phrase, sensitivity)
        if (!helper) return primary
        val trained = runCatching { AriyaEmbeddedDetector.create(context, sensitivity) }
            .onSuccess { if (!strict) Log.i("Y700Ariya", "Local supplement ready; primary Sherpa unchanged") }
            .onFailure { if (!strict) Log.w("Y700Ariya", "Helper unavailable; primary Sherpa remains active (" + it.javaClass.simpleName + ")") }
            .getOrNull()
        if (strict && trained == null) {
            runCatching { primary.close() }
            error("두 채널을 같은 호출어 모델로 준비하지 못했습니다.")
        }
        return if (trained != null) AriyaWakeDetector(primary, trained) else primary
    }

    fun openBox(context: Context): Pair<WakeConfig, LocalWakeDetector> {
        val cfg = config(context)
        val detector = open(context, cfg.nabu, cfg.phrase, cfg.sensitivity, cfg.helper, strict = false)
        return cfg to detector
    }
}
