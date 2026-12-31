package local.y700.sensevoice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.*
import android.speech.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

// Keep the tablet's local UI, cue sounds and physical mic out of a BOX session.
@android.annotation.TargetApi(33)
internal class BoxSpeech(private val c:Context,private val partial:(String)->Unit) {
    private val main=Handler(Looper.getMainLooper())
    private val pipe=ParcelFileDescriptor.createPipe()
    private val output=ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
    private val writer=Executors.newSingleThreadExecutor()
    private val result=CompletableFuture<String>()
    private val stopped=AtomicBoolean()
    private var recognizer:SpeechRecognizer?=null
    private val timeout=Runnable { close() }
    init {
        main.post {
            if(stopped.get()) return@post
            runCatching {
                check(Build.VERSION.SDK_INT>=33)
                val component=checkNotNull(GoogleSpeech.component(c))
                val r=SpeechRecognizer.createSpeechRecognizer(c,component)
                recognizer=r
                r.setRecognitionListener(object:RecognitionListener {
                    override fun onReadyForSpeech(params:Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB:Float) {}
                    override fun onBufferReceived(buffer:ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error:Int){result.complete("");close()}
                    override fun onEvent(eventType:Int,params:Bundle?) {}
                    private fun text(b:Bundle?)=b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty().take(300)
                    override fun onPartialResults(b:Bundle?){if(!stopped.get())text(b).takeIf{it.isNotBlank()}?.let(partial)}
                    override fun onResults(b:Bundle?){result.complete(text(b));close()}
                })
                r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE,"ko-KR")
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true)
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,5)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE,pipe[0])
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT,1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE,16000)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING,AudioFormat.ENCODING_PCM_16BIT))
                main.postDelayed(timeout,19000)
            }.onFailure { close() }
        }
    }
    fun feed(data:ByteArray){
        if(!stopped.get()) runCatching {writer.execute {runCatching {output.write(data,1,data.size-1)}}}
    }
    fun finish():String {
        runCatching {writer.execute {runCatching {output.close()}}}
        return try {result.get(6,TimeUnit.SECONDS)} finally {close()}
    }
    fun close(){
        if(!stopped.compareAndSet(false,true))return
        result.complete("")
        main.removeCallbacks(timeout)
        main.post{ recognizer?.destroy();recognizer=null }
        runCatching { pipe[0].close() }
        runCatching { output.close() }
        writer.shutdownNow()
    }
}
