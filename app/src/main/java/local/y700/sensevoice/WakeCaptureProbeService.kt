package local.y700.sensevoice

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** One bounded A/B measurement. Only status scalars, never PCM, cross private Binder. */
internal object SideProcessMicCheck {
    const val PREF="mic_same_uid_capture_result_2753"
    fun measure(context:Context, current:()->Boolean):String {
        if(Build.VERSION.SDK_INT<30)return "unsupported_api"
        val result=AtomicReference("unavailable")
        val endpoint=AtomicReference<Messenger?>()
        val done=CountDownLatch(1)
        val incoming=Messenger(Handler(Looper.getMainLooper()){msg->
            if(msg.what==3 && msg.sendingUid==android.os.Process.myUid()){
                result.set(msg.data.getString("summary").orEmpty().take(850));done.countDown()
            }
            true
        })
        val conn=object:ServiceConnection{
            override fun onServiceConnected(n:ComponentName?,b:IBinder?){
                if(b==null){result.set("no_binder");done.countDown();return}
                val remote=Messenger(b);endpoint.set(remote)
                try{remote.send(Message.obtain(null,1).also{it.replyTo=incoming})}
                catch(_:Exception){result.set("send_failed");done.countDown()}
            }
            override fun onServiceDisconnected(n:ComponentName?){result.set("disconnected");done.countDown()}
            override fun onNullBinding(n:ComponentName?){result.set("null_binding");done.countDown()}
            override fun onBindingDied(n:ComponentName?){result.set("binding_died");done.countDown()}
        }
        val bound=try{context.bindService(Intent(context,WakeCaptureProbeService::class.java),conn,
            Context.BIND_AUTO_CREATE or Context.BIND_INCLUDE_CAPABILITIES)}catch(_:Exception){false}
        if(!bound)return "bind_refused"
        try{
            val until=SystemClock.elapsedRealtime()+23200L
            while(current()&&SystemClock.elapsedRealtime()<until){
                if(done.await(125,TimeUnit.MILLISECONDS))return result.get()
            }
            return if(current())"timeout" else "cancelled"
        }finally{
            runCatching{endpoint.get()?.send(Message.obtain(null,2))}
            runCatching{context.unbindService(conn)}
        }
    }
}

/** A different PID; same app UID, existing permissions. Never exported or force-started. */
class WakeCaptureProbeService:Service(){
    private val active=AtomicBoolean()
    @Volatile private var opened:AudioRecord?=null
    private val mailbox by lazy { Messenger(Handler(Looper.getMainLooper()){m->
        if(m.sendingUid==android.os.Process.myUid()){
            if(m.what==2)cancel()
            if(m.what==1 && m.replyTo!=null && active.compareAndSet(false,true)){
                val target=m.replyTo
                Thread({
                    val summary=try{measure()}catch(e:Exception){"error="+e.javaClass.simpleName}
                    active.set(false)
                    runCatching{target?.send(Message.obtain(null,3).also{
                        it.data=Bundle().apply{putString("summary",summary)}
                    })}
                },"same-uid-capture-probe").start()
            }
        }
        true
    }) }
    override fun onBind(i:Intent):IBinder=mailbox.binder
    private fun cancel(){active.set(false);runCatching{opened?.stop()}}
    override fun onDestroy(){cancel();super.onDestroy()}

    private fun measure():String {
        if(Build.VERSION.SDK_INT<30)return "unsupported_api"
        val devices=getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS)
        val port=devices.firstOrNull{it.type==AudioDeviceInfo.TYPE_BUILTIN_MIC && it.id==17}
        val results=mutableListOf<String>()
        val srcs=intArrayOf(MediaRecorder.AudioSource.UNPROCESSED,MediaRecorder.AudioSource.UNPROCESSED,MediaRecorder.AudioSource.VOICE_RECOGNITION)
        val input=ShortArray(1920);val out=ShortArray(320)
        try{
            for(k in srcs.indices){
                if(!active.get())break
                if(k>0&&port==null){results.add("r"+k+"=no17");continue}
                var r:AudioRecord?=null
                try{
                    val src=srcs[k]
                    val rec=AudioRecord.Builder().setAudioSource(src).setAudioFormat(AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48000)
                        .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()).setBufferSizeInBytes(48000).build()
                    r=rec;opened=rec
                    if(rec.state!=AudioRecord.STATE_INITIALIZED || (k>0&&!rec.setPreferredDevice(port))){results.add("r"+k+"=init");continue}
                    rec.startRecording()
                    repeat(8){if(!active.get()||rec.read(input,0,1920,AudioRecord.READ_BLOCKING)<=0)throw IllegalStateException("read")}
                    val conf=rec.activeRecordingConfiguration
                    val dev=rec.routedDevice
                    val hal=conf?.format?.channelCount?:0;val hz=conf?.format?.sampleRate?:0
                    fun valid():Boolean {
                        val c=rec.activeRecordingConfiguration?:return false
                        return rec.channelCount==2 && rec.sampleRate==48000 &&
                            c.clientAudioSessionId==rec.audioSessionId && !c.isClientSilenced &&
                            c.clientAudioSource==src && c.audioSource==src &&
                            c.clientFormat.channelCount==2 && c.clientFormat.sampleRate==48000 &&
                            c.clientFormat.encoding==AudioFormat.ENCODING_PCM_16BIT &&
                            c.format.channelCount==2 && c.format.sampleRate==48000 && c.format.encoding==AudioFormat.ENCODING_PCM_16BIT &&
                            rec.routedDevice?.type==AudioDeviceInfo.TYPE_BUILTIN_MIC && (k==0||rec.routedDevice?.id==17)
                    }
                    var frames=0;var pair=false
                    var invalid=!valid()
                    if(!invalid){
                        val beam=WakeBeamformer()
                        try{
                            while(active.get()&&frames<720){
                                val n=rec.read(input,0,input.size,AudioRecord.READ_BLOCKING)
                                if(n!=1920 || (frames%25==0&&!valid())){invalid=true;break}
                                beam.process(input,out);frames++;pair=beam.pairEvidence
                                if(beam.degraded){invalid=true;break}
                            }
                            if(!valid())invalid=true
                        }finally{beam.close()}
                    }
                    val accepted=!invalid&&frames==720
                    results.add("r"+k+":src="+src+",id="+(dev?.id?:0)+",app="+rec.channelCount+",hal="+hal+",hz="+hz+
                        ",muted="+(conf?.isClientSilenced?:true)+",frames="+frames+",pair="+pair+",pass="+accepted)
                    if(accepted)break
                }catch(e:Exception){results.add("r"+k+"="+e.javaClass.simpleName)}
                finally{runCatching{r?.stop()};runCatching{r?.release()};opened=null}
            }
        }finally{input.fill(0);out.fill(0)}
        return results.joinToString(";").ifEmpty{"cancelled"}
    }
}
