package local.y700.sensevoice

import java.text.Normalizer
import java.util.Locale

internal object MelonConsensus {
    private val variant=Regex("""\b(?:live|acoustic|instrumental|inst|karaoke|remix|cover|concert|tour|ver|version|remaster(?:ed)?)\b|라이브|공연|반주|노래방|리믹스|커버""",RegexOption.IGNORE_CASE)
    private val titleVersion=Regex("""(?:\([^()]*\)|\[[^\[\]]*])\s*$|\s[–—-]\s[^\n]+$|(?:\bLive at\b|\bLive in (?:Concert|Tokyo|Seoul)\b).*$""",RegexOption.IGNORE_CASE)
    private val requestedVariant=Regex("""(?:\b(?:live|acoustic|instrumental|karaoke|remix|cover|remaster(?:ed)?)(?:\s+(?:ver\.?|version))?\s*$|(?:라이브|공연|반주|노래방|리믹스|커버)(?:\s*버전)?\s*$)""",RegexOption.IGNORE_CASE)
    private val guest=Regex("""\((?:feat\.?|featuring|with)\s+""",RegexOption.IGNORE_CASE)
    private val percent=Regex("""(?:\d|[일이삼사오육칠팔구십백천])\s*(?:%|퍼센트)""")
    internal fun norm(s:String)=Normalizer.normalize(s,Normalizer.Form.NFKC).lowercase(Locale.ROOT).filter{it.isLetterOrDigit()||it=='%'}
    fun safeNumber(query:String,title:String):Boolean {
        if(!percent.containsMatchIn(query))return true
        val q=MelonArtistAlias.normalizePercent(query)
        val t=MelonArtistAlias.normalizePercent(title)
        return Regex("""\d+\s*%""").findAll(q).map{it.value.replace(" ","")}.toList()
            .let { expected->expected.isNotEmpty()&&Regex("""\d+\s*%""").findAll(t).map{it.value.replace(" ","")}.toList()==expected }
    }
    fun standard(query:String,track:MelonWebLogic.Track)=
        requestedVariant.containsMatchIn(query)||(!titleVersion.findAll(track.title).any{variant.containsMatchIn(it.value)}&&!variant.containsMatchIn(track.album))
    data class Pick(val track:MelonWebLogic.Track?=null,val ambiguous:Boolean=false,val choices:List<MelonWebLogic.Track> = emptyList())
    fun choose(query:String,items:List<MelonWebLogic.Track>):Pick {
        val rows=items.filter{safeNumber(query,it.title)&&standard(query,it)}.distinctBy{it.id}
        if(rows.isEmpty())return Pick()
        // Explicitly matching artists outrank title-only candidates, never vice versa.
        val identified=rows.filter{MelonWebLogic.matches(query,it.title,it.artist)}
        val candidates=identified.ifEmpty{rows}
        val groups=candidates.groupBy{ norm(it.title) to norm(it.artist.substringBefore('(')) }
        if(groups.size==1)return Pick(groups.values.first().maxByOrNull{if(it.album.isBlank())0 else 1})
        // For an exact base title prefer the unfeatured recording when an artist
        // was named; don't collapse a distinct featured title into that recording.
        if(identified.isNotEmpty()){
            val plain=groups.values.filter{!guest.containsMatchIn(it.first().title)}
            if(plain.size==1&&groups.values.any{guest.containsMatchIn(it.first().title)}&&
                groups.values.map{norm(it.first().artist.substringBefore('('))}.distinct().size==1)
                return Pick(plain.first().first())
        }
        return Pick(ambiguous=true,choices=groups.values.mapNotNull{g->g.maxByOrNull{if(it.album.isBlank())0 else 1}}.take(3))
    }
}
