package local.y700.sensevoice

import java.io.IOException
import java.io.EOFException
import java.io.InterruptedIOException
import java.net.SocketException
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
    private val report:(String)->Unit = {},
    private val parallelFirstTwo:Boolean = false
){
    data class Reply(val body:String,val matchId:String?=null,val matchScore:Double?=null)
    enum class Source(val budget:Long){ LRCLIB(5200), BUGS(9000), NETEASE(6200), LYRICSDB(6500) }
    data class Result(val lines:List<LyricLine>,val source:Source?,val hadError:Boolean,val instrumental:Boolean=false)
    private data class Candidate(val id:String,val rank:Int,val albumMatches:Boolean,val delta:Double,val exactRecording:Boolean)
    class HttpFailure(val code:Int,val retryAfter:Boolean=false):IOException()
    private class RunContext(
        val source:Source,
        val deadline:Long,
        val isActive:()->Boolean,
        var instrumental:Boolean=false,
        var error:Boolean=false,
        var neteaseMatch:Candidate?=null
    )
    private data class StageOutcome(val source:Source,val lines:List<LyricLine>,val instrumental:Boolean,val hadError:Boolean,val neteaseMatch:Candidate?=null)

    private fun runSource(t:LyricTrack,source:Source,isActive:()->Boolean,priorNetease:Candidate?=null):StageOutcome{
        if(!isActive())return StageOutcome(source,emptyList(),false,false,priorNetease)
        val ctx=RunContext(source,now()+source.budget,isActive,neteaseMatch=priorNetease)
        report("provider="+source.name+" started")
        val lines=try{
            when(source){
                Source.LRCLIB->lrclib(t,ctx)
                Source.BUGS->bugs(t,ctx)
                Source.NETEASE->netease(t,ctx)
                Source.LYRICSDB->lyricsDb(t,ctx)
            }
        }catch(e:Exception){
            if(!isActive())return StageOutcome(source,emptyList(),false,ctx.error,ctx.neteaseMatch)
            ctx.error=true
            report("provider="+source.name+" error="+e.javaClass.simpleName)
            emptyList()
        }
        if(!isActive())return StageOutcome(source,emptyList(),false,ctx.error,ctx.neteaseMatch)
        if(ctx.instrumental){
            report("provider="+source.name+" confirmed instrumental")
            return StageOutcome(source,emptyList(),true,ctx.error,ctx.neteaseMatch)
        }
        if(lines.isNotEmpty()){
            report("provider="+source.name+" matched lines="+lines.size)
            return StageOutcome(source,lines,false,ctx.error,ctx.neteaseMatch)
        }
        report("provider="+source.name+" unavailable")
        return StageOutcome(source,emptyList(),false,ctx.error,ctx.neteaseMatch)
    }

    fun lookup(t:LyricTrack):Result {
        if(active()&&InstrumentalLyrics.titledInstrumental(t.title))
            return Result(emptyList(),null,false,instrumental=true)
        var anyError=false
        var neteaseMatch:Candidate?=null
        val remaining=if(parallelFirstTwo){
            val raceDone=java.util.concurrent.atomic.AtomicBoolean(false)
            val pool=java.util.concurrent.Executors.newFixedThreadPool(2)
            val cs=java.util.concurrent.ExecutorCompletionService<StageOutcome>(pool)
            val raceActive={active()&&!raceDone.get()&&!Thread.currentThread().isInterrupted}
            val futures=listOf(Source.LRCLIB,Source.BUGS).map{src->
                cs.submit(java.util.concurrent.Callable{runSource(t,src,raceActive)})
            }
            var instOutcome:StageOutcome?=null
            try{
                for(i in futures.indices){
                    if(!active())return Result(emptyList(),null,anyError)
                    val out=try{cs.take().get()}catch(_:Exception){null}?:continue
                    if(out.hadError)anyError=true
                    if(out.lines.isNotEmpty()){
                        raceDone.set(true)
                        return Result(out.lines,out.source,anyError)
                    }
                    if(out.instrumental&&instOutcome==null)instOutcome=out
                }
            }finally{
                raceDone.set(true)
                futures.forEach{it.cancel(true)}
                pool.shutdownNow()
            }
            if(instOutcome!=null)return Result(emptyList(),instOutcome.source,anyError,instrumental=true)
            listOf(Source.NETEASE,Source.LYRICSDB)
        }else Source.entries
        for(source in remaining){
            if(!active())return Result(emptyList(),null,anyError)
            val out=runSource(t,source,active,neteaseMatch)
            if(out.hadError)anyError=true
            if(out.neteaseMatch!=null)neteaseMatch=out.neteaseMatch
            if(!active())return Result(emptyList(),null,anyError)
            if(out.instrumental)return Result(emptyList(),out.source,anyError,instrumental=true)
            if(out.lines.isNotEmpty())return Result(out.lines,out.source,anyError)
        }
        return Result(emptyList(),null,anyError)
    }

    private fun encode(s:String)=URLEncoder.encode(s,"UTF-8")
    private fun url(base:String,vararg fields:Pair<String,String>)=
        base+"?"+fields.joinToString("&"){encode(it.first)+"="+encode(it.second)}

    // Retry only a failed GET, sharing the original provider deadline. Never log the URL or lyrics.
    private fun get(ctx:RunContext,stage:String,base:String,vararg fields:Pair<String,String>):Reply?{
        val request=if(fields.isEmpty())base else url(base,*fields)
        for(attempt in 1..2){
            check(ctx.isActive()){"lookup cancelled"}
            val remaining=ctx.deadline-now()
            if(remaining<=0)throw IOException("provider budget expired")
            val started=now()
            try{
                val reply=fetch(request,minOf(remaining,3500L))
                check(ctx.isActive()){"lookup cancelled"}
                report("provider=${ctx.source} stage=$stage attempt=$attempt result="+
                    (if(reply==null)"miss" else "received")+" ms="+(now()-started))
                return reply
            }catch(e:IOException){
                if(!ctx.isActive())throw e
                val retryable=when(e){
                    is HttpFailure->!e.retryAfter&&e.code in setOf(408,500,502,503,504)
                    is SocketException,is EOFException,is InterruptedIOException->!Thread.currentThread().isInterrupted
                    else->false
                }
                val retry=attempt==1&&retryable&&ctx.deadline-now()>450
                val reason=if(e is HttpFailure)"HTTP_"+e.code else e.javaClass.simpleName
                report("provider=${ctx.source} stage=$stage attempt=$attempt error=$reason retry=$retry")
                if(!retry){
                    ctx.error=true
                    // A failed candidate does not invalidate other verified IDs.
                    if(stage=="lyrics"&&retryable)return null
                    throw e
                }
                Thread.sleep(160)
            }
        }
        return null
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
    private fun usable(ctx:RunContext,t:LyricTrack,rows:List<LyricLine>,exact:Boolean,explicit:Boolean=false):List<LyricLine>{
        val payload=InstrumentalLyrics.classify(rows,explicit)
        if(exact&&payload.instrumental)ctx.instrumental=true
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

    private fun lrclib(t:LyricTrack,ctx:RunContext):List<LyricLine>{
        val pairs=LyricLogic.searchPairs(t)
        if(pairs.isEmpty())return emptyList()
        fun lines(o:JSONObject):List<LyricLine>{
            val seconds=o.optDouble("duration",0.0)
            val rank=LyricLogic.matchRank(t,o.optString("trackName"),o.optString("artistName"),seconds)
            if(rank==0)return emptyList()
            return usable(ctx,t,LyricLogic.parse(o.optString("syncedLyrics","")),eligible(t,rank,seconds),o.optBoolean("instrumental",false))
        }
        fun best(a:JSONArray):List<LyricLine>{
            val candidates=objects(a).filter{LyricLogic.matches(t,it.optString("trackName"),it.optString("artistName"),it.optDouble("duration",0.0))}
                .sortedWith(compareByDescending<JSONObject>{ LyricLogic.matchRank(t,it.optString("trackName"),it.optString("artistName"),it.optDouble("duration",0.0)) }
                    .thenByDescending{ t.album.isNotBlank()&&LyricLogic.norm(t.album)==LyricLogic.norm(it.optString("albumName")) }
                    .thenBy{if(t.duration>0)abs(it.optDouble("duration",0.0)*1000-t.duration)else 0.0})
            for(o in candidates){val l=lines(o);if(l.isNotEmpty()||ctx.instrumental)return l}
            return emptyList()
        }
        val first=pairs.first()
        val params=mutableListOf("track_name" to first.first,"artist_name" to first.second)
        if(t.album.isNotBlank())params.add("album_name" to t.album)
        if(t.duration>0)params.add("duration" to (t.duration/1000.0).roundToLong().toString())
        get(ctx,"exact","https://lrclib.net/api/get",*params.toTypedArray())?.let{
            val l=lines(JSONObject(it.body));if(l.isNotEmpty()||ctx.instrumental)return l
        }
        // A title-only query can surface the artist's other writing system. All results
        // still pass the same artist, edition and duration checks before parsing.
        val queries=linkedSetOf<List<Pair<String,String>>>()
        for((title,artist) in pairs.take(3)){
            queries.add(listOf("track_name" to title,"artist_name" to artist))
        }
        for(title in pairs.map{it.first}.distinct().asReversed()){
            queries.add(listOf("track_name" to title))
        }
        for(fields in queries.take(5)){
            val reply=get(ctx,"search","https://lrclib.net/api/search",*fields.toTypedArray())?:continue
            val l=best(JSONArray(reply.body))
            if(l.isNotEmpty()||ctx.instrumental)return l
        }
        return emptyList()
    }

    private fun bugs(t:LyricTrack,ctx:RunContext):List<LyricLine>{
        val tried=mutableSetOf<String>()
        val pairs=LyricLogic.searchPairs(t)
        val titles=(listOf(t.title)+pairs.map{it.first}).distinctBy(LyricLogic::norm)
        val queries=(titles+pairs.drop(1).map{it.first+" "+it.second}+(t.title+" "+t.artist)).distinct().take(4)
        for(query in queries){
            val reply=get(ctx,"search","https://m.bugs.co.kr/api/getSearchList",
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
                val lyric=get(ctx,"lyrics","https://music.bugs.co.kr/player/lyrics/T/"+c.id)?:continue
                val l=usable(ctx,t,parseBugs(JSONObject(lyric.body).optString("lyrics")),c.exactRecording)
                if(l.isNotEmpty()||ctx.instrumental)return l
            }
        }
        return emptyList()
    }

    private fun netease(t:LyricTrack,ctx:RunContext):List<LyricLine>{
        val tried=mutableSetOf<String>()
        val queries=(listOf(t.title+" "+t.artist)+LyricLogic.searchPairs(t).map{it.first+" "+it.second}).distinct().take(4)
        for(query in queries){
            val reply=get(ctx,"search","https://music.163.com/api/search/get","s" to query,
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
                if(ctx.neteaseMatch==null||c.exactRecording&&ctx.neteaseMatch?.exactRecording!=true)ctx.neteaseMatch=c
                val response=get(ctx,"lyrics","https://music.163.com/api/song/lyric","os" to "pc","id" to c.id,"lv" to "-1","tv" to "-1")?:continue
                val rootLyric=JSONObject(response.body)
                if(rootLyric.optInt("code",200)!=200)continue
                val l=usable(ctx,t,LyricLogic.parse(rootLyric.optJSONObject("lrc")?.optString("lyric").orEmpty()),c.exactRecording)
                if(l.isNotEmpty()||ctx.instrumental)return l
            }
        }
        return emptyList()
    }

    private fun lyricsDb(t:LyricTrack,ctx:RunContext):List<LyricLine>{
        val base="https://lyricsdb.kollod.dev/api"
        val format=arrayOf("format" to "json","translation" to "none","pronunciation" to "none")
        fun decode(reply:Reply):List<LyricLine>{
            if(!reply.body.trimStart().startsWith("["))return emptyList() // unsynced object
            return parseLyricsDb(JSONArray(reply.body))
        }
        // A NetEase recording previously verified against Melon metadata is safer than fuzzy matching.
        ctx.neteaseMatch?.let{match->
            val response=get(ctx,"lyrics",base+"/lyrics","platform" to "netease","id" to match.id,*format)
            if(response!=null){val l=usable(ctx,t,decode(response),match.exactRecording);if(l.isNotEmpty()||ctx.instrumental)return l}
        }
        val pairs=LyricLogic.searchPairs(t)
        val queries=linkedSetOf<Triple<String,String,String>>()
        pairs.firstOrNull()?.let{queries.add(Triple(it.first,it.second,t.album))}
        for((title,artist) in pairs)queries.add(Triple(title,artist,""))
        for((title,artist,album) in queries.take(5)){
            val params=mutableListOf("title" to title,"artist" to artist)
            if(album.isNotBlank())params.add("album" to album)
            if(t.duration>0)params.add("duration" to (t.duration/1000.0).toString())
            params.addAll(format)
            val response=get(ctx,"search",base+"/lyrics/fuzzy",*params.toTypedArray())?:continue
            val l=decode(response)
            if(l.isEmpty())continue
            val id=response.matchId?.takeIf{it.matches(Regex("[0-9a-fA-F-]{36}"))}?:continue
            if(response.matchScore?.let{it.isFinite()&&it in 0.8..1.0}!=true)continue
            val meta=get(ctx,"verify",base+"/tracks/"+id)?.let{JSONObject(it.body)}?:continue
            val seconds=meta.optDouble("durationMs",0.0)/1000.0
            val rank=strings(meta.optJSONArray("artists")).maxOfOrNull{
                LyricLogic.matchRank(t,meta.optString("title"),it,seconds)
            }?:0
            if(rank>0){
                val verified=usable(ctx,t,l,eligible(t,rank,seconds))
                if(verified.isNotEmpty()||ctx.instrumental)return verified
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
