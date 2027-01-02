package local.y700.sensevoice

import android.content.Context
import android.os.SystemClock
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.InterruptedIOException
import java.text.Normalizer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/** Four-stage production port of the final clean-ASR Melon benchmark (run 49108778225). */
internal class MelonCleanSearch(private val c:Context,private val http:OkHttpClient) {
    internal data class Track(val id:String,val title:String,val artists:List<String>,val album:String="")
    private data class Artist(val id:String,val name:String)
    private data class Results(val tracks:List<Track>,val people:List<Artist>)
    private data class Query(val kind:String,val value:String)
    private data class Split(val artist:String,val title:String,val explicit:Boolean)
    private val noResults=Results(emptyList(),emptyList())
    private val idPattern=Regex("[0-9]{3,12}")
    private val artistId=Regex("""(?:goArtistDetail|goArtist)\s*\(\s*['"]?(\d+)|artistId=(\d+)""",RegexOption.IGNORE_CASE)
    private val songId=Regex("""(?:goSongDetail\s*\(\s*['"]?|songId=)(\d+)""",RegexOption.IGNORE_CASE)
    private val playId=Regex("""playSong\s*\(\s*['"]?\d+['"]?\s*,\s*['"]?(\d+)""",RegexOption.IGNORE_CASE)
    private val explicitSplit=Regex("""^(.+?)의\s+(.+)$""")
    private val detailSuffix=Regex("""\s*상세정보 페이지 이동$""")
    private val boilerplate=setOf("","곡정보","재생","듣기","담기","다운로드","상세정보","닫기","아티스트 더보기","아티스트","상세정보 페이지 이동","곡재생","재생 담기","Title")

    companion object {
        private val resources=Any()
        @Volatile private var light:MelonLightLexicon?=null
        @Volatile private var loaded=false
        internal fun norm(s:String)=MelonSearchLogic.norm(s)
        private val releaseSuffix=Regex("""\s*[\(\[](?:(?:\d{4}\s+)?(?:remaster(?:ed)?|radio edit|album version)|(?:feat\.?|featuring)\s+[^)\]]+)[^)\]]*[\)\]]\s*$""",RegexOption.IGNORE_CASE)
        internal fun base(s:String)=releaseSuffix.replace(s,"").trim()
        internal fun parts(s:String)=(listOf(s,s.substringBefore("("))+Regex("""\(([^()]+)\)""").findAll(s).map{it.groupValues[1]}.toList())
            .map(::norm).filter{it.isNotEmpty()}.toSet()
        internal fun exact(query:String,all:List<Track>):Track? {
            val m=Regex("""^(.+?)의\s+(.+)$""").matchEntire(query.trim())?:return null
            val a=parts(m.groupValues[1]);val b=norm(m.groupValues[2])
            val matches=all.filter{norm(base(it.title))==b&&it.artists.any{x->parts(x).any{p->p in a}}}
            return matches.firstOrNull{norm(it.title)==b}?:matches.firstOrNull()
        }
        internal fun selectRank(ranked:List<Pair<String,Int>>,threshold:Int,margin:Int):String? =
            ranked.firstOrNull()?.takeIf{it.second>=threshold&&(ranked.size<2||it.second-ranked[1].second>=margin)}?.first
    }
    private fun init(){
        if(loaded)return
        synchronized(resources){
            if(loaded)return
            MusicPhonetics.load{GZIPInputStream(c.assets.open("melon/cmudict.dict.bin"))}
            JointMusicMatcher.loadKorean{GZIPInputStream(c.assets.open("melon/ko-pron.tsv.bin"))}
            light=MelonLightLexicon(c.assets.open("melon/light-lexicon.tsv.bin"))
            loaded=true
            android.util.Log.i(MelonBackground.TAG,"MELON_ASSET_LOAD_VERIFIED")
        }
    }
    private fun artist(a:Element):Artist? {
        val m=artistId.find(a.attr("href")+" "+a.attr("onclick"))?:return null
        val id=m.groupValues[1].ifEmpty{m.groupValues[2]}
        val name=a.text().trim()
        return if(idPattern.matches(id)&&name !in boilerplate) Artist(id,name) else null
    }
    private fun html(raw:String,total:Boolean):Results {
        val root=Jsoup.parse(raw)
        val people=if(total) mutableListOf() else root.select("a").mapNotNull(::artist).toMutableList()
        val ids="input.input_check,input[name=songId],input[name=songIds],[data-song-no],[data-song-id]"
        val titleSelectors=if(total) listOf(".rank01 a",".songname12 a",".songname12",".ellipsis.rank01 a","a[href*=goSongDetail]","a[href*=playSong]","a[onclick*=playSong]")
            else listOf(".rank01 a,.songname12 a,.ellipsis.rank01 a","a[href*=goSongDetail]")
        val tracks=root.select("tr").mapNotNull{row->
            val id=row.select(ids).firstNotNullOfOrNull{e->
                listOf(e.attr("data-song-no"),e.attr("data-song-id"),e.attr("value")).firstOrNull{idPattern.matches(it)}
            }?:row.select("a,button").firstNotNullOfOrNull{a->
                val h=a.attr("href")+" "+a.attr("onclick")
                (songId.find(h)?:playId.find(h))?.groupValues?.get(1)
            }?:return@mapNotNull null
            if(!idPattern.matches(id))return@mapNotNull null
            val title=titleSelectors.firstNotNullOfOrNull{selector->
                row.select(selector).map{detailSuffix.replace(it.text(),"").trim()}.firstOrNull{it !in boilerplate}
            }?:row.select("a[title]").firstNotNullOfOrNull{a->
                a.attr("title").takeIf{it.endsWith("상세정보 페이지 이동")}?.let{detailSuffix.replace(it,"").trim()}
            }?:return@mapNotNull null
            val links=row.select("a").mapNotNull(::artist)
            if(total)people.addAll(links)
            val artists=links.map{it.name}.ifEmpty{row.select(".checkEllipsis a,.rank02 a,.wrapArtistName a,.artistName a").map{it.text().trim()}.filter{it !in boilerplate}}
            if(artists.isEmpty())return@mapNotNull null
            val album=row.selectFirst("a[href*=goAlbumDetail],a[onclick*=goAlbumDetail],.rank03 a")?.text().orEmpty()
            Track(id,title,artists.distinct(),album)
        }
        return Results(tracks,people.distinct())
    }
    private fun keyword(raw:String):Results {
        val start=raw.indexOf('{');val end=raw.lastIndexOf('}')
        if(start<0||end<start)return noResults
        val json=JSONObject(raw.substring(start,end+1))
        val tracks=ArrayList<Track>();val people=ArrayList<Artist>()
        for(key in listOf("ARTISTCONTENTS","SONGCONTENTS")){
            val rows=json.optJSONArray(key)?:continue
            for(i in 0 until rows.length()){
                val o=rows.optJSONObject(i)?:continue
                val id=o.optString("SONGID");val aid=o.optString("ARTISTID")
                val title=Jsoup.parse(o.optString("SONGNAME")).text()
                val name=Jsoup.parse(o.optString("ARTISTNAME")).text()
                if(idPattern.matches(aid)&&name.isNotBlank())people.add(Artist(aid,name))
                if(idPattern.matches(id)&&title.isNotBlank()&&name.isNotBlank())
                    tracks.add(Track(id,title,name.split(',').map{it.trim()}.filter{it.isNotBlank()}))
            }
        }
        return Results(tracks,people.distinct())
    }
    private fun url(q:Query):HttpUrl {
        val b=HttpUrl.Builder().scheme("https").host("www.melon.com")
        return when(q.kind){
            "keyword"->b.addPathSegments("search/keyword/index.json").addQueryParameter("query",q.value)
                .addQueryParameter("jscallback","melonResult").build()
            "catalog"->b.addPathSegments("artist/songPaging.htm").addQueryParameter("artistId",q.value)
                .addQueryParameter("startIndex","1").addQueryParameter("pageSize","50")
                .addQueryParameter("orderBy","LIKE").addQueryParameter("listType","0").build()
            "total"->b.addPathSegments("search/total/index.htm").addQueryParameter("q",q.value).build()
            else->b.addPathSegments("search/"+q.kind+"/index.htm").addQueryParameter("q",q.value)
                .addQueryParameter("section",q.kind).addQueryParameter("sort","weight").build()
        }
    }
    internal fun prewarm(){init()}
    private var nextRequest=0L
    @Volatile private var stopped=false
    private val pacing=Any()
    private fun fetch(q:Query,end:Long,alive:()->Boolean):Results {
        synchronized(pacing){
            val now=SystemClock.elapsedRealtime()
            val delay=(nextRequest-now).coerceAtLeast(0)
            if(stopped||!alive()||now+delay+90>=end)return noResults
            if(delay>0)Thread.sleep(delay)
            nextRequest=SystemClock.elapsedRealtime()+140
        }
        if(stopped||!alive())return noResults
        val remaining=end-SystemClock.elapsedRealtime()
        if(remaining<90)return noResults
        val req=Request.Builder().url(url(q)).header("Referer","https://www.melon.com/")
            .header("User-Agent","Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36").build()
        return try{
            http.newCall(req).apply{timeout().timeout(remaining,TimeUnit.MILLISECONDS)}.execute().use{response->
                if(response.code in setOf(401,403,429))stopped=true
                if(!response.isSuccessful)return@use noResults
                val body=response.body?:return@use noResults
                val source=body.source()
                if(source.request(2_000_001))return@use noResults
                val raw=source.readUtf8()
                if(q.kind=="keyword")keyword(raw)else html(raw,q.kind=="total")
            }
        }catch(_:InterruptedIOException){noResults}
        catch(_:Exception){noResults}
    }
    private fun names(s:String,minimum:Int):List<String> = MelonSearchLogic.benchmarkArtistGroups()
        .map{it.first() to it.maxOf{a->JointMusicMatcher.artistDirectoryScore(s,a)}}
        .filter{it.second>=minimum}.sortedByDescending{it.second}.take(2).map{it.first}
    private fun split(q:String):Split {
        explicitSplit.matchEntire(q.trim())?.let{return Split(it.groupValues[1].trim(),it.groupValues[2].trim(),true)}
        val words=q.split(Regex("\\s+")).filter{it.isNotBlank()}
        val candidates=if(words.size>=2)(1 until minOf(5,words.size)).map{i->
            Split(words.take(i).joinToString(" ").removeSuffix("의"),words.drop(i).joinToString(" "),false)
        }else if(q.all{it in '가'..'힣'})(2 until minOf(10,q.length)).map{i->Split(q.take(i),q.drop(i),false)}else emptyList()
        return candidates.sortedWith(compareByDescending<Split>{if(names(it.artist,88).isNotEmpty())1 else 0}.thenBy{it.artist.length})
            .firstOrNull()?:Split("",q,false)
    }
    private fun combine(tracks:MutableMap<String,Track>, results:List<Track>){
        for(t in results) {
            val prev=tracks[t.id]
            if(prev==null){if(tracks.size<420)tracks[t.id]=t}
            else tracks[t.id]=Track(t.id,if(t.title.length>prev.title.length)t.title else prev.title,(prev.artists+t.artists).distinct(),prev.album.ifBlank{t.album})
        }
    }
    private fun ranked(q:String,t:Collection<Track>,alive:()->Boolean):List<Pair<String,Int>>{
        data class Rank(val track:Track,val value:Int,val title:String,val artist:String)
        val scores=ArrayList<Rank>()
        synchronized(resources){
            JointMusicMatcher.clearRuntimeCaches()
            for(track in t){
                if(!alive())return emptyList()
                var best:Rank?=null
                for(artist in track.artists.take(6))for(title in listOf(track.title,base(track.title)).distinct()){
                    val v=JointMusicMatcher.ranks(q,title,artist)[1]
                    if(v>(best?.value?:0))best=Rank(track,v,title,artist)
                }
                best?.let{scores.add(it)}
            }
        }
        val ordered=scores.sortedWith(compareByDescending<Rank>{it.value}.thenBy{it.track.id})
            .distinctBy{norm(it.artist)+"|"+norm(it.title)}.take(5)
        val unique=ArrayList<Rank>()
        for(r in ordered)if(unique.none{other->
            norm(base(other.track.title))==norm(base(r.track.title)) &&
            other.track.artists.flatMap{parts(it)}.intersect(r.track.artists.flatMap{parts(it)}.toSet()).isNotEmpty()
        })unique.add(r)
        return unique.map{it.track.id to it.value}
    }
    /** Canonical catalog rows without the pronunciation assets or fuzzy ranker. */
    @Synchronized fun exactRows(query:String,budget:Long,alive:()->Boolean):List<Track> {
        stopped=false
        nextRequest=0
        return fetch(Query("song",query),SystemClock.elapsedRealtime()+budget,alive).tracks
    }

    @Synchronized fun search(input:String,budget:Long,alive:()->Boolean,seedTracks:List<Track> = emptyList()):Track? {
        stopped=false
        val q=input.trim().take(150).takeIf{it.isNotBlank()}?:return null
        val end=SystemClock.elapsedRealtime()+budget.coerceAtMost(20_000)
        fun active()=alive()&&!stopped&&SystemClock.elapsedRealtime()+90<end
        // Resource loading is lazy and does not block startup or exact first-pass matching.
        val pool=Executors.newFixedThreadPool(2)
        val people=LinkedHashSet<Artist>();val all=LinkedHashMap<String,Track>();val used=HashSet<Pair<String,String>>()
        var winner:Track?=null;var rank=emptyList<Pair<String,Int>>()
        fun evaluate(stageEnd:Long){
            winner=exact(q,all.values.toList())
            if(winner==null&&all.isNotEmpty()&&active()){
                init()
                val ranked=ranked(q,all.values){active()&&SystemClock.elapsedRealtime()<stageEnd}
                if(ranked.isNotEmpty())rank=ranked
                winner=selectRank(rank,95,5)?.let{all[it]}
            }
        }
        fun stage(vararg specs:Query){
            val stageEnd=minOf(end,SystemClock.elapsedRealtime()+3500)
            val futures=specs.filter{it.value.isNotBlank()&&used.add(it.kind to norm(it.value))}
                .map{pool.submit<Results>{fetch(it,stageEnd-160,alive)}}
            try{for(f in futures){
                val left=stageEnd-SystemClock.elapsedRealtime()
                if(left<=0)break
                val r=runCatching{f.get(left,TimeUnit.MILLISECONDS)}.getOrDefault(noResults)
                combine(all,r.tracks);people.addAll(r.people)
            }} finally {futures.filterNot{it.isDone}.forEach{it.cancel(true)}}
            evaluate(stageEnd)
        }
        try {
            var p=explicitSplit.matchEntire(q)?.let{Split(it.groupValues[1].trim(),it.groupValues[2].trim(),true)}
            val whole=if(p!=null)p.artist+" "+p.title else q
            if(seedTracks.isNotEmpty()){
                combine(all,seedTracks)
                used.add("song" to norm(whole))
                evaluate(minOf(end,SystemClock.elapsedRealtime()+1200))
                if(winner!=null||!active())return winner?.takeIf{alive()}
            }
            stage(Query("keyword",whole),Query("total",whole))
            if(winner!=null||!active())return winner?.takeIf{alive()}
            init()
            if(p==null)p=synchronized(resources){split(q)}
            val a=p!!.artist;val b=p.title
            stage(Query("total",b),Query("keyword",b),Query("song",whole))
            if(winner==null&&active()){
                val lex=light
                val titles=(listOf(b)+(lex?.reverse(b,5,::active)?:emptyList())).distinct()
                val actors=(listOf(a)+synchronized(resources){names(a,85)}+(lex?.reverse(a,3,::active)?:emptyList())).distinct().filter{it.isNotBlank()}
                stage(*(actors.take(2).map{Query("artist",it)}+titles.drop(1).take(2).map{Query("total",it)}).toTypedArray())
                if(winner==null&&active()){
                    val ids=people.map{p2->p2.id to (synchronized(resources){actors.maxOfOrNull{JointMusicMatcher.artistDirectoryScore(it,p2.name)}}?:0)}
                        .filter{it.second>=69}.sortedWith(compareByDescending<Pair<String,Int>>{it.second}.thenByDescending{it.first})
                        .map{it.first}.distinct().take(2)
                    stage(*(ids.map{Query("catalog",it)}+titles.drop(1).take(2).map{Query("keyword",it)}).toTypedArray())
                }
            }
            return if(alive())winner?:selectRank(rank,76,3)?.let{all[it]} else null
        } finally {
            pool.shutdownNow()
        }
    }
}
