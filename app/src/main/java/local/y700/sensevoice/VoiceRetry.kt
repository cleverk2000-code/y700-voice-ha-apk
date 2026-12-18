package local.y700.sensevoice

import org.json.JSONObject

internal open class RetryableVoice(message:String):Exception(message)
internal class NoSpeechVoice(message:String):RetryableVoice(message)
internal class SilentCancelVoice:Exception("무음으로 음성 명령을 취소했습니다.")
internal class CancelVoice:Exception("음성 명령을 취소했습니다.")
internal class UncertainCommand:Exception("명령 처리 결과를 확인할 수 없습니다. 기기 상태를 확인해 주세요.")
internal data class AssistOutcome(val reply:String,val success:Boolean,val retry:Boolean)
internal object VoiceRetry{
    const val MAX_RETRIES=3
    const val RETRY_SILENCE_MS=1500L
    fun silenceTimeout(retries:Int)=if(retries>0)RETRY_SILENCE_MS else 0L
    fun cancelOnSilence(retries:Int)=retries>0
    fun cancelled(text:String):Boolean{
        val n=NameMatcher.norm(text).trim('.','!','?').removeSuffix("요")
        return n in setOf("취소","취소해","취소해줘","취소해주세요","그만","그만해","그만해줘","그만해주세요","중단","중단해","중단해줘")
    }
    fun failurePrompt(reason:String,retries:Int):String{
        val cleaned=reason.trim().trimEnd('.','!','?').take(120)
        return if(retries<MAX_RETRIES)cleaned+". 다시 말씀해 주세요." else cleaned+". 음성 대기를 종료합니다."
    }
    fun outcome(obj:JSONObject):AssistOutcome{
        val speech=obj.optJSONObject("speech")?.optJSONObject("plain")?.optString("speech")?.takeIf{it.isNotBlank()}
        val data=obj.optJSONObject("data")
        val successCount=data?.optJSONArray("success")?.length()?:0
        val failedCount=data?.optJSONArray("failed")?.length()?:0
        val code=data?.optString("code","")?:""
        val type=obj.optString("response_type","")
        if(type=="error"){
            if(successCount>0||failedCount>0)return AssistOutcome(speech?:"일부 명령이 처리되지 않았습니다. 기기 상태를 확인해 주세요.",false,false)
            return when(code){
                "no_intent_match"->AssistOutcome("명령을 이해하지 못했습니다.",false,true)
                "no_valid_targets"->AssistOutcome("해당 기기를 찾지 못했습니다.",false,true)
                else->AssistOutcome(speech?:"명령 처리 결과를 확인할 수 없습니다. 기기 상태를 확인해 주세요.",false,false)
            }
        }
        if(failedCount>0)return AssistOutcome(speech?:"일부 기기 제어에 실패했습니다. 기기 상태를 확인해 주세요.",false,false)
        if(type in setOf("action_done","query_answer"))return AssistOutcome(speech?:"응답이 없습니다.",true,false)
        return AssistOutcome(speech?:"명령 처리 결과를 확인할 수 없습니다.",false,false)
    }
}
