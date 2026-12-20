package local.y700.sensevoice

import java.io.IOException
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToLong

/** Provider-independent lookup. Only timed lyrics are accepted; every source gets its own budget. */
internal class LyricProviders(
    private val fetch:(String,Long)->Reply?,
    private val now:()->Long,
    private val active:()->Boolean,
    private val report:(String)->Unit = {}
){
    data class Reply(val body:String,val matchId:String?=null,val matchScore:Double?=null)
    enum class Source(val budget:Long){ LRCLIB(9000), BUGS(10000), NETEASE(8500), LYRICSDB(10000) }
    data class Result(val lines:List<LyricLine>,val source:Source?,val hadError:Boolean,val instrumental:Boolean=false)
    private data class Candidate(val id:String,val rank:Int,val albumMatches:Boolean,val delta:Double,val exactRecording:Boolean)
    private var deadline=0L
    private var neteaseMatch:Candidate?=null
    private var instrumental=false
    private var error=false

    fun lookup(t:LyricTrack):Result {
        error=false;neteaseMatch=null;instrumental=false
        if(active()&&InstrumentalLyrics.titledInstrumental(t.title))
            return Result(emptyList(),null,false,instrumental=true)
        for(source in Source.entries){
            if(!active())return Result(emptyList(),null,error)
            deadline=now()+source.budget
            report("provider="+source.name+" started")
            val lines=try{
                when(source){
                    Source.LRCLIB->lrclib(t)
                    Source.BUGS->bugs(t)
                    Source.NETEASE->netease(t)
                    Source.LYRICSDB->lyricsDb(t)
                }
            }catch(e:Exception){
                error=true;report("provider="+source.name+" error="+e.javaClass.simpleName)
                emptyList()
            }
            if(!active())return Result(emptyList(),null,error)
            if(instrumental){
                report("provider="+source.name+" confirmed instrumental")
                return Result(emptyList(),source,error,instrumental=true)
            }
            if(lines.isNotEmpty()){
                report("provider="+source.name+" matched lines="+lines.size)
                return Result(lines,source,error)
            }
            report("provider="+source.name+" unavailable")
        }
        return Result(emptyList(),null,error)
    }

    private fun encode(s:String)=URLEncoder.encode(s,"UTF-8")
    private fun url(base:String,vararg fields:Pair<String,String>)=
        base+"?"+fields.joinToString("&"){encode(it.first)+"="+encode(it.second)}

    private fun get(base:String,vararg fields:Pair<String,String>):Reply?{
        check(active()){"lookup cancelled"}
        val remaining=deadline-now()
        if(remaining<=0)throw IOException("provider budget expired")
        return fetch(if(fields.isEmpty())base else url(base,*fields),minOf(remaining,5500L))
    }
    private fun objects(a:JSONArray?):List<JSONObject> =
        if(a==null)emptyList() else (0 until minOf(a.length(),100)).mapNotNull{a.optJSONObject(it)}
    private fun strings(a:JSONArray?):List<String> =
        if(a==null)emptyList() else (0 until minOf(a.length(),30)).map{a.optString(it)}.filter{it.isNotBlank()}
    private fun valid(t:LyricTrack,rows:List<LyricLine>):List<LyricLine>{
        val lines=rows.filter{it.time>=0&&it.words.isNotBlank()}.sortedBy{it.time}.distinctBy{it.time}
        if(lines.size<2||lines.first().time==lines.last().time)return emptyList()
        if(t.duration>0&&lines.last().time>t.duration+5000)return emptyList()
        return lines
    }
    private fun eligible(t:LyricTrack,rank:Int,seconds:Double)=
        rank==2&&t.duration>0L&&seconds.isFinite()&&seconds>0.0&&abs(seconds*1000-t.duration)<=5000
    private fun usable(t:LyricTrack,rows:List<LyricLine>,exact:Boolean,explicit:Boolean=false):List<LyricLine>{
        val payload=InstrumentalLyrics.classify(rows,explicit)
        if(exact&&payload.instrumental)instrumental=true
        return valid(t,payload.lines)
    }
    private fun candidate(t:LyricTrack,id:String,title:String,artists:List<String>,album:String,seconds:Double):Candidate?{
        if(!id.matches(Regex("[0-9]+")))return null
        val rank=artists.maxOfOrNull{LyricLogic.matchRank(t,title,it,seconds)}?:0
        if(rank==0)return null
        val albumMatches=t.album.isNotBlank()&&LyricLogic.norm(t.album)==LyricLogic.norm(album)
        val delta=if(t.duration>0&&seconds.isFinite())abs(seconds*1000-t.duration)else 0.0
        return Candidate(id,rank,albumMatches,delta,eligible(t,rank,seconds))
    }
    private fun ranked(candidates:List<Candidate>)=candidates.distinctBy{it.id}
        .sortedWith(compareByDescending<Candidate>{it.rank}.thenByDescending{it.albumMatches}.thenBy{it.delta})

    private fun lrclib(t:LyricTrack):List<LyricLine>{
        val pairs=LyricLogic.searchPairs(t)
        if(pairs.isEmpty())return emptyList()
        fun lines(o:JSONObject):List<LyricLine>{
            val seconds=o.optDouble("duration",0.0)
            val rank=LyricLogic.matchRank(t,o.optString("trackName"),o.optString("artistName"),seconds)
            if(rank==0)return emptyList()
            return usable(t,LyricLogic.parse(o.optString("syncedLyrics","")),eligible(t,rank,seconds),o.optBoolean("instrumental",false))
        }
        fun best(a:JSONArray):List<LyricLine>{
            val candidates=objects(a).filter{LyricLogic.matches(t,it.optString("trackName"),it.optString("artistName"),it.optDouble("duration",0.0))}
                .sortedWith(compareByDescending<JSONObject>{ LyricLogic.matchRank(t,it.optString("trackName"),it.optString("artistName"),it.optDouble("duration",0.0)) }
                    .thenByDescending{ t.album.isNotBlank()&&LyricLogic.norm(t.album)==LyricLogic.norm(it.optString("albumName")) }
                    .thenBy{if(t.duration>0)abs(it.optDouble("duration",0.0)*1000-t.duration)else 0.0})
            for(o in candidates){val l=lines(o);if(l.isNotEmpty()||instrumental)return l}
            return emptyList()
        }
        val first=pairs.first()
        val params=mutableListOf("track_name" to first.first,"artist_name" to first.second)
        if(t.album.isNotBlank())params.add("album_name" to t.album)
        if(t.duration>0)params.add("duration" to (t.duration/1000.0).roundToLong().toString())
        get("https://lrclib.net/api/get",*params.toTypedArray())?.let{
            val l=lines(JSONObject(it.body));if(l.isNotEmpty()||instrumental)return l
        }
        for((title,artist) in pairs){
            if(now()>=deadline)throw IOException("LRCLIB budget expired")
            val reply=get("https://lrclib.net/api/search","track_name" to title,"artist_name" to artist)?:continue
            val l=best(JSONArray(reply.body));if(l.isNotEmpty()||instrumental)return l
        }
        val reply=get("https://lrclib.net/api/search","q" to (first.first+" "+first.second))?:return emptyList()
        return best(JSONArray(reply.body))
    }

    private fun bugs(t:LyricTrack):List<LyricLine>{
        val tried=mutableSetOf<String>()
        val pairs=LyricLogic.searchPairs(t)
        val titles=(listOf(t.title)+pairs.map{it.first}).distinctBy(LyricLogic::norm)
        val queries=(titles+titles.map{it+" "+t.artist}).distinct().take(4)
        for(query in queries){
            val reply=get("https://m.bugs.co.kr/api/getSearchList",
                "type" to "track","query" to query,"page" to "1","size" to "30")?:continue
            val root=JSONObject(reply.body)
            if(root.optInt("ret_code",-1)!=0)throw IOException("Bugs search error")
            val list=ranked(objects(root.optJSONArray("list")).mapNotNull{o->
                candidate(t,o.optString("track_id"),o.optString("track_title"),
                    objects(o.optJSONArray("artists")).map{it.optString("artist_nm")},
                    o.optJSONObject("album")?.optString("title").orEmpty(),bugsDuration(o.optString("len")))
            })
            for(c in list.take(4)){
                if(!tried.add(c.id))continue
                val lyric=get("https://music.bugs.co.kr/player/lyrics/T/"+c.id)?:continue
                val l=usable(t,parseBugs(JSONObject(lyric.body).optString("lyrics")),c.exactRecording)
                if(l.isNotEmpty()||instrumental)return l
            }
        }
        return emptyList()
    }

    private fun netease(t:LyricTrack):List<LyricLine>{
        val tried=mutableSetOf<String>()
        val queries=(listOf(t.title+" "+t.artist)+LyricLogic.searchPairs(t).map{it.first+" "+it.second}).distinct().take(4)
        for(query in queries){
            val reply=get("https://music.163.com/api/search/get","s" to query,
                "type" to "1","offset" to "0","limit" to "12")?:continue
            val root=JSONObject(reply.body)
            if(root.optInt("code",200)!=200)throw IOException("NetEase search error")
            val list=ranked(objects(root.optJSONObject("result")?.optJSONArray("songs")).mapNotNull{o->
                val artistObjects=objects(o.optJSONArray("artists"))
                val artists=artistObjects.flatMap{a->listOf(a.optString("name"))+strings(a.optJSONArray("alias"))}
                val names=listOf(o.optString("name"))+strings(o.optJSONArray("alias"))+strings(o.optJSONArray("transNames"))
                names.mapNotNull{title->candidate(t,o.optString("id"),title,artists,
                    o.optJSONObject("album")?.optString("name").orEmpty(),o.optDouble("duration",0.0)/1000.0)}
                    .maxByOrNull{it.rank}
            })
            for(c in list.take(4)){
                if(!tried.add(c.id))continue
                if(neteaseMatch==null||c.exactRecording&&neteaseMatch?.exactRecording!=true)neteaseMatch=c
                val response=get("https://music.163.com/api/song/lyric","os" to "pc","id" to c.id,"lv" to "-1","tv" to "-1")?:continue
                val rootLyric=JSONObject(response.body)
                if(rootLyric.optInt("code",200)!=200)continue
                val l=usable(t,LyricLogic.parse(rootLyric.optJSONObject("lrc")?.optString("lyric").orEmpty()),c.exactRecording)
                if(l.isNotEmpty()||instrumental)return l
            }
        }
        return emptyList()
    }

    private fun lyricsDb(t:LyricTrack):List<LyricLine>{
        val base="https://lyricsdb.kollod.dev/api"
        val format=arrayOf("format" to "json","translation" to "none","pronunciation" to "none")
        fun decode(reply:Reply):List<LyricLine>{
            if(!reply.body.trimStart().startsWith("["))return emptyList() // unsynced object
            return parseLyricsDb(JSONArray(reply.body))
        }
        // A NetEase recording previously verified against Melon metadata is safer than fuzzy matching.
        neteaseMatch?.let{match->
            val response=get(base+"/lyrics","platform" to "netease","id" to match.id,*format)
            if(response!=null){val l=usable(t,decode(response),match.exactRecording);if(l.isNotEmpty()||instrumental)return l}
        }
        for((title,artist) in LyricLogic.searchPairs(t).take(4)){
            val params=mutableListOf("title" to title,"artist" to artist)
            if(t.album.isNotBlank())params.add("album" to t.album)
            if(t.duration>0)params.add("duration" to (t.duration/1000.0).toString())
            params.addAll(format)
            val response=get(base+"/lyrics/fuzzy",*params.toTypedArray())?:continue
            val l=decode(response)
            if(l.isEmpty())continue
            val id=response.matchId?.takeIf{it.matches(Regex("[0-9a-fA-F-]{36}"))}?:continue
            if((response.matchScore?:0.0)<0.8)continue
            val meta=get(base+"/tracks/"+id)?.let{JSONObject(it.body)}?:continue
            val seconds=meta.optDouble("durationMs",0.0)/1000.0
            val rank=strings(meta.optJSONArray("artists")).maxOfOrNull{
                LyricLogic.matchRank(t,meta.optString("title"),it,seconds)
            }?:0
            if(rank>0){
                val verified=usable(t,l,eligible(t,rank,seconds))
                if(verified.isNotEmpty()||instrumental)return verified
            }
        }
        return emptyList()
    }

    companion object{
        fun bugsDuration(s:String):Double {
            val parts=s.split(":")
            if(parts.size==2){
                val min=parts[0].toDoubleOrNull()?:return 0.0
                val sec=parts[1].toDoubleOrNull()?:return 0.0
                return min*60+sec
            }
            return s.toDoubleOrNull()?:0.0
        }
        fun parseBugs(s:String):List<LyricLine> = s.split('＃','#').mapNotNull{entry->
            val i=entry.indexOf('|');if(i<=0)return@mapNotNull null
            val seconds=entry.substring(0,i).trim().toDoubleOrNull()?:return@mapNotNull null
            if(!seconds.isFinite()||seconds<0)return@mapNotNull null
            val words=entry.substring(i+1).trim()
            if(words.isBlank())null else LyricLine((seconds*1000).roundToLong(),words)
        }
        fun parseLyricsDb(a:JSONArray):List<LyricLine>{
            val result=mutableListOf<LyricLine>()
            for(i in 0 until minOf(a.length(),1000)){
                val line=a.optJSONArray(i)?:continue
                val lead=mutableListOf<Pair<Long,String>>()
                val background=mutableListOf<Pair<Long,String>>()
                for(j in 0 until minOf(line.length(),500)){
                    val word=line.optJSONArray(j)?:continue // ignore translation / pronunciation strings
                    val type=word.optInt(0,0)
                    val time=word.optLong(1,-1)
                    val text=word.optString(3,"")
                    if(time<0||text.isEmpty()||type !in 1..4)continue
                    if(type==1||type==3)lead.add(time to text) else background.add(time to text)
                }
                val words=lead.ifEmpty{background}
                if(words.isEmpty())continue
                val text=words.joinToString(""){it.second}.trim()
                if(text.isNotBlank())result.add(LyricLine(words.minOf{it.first},text))
            }
            return result.sortedBy{it.time}.distinctBy{it.time}
        }
    }
}
