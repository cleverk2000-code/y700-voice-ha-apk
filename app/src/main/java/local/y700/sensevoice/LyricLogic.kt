package local.y700.sensevoice

import java.util.Locale
import java.text.Normalizer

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
    private const val INTERLUDE_MIN_GAP_MS=10_000L
    private const val INTERLUDE_HOLD_MS=5_500L
    private const val INTERLUDE_LEAD_MS=1_500L
    fun windowWithInterlude(lines:List<LyricLine>,position:Long):List<String>{
        var low=0;var high=lines.size
        while(low<high){val mid=(low+high)/2;if(lines[mid].time<=position)low=mid+1 else high=mid}
        val current=low-1
        if(current>=0&&current+1<lines.size){
            val curTime=lines[current].time
            val nextTime=lines[current+1].time
            if(nextTime-curTime>=INTERLUDE_MIN_GAP_MS&&
                position-curTime>=INTERLUDE_HOLD_MS&&
                nextTime-position>=INTERLUDE_LEAD_MS){
                return listOf(
                    lines.getOrNull(current-1)?.words.orEmpty(),
                    lines[current].words,
                    "♪",
                    lines[current+1].words,
                    lines.getOrNull(current+2)?.words.orEmpty()
                )
            }
        }
        return List(5){i->lines.getOrNull(current+i-2)?.words.orEmpty()}
    }
    fun nextTransitionDelayMs(lines:List<LyricLine>,position:Long,speed:Float):Long?{
        if(lines.isEmpty()||!speed.isFinite()||speed<=0f)return null
        var low=0;var high=lines.size
        while(low<high){val mid=(low+high)/2;if(lines[mid].time<=position)low=mid+1 else high=mid}
        val nextLineTime=lines.getOrNull(low)?.time?:return null
        var target=nextLineTime
        val current=low-1
        if(current>=0){
            val curTime=lines[current].time
            if(nextLineTime-curTime>=INTERLUDE_MIN_GAP_MS){
                val enterAt=curTime+INTERLUDE_HOLD_MS
                val exitAt=nextLineTime-INTERLUDE_LEAD_MS
                if(enterAt in (position+1) until exitAt)target=minOf(target,enterAt)
                else if(exitAt in (position+1) until nextLineTime)target=minOf(target,exitAt)
            }
        }
        val delta=(target-position).coerceAtLeast(1L)
        return ((delta/speed).toLong()+8L).coerceAtLeast(16L)
    }
    private fun clean(s:String)=Normalizer.normalize(s,Normalizer.Form.NFKC).trim()
    private val punctuation=Regex("[^\\p{L}\\p{N}]")
    fun norm(s:String)=clean(s).lowercase(Locale.ROOT).replace(punctuation,"")

    // Only transliterate a complete sequence of letter names, never a substring.
    private val alphabet="에이 비 씨 디 이 에프 지 에이치 아이 제이 케이 엘 엠 엔 오 피 큐 알 에스 티 유 브이 더블유 엑스 와이 제트".split(' ')
    private fun initials(s:String):String?{
        if(s.length !in 3..24||s.any{it !in '가'..'힣'})return null
        val parsed=arrayOfNulls<String>(s.length+1)
        parsed[s.length]=""
        for(i in s.indices.reversed()){
            for((index,name) in alphabet.withIndex()){
                if(!s.startsWith(name,i))continue
                val rest=parsed[i+name.length]?:continue
                parsed[i]=('A'+index).toString()+rest
                break
            }
        }
        return parsed[0]?.takeIf{it.length in 2..8}
    }
    private val multiArtist=Regex("""\s*(?:,|&|\bfeat\.?\b|\bft\.?\b|\bfeaturing\b|\bwith\b|\s+[xX×]\s+)\s*""",RegexOption.IGNORE_CASE)
    fun artistNames(s:String):List<String>{
        val raw=clean(s)
        val names=mutableListOf<String>()
        val extraAliases=mutableListOf<String>()
        fun addUnit(u:String){
            val trimmed=clean(u)
            if(trimmed.isEmpty())return
            names.add(trimmed)
            val split=bilingualTitle.matchEntire(trimmed)
            if(split!=null){
                val left=split.groupValues[1].trim()
                val right=split.groupValues[2].trim()
                val first=singleScript(left)
                val second=singleScript(right)
                if(first!=null&&second!=null&&first!=second&&!versionLabel.containsMatchIn(right)){
                    names.add(left)
                    names.add(right)
                    extraAliases.addAll(MelonSearchLogic.benchmarkArtistAliases(left))
                    extraAliases.addAll(MelonSearchLogic.benchmarkArtistAliases(right))
                }
            }
            initials(norm(trimmed))?.let{names.add(it)}
            extraAliases.addAll(MelonSearchLogic.benchmarkArtistAliases(trimmed))
        }
        addUnit(raw)
        if(multiArtist.containsMatchIn(raw)){
            for(piece in multiArtist.split(raw))addUnit(piece)
        }
        names.addAll(extraAliases)
        return names.filter{norm(it).isNotEmpty()}.distinctBy(::norm)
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
        val title=clean(raw)
        if(creditedBase(title)!=null)return listOf(title)
        val parts=bilingualTitle.matchEntire(title)?.groupValues?.drop(1)?.map{it.trim()}?:return listOf(title)
        val scripts=parts.map(::singleScript).toSet()
        return if(scripts==setOf(Character.UnicodeScript.HANGUL,Character.UnicodeScript.LATIN)&&
            parts.none{versionLabel.containsMatchIn(it)}) listOf(title)+parts else listOf(title)
    }
    // A credit is useful for discovery, but cannot override an edition or another credit.
    private val credit=Regex("""(?i)^(.+?)\s*[(\[]\s*(?:feat(?:uring)?|ft|narr(?:ation)?|prod(?:uced by)?)\.?\s+([^()\[\]]+)[)\]]$""")
    private fun creditedBase(s:String):String?{
        val parts=credit.matchEntire(clean(s))?:return null
        return parts.groupValues[1].trim().takeUnless{versionLabel.containsMatchIn(parts.groupValues[2])}
    }
    fun searchPairs(t:LyricTrack):List<Pair<String,String>>{
        val titles=(titleParts(clean(t.title))+listOfNotNull(creditedBase(t.title)))
            .filter{norm(it).isNotEmpty()}.distinctBy(::norm)
        val names=artistNames(t.artist)
        if(titles.isEmpty()||names.isEmpty())return emptyList()
        // Interleave alternate scripts and title forms so that one cannot crowd out the other.
        val primary=names.getOrNull(1)?:names.first()
        val pairs=linkedSetOf(titles.first() to names.first())
        for(title in titles)pairs.add(title to primary)
        for(artist in names.asReversed())for(title in titles.asReversed())pairs.add(title to artist)
        return pairs.take(6)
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
        val left=creditedBase(t.title)
        val right=creditedBase(title)
        if(left!=null||right!=null){
            if(left!=null&&right!=null)return 0
            val base=norm(left?:right?:return 0)
            val plain=if(left==null)full else norm(title)
            return if(base.isNotEmpty()&&base==plain&&kotlin.math.abs(durationSeconds*1000-t.duration)<=2000)1 else 0
        }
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
