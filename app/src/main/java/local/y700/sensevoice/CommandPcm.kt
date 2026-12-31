package local.y700.sensevoice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.*
import android.speech.*
import android.system.*
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/** Mono 16 kHz Google input after stereo spatial filtering. No recording on disk. */
internal class CommandPcm:AutoCloseable {
    private val pipe=ParcelFileDescriptor.createPipe()
    private val reader=ParcelFileDescriptor.AutoCloseInputStream(pipe[0])
    private val bytes=ByteArray(640)
    private val samples=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    @Volatile var consumed=0
        private set
    private var written=0
    fun attach(intent:Intent){
        check(Build.VERSION.SDK_INT>=33)
        val fd=pipe[1].fileDescriptor
        Os.fcntlInt(fd,OsConstants.F_SETFL,Os.fcntlInt(fd,OsConstants.F_GETFL,0) or OsConstants.O_NONBLOCK)
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE,pipe[0])
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT,1)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE,16000)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING,AudioFormat.ENCODING_PCM_16BIT)
    }
    fun write(frame:ShortArray,active:()->Boolean){
        samples.rewind()
        samples.put(frame)
        val deadline=SystemClock.elapsedRealtime()+1200
        while(active()){
            try{
                check(Os.write(pipe[1].fileDescriptor,bytes,0,bytes.size)==bytes.size)
                written+=bytes.size
                consumed=written-reader.available()
                if(written>=48000)check(consumed>0)
                return
            }catch(e:ErrnoException){
                if(e.errno!=OsConstants.EAGAIN||SystemClock.elapsedRealtime()>=deadline)throw e
                Thread.sleep(10)
            }
        }
    }
    fun eof(){runCatching{pipe[1].close()}}
    override fun close(){eof();runCatching{reader.close()};bytes.fill(0)}

    companion object {
        // DUMP-protected activity only. Send synthetic silence, never captured audio.
        @JvmStatic fun probe(c:android.app.Activity){
            if(Build.VERSION.SDK_INT<33){c.finish();return}
            val done=AtomicBoolean()
            val pipe=CommandPcm()
            var recognizer:SpeechRecognizer?=null
            val main=Handler(Looper.getMainLooper())
            fun stop(reason:String){
                if(!done.compareAndSet(false,true))return
                main.post{
                    Log.i("Y700PCM","PCM_PROBE consumed="+pipe.consumed+" reason="+reason)
                    runCatching{recognizer?.cancel();recognizer?.destroy()}
                    pipe.close()
                    c.finish()
                }
            }
            try{
                val intent=Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE,"ko-KR")
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true)
                pipe.attach(intent)
                val r=SpeechRecognizer.createSpeechRecognizer(c,checkNotNull(GoogleSpeech.component(c)))
                recognizer=r
                r.setRecognitionListener(object:RecognitionListener{
                    override fun onReadyForSpeech(params:Bundle?){}
                    override fun onBeginningOfSpeech(){}
                    override fun onEndOfSpeech(){}
                    override fun onError(error:Int){stop("code"+error)}
                    override fun onResults(results:Bundle?){stop("result")}
                    override fun onPartialResults(results:Bundle?){}
                    override fun onEvent(eventType:Int,params:Bundle?){}
                    override fun onRmsChanged(rmsdB:Float){}
                    override fun onBufferReceived(buffer:ByteArray?){}
                })
                r.startListening(intent)
                main.postDelayed({stop("timeout")},5500)
                Thread{
                    try{
                        WakeFrontEnd(WakeFrontEndProfile.BEAMFORM).use{front->
                            val level=FarFieldGain()
                            repeat(150){
                                if(done.get())return@Thread
                                front.advance()
                                level.apply(front.output,1f,front.speechProb,front.snrTenths)
                                pipe.write(front.output){!done.get()}
                                Thread.sleep(20)
                            }
                        }
                        pipe.eof()
                    }catch(t:Throwable){stop(t.javaClass.simpleName)}
                }.start()
            }catch(t:Throwable){stop(t.javaClass.simpleName)}
        }
    }
}
