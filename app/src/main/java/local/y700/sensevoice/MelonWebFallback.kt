package local.y700.sensevoice

import android.content.Context
import android.os.SystemClock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** User-initiated music lookups only. No browser UI, page scripts, or private cookies. */
internal class MelonWebFallback(private val context:Context,client:OkHttpClient){
    private val http=client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val melon="https://www.melon.com/song/detail.htm".toHttpUrl()
    private val kakao="https://dapi.kakao.com/v2/search/web".toHttpUrl()
    data class Outcome(val track:MelonWebLogic.Track?=null,val ambiguous:Boolean=false,val candidates:List<MelonWebLogic.Track> = emptyList())
    fun search(
        input:String,
        budgetMs:Long,
        alive:()->Boolean,
        tryLocal:Boolean,
        local:(String,Long)->List<MelonWebLogic.Track>
    ):Outcome {
        val q=MelonWebLogic.clean(input)
        if(q.isEmpty()||budgetMs<600||!alive())return Outcome()
        val end=SystemClock.elapsedRealtime()+budgetMs.coerceAtMost(8800)
        var stageEnd=end
        fun remaining(cap:Long)=minOf(cap,stageEnd-SystemClock.elapsedRealtime()).coerceAtLeast(0)
        fun active()=alive()&&remaining(1000)>280
        fun read(r:Request,cap:Long,max:Long):String?{
            val wait=remaining(cap)
            if(wait<280||!alive())return null
            return runCatching {
                http.newCall(r).apply{timeout().timeout(wait,TimeUnit.MILLISECONDS)}.execute().use { res ->
                    if(!res.isSuccessful){
                        android.util.Log.w(MelonBackground.TAG,"RESOLVE_HTTP host="+r.url.host+" code="+res.code)
                        return@use null
                    }
                    if(!alive())return@use null
                    val src=res.body?.source()?:return@use null
                    if(src.request(max+1))return@use null
                    src.readUtf8()
                }
            }.getOrNull()
        }
        fun json(r:Request):JSONObject?=read(r,1850,384_000)?.let{runCatching{JSONObject(it)}.getOrNull()}
        fun lookup(query:String,cap:Long):List<MelonWebLogic.Track> =
            if(active())runCatching{local(query,remaining(cap))}.getOrDefault(emptyList()) else emptyList()
        fun accepted(found:List<MelonWebLogic.Track>,reference:String):Outcome {
            val picks=MelonWebLogic.distinct(found.filter { MelonWebLogic.matchesLookup(reference,it.title,it.artist) })
            return Outcome(picks.singleOrNull(),picks.size>1,picks)
        }
        fun finished(o:Outcome)=o.track!=null||o.ambiguous
        val first=MelonWebLogic.lookupText(q)
        if(first.isBlank())return Outcome()
        if(tryLocal){
            val found=accepted(lookup(first,1650),q)
            if(finished(found))return found
        }

        // Credentialled, documented APIs only. The public search HTML sites disallow bots.
        val auth=MusicSearchKeys.read(context)
        fun list(o:JSONObject?,key:String,link:String):List<MelonWebLogic.Hit> {
            val rows=o?.optJSONArray(key)?:return emptyList()
            return (0 until minOf(rows.length(),6)).mapNotNull{i->
                rows.optJSONObject(i)?.let{
                    MelonWebLogic.Hit(it.optString(link).take(1000),it.optString("title").take(400))
                }
            }
        }
        fun inspect(hits:List<MelonWebLogic.Hit>,reference:String,allowHints:Boolean):Outcome {
            val found=ArrayList<MelonWebLogic.Track>()
            val ids=hits.mapNotNull{MelonWebLogic.idFromUrl(it.url)}.distinct()
            if(ids.isNotEmpty()){
                val pool=java.util.concurrent.Executors.newFixedThreadPool(2)
                val until=stageEnd
                try{
                    val jobs=ids.take(3).map{id->pool.submit<MelonWebLogic.Track?> {
                        if(!active()||Thread.currentThread().isInterrupted)return@submit null
                        val req=Request.Builder().url(melon.newBuilder().addQueryParameter("songId",id).build())
                            .header("Accept","text/html").build()
                        read(req,1300,1_000_000)?.let{MelonWebLogic.metadata(id,it)}
                    }}
                    // Preserve source order and check ambiguity even if result #2 completes first.
                    for(job in jobs){
                        try{job.get((until-SystemClock.elapsedRealtime()).coerceAtLeast(0),TimeUnit.MILLISECONDS)?.let(found::add)}
                        catch(e:InterruptedException){throw e}
                        catch(_:Exception){}
                    }
                }finally{pool.shutdownNow()}
            }
            val direct=accepted(found,reference)
            if(finished(direct))return direct
            val official=found.toList()
            if(allowHints){
            val hints=hits.mapNotNull(MelonWebLogic::verifiedHint).distinct().take(2)
            for((title,artist) in hints){
                if(!active()||!MelonWebLogic.matchesLookup(reference,title,artist))continue
                found.addAll(lookup(artist+" "+title,1400))
            }
                val exactFromHints=accepted(found,reference)
                if(finished(exactFromHints))return exactFromHints
            }
            // Do not accept a fuzzy singleton if other official results were not verified.
            if(!alive()||ids.size!=official.size)return Outcome()
            val near=MelonWebLogic.kakaoNearCandidates(reference,official)
            return Outcome(near.singleOrNull(),near.size>1,near)
        }
        fun daum(query:String)=list(json(Request.Builder()
            .url(kakao.newBuilder().addQueryParameter("query",query).addQueryParameter("size","6").build())
            .header("Authorization","KakaoAK "+auth.kakao).header("Accept","application/json").build()),
            "documents","url")
        if(auth.kakao.isNotEmpty()&&active()){
            android.util.Log.i(MelonBackground.TAG,"RESOLVE_STAGE kakao")
            // Bound site-only searching so a slow result cannot consume the broad-search budget.
            stageEnd=minOf(end,SystemClock.elapsedRealtime()+3300L)
            val site=inspect(daum("site:melon.com/song/detail.htm "+first),q,false)
            if(finished(site))return site
            stageEnd=end
            if(active()){
                android.util.Log.i(MelonBackground.TAG,"RESOLVE_STAGE kakao_broad")
                val broad=inspect(daum(q),q,true)
                if(finished(broad))return broad
            }
        }
        return Outcome()
    }
}
