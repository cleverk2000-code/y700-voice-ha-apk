package local.y700.sensevoice

import android.content.Context
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Route recognition start/end cues through the same private output as spoken replies. */
internal class VoiceCues(context:Context){
    companion object{
        const val START_MS=120
        const val END_MS=90
        const val QUIET_MS=40L
    }
    private val output=RoutedVoiceAudio(context)
    private val worker=Executors.newSingleThreadExecutor()
    @Volatile private var pending:CountDownLatch?=null
    @Volatile private var closed=false
    @Synchronized private fun play(start:Boolean,duration:Int,alive:()->Boolean={true},complete:()->Unit={},success:Boolean=false){
        if(closed){complete();return}
        val done=CountDownLatch(1);pending=done
        try{worker.execute{
            val phase=if(success)"success" else if(start)"ready" else "end"
            try{
                val ok=output.playCue(if(success)VoicePcmCodec.successCue() else VoicePcmCodec.cue(start,duration)){!closed&&alive()}
                Log.i("Y700VoiceCue","phase="+phase+" played="+ok)
            }catch(e:Exception){Log.w("Y700VoiceCue","phase="+phase+" failure="+e.javaClass.simpleName)}
            finally{done.countDown();complete()}
        }}catch(_:Exception){done.countDown();complete()}
    }
    fun start(alive:()->Boolean={true},complete:()->Unit={}){play(true,START_MS,alive,complete)}
    fun end(){play(false,END_MS)}
    fun success(alive:()->Boolean){play(false,80,alive,success=true);awaitQuiet()}
    fun awaitQuiet(){
        pending?.await(3,TimeUnit.SECONDS)
        if(!closed)Thread.sleep(QUIET_MS)
    }
    fun speak(pcm:VoicePcm,alive:()->Boolean):Boolean=speak(pcm,1f,alive)
    fun speak(pcm:VoicePcm,volume:Float,alive:()->Boolean):Boolean{
        awaitQuiet()
        return output.play(pcm,volume){!closed&&alive()}
    }
    @Synchronized fun close(){
        closed=true;output.close();pending?.countDown();worker.shutdownNow()
    }
}
