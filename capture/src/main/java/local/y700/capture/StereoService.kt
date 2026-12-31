package local.y700.capture

import android.app.Activity
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.media.*
import android.os.*

class MainActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == 0) finish()
        else requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 1)
    }
    override fun onRequestPermissionsResult(code:Int, permissions:Array<out String>, results:IntArray) {
        super.onRequestPermissionsResult(code,permissions,results)
        finish()
    }
}

// Bound only for the lifetime of Voice's microphone foreground service session.
// A synchronous pull limits audio in transit to one frame. No network or file access.
class StereoService : Service() {
    private var session: Session? = null
    override fun onBind(intent:Intent):IBinder = Session().also { session=it }
    override fun onUnbind(intent:Intent):Boolean {
        session?.close()
        session=null
        return false
    }
    override fun onDestroy() { session?.close(); super.onDestroy() }

    private inner class Session : Binder() {
        private val frame = ByteArray(3840)
        private var mic: AudioRecord? = null
        private var ended=false
        private var count=0
        private fun open():AudioRecord {
            val format=AudioFormat.Builder().setSampleRate(48000)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
            val r=AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.UNPROCESSED)
                .setAudioFormat(format).setBufferSizeInBytes(48000).build()
            mic=r
            r.startRecording()
            check(r.recordingState==AudioRecord.RECORDSTATE_RECORDING)
            repeat(8){ readFrame(r) }
            return r
        }
        private fun readFrame(r:AudioRecord) {
            var offset=0
            val limit=SystemClock.elapsedRealtime()+500
            while(offset<frame.size) {
                val n=r.read(frame,offset,frame.size-offset,AudioRecord.READ_NON_BLOCKING)
                check(n>=0 && SystemClock.elapsedRealtime()<limit)
                if(n==0) SystemClock.sleep(3) else offset+=n
            }
        }
        private fun validate(r:AudioRecord) {
            val c=checkNotNull(r.activeRecordingConfiguration)
            check(!c.isClientSilenced && c.clientAudioSessionId==r.audioSessionId)
            check(c.audioSource==9 && c.clientAudioSource==9)
            check((r.routedDevice ?: c.audioDevice)?.type==AudioDeviceInfo.TYPE_BUILTIN_MIC)
            for(f in listOf(c.clientFormat,c.format)) {
                check(f.channelCount==2 && f.sampleRate==48000 && f.encoding==AudioFormat.ENCODING_PCM_16BIT)
            }
        }
        @Synchronized fun close() {
            ended=true
            val r=mic ?: return
            mic=null
            runCatching { r.stop() }
            r.release()
        }
        @Synchronized override fun onTransact(code:Int,data:Parcel,reply:Parcel?,flags:Int):Boolean {
            if(code !in 1..2 || reply==null) return super.onTransact(code,data,reply,flags)
            data.enforceInterface("local.y700.capture.StereoV1")
            val uid=Binder.getCallingUid()
            if(packageManager.getPackageUid("local.y700.googlevoice",0)!=uid ||
                packageManager.checkSignatures(uid,android.os.Process.myUid())!=PackageManager.SIGNATURE_MATCH)
                throw SecurityException()
            val token=Binder.clearCallingIdentity()
            try {
                if(code==2){close();reply.writeNoException();return true}
                check(!ended)
                val r=mic ?: open()
                readFrame(r)
                if(count++%25==0) validate(r)
                reply.writeNoException()
                reply.writeByteArray(frame)
                return true
            } catch(e:Exception) {
                close()
                android.util.Log.w("Y700Stereo","Capture stopped at frame "+count,e)
                throw IllegalStateException("Stereo input unavailable")
            } finally { Binder.restoreCallingIdentity(token) }
        }
    }
}
