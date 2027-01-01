package local.y700.sensevoice
import android.media.AudioTrack
import android.media.AudioTimestamp
import kotlin.math.abs

/** Playback writes and capture reads are independent. Only published frames are visible. */
internal class Reply84 {
    companion object {
        val playing=ThreadLocal<Reply84>()
        @Volatile var active=false
        @Volatile var pitchMode="android"
        @Volatile var erle10=0
        @Volatile var reason="idle"
        @Volatile var failures=0
        @Volatile var delayMs=0
        @Volatile var measured=0
    }
    private val ring=ShortArray(16000)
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
        if(rate==0||bad)return
        val limit=(written-pre)*16000/rate
        while(end<limit){
            val k=(end*rate/16000).toInt()*4
            fun sample(i:Int)=(pcm[i].toInt() and 255) or (pcm[i+1].toInt() shl 8)
            ring[(end%16000).toInt()]=((sample(k)+sample(k+2))/2).toShort()
            end++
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
        if(cursor<end-16000){fail("overrun");return null}
        if(abs((now-anchor)*16/1000000-cursor-320)>1280){fail("jitter");return null}
        for(i in frame.indices)frame[i]=if(cursor+i<end)ring[((cursor+i)%16000).toInt()] else 0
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