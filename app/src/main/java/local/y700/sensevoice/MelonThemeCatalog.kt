package local.y700.sensevoice

import android.net.Uri
import android.os.SystemClock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.util.concurrent.TimeUnit

internal data class ThemeTrack(val id:String,val title:String,val artist:String)
internal data class ThemePlaylist(val name:String,val tracks:List<ThemeTrack>)
internal object MelonThemeCatalog {
    private const val ROOT="https://www.melon.com"
    private const val UA="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
    private val detailId=Regex("goDjPlaylistDetail\\([^)]*?['\"]([0-9]{3,12})['\"]\\s*\\)")
    internal data class Candidate(val id:String,val name:String,val context:String)
    fun candidates(html:String):List<Candidate>{
        return Jsoup.parse(html).select("a[onclick*=goDjPlaylistDetail], a[href*=goDjPlaylistDetail]").mapNotNull{a->
            val id=detailId.find(a.attr("onclick")+" "+a.attr("href"))?.groupValues?.get(1)?:return@mapNotNull null
            val title=a.attr("title").substringBefore(" - 페이지 이동").trim().ifBlank{a.text().trim()}
            if(title.isBlank())return@mapNotNull null
            val context=title+" "+(a.parent()?.parent()?.text().orEmpty().take(1800))
            Candidate(id,title,context)
        }.distinctBy{it.id}
    }
    fun tracks(html:String):List<ThemeTrack>{
        return Jsoup.parse(html).select("tr").mapNotNull{row->
            val input=row.selectFirst("input[name=input_check][value], input.input_check[value]")?:return@mapNotNull null
            val id=input.attr("value").takeIf{it.matches(Regex("[0-9]{3,12}"))}?:return@mapNotNull null
            val checkboxTitle=input.attr("title").replace(Regex("\\s*곡 선택\\s*$"),"").trim()
            val title=checkboxTitle.ifBlank{
                row.select(".rank01 a, a[href*=goSongDetail], a[onclick*=goSongDetail]").firstOrNull{it.text().isNotBlank()}?.text()?.trim().orEmpty()
            }
            val scoped=row.selectFirst(".rank02, .artistName, .checkEllipsis")
            val artistLinks=(scoped?:row).select("a[href*=goArtistDetail], a[onclick*=goArtistDetail]").map{it.text().trim()}.filter{it.isNotBlank()}.distinct()
            val artist=artistLinks.joinToString(", ").ifBlank{scoped?.text()?.trim().orEmpty()}
            if(title.isBlank()||artist.isBlank())null else ThemeTrack(id,title,artist)
        }.distinctBy{MelonSearchLogic.norm(it.title)+"|"+MelonSearchLogic.norm(it.artist)}.take(50)
    }
    fun find(http:OkHttpClient,query:String,alive:()->Boolean,budget:Long):ThemePlaylist?{
        val end=SystemClock.elapsedRealtime()+budget
        fun get(url:String):String?{
            val remaining=(end-SystemClock.elapsedRealtime()).coerceAtMost(4000L)
            if(!alive()||remaining<200)return null
            val req=Request.Builder().url(url).header("User-Agent",UA).header("Referer",ROOT+"/").header("Accept","text/html").build()
            return runCatching{http.newCall(req).apply{timeout().timeout(remaining,TimeUnit.MILLISECONDS)}.execute().use{if(it.isSuccessful)it.body?.string()else null}}.getOrNull()
        }
        for(q in ThemeSearchLogic.queries(query)){
            val url=Uri.parse(ROOT+"/search/dj/index.htm").buildUpon().appendQueryParameter("q",q).appendQueryParameter("section","dj").build().toString()
            val page=get(url)?:continue
            val lists=candidates(page).filter{ThemeSearchLogic.relevant(query,it.context)}.take(3)
            android.util.Log.i(MelonBackground.TAG,"theme search results="+lists.size)
            for(list in lists){
                val detail=Uri.parse(ROOT+"/mymusic/dj/mymusicdjplaylistview_inform.htm").buildUpon().appendQueryParameter("plylstSeq",list.id).build().toString()
                val songs=tracks(get(detail)?:continue)
                if(songs.size>=2){
                    android.util.Log.i(MelonBackground.TAG,"theme playlist id="+list.id+" count="+songs.size+" name="+list.name+" first="+songs.take(3).joinToString(" / "){it.id+":"+it.artist+":"+it.title})
                    return ThemePlaylist(list.name,songs)
                }
            }
        }
        return null
    }
}
