package local.y700.sensevoice

import java.util.Locale

internal data class LyricLine(val time:Long,val words:String)
internal data class LyricTrack(val title:String,val artist:String,val album:String,val duration:Long,val id:String)
internal object LyricLogic{
    const val MODE="melon_lyrics_mode"
    const val SHOW="melon_lyrics_show"
    const val OFFSET="melon_lyrics_offset"
    const val EXTERNAL="external"
    const val NATIVE="native"
    const val HYBRID="hybrid"
    private const val HYBRID_MIGRATION="melon_lyrics_multisource_v1"
    fun mode(p:android.content.SharedPreferences):String {
        if(!p.getBoolean(HYBRID_MIGRATION,false)) {
            p.edit().putString(MODE,HYBRID).putBoolean(HYBRID_MIGRATION,true).apply()
            return HYBRID
        }
        return p.getString(MODE,HYBRID)?.takeIf{it in setOf(HYBRID,EXTERNAL,NATIVE)}?:HYBRID
    }
    fun usesLrc(mode:String)=mode==EXTERNAL||mode==HYBRID
    enum class LookupState { WAITING, MATCHED, INSTRUMENTAL, NO_SYNCED_LYRICS, HTTP_ERROR }
    fun nativeStatus(state:LookupState,observed:Boolean):String = when(state){
        LookupState.WAITING->"lookup pending; native visible=$observed"
        LookupState.MATCHED->"LRC matched"
        LookupState.INSTRUMENTAL->"instrumental; lyric card hidden"
        LookupState.NO_SYNCED_LYRICS->"no matching synced lyrics; native visible=$observed"
        LookupState.HTTP_ERROR->"lookup error; native visible=$observed"
    }
    private val timestamp=Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\]")
    fun parse(input:String):List<LyricLine>{
        val offset=Regex("(?im)^\\[offset:\\s*([+-]?\\d+)\\s*\\]").find(input)?.groupValues?.get(1)?.toLongOrNull()?:0L
        return input.lineSequence().flatMap{line->
            val stamps=timestamp.findAll(line).toList()
            val words=if(stamps.isEmpty())"" else line.substring(stamps.last().range.last+1).trim()
            if(words.isEmpty())emptySequence() else stamps.asSequence().map{
                val frac=(it.groupValues[3]+"000").take(3).toLong()
                LyricLine((it.groupValues[1].toLong()*60000+it.groupValues[2].toLong()*1000+frac+offset).coerceAtLeast(0),words)
            }
        }.sortedBy{it.time}.distinctBy{it.time to it.words}.toList()
    }
    fun window(lines:List<LyricLine>,position:Long):List<String>{
        var low=0;var high=lines.size
        while(low<high){val mid=(low+high)/2;if(lines[mid].time<=position)low=mid+1 else high=mid}
        val current=low-1
        return List(5){i->lines.getOrNull(current+i-2)?.words.orEmpty()}
    }
    fun norm(s:String)=s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"),"")
    fun artistNames(s:String):List<String>{
        val raw=s.trim()
        val parts=Regex("^(.+?)\\s*\\(([^()]+)\\)\\s*$").matchEntire(raw)
        val names=(listOf(raw)+if(parts!=null)listOf(parts.groupValues[1].trim(),parts.groupValues[2].trim())else emptyList()).filter{it.isNotBlank()}
        val keys=names.map(::norm)
        val official=when{
            keys.any{it in setOf("yena","최예나","yena최예나")}->listOf("YENA","최예나")
            keys.any{it in setOf("iu","아이유","iu아이유","아이유iu")}->listOf("IU","아이유")
            keys.any{it in setOf("이문세","李文世","leemoonsae","leemoonse")}->listOf("이문세","李文世","Lee Moon Sae","Lee Moon Se")
            else->emptyList()
        }
        return (official+names).distinctBy(::norm)
    }
    // Use only alternate spellings actually present in a provider's metadata.
    // An arbitrary subtitle or version label is not a translation.
    private val bilingualTitle = Regex("""^(.+?)\s*[（(]([^()（）]+)[)）]$""")
    private val versionLabel = Regex(
        """\b(live|acoustic|instrumental|karaoke|remix|remaster(?:ed)?|demo|version|edit|sped|slowed|cover)\b|라이브|어쿠스틱|인스트루멘탈|반주|리믹스|리마스터|버전|커버""",
        RegexOption.IGNORE_CASE
    )
    private fun singleScript(text:String):Character.UnicodeScript? =
        text.filter{it.isLetter()}.map{Character.UnicodeScript.of(it.code)}.distinct().singleOrNull()
    private fun titleParts(raw:String):List<String>{
        val title=raw.trim()
        val parts=bilingualTitle.matchEntire(title)?.groupValues?.drop(1)?.map{it.trim()}?:return listOf(title)
        val scripts=parts.map(::singleScript).toSet()
        return if(scripts==setOf(Character.UnicodeScript.HANGUL,Character.UnicodeScript.LATIN)&&
            parts.none{versionLabel.containsMatchIn(it)}) listOf(title)+parts else listOf(title)
    }
    fun searchPairs(t:LyricTrack):List<Pair<String,String>>{
        val titles=titleParts(t.title).filter{norm(it).isNotEmpty()}.distinctBy(::norm)
        return titles.flatMap{title->artistNames(t.artist).map{artist->title to artist}}.distinct().take(6)
    }
    fun matchRank(t:LyricTrack,title:String,artist:String,durationSeconds:Double):Int{
        val artists=artistNames(artist).map(::norm).filter{it.isNotEmpty()}.toSet()
        if(artistNames(t.artist).none{norm(it) in artists})return 0
        val durationMatches=t.duration>0&&durationSeconds.isFinite()&&durationSeconds>0&&
            kotlin.math.abs(durationSeconds*1000-t.duration)<=5000
        if(t.duration>0&&!durationMatches)return 0
        val full=norm(t.title)
        if(full.isNotEmpty()&&full==norm(title))return 2
        if(!durationMatches)return 0
        val observed=titleParts(t.title).map(::norm).toSet()
        val candidate=titleParts(title).map(::norm).toSet()
        // Where both sides are bilingual, do not accept conflicting translations.
        if(observed.size>1&&candidate.size>1)
            return if(observed.intersect(candidate).size>=2)1 else 0
        return if(observed.intersect(candidate).any{it.isNotEmpty()})1 else 0
    }
    fun matches(t:LyricTrack,title:String,artist:String,durationSeconds:Double)=
        matchRank(t,title,artist,durationSeconds)>0
    fun position(position:Long,updated:Long,now:Long,speed:Float,duration:Long):Long{
        val delta=if(updated>0&&now>=updated&&speed.isFinite()&&speed>0)( (now-updated)*speed ).toLong() else 0L
        val result=(position.coerceAtLeast(0)+delta).coerceAtLeast(0)
        return if(duration>0)result.coerceAtMost(duration) else result
    }
}
