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
    private const val HYBRID_MIGRATION="melon_lyrics_hybrid_v1"
    fun mode(p:android.content.SharedPreferences):String {
        if(!p.getBoolean(HYBRID_MIGRATION,false)) {
            p.edit().putString(MODE,HYBRID).putBoolean(HYBRID_MIGRATION,true).apply()
            return HYBRID
        }
        return p.getString(MODE,HYBRID)?.takeIf{it in setOf(HYBRID,EXTERNAL,NATIVE)}?:HYBRID
    }
    fun usesLrc(mode:String)=mode==EXTERNAL||mode==HYBRID
    enum class LookupState { WAITING, MATCHED, NO_SYNCED_LYRICS, HTTP_ERROR }
    fun nativeStatus(state:LookupState,observed:Boolean):String = when(state){
        LookupState.WAITING->"lookup pending; native visible=$observed"
        LookupState.MATCHED->"LRC matched"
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
            keys.any{it in setOf("iu","아이유","iu아이유")}->listOf("IU","아이유")
            else->emptyList()
        }
        return (official+names).distinctBy(::norm)
    }
    fun titleNames(t:LyricTrack):List<String>{
        val title=t.title.trim()
        val keys=artistNames(t.artist).map(::norm)
        val alias=if("yena" in keys&&norm(title) in setOf("캐치캐치","catchcatch"))listOf("Catch Catch","캐치 캐치") else emptyList()
        return (alias+title).filter{it.isNotBlank()}.distinctBy(::norm)
    }
    fun searchPairs(t:LyricTrack):List<Pair<String,String>>{
        return titleNames(t).flatMap{title->artistNames(t.artist).map{artist->title to artist}}.distinct().take(6)
    }
    fun matches(t:LyricTrack,title:String,artist:String,durationSeconds:Double)=
        titleNames(t).any{norm(it)==norm(title)}&&
        artistNames(t.artist).any{expected->artistNames(artist).any{norm(expected)==norm(it)}}&&
        (t.duration<=0||durationSeconds>0&&kotlin.math.abs(durationSeconds*1000-t.duration)<=5000)
    fun position(position:Long,updated:Long,now:Long,speed:Float,duration:Long):Long{
        val delta=if(updated>0&&now>=updated&&speed.isFinite()&&speed>0)( (now-updated)*speed ).toLong() else 0L
        val result=(position.coerceAtLeast(0)+delta).coerceAtLeast(0)
        return if(duration>0)result.coerceAtMost(duration) else result
    }
}
