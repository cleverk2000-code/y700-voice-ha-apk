package local.y700.sensevoice

import kotlin.math.pow
import kotlin.math.roundToInt

internal object WakeTuning {
    const val MODE="wake_engine"
    const val PHRASE="sherpa_wake_phrase"
    const val SENSITIVITY="wake_sensitivity"
    const val GAIN="wake_gain_db"
    const val SHERPA="sherpa"
    const val NABU="nabu"
    const val DEFAULT_PHRASE="아리야"
    const val ARIYA_HELPER="ariya_wake_helper"
    fun useAriyaHelper(engine:String?,rawPhrase:String,enabled:Boolean)=enabled&&engine==SHERPA&&phrase(rawPhrase)==DEFAULT_PHRASE
    const val LISTEN_TEST="settings_kws_test"
    const val SPEECH_TEST="settings_stt_test"
    const val TEST_MS=20_000L
    fun phrase(raw:String)=raw.trim().replace(Regex("""\s+""")," ")
        .takeIf{it.length in 3..24&&it.count{c->c!=' '}>=3&&it.all{c->c in '가'..'힣'||c==' '}}
    fun gain(db:Int)=10.0.pow(db.coerceIn(-6,12)/20.0).toFloat()
    fun sample(raw:Short,scale:Float)=(raw*scale).roundToInt().coerceIn(-32768,32767).toShort()
    fun sherpaThreshold(sensitivity:Int)=0.85f-0.005f*sensitivity.coerceIn(0,100)
    fun keywordCutoff(phrase:String,sensitivity:Int):Float {
        val base=sherpaThreshold(sensitivity)
        return if(phrase==DEFAULT_PHRASE)base-0.05f*sensitivity.coerceIn(0,100)/100f else base
    }
    fun variants(phrase:String):List<String> = if(phrase==DEFAULT_PHRASE)
        listOf(phrase,phrase+"아",phrase+"아아",phrase+" 아") else listOf(phrase)
    fun variantCutoff(phrase:String,sensitivity:Int,extended:Boolean):Float {
        val base=keywordCutoff(phrase,sensitivity)
        return if(extended && phrase==DEFAULT_PHRASE)
            base-0.035f*sensitivity.coerceIn(0,100)/100f else base
    }
    fun nabuThreshold(sensitivity:Int)=0.95f-0.002f*sensitivity.coerceIn(0,100)
}

// The bundled SentencePiece model is unigram. Only normalized Hangul syllables
// and word boundaries are accepted, so its scored normal pieces suffice here.
internal class HangulWakeTokens(lines:Sequence<String>) {
    private data class Piece(val text:String,val score:Double)
    private val index=lines.mapNotNull{line->
        val p=line.split('\t',limit=2)
        val word=p.first()
        val score=p.getOrNull(1)?.toDoubleOrNull()
        if(word.isNotEmpty()&&word.all{it=='▁'||it in '가'..'힣'}&&score!=null) Piece(word,score) else null
    }.groupBy{it.text[0]}
    fun encode(phrase:String):List<String>?{
        val normalized=WakeTuning.phrase(phrase)?:return null
        val input="▁"+normalized.replace(' ','▁')
        val best=DoubleArray(input.length+1){Double.NEGATIVE_INFINITY}
        val chosen=arrayOfNulls<Piece>(input.length+1)
        best[0]=0.0
        for(i in input.indices) if(best[i].isFinite()){
            for(p in index[input[i]].orEmpty()){
                val end=i+p.text.length
                if(end<=input.length&&input.startsWith(p.text,i)&&best[i]+p.score>best[end]){
                    best[end]=best[i]+p.score;chosen[end]=p
                }
            }
        }
        if(!best.last().isFinite())return null
        val result=mutableListOf<String>()
        var end=input.length
        while(end>0){
            val p=chosen[end]?:return null
            result.add(p.text);end-=p.text.length
        }
        return result.asReversed()
    }
}
