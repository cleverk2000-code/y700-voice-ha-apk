package local.y700.sensevoice

import android.content.*
import android.media.*
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Explicit shell-only acoustic check; uses current volume and never opens a microphone. */
class StereoCheckReceiver:BroadcastReceiver(){
    companion object{
        val busy=AtomicBoolean(false)
        @Volatile var phase="idle"
        @Volatile private var again=0L
    }
    override fun onReceive(context:Context,intent:Intent){
        if(intent.action=="local.y700.REPLY84"){
            if(!WakeService.running||WakeService.micPath!="beamform"||SystemClock.elapsedRealtime()<again||!busy.compareAndSet(false,true))return
            again=SystemClock.elapsedRealtime()+90000
            val app=context.applicationContext
            thread(name="voice84-local-probe"){
                try{Probe84.run(app)}catch(e:Exception){Log.w("Y700AFE","AFE_REPLY error="+e.javaClass.simpleName)}
                finally{busy.set(false)}
            }
            return
        }
        if(intent.action!="local.y700.STEREO_CHECK"||!WakeService.running||
            WakeService.micPath!="beamform"||SystemClock.elapsedRealtime()<again||
            !busy.compareAndSet(false,true))return
        again=SystemClock.elapsedRealtime()+30000
        val token=goAsync()
        val app=context.applicationContext
        thread(name="local-stereo-check"){
            var track:AudioTrack?=null
            try{
                val manager=app.getSystemService(AudioManager::class.java)
                check(!manager.isMusicActive&&manager.mode==AudioManager.MODE_NORMAL)
                val speaker=manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    .first{it.type==AudioDeviceInfo.TYPE_BUILTIN_SPEAKER}
                val rate=48000
                val pcm=ShortArray(rate*2*4)
                val rng=java.util.Random(279)
                // A silent lead, then two independent 1.2 s band-limited noise bursts.
                for(side in 0..1){
                    var low=0.0
                    var high=0.0
                    for(i in 0 until 57600){
                        val noise=rng.nextDouble()*2-1
                        low+=.55*(noise-low)
                        high+=.055*(noise-high)
                        val ramp=minOf(1.0,i/1800.0,(57599-i)/1800.0)
                        pcm[2*(19200+side*76800+i)+side]=(4200*ramp*(low-high)).toInt().toShort()
                    }
                }
                val player=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size*2).build()
                track=player
                check(player.setPreferredDevice(speaker))
                check(player.write(pcm,0,pcm.size)==pcm.size)
                player.setVolume(.55f)
                phase="baseline"
                Thread.sleep(1050)
                check(WakeService.micPath=="beamform"&&!manager.isMusicActive)
                player.play()
                val start=SystemClock.elapsedRealtime()
                var routed=false
                while(SystemClock.elapsedRealtime()-start<4600){
                    val ms=player.playbackHeadPosition/48
                    if(ms>=4000)break
                    if(ms>=120||routed){
                        check(player.routedDevice?.id==speaker.id)
                        if(!routed)Log.i("Y700AFE","AFE_CHECK speaker=builtin volume="+manager.getStreamVolume(AudioManager.STREAM_MUSIC))
                        routed=true
                    }
                    phase=when(ms){in 400..1599->"left";in 2000..3199->"right";else->"gap"}
                    Thread.sleep(25)
                }
                Log.i("Y700AFE","AFE_CHECK done="+routed+" pair="+WakeService.micPairEvidence)
            }catch(e:Exception){
                Log.w("Y700AFE","AFE_CHECK failed="+e.javaClass.simpleName)
            }finally{
                track?.release()
                phase="idle";busy.set(false);token.finish()
            }
        }
    }
}

internal object Probe84 {
    @Volatile var ref:Reply84?=null
    @Volatile var hits=0
    fun run(c:Context){
        val audio=c.getSystemService(AudioManager::class.java)
        check(!audio.isMusicActive&&audio.mode==AudioManager.MODE_NORMAL&&RoutedVoiceAudio.mode(c)==RoutedVoiceAudio.INTERNAL)
        val player=RoutedVoiceAudio(c)
        val tts=VoiceTtsRouter(c)
        val file=java.io.File.createTempFile("probe84-",".wav",c.cacheDir)
        try{
            check(tts.awaitReady(4500))
            for((i,line) in listOf("지금은 목소리를 확인하고 있습니다.","영어로 사과는 apple 입니다.").withIndex()){
                tts.probePitch=1f
                check(tts.synthesize(line,file))
                val pcm=VoicePcmCodec.wave(file.readBytes())
                tts.probePitch=VoiceTtsOptions.pitch(c)*.01f
                check(tts.synthesize(line,file))
                val pitched=VoicePcmCodec.wave(file.readBytes())
                Log.i("Y700AFE","AFE_REPLY i=$i engineSame="+pcm.data.contentEquals(pitched.data)+" frames="+pcm.frames+" pitched="+pitched.frames)
                check(WakeService.running&&audio.mode==AudioManager.MODE_NORMAL)
                val session=Reply84()
                hits=0
                ref=session
                Reply84.playing.set(session)
                try{
                    val begin=SystemClock.elapsedRealtime()
                    val cpu=android.os.Process.getElapsedCpuTime()
                    val ok=player.play(pcm,.65f){WakeService.running&&SystemClock.elapsedRealtime()-begin<6500}
                    Thread.sleep(240)
                    Log.i("Y700AFE","AFE_REPLY i=$i ok=$ok path="+Reply84.pitchMode+" state="+Reply84.reason+
                        " frames="+Reply84.measured+" reduction10="+Reply84.erle10+" delay="+Reply84.delayMs+
                        " hits="+hits+" cpuMs="+(android.os.Process.getElapsedCpuTime()-cpu)+" ms="+(SystemClock.elapsedRealtime()-begin))
                }finally{ref=null;Reply84.playing.remove();session.stop()}
            }
        }finally{file.delete();player.close();tts.close()}
    }
}