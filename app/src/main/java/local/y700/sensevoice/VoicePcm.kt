package local.y700.sensevoice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

internal data class VoicePcm(val rate:Int,val channels:Int,val bits:Int,val data:ByteArray){
    val frameBytes:Int get()=channels*(bits/8)
    val frames:Int get()=data.size/frameBytes
    fun limitedToMillis(milliseconds:Long):VoicePcm{
        val limit=(rate*milliseconds/1000L).coerceIn(0L,frames.toLong()).toInt()
        return if(limit==frames)this else copy(data=data.copyOf(limit*frameBytes))
    }
    /** Center speech/cue audio explicitly so the output does not rely on mono expansion. */
    fun balancedStereo():VoicePcm{
        require(bits==16&&channels in 1..2&&data.size%frameBytes==0)
        val input=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val output=ByteBuffer.allocate(frames*4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames){
            val left=input.getShort().toInt()
            val center=if(channels==1)left else (left+input.getShort().toInt())/2
            output.putShort(center.toShort()).putShort(center.toShort())
        }
        return copy(channels=2,data=output.array())
    }
}
internal object VoicePcmCodec{
    /** Android TTS normally returns RIFF/WAVE PCM. Reject unsupported/truncated audio safely. */
    fun wave(bytes:ByteArray):VoicePcm{
        require(bytes.size in 44..16000000)
        val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(i:Int)=String(bytes,i,4,Charsets.US_ASCII)
        require(tag(0)=="RIFF"&&tag(8)=="WAVE")
        var pos=12;var rate=0;var channels=0;var bits=0;var format=0
        var data:ByteArray?=null
        while(pos+8<=bytes.size){
            val size=b.getInt(pos+4)
            val start=pos+8
            require(size>=0&&size<=bytes.size-start)
            when(tag(pos)){
                "fmt "->{
                    require(size>=16)
                    format=b.getShort(start).toInt() and 65535
                    channels=b.getShort(start+2).toInt() and 65535
                    rate=b.getInt(start+4)
                    bits=b.getShort(start+14).toInt() and 65535
                    if(format==65534&&size>=40)format=b.getShort(start+24).toInt() and 65535
                }
                "data"->data=bytes.copyOfRange(start,start+size)
            }
            pos=start+size+(size and 1)
        }
        require(format==1&&channels in 1..2&&rate in 8000..96000&&bits in setOf(8,16))
        val audio=requireNotNull(data)
        require(audio.isNotEmpty()&&audio.size%(channels*(bits/8))==0)
        // Convert unsigned PCM8 to PCM16 so route probes use zero-valued silence.
        if(bits==8){
            val out=ByteBuffer.allocate(audio.size*2).order(ByteOrder.LITTLE_ENDIAN)
            audio.forEach{out.putShort((((it.toInt() and 255)-128)*256).toShort())}
            return VoicePcm(rate,channels,16,out.array())
        }
        return VoicePcm(rate,channels,bits,audio)
    }
    fun cue(start:Boolean,duration:Int):VoicePcm{
        val rate=24000
        val frames=rate*duration/1000
        val buf=ByteBuffer.allocate(frames*2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames){i->
            val t=i.toDouble()/rate
            val freq=if(start)if(i<frames/2)740.0 else 990.0 else 560.0
            val env=minOf(1.0,i/120.0,(frames-1-i)/120.0)
            buf.putShort((sin(2*PI*freq*t)*env*7500).toInt().toShort())
        }
        return VoicePcm(rate,1,16,buf.array())
    }
    /** Brief success sound distinct from both recognition beeps. */
    fun successCue():VoicePcm{
        val hz=24000
        val b=ByteBuffer.allocate(hz*80/1000*2).order(ByteOrder.LITTLE_ENDIAN)
        for(i in 0 until b.capacity()/2){
            val t=i.toDouble()/hz
            val envelope=minOf(1.0,t/0.012,(0.08-t)/0.04).coerceAtLeast(0.0)
            val x=(sin(2*PI*440*t)+0.6*sin(2*PI*660*t))*2900*envelope
            b.putShort(x.toInt().toShort())
        }
        return VoicePcm(hz,1,16,b.array())
    }

}
