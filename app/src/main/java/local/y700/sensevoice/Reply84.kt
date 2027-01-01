package local.y700.sensevoice
import android.media.AudioTrack
import android.media.AudioTimestamp
import kotlin.math.abs

/** Playback writes and capture reads are independent. Only published frames are visible. */
internal class Reply84 {
    companion object {
        private const val RING_SIZE=32000
        val playing=ThreadLocal<Reply84>()
        @Volatile var active=false
        @Volatile var pitchMode="android"
        @Volatile var erle10=0
        @Volatile var reason="idle"
        @Volatile var failures=0
        @Volatile var delayMs=0
        @Volatile var measured=0

        /** Band-limited stereo-to-16kHz mono downsampler to avoid decimation aliasing into SpeexDSP AEC. */
        internal fun downsampleMono(pcm:ByteArray,srcRate:Int,outIndex:Long):Short{
            val totalFrames=pcm.size/4
            if(totalFrames<=0||srcRate<=0)return 0
            fun stereoAvg(frameIdx:Int):Double{
                val f=frameIdx.coerceIn(0,totalFrames-1)
                val i=f*4
                val l=(pcm[i].toInt() and 255) or (pcm[i+1].toInt() shl 8)
                val r=(pcm[i+2].toInt() and 255) or (pcm[i+3].toInt() shl 8)
                return (l+r)*0.5
            }
            val pos=outIndex.toDouble()*srcRate/16000.0
            if(srcRate<=16000){
                val base=pos.toInt()
                val frac=pos-base
                val v=stereoAvg(base)*(1.0-frac)+stereoAvg(base+1)*frac
                return v.toInt().coerceIn(-32768,32767).toShort()
            }
            val radius=srcRate.toDouble()/16000.0
            val lo=kotlin.math.ceil(pos-radius).toInt().coerceAtLeast(0)
            val hi=kotlin.math.floor(pos+radius).toInt().coerceAtMost(totalFrames-1)
            var sum=0.0
            var weightSum=0.0
            for(j in lo..hi){
                val w=1.0-abs(j-pos)/radius
                if(w>0.0){sum+=stereoAvg(j)*w;weightSum+=w}
            }
            val v=if(weightSum>0.0)sum/weightSum else stereoAvg(pos.toInt())
            return v.toInt().coerceIn(-32768,32767).toShort()
        }
    }
    private val ring=ShortArray(RING_SIZE)
    private val frame=ShortArray(320)
    private val stamp=AudioTimestamp()
    private var rate=0
    private var cursor=-1L
    private var pre=0L
    private var end=0L
    private var anchor=0L
    private var stable=0
    @Volatile var bad=false
        private set
    private var since=0L
    private var count=0
    private var sum=0L
    init{active=false;reason="waiting";erle10=0;measured=0}
    @Synchronized fun start(hz:Int,silent:Long){
        pre=silent;rate=hz;since=System.nanoTime()
    }
    @Synchronized fun write(a:AudioTrack,pcm:ByteArray,written:Long){
        if(rate==0||bad||pcm.size<4)return
        val avail=written-pre
        if(avail>0){
            val maxFrames=pcm.size/4L
            val clamped=minOf(avail,maxFrames)
            val limit=clamped*16000L/rate
            while(end<limit){
                ring[(end%RING_SIZE).toInt()]=downsampleMono(pcm,rate,end)
                end++
            }
        }
        if(!runCatching{a.getTimestamp(stamp)}.getOrDefault(false)||stamp.framePosition<=0)return
        val pos=stamp.nanoTime-(stamp.framePosition-pre)*1000000000L/rate
        if(abs(pos-anchor)<8_000_000)stable++ else stable=0
        if(cursor<0)anchor=pos else if(abs(pos-anchor)>60_000_000)fail("clock")
    }
    @Synchronized fun next():ShortArray?{
        if(bad||rate==0)return null
        val now=System.nanoTime()
        if(cursor<0){
            if(stable<1){if(now-since>700_000_000)fail("timestamp");return null}
            val elapsed=now-anchor
            if(elapsed<20_000_000)return null
            delayMs=((anchor-since)/1000000).toInt()
            cursor=(elapsed-20_000_000)*16/1000000
        }
        if(cursor<end-RING_SIZE){fail("overrun");return null}
        if(abs((now-anchor)*16/1000000-cursor-320)>1280){fail("jitter");return null}
        for(i in frame.indices)frame[i]=if(cursor+i<end)ring[((cursor+i)%RING_SIZE).toInt()] else 0
        cursor+=320
        return frame
    }
    @Synchronized fun record(n:Int){
        if(n<=0){fail("filter");return}
        if(bad)return
        active=true;reason="active"
        if(frame.any{it>50||it< -50}){
            sum+=n-10000;count++;measured=count;erle10=(sum/count).toInt()
        }
    }
    @Synchronized fun fail(why:String){if(!bad)failures++;bad=true;reason=why;active=false}
    @Synchronized fun stop(){bad=true;ring.fill(0);frame.fill(0);active=false;if(reason=="active")reason="complete"}
}