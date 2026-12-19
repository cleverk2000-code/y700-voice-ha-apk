package local.y700.sensevoice

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/** Parse only the lyric section of Melon's public song page; no timing is inferred. */
internal object MelonSmallLyrics {
    private val numeric=Regex("[0-9]{3,12}")
    private data class Hint(val id:String,val title:String,val artist:String,val at:Long)
    @Volatile private var hint:Hint?=null
    fun remember(id:String,title:String,artist:String,now:Long){
        if(numeric.matches(id)&&title.isNotBlank()&&artist.isNotBlank())hint=Hint(id,title,artist,now)
    }
    fun songId(track:LyricTrack,now:Long):String? {
        if(numeric.matches(track.id))return track.id
        val h=hint?:return null
        if(now-h.at !in 0L..900_000L)return null
        return h.id.takeIf{identity(track,h.title,h.artist)}
    }
    private fun identity(track:LyricTrack,title:String,artist:String):Boolean {
        if(title.isBlank()||artist.isBlank()||track.title.isBlank()||track.artist.isBlank())return false
        return MelonWebLogic.matches(track.artist+"의 "+track.title,title,artist)
    }
    fun parse(html:String,track:LyricTrack):List<String>{
        val p=Jsoup.parse(html)
        val info=p.select(".d-plyscheme-info[d-title][d-writer]").singleOrNull()?:return emptyList()
        if(!identity(track,info.attr("d-title"),info.attr("d-writer")))return emptyList()
        val content=p.select(".lyrics__content").singleOrNull()?.clone()?:return emptyList()
        if(content.select(".lyric_none, .lyrics__none, .lyrics__notice, form").isNotEmpty())return emptyList()
        content.select("script,style,button,[hidden],[aria-hidden=true]").remove()
        val text=StringBuilder()
        fun append(n:Node){
            when(n){
                is TextNode -> text.append(n.text())
                is Element -> if(n.normalName()=="br")text.append('\n') else {
                    val block=n.normalName() in setOf("p","div","li")
                    if(block)text.append('\n')
                    n.childNodes().forEach(::append)
                    if(block)text.append('\n')
                }
            }
        }
        content.childNodes().forEach(::append)
        val rows=text.lineSequence().map{it.trim()}.filter{it.isNotEmpty()}.take(260).map{it.take(240)}.toList()
        val absent=listOf("등록된 가사가 없","가사가 제공되지","로그인이 필요","이용권 구매","가사를 제공하지")
        return rows.takeIf{it.size>=2&&absent.none{bad->rows.any{line->line.contains(bad)}}}?:emptyList()
    }
}
