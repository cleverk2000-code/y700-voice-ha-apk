package local.y700.sensevoice

import android.content.Context
import android.util.Log
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Arrays

/**
 * Optional second detector for the exact default phrase. Sherpa is always the
 * primary; the helper cannot veto an existing hit. The microphone input is
 * local and only bounded in-memory windows are retained.
 */
internal class AriyaWakeDetector(
    private val primary:LocalWakeDetector,
    private var helper:LocalWakeDetector?
):LocalWakeDetector {
    override fun supplement(raw:ShortArray,processed:ShortArray,prob:Int,snr:Int):Boolean{
        val hit=primary.supplement(raw,processed,prob,snr)
        if(hit)helper?.reset()
        return hit
    }
    val hasHelper get()=helper!=null
    override fun detect(pcm:ShortArray):Boolean {
        if(primary.detect(pcm)) {
            helper?.reset()
            return true
        }
        val extra=helper ?: return false
        val hit=try{extra.detect(pcm)}catch(e:RuntimeException){
            runCatching{Log.w("Y700Ariya","Helper disabled; primary Sherpa remains active ("+e.javaClass.simpleName+")")}
            disableHelper()
            false
        }catch(e:LinkageError){
            runCatching{Log.w("Y700Ariya","Helper runtime unavailable; primary Sherpa remains active")}
            disableHelper()
            false
        }
        if(hit)reset()
        return hit
    }
    private fun disableHelper(){
        val extra=helper
        helper=null
        runCatching{extra?.close()}
    }
    override fun reset(){
        primary.reset()
        helper?.reset()
    }
    override fun close(){
        try{primary.close()}finally{disableHelper()}
    }
}

/** A high model score by itself is insufficient under overlapping noise. */
internal class AriyaWakeGate(sensitivity:Int) {
    private val energy=FloatArray(64)
    private val sortBuffer=FloatArray(64)
    private var next=0
    private var count=0
    private var ticks=0
    private var previous=Float.NEGATIVE_INFINITY
    private val cutoff=6.906755f + 0.045f*(100-sensitivity.coerceIn(0,100))

    fun feedEnergy(rmsSquared:Float) {
        energy[next]=rmsSquared
        next=(next+1)%energy.size
        if(count<energy.size)count++
    }
    fun accept(logit:Float):Boolean{
        if(ticks<2) {
            ticks++
            return false
        }
        val pair=previous.isFinite()&&logit.isFinite()&&minOf(previous,logit)>=cutoff
        previous=logit
        if(!pair||count<16)return false
        energy.copyInto(sortBuffer,endIndex=count)
        Arrays.sort(sortBuffer,0,count)
        val n=maxOf(1,count/5)
        var low=0f
        var high=0f
        for(i in 0 until n){
            low+=sortBuffer[i]
            high+=sortBuffer[count-1-i]
        }
        // The relative energy of the loud and quiet fifths over 1.28 s,
        // not a microphone distance, physical SNR, or environment reading.
        return high/n>=158.489319f*maxOf(1e-10f,low/n)
    }
    fun reset() {
        next=0
        count=0
        ticks=0
        previous=Float.NEGATIVE_INFINITY
        energy.fill(0f)
    }
}

internal class AriyaWakeNetwork private constructor(private val weights:FloatArray) {
    private val h1=FloatArray(H1)
    private val h2=FloatArray(H2)
    fun logit(input:FloatArray):Float {
        require(input.size==DIM)
        dense(input,h1,0,DIM*H1)
        val first=DIM*H1+H1
        dense(h1,h2,first,first+H1*H2)
        val last=first+H1*H2+H2
        var out=weights[last+H2]
        for(i in h2.indices)out+=h2[i]*weights[last+i]
        return out
    }
    private fun dense(input:FloatArray,out:FloatArray,w:Int,b:Int) {
        for(j in out.indices)out[j]=weights[b+j]
        for(i in input.indices) {
            val row=w+i*out.size
            for(j in out.indices)out[j]+=input[i]*weights[row+j]
        }
        for(j in out.indices)out[j]=maxOf(0f,out[j])
    }
    companion object {
        const val DIM=384
        private const val H1=40
        private const val H2=16
        private const val COUNT=DIM*H1+H1+H1*H2+H2+H2+1
        fun decode(bytes:ByteArray):AriyaWakeNetwork {
            require(bytes.size==8+COUNT*4)
            val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(b.int==0x32575241 && b.int==COUNT)
            val weights=FloatArray(COUNT){b.float}
            require(weights.all{it.isFinite()})
            return AriyaWakeNetwork(weights)
        }
    }
}

internal class AriyaEmbeddedDetector private constructor(
    private val mel:Interpreter,
    private val embed:Interpreter,
    private val network:AriyaWakeNetwork,
    sensitivity:Int
):LocalWakeDetector {
    private val gate=AriyaWakeGate(sensitivity)
    private val pcmWindow=ShortArray(1760)
    private val melHistory=FloatArray(76*32){1f}
    private val embeddings=FloatArray(AriyaWakeNetwork.DIM)
    private var frame=0
    private val melInput=buffer(1760)
    private val melOutput=buffer(8*32)
    private val embedInput=buffer(76*32)
    private val embedOutput=buffer(96)
    override fun detect(pcm:ShortArray):Boolean {
        require(pcm.size==320)
        pcm.copyInto(pcmWindow,480+frame*320)
        var energy=0f
        for(sample in pcm) {
            val v=sample/32768f
            energy+=v*v
        }
        gate.feedEnergy(energy/pcm.size)
        frame++
        if(frame<4)return false
        frame=0
        melInput.clear()
        for(sample in pcmWindow)melInput.putFloat(sample.toFloat())
        melInput.rewind()
        melOutput.clear()
        mel.run(melInput,melOutput)
        pcmWindow.copyInto(pcmWindow,0,1280,1760)
        melHistory.copyInto(melHistory,0,8*32)
        for(i in 0 until 8*32)melHistory[68*32+i]=melOutput.getFloat(i*4)/10f+2f
        embedInput.clear()
        for(value in melHistory)embedInput.putFloat(value)
        embedInput.rewind()
        embedOutput.clear()
        embed.run(embedInput,embedOutput)
        embeddings.copyInto(embeddings,0,96)
        for(i in 0 until 96)embeddings[288+i]=embedOutput.getFloat(i*4)
        return gate.accept(network.logit(embeddings))
    }
    override fun reset(){
        frame=0
        pcmWindow.fill(0)
        melHistory.fill(1f)
        embeddings.fill(0f)
        gate.reset()
    }
    override fun close(){
        try{mel.close()}finally{embed.close();reset()}
    }
    companion object {
        private fun buffer(floats:Int)=ByteBuffer.allocateDirect(floats*4).order(ByteOrder.nativeOrder())
        private fun open(context:Context,path:String):Interpreter {
            val model=context.assets.openFd(path).use{fd->
                FileInputStream(fd.fileDescriptor).use{stream->
                    stream.channel.map(FileChannel.MapMode.READ_ONLY,fd.startOffset,fd.declaredLength)
                }
            }
            return Interpreter(model,Interpreter.Options().setNumThreads(1))
        }
        fun create(context:Context,sensitivity:Int):AriyaEmbeddedDetector {
            val network=context.assets.open("wake-models/ariya-weights-v1.bin").use{AriyaWakeNetwork.decode(it.readBytes())}
            val mel=open(context,"wake-ko/ariya-mel.tflite")
            try {
                mel.resizeInput(0,intArrayOf(1,1760))
                mel.allocateTensors()
                require(mel.getInputTensor(0).dataType()==DataType.FLOAT32)
                require(mel.getOutputTensor(0).dataType()==DataType.FLOAT32)
                require(mel.getOutputTensor(0).shape().contentEquals(intArrayOf(1,1,8,32)))
                val embed=open(context,"wake-ko/ariya-embedding.tflite")
                try {
                    require(embed.getInputTensor(0).dataType()==DataType.FLOAT32)
                    require(embed.getInputTensor(0).shape().contentEquals(intArrayOf(1,76,32,1)))
                    require(embed.getOutputTensor(0).dataType()==DataType.FLOAT32)
                    require(embed.getOutputTensor(0).shape().contentEquals(intArrayOf(1,1,1,96)))
                    // Verify the two native graphs can execute before announcing
                    // availability. This is in-memory silence, never playback.
                    val detector=AriyaEmbeddedDetector(mel,embed,network,sensitivity)
                    val silence=ShortArray(320)
                    repeat(4){detector.detect(silence)}
                    detector.reset()
                    return detector
                }catch(e:Throwable){embed.close();throw e}
            }catch(e:Throwable){mel.close();throw e}
        }
    }
}
