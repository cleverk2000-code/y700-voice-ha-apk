package local.y700.sensevoice

import android.content.Context
import android.media.*
import android.os.SystemClock
import android.util.Log

/** Only routes our own PCM track. Never changes global mode, communication device or BT connection. */
internal class RoutedVoiceAudio(context:Context){
    companion object{
        const val KEY="voice_output_device"
        const val INTERNAL="internal"
        const val BLUETOOTH="bluetooth"
        const val SYSTEM="system"
        @Volatile var lastRoute="아직 음성 출력 시험 전"
            private set
        fun mode(c:Context)=prefs(c).getString(KEY,INTERNAL)?:INTERNAL
        fun bluetooth(type:Int)=type in setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,AudioDeviceInfo.TYPE_BLE_SPEAKER,AudioDeviceInfo.TYPE_HEARING_AID)
        fun routeMatches(mode:String,type:Int?,targetId:Int?,actualId:Int?):Boolean=when(mode){
            INTERNAL->type==AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            BLUETOOTH->type!=null&&bluetooth(type)&&targetId!=null&&targetId==actualId
            else->type!=null
        }
    }
    private val c=context.applicationContext
    private val am=c.getSystemService(AudioManager::class.java)
    @Volatile private var closed=false
    private fun name(device:AudioDeviceInfo?)=device?.let{
        if(it.type==AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)"내장 스피커" else it.productName.toString().ifBlank{"장치 "+it.type}
    }?:"미확인"
    private fun failure(message:String):Boolean{lastRoute=message;return false}
    private fun preferred(mode:String):AudioDeviceInfo?{
        val devices=am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?:return null
        return when(mode){
            INTERNAL->devices.firstOrNull{it.type==AudioDeviceInfo.TYPE_BUILTIN_SPEAKER}
            BLUETOOTH->devices.firstOrNull{it.type==AudioDeviceInfo.TYPE_BLUETOOTH_A2DP}
                ?:devices.firstOrNull{it.type==AudioDeviceInfo.TYPE_BLE_SPEAKER}
                ?:devices.firstOrNull{it.type==AudioDeviceInfo.TYPE_BLE_HEADSET}
                ?:devices.firstOrNull{bluetooth(it.type)&&it.type!=AudioDeviceInfo.TYPE_BLUETOOTH_SCO}
            else->null
        }
    }
    /** Play cues and speech with the same media routing and explicit equal L/R samples. */
    @Synchronized fun playCue(pcm:VoicePcm,alive:()->Boolean={true}):Boolean{
        val mode=mode(c)
        return playTrack(pcm,alive,mode,100).also{
            Log.i("Y700VoiceCue","media_stereo_ok="+it+" mode="+mode)
        }
    }
    /** Prime with silent PCM and verify the actual route before sending any audible samples. */
    @Synchronized fun play(pcm:VoicePcm,alive:()->Boolean={true}):Boolean=play(pcm,1f,alive)
    @Synchronized fun play(pcm:VoicePcm,volume:Float,alive:()->Boolean):Boolean=playTrack(pcm,alive,mode(c),VoiceTtsOptions.pitch(c),volume)
    private fun playTrack(source:VoicePcm,alive:()->Boolean,mode:String,pitch:Int,volume:Float=1f):Boolean{
        if(closed||!alive())return false
        var track:AudioTrack?=null
        fun active()=!closed&&alive()&&!Thread.currentThread().isInterrupted
        try{
            val target=preferred(mode)
            if(mode!=SYSTEM&&target==null)return failure("선택한 출력 장치 없음 · 음성 미출력")
            val pcm=source.balancedStereo()
            val session=Reply84.playing.get()
            val converted=if(pitch!=100&&(session!=null||Voice84.on(c,"pitch_preprocess")))
                runCatching{WakeFrontEndNative.pitch84(pcm.data,pcm.rate,pitch)}.getOrNull() else null
            val bytes=converted?:pcm.data
            if(pitch!=100)Reply84.pitchMode=if(converted!=null)"sonic" else "android"
            val ref=if(pitch==100||converted!=null)session else null
            if(ref==null)session?.fail("pitch")
            val channel=AudioFormat.CHANNEL_OUT_STEREO
            val min=AudioTrack.getMinBufferSize(pcm.rate,channel,AudioFormat.ENCODING_PCM_16BIT)
            if(min<=0)return failure("음성 출력 형식 미지원")
            val frame=pcm.frameBytes
            val buffer=((maxOf(min,pcm.rate*frame/10)+frame-1)/frame)*frame
            val a=AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(pcm.rate).setChannelMask(channel).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(buffer).setTransferMode(AudioTrack.MODE_STREAM).build()
            track=a
            if(a.state!=AudioTrack.STATE_INITIALIZED)return failure("음성 출력 초기화 실패")
            if(target!=null&&!a.setPreferredDevice(target))return failure("출력 장치 지정 거부 · 음성 미출력")
            // Use per-track routing only. The silent pre-roll also avoids clipping the first word.
            val zero=ByteArray((pcm.rate*frame/25).coerceAtLeast(frame))
            var written=0L
            fun put(data:ByteArray,verify:Boolean,deadline:Long):Boolean{
                var off=0
                while(off<data.size&&active()&&SystemClock.elapsedRealtime()<deadline){
                    if(verify&&mode!=SYSTEM&&!routeMatches(mode,a.routedDevice?.type,target?.id,a.routedDevice?.id))return false
                    val n=a.write(data,off,minOf(data.size-off,buffer),AudioTrack.WRITE_NON_BLOCKING)
                    if(n<0)return false
                    if(n==0){Thread.sleep(5);continue}
                    off+=n;written+=n/frame
                    if(verify)ref?.write(a,bytes,written)
                }
                return off==data.size&&active()
            }
            a.setVolume(volume.coerceIn(0f,1f))
            a.play()
            // Speech pitch is independent of the engine synthesis rate. Keep cues at 100%.
            if(pitch!=100&&converted==null){
                a.playbackParams=PlaybackParams().allowDefaults()
                    .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_FAIL)
                    .setSpeed(1f).setPitch(pitch/100f)
                val actualParams=a.playbackParams
                if(kotlin.math.abs(actualParams.pitch-pitch/100f)>0.001f||kotlin.math.abs(actualParams.speed-1f)>0.001f)
                    return failure("음성 피치 적용 실패")
                Log.i("Y700TTS","playback_pitch=$pitch speed=100")
            }
            val probeEnd=SystemClock.elapsedRealtime()+900
            var actual:AudioDeviceInfo?=null
            do{
                if(!put(zero,false,probeEnd))break
                Thread.sleep(15)
                actual=a.routedDevice
                if(routeMatches(mode,actual?.type,target?.id,actual?.id))break
            }while(active()&&SystemClock.elapsedRealtime()<probeEnd)
            if(!active())return false
            if(!routeMatches(mode,actual?.type,target?.id,actual?.id))
                return failure("출력 경로 불일치 ("+name(actual)+") · 음성 미출력")
            lastRoute="실제 출력: "+name(actual)
            ref?.start(pcm.rate,written)
            val deadline=SystemClock.elapsedRealtime()+bytes.size/frame*1000L/pcm.rate+4000
            if(!put(bytes,true,deadline))return failure("음성 출력 중단 또는 경로 변경")
            while(active()&&SystemClock.elapsedRealtime()<deadline){
                if(mode!=SYSTEM&&!routeMatches(mode,a.routedDevice?.type,target?.id,a.routedDevice?.id))
                    return failure("음성 재생 중 경로 변경")
                ref?.write(a,bytes,written)
                val head=a.playbackHeadPosition.toLong() and 0xffffffffL
                if(head>=written)return true
                Thread.sleep(10)
            }
            return failure("음성 재생 완료 확인 실패")
        }catch(_:InterruptedException){Thread.currentThread().interrupt();return false}
        catch(e:Exception){return failure("음성 출력 실패 · "+e.javaClass.simpleName)}
        finally{
            track?.let{a->try{a.stop()}catch(_:Exception){};try{a.release()}catch(_:Exception){}}
        }
    }
    fun close(){closed=true}
}
