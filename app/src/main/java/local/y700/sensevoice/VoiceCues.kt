package local.y700.sensevoice

import android.content.Context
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
    @Synchronized private fun play(start:Boolean,duration:Int){
        if(closed)return
        val done=CountDownLatch(1);pending=done
        try{worker.execute{
            try{output.play(VoicePcmCodec.cue(start,duration)){!closed}}
            finally{done.countDown()}
        }}catch(_:Exception){done.countDown()}
    }
    fun start(){play(true,START_MS)}
    fun end(){play(false,END_MS)}
    fun awaitQuiet(){
        pending?.await(3,TimeUnit.SECONDS)
        if(!closed)Thread.sleep(QUIET_MS)
    }
    fun speak(pcm:VoicePcm,alive:()->Boolean):Boolean{
        awaitQuiet()
        return output.play(pcm){!closed&&alive()}
    }
    @Synchronized fun close(){
        closed=true;output.close();pending?.countDown();worker.shutdownNow()
    }
}
