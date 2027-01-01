package local.y700.sensevoice

import kotlin.math.*

/** In-memory only: no speaker identity, recording history, or estimated distance. */
internal object WakeFeatures {
    const val SEAMLESS="wake_seamless_command"
    const val ADAPTIVE="wake_adaptive_noise"
    const val BARGE="wake_reply_interrupt"
    const val FOLLOW="wake_follow_up"
    const val VOICE_VOLUME="wake_reply_volume"
    const val MEDIA_DUCK="wake_media_duck"
    const val SIMPLE_CUE="wake_visible_cue"
    const val STATS="wake_local_statistics"
}

internal class WakeAmbient {
    private var floor=55.0
    private var shape=1.0
    private var observed=0
    private var wakePeak=0.0
    fun rms(frame:ShortArray):Double{
        var energy=0.0
        for(x in frame)energy+=x.toDouble()*x
        return sqrt(energy/frame.size)
    }
    fun observe(level:Double,voiced:Boolean){
        if(!voiced)floor+=(level.coerceIn(10.0,2000.0)-floor)*if(level<floor)0.15 else 0.025
        wakePeak=max(level,wakePeak*0.93)
        if(observed<300)observed++
    }
    fun adapt(frame:ShortArray,voiced:Boolean){
        // Keep the calibrated detector and its speech gain. Below the speech gate,
        // trim at most 1.7 dB of sustained background after the noise estimate settles.
        val target=if(voiced||observed<60)1.0 else 1.0-((floor-90.0)/550.0).coerceIn(0.0,1.0)*0.18
        if(voiced)shape=1.0 else shape+=(target-shape)*0.16
        if(shape>=0.999)return
        for(i in frame.indices)frame[i]=(frame[i]*shape).roundToInt().toShort()
    }
    fun vad(voiced:Boolean,rms:Double,probability:Int,snr:Int):Boolean=
        voiced&&rms>=max(14.0,floor*1.23)&&(probability>=28||snr>=32)
    fun noiseDb()=db(floor)
    fun signalDb()=db(wakePeak)
    private fun db(value:Double)=(20*log10((value/32768.0).coerceAtLeast(1e-5))).roundToInt()
}

/** At most 200 ms preceding the confirmed wake. Only used on a continuous turn. */
internal class WakeLead(private val capacity:Int=10){
    private val frames=Array(capacity){ShortArray(320)}
    private var cursor=0
    private var count=0
    fun append(frame:ShortArray){
        frame.copyInto(frames[cursor]);cursor=(cursor+1)%capacity
        if(count<capacity)count++
    }
    fun take():List<ShortArray>{
        val copy=List(count){frames[(cursor-count+it+capacity)%capacity].copyOf()}
        clear()
        return copy
    }
    fun clear(){frames.forEach{it.fill(0)};cursor=0;count=0}
}

/** The gate selects the cue, never whether to discard captured command audio. */
internal class WakeSeed(val frames:List<ShortArray>,val readyCue:Boolean){
    fun clear()=frames.forEach{it.fill(0)}
}

/** 20 ms frames. Reject one residual phoneme and require speech after the wake tail.
 * If hesitant or quiet, do not speculate: fall back to the normal ready chime. */
internal class WakeSuffixGate {
    private var index=0
    private var late=0
    private var consecutive=0
    fun push(voiced:Boolean):Boolean{
        index++
        consecutive=if(voiced)consecutive+1 else 0
        if(voiced&&index>=7)late++
        return index>=9&&late>=3&&consecutive>=3
    }
    fun handoff(frames:List<ShortArray>,speech:Boolean):WakeSeed{
        // Without sustained speech, skip the wake pre-roll (often just "야").
        // Preserve every frame AFTER detection, including subthreshold speech.
        if(speech)return WakeSeed(frames,false)
        val first=(frames.size-index).coerceAtLeast(0)
        for(i in 0 until first)frames[i].fill(0)
        return WakeSeed(frames.drop(first),true)
    }
    companion object{const val MAX_FRAMES=18}
}

internal object WakeTranscript {
    // Internal control result, never sent to HA/Chrome/Groq or shown as speech.
    const val FOLLOW_READY="\u001FWAKE_READY"
    private fun prefix(phrase:String):Regex{
        val options=if(phrase=="아리야")listOf("아리야아아아아","아리야아아아","아리야아아","아리야아","아리야") else listOf(phrase)
        val patterns=options.map{word->word.trim().filterNot{it.isWhitespace()}.map{Regex.escape(it.toString())}.joinToString("\\s*")}
        return Regex("^(?:"+patterns.joinToString("|")+")(?=$|[\\s,.!?…:·])\\s*[,\\s.!?…:·]*",RegexOption.IGNORE_CASE)
    }
    fun explicit(raw:String,phrase:String,known:List<String> = emptyList()):String?{
        val text=raw.trim()
        if(phrase.isBlank()||!(prefix(phrase).containsMatchIn(text)||glued(text,phrase,known)!=null))return null
        return command(text,phrase,known)?:FOLLOW_READY
    }
    private val joinedStarts=listOf("멜론","유튜브","youtube","거실","안방","복도","주방","온도","날씨",
        "조명","전등","선풍기","공기청정기","창문","난방","보일러","오늘","내일","지금","뭐","왜","알려",
        "켜","꺼","몇","틀어","재생","볼륨","다음","이전","취소","중단")
    private fun glued(text:String,phrase:String,known:List<String>):String?{
        if(phrase!="아리야")return null
        val repeat=listOf("아리야 아","아리야아아아아","아리야아아아","아리야아아","아리야아","아리야")
        for(word in repeat){
            if(!text.startsWith(word))continue
            val rest=text.substring(word.length)
            if((joinedStarts+known).any{it.isNotBlank()&&rest.startsWith(it,ignoreCase=true)})return rest
        }
        return null
    }
    fun command(raw:String,phrase:String,known:List<String> = emptyList()):String?{
        val text=raw.trim()
        val prefix=prefix(phrase)
        // A verified KWS hit and the short pre-roll can leave only final syllables.
        // Remove them only at a token boundary. "야간" and "아리야나" are untouched.
        val clipped=Regex("^(?:리\\s*)?야(?:\\s*아){0,4}(?=$|[\\s,.!?…:·])[,\\s.!?…:·]*")
        val withoutWake=glued(text,phrase,known)?:when{
            prefix.containsMatchIn(text)->prefix.replaceFirst(text,"")
            else->if(phrase=="아리야")clipped.replaceFirst(text,"") else text
        }.trim()
        // Do not route a bare or repeatedly recognized wake word as a command.
        val isolated=withoutWake.trim(' ','.','!','?',',','…')
        if(isolated in setOf("아","야","야아","리야","리야아") || (phrase=="아리야" && isolated.replace(" ","").matches(Regex("아{2,5}"))))return null
        if(withoutWake.none{it.isLetterOrDigit()}||prefix.replaceFirst(withoutWake,"").none{it.isLetterOrDigit()})return null
        return withoutWake
    }
}

internal data class LightFollowUp(val area:String,val on:Boolean)
internal object LightFollowUpGrammar {
    private val change=Regex("""^(?:다시)?(켜|꺼)(?:줘|줘요|주세요|봐)?$""")
    fun resolve(raw:String,previous:LightFollowUp,targets:List<NamedTarget>):String?{
        val n=NameMatcher.norm(raw).trimEnd('.','!','?','。','…')
        val action=change.matchEntire(n)
        if(action!=null){
            if(!n.startsWith("다시"))return null  // too little context for a bare command
            return previous.area+" 조명 "+(if(action.groupValues[1]=="켜")"켜 줘" else "꺼 줘")
        }
        if(!n.endsWith("도"))return null
        val name=n.dropLast(1)
        if(name.isBlank())return null
        val area=targets.filter{it.domain=="area"&&AreaControl.exact(name,it)}.distinctBy{it.id}.singleOrNull()?:return null
        return area.name+" 조명 "+(if(previous.on)"켜 줘" else "꺼 줘")
    }
    const val MAX_TURNS=2
    const val WAIT_MS=2200L
}

internal object WakeReplyVolume {
    fun level(enabled:Boolean,hour:Int,ambientDb:Int):Float{
        if(!enabled)return 1f
        return if(hour>=22||hour<7)0.62f
        else (0.87f+((ambientDb+55)/18f).coerceIn(0f,1f)*0.13f)
    }
}

internal object WakeLocalStats {
    @Volatile var summary="이 실행에서 아직 호출 없음"
        private set
    private var hits=0
    private var seamless=0
    private var ready=0
    private var interrupt=0
    private var signal=-100
    private var noise=-100
    @Synchronized private fun update(){
        summary="호출 "+hits+" · 이어 말하기 "+seamless+" · 준비음 "+ready+" · 끼어들기 "+interrupt+
            " / 최근 신호 "+signal+" dBFS · 주변 기준 "+noise+" dBFS"
    }
    @Synchronized fun wake(signalDb:Int,noiseDb:Int,barge:Boolean){hits++;if(barge)interrupt++;signal=signalDb;noise=noiseDb;update()}
    @Synchronized fun command(continuous:Boolean){if(continuous)seamless++ else ready++;update()}
    @Synchronized fun clear(){hits=0;seamless=0;ready=0;interrupt=0;signal=-100;noise=-100;summary="이 실행에서 아직 호출 없음"}
}
