package local.y700.sensevoice

/** Accept only a provider's final callback. Interim hypotheses never dispatch actions.
 * Empty placeholders are not hypotheses: preserve the first nonblank result just
 * as in the pre-seamless path. A meaningful but unsafe/out-of-context first choice
 * cannot be rescued by a lower-ranked, unrelated alternative. */
internal object FinalRecognition {
    fun choices(raw:List<String?>,transform:(String)->String?):List<String>{
        val candidates=raw.mapNotNull{it?.trim()?.takeIf(String::isNotBlank)}
        val first=candidates.firstOrNull()?.let(transform)?.takeIf(String::isNotBlank)?:return emptyList()
        return (listOf(first)+candidates.drop(1).mapNotNull{transform(it)?.takeIf(String::isNotBlank)}).distinct().take(5)
    }
}

internal enum class FinalRecoveryMode{NONE,COMMAND,REPLY}
internal data class FinalRecovered(val text:String,val stable:Boolean)

/** Recovery is called ONLY from onResults after a real provider end-of-speech,
 * never from a timer, onError or onPartialResults. A complete local PCM
 * silence endpoint may provide the same endpoint evidence as the provider. Preserve just the latest
 * hypothesis in memory; never fall back when a real final choice exists. */
internal class FinalPartialHistory{
    private var text:String?=null
    private var observedAt=0L
    private var changedAt=0L
    private var consecutive=0
    fun observe(value:String?,now:Long){
        val next=value?.trim()?.takeIf{it.isNotBlank()&&it!=WakeTranscript.FOLLOW_READY}
        if(next==null){text=null;consecutive=0;return}
        if(text!=null&&NameMatcher.norm(text!!)==NameMatcher.norm(next))consecutive++
        else {changedAt=now;consecutive=1}
        text=next;observedAt=now
    }
    fun recover(raw:List<String?>,speechEnded:Boolean,now:Long,mode:FinalRecoveryMode):FinalRecovered?{
        if(mode==FinalRecoveryMode.NONE||!speechEnded||raw.any{!it.isNullOrBlank()})return null
        val candidate=text?:return null
        if(now-observedAt !in 0L..7000L||candidate.length>180)return null
        val stable=consecutive>=2||now-changedAt>=180L
        val allowed=when(mode){
            FinalRecoveryMode.COMMAND->FinalRecoveryPolicy.complete(candidate)
            FinalRecoveryMode.REPLY->FinalRecoveryPolicy.reply(candidate)
            else->false
        }
        return if(allowed)FinalRecovered(candidate,stable)else null
    }
}

internal object FinalRecoveryPolicy{
    private fun compact(text:String)=NameMatcher.norm(text).trimEnd('.','!','?','。','…')
    private val verb=Regex("(?:켜기|끄기|켜|꺼|열어|닫아|멈춰|정지해|시작해|설정해|맞춰|올려|내려|줄여|높여|틀어|재생해|재생|들려|검색해|검색|찾아|실행해|실행|보여|알려|설명해|말해|확인해|해줘|해)(?:줘요|주세요|줘|요)?$")
    private val question=Regex("(?:뭐야|뭐지|어디야|언제야|어때|누구야|왜그래|얼마야|몇도야|몇시야|몇이야|인가요|인지|이니|되나요|할까|될까|무슨뜻이야|무슨뜻|뜻이뭐야)$")
    private val mediaRequest=Regex("(?:틀어|재생해|재생|들려|검색해|검색|찾아|열어|실행해|실행|켜|꺼|멈춰|닫아|보여)(?:줘요|주세요|줘|요)?$")
    private val explicitMedia=Regex("^(?:멜론|유튜브|youtube|모르페|morphe)",RegexOption.IGNORE_CASE)
    private val directPlayback=setOf(MusicAction.PLAY,MusicAction.PAUSE,MusicAction.STOP,MusicAction.NEXT,MusicAction.PREVIOUS,
        MusicAction.INFO,MusicAction.LYRICS,MusicAction.LYRICS_OFF,MusicAction.FRAME,MusicAction.CHART,MusicAction.PLAYLIST)
    fun directMedia(text:String):Boolean{
        val n=compact(text)
        val music=MusicRouter.parse(text)
        if(music!=null&&music.action in directPlayback)return true
        if(!explicitMedia.containsMatchIn(n)||!mediaRequest.containsMatchIn(n))return false
        if(music!=null&&music.action!=MusicAction.VOLUME)return true
        val video=YouTubeRouter.parse(text)
        return video!=null&&!(video.action==YouTubeAction.OPEN&&n in setOf("유튜브","youtube","모르페","morphe"))
    }
    fun complete(text:String):Boolean{
        val n=compact(text)
        if(VoiceRetry.cancelled(text)||directMedia(text))return true
        if(n.length<4)return false
        // A bare service, room, artist/title fragment, number, or dangling particle
        // is never an action. Uncertain but completed non-media commands are
        // presented to the user for confirmation before any service dispatch.
        return AreaControl.parse(text)!=null||verb.containsMatchIn(n)||question.containsMatchIn(n)||text.trim().endsWith("?")
    }
    fun affirmative(text:String)=compact(text) in setOf("네","예","응","맞아","맞아요","실행해","실행해줘","네실행해","예실행해","응실행해","맞아실행해")
    fun reply(text:String):Boolean{
        val n=compact(text)
        return affirmative(text)||VoiceRetry.cancelled(text)||n in setOf("아니","아니요","아냐","첫번째","두번째","세번째","네번째","다섯번째","에이","비","씨","디","이")||
            Regex("^[1-5](?:번|번째)?$").matches(n)||Regex("^[abcde]$").matches(n)
    }
}
