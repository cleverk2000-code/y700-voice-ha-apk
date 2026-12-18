package local.y700.sensevoice
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class VoiceRetryTest{
    private fun outcome(s:String)=VoiceRetry.outcome(JSONObject(s))
    @Test fun explicitIntentErrorsRetry(){
        assertTrue(outcome("""{"response_type":"error","data":{"code":"no_intent_match"}}""").retry)
        assertTrue(outcome("""{"response_type":"error","data":{"code":"no_valid_targets"}}""").retry)
        assertFalse(outcome("""{"response_type":"error","data":{"code":"failed_to_handle"}}""").retry)
        assertFalse(outcome("""{"response_type":"error","data":{"code":"no_valid_targets","success":[{}]}}""").retry)
        assertFalse(outcome("""{"response_type":"action_done","data":{"failed":[{}]}}""").retry)
        assertFalse(outcome("""{"response_type":"action_done","data":{"failed":[{}]}}""").success)
        assertTrue(outcome("""{"response_type":"action_done","data":{"success":[{}],"failed":[]}}""").success)
        assertTrue(outcome("""{"response_type":"query_answer"}""").success)
        assertFalse(outcome("""{}""").success)
    }
    @Test fun silentRetryCancelsButFirstAttemptCanRetry(){
        assertFalse(VoiceRetry.cancelOnSilence(0))
        for(i in 1..VoiceRetry.MAX_RETRIES)assertTrue(VoiceRetry.cancelOnSilence(i))
        assertTrue(GoogleSpeech.noSpeechError(android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT,false))
        assertTrue(GoogleSpeech.noSpeechError(android.speech.SpeechRecognizer.ERROR_NO_MATCH,false))
        assertFalse(GoogleSpeech.noSpeechError(android.speech.SpeechRecognizer.ERROR_NO_MATCH,true))
        assertFalse(GoogleSpeech.noSpeechError(android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT,true))
        assertFalse(GoogleSpeech.noSpeechError(android.speech.SpeechRecognizer.ERROR_NETWORK,false))
        assertFalse(GoogleSpeech.noSpeechError(android.speech.SpeechRecognizer.ERROR_AUDIO,false))
    }
    @Test fun retrySilenceTimer(){
        val looper=android.os.Looper.getMainLooper()
        val shadow=org.robolectric.Shadows.shadowOf(looper)
        val h=android.os.Handler(looper)
        var count=0
        val initial=RetrySilenceTimer(h,VoiceRetry.silenceTimeout(0)){count++}
        initial.ready()
        shadow.idleFor(2,java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(0,count)
        for(i in 1..3){
            val timer=RetrySilenceTimer(h,VoiceRetry.silenceTimeout(i)){count++}
            timer.ready()
            shadow.idleFor(1499,java.util.concurrent.TimeUnit.MILLISECONDS)
            assertEquals(i-1,count)
            timer.ready() // duplicate provider callback cannot extend the deadline
            shadow.idleFor(1,java.util.concurrent.TimeUnit.MILLISECONDS)
            assertEquals(i,count)
        }
        val speech=RetrySilenceTimer(h,1500){count++}
        speech.ready()
        shadow.idleFor(1200,java.util.concurrent.TimeUnit.MILLISECONDS)
        speech.stop()
        shadow.idleFor(5,java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(3,count)
        val early=RetrySilenceTimer(h,1500){count++}
        early.stop();early.ready()
        shadow.idleFor(2,java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(3,count)
    }
    @Test fun cancelAndBudget(){
        assertTrue(VoiceRetry.cancelled("취소해 줘"))
        assertTrue(VoiceRetry.cancelled("그만"))
        assertFalse(VoiceRetry.cancelled("거실 불 꺼"))
        assertEquals(3,VoiceRetry.MAX_RETRIES)
        assertTrue(VoiceRetry.failurePrompt("인식 실패",2).contains("다시 말씀"))
        assertFalse(VoiceRetry.failurePrompt("인식 실패",3).contains("다시 말씀"))
    }
}
