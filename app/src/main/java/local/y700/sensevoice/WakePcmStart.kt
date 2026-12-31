package local.y700.sensevoice

import java.util.concurrent.atomic.AtomicBoolean

/**
 * One exclusive reader for 16 kHz command PCM. The same already-verified stereo
 * recorder and warmed frontend can be handed from wake detection to Google.
 * Handoff contains only a short memory buffer around a confirmed keyword.
 */
internal class WakePcmStart(
    val mic:StereoInput,
    val front:WakeFrontEnd,
    val gain:FarFieldGain,
    private val release:()->Unit,
    val phrase:String,
    val seed:List<ShortArray>,
    val knownPrefixes:List<String> = emptyList(),
    val readyCue:Boolean=false
):AutoCloseable {
    private val closed=AtomicBoolean()
    fun read(){check(!closed.get());mic.read(front.input)}
    override fun close(){
        if(!closed.compareAndSet(false,true))return
        seed.forEach{it.fill(0)}
        release()
    }
}
