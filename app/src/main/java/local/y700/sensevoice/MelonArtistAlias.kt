package local.y700.sensevoice

import android.os.SystemClock
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import java.text.Normalizer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Optional, read-only web sidecar. It never dispatches playback or waits on the normal path. */
internal class MelonArtistAlias(private val http:OkHttpClient,private val key:String){
    companion object {
        private val pool=ThreadPoolExecutor(2,2,30L,TimeUnit.SECONDS,ArrayBlockingQueue<Runnable>(2),
            { task -> Thread(task,"melon-artist-lookup").apply { isDaemon=true } })
            .apply { allowCoreThreadTimeOut(true) }
        private val kakao="https://dapi.kakao.com/v2/search/web".toHttpUrl()
        private val percent=Regex("""(?<![\p{L}\p{N}])([영공일이삼사오육칠팔구십백천만]+|\d+)\s*퍼센트(?![\p{L}\p{N}])""")
        private val explicit=Regex("""^(.{1,55}?)의\s+(.+)$""")
        private val digits="영일이삼사오육칠팔구"
        private val units=mapOf('십' to 10,'백' to 100,'천' to 1000)
        private val artistJs=Regex("""(?i)(?:goArtistDetail|goArtist)\s*\(\s*['"]?([0-9]{3,12})""")
        private fun koreanInt(token:String):Int? {
            token.toIntOrNull()?.let{return it}
            if(token.length>12)return null
            var total=0;var group=0;var digit=-1;var prior=10000
            var usedMan=false
            for(a in token){
                val n=if(a=='공')0 else digits.indexOf(a)
                if(n>=0){if(digit>=0)return null;digit=n;continue}
                if(a=='만'){
                    if(usedMan)return null
                    total=(group+(if(digit>=0)digit else if(group==0)1 else 0))*10000
                    digit=-1;group=0;prior=10000;usedMan=true
                    continue
                }
                val u=units[a]?:return null
                if(u>=prior||digit==0)return null
                group+=(if(digit>=0)digit else 1)*u;prior=u;digit=-1
            }
            return total+group+digit.coerceAtLeast(0)
        }
        fun normalizePercent(title:String):String=percent.replace(title){ m ->
            koreanInt(m.groupValues[1])?.let{"$it%"}?:m.value
        }
        private fun split(q:String):Pair<String,String>? {
            explicit.matchEntire(q.trim())?.let {return it.groupValues[1] to it.groupValues[2]}
            val words=q.trim().split(Regex("""\s+"""))
            if(words.size<2)return null
            val boundary=(1 until words.size).firstOrNull{ i ->
                val first=words[0].firstOrNull()?:return@firstOrNull false
                val next=words[i].firstOrNull()?:return@firstOrNull false
                (first in '가'..'힣' && (next.isDigit() || next in 'A'..'Z' || next in 'a'..'z')) ||
                    ((first in 'A'..'Z'||first in 'a'..'z') && (next in '가'..'힣'||next.isDigit()))
            } ?: 1
            return words.take(boundary).joinToString(" ") to words.drop(boundary).joinToString(" ")
        }
        private fun dist(a:String,b:String):Int {
            var previous=IntArray(b.length+1){it}
            a.forEachIndexed{ i,c ->
                val next=IntArray(b.length+1)
                next[0]=i+1
                b.forEachIndexed{j,d->next[j+1]=minOf(next[j]+1,previous[j+1]+1,previous[j]+(if(c==d)0 else 1))}
                previous=next
            }
            return previous.last()
        }
        private fun titleNorm(s:String):String=
            Normalizer.normalize(MelonWebLogic.compact(MelonCleanSearch.base(normalizePercent(s))),Normalizer.Form.NFD)
        private fun melonUrl(s:String):HttpUrl?=s.toHttpUrlOrNull()?.takeIf {
            it.isHttps && it.port==443 && it.username.isEmpty() && it.password.isEmpty() &&
                it.host in setOf("melon.com","www.melon.com")
        }
        private fun artistId(url:String):String?{
            val u=melonUrl(url)?:return null
            if(u.encodedPath !in setOf("/artist/timeline.htm","/artist/detail.htm","/artist/song.htm","/artist/album.htm","/artist/video.htm"))return null
            return u.queryParameterValues("artistId").singleOrNull()?.takeIf{it.matches(Regex("[0-9]{3,12}"))}
        }
    }
    private data class Artist(val id:String,val name:String,val title:String)
    fun begin(query:String,budget:Long,alive:()->Boolean):Probe? {
        if(key.isBlank()||budget<1000||!alive())return null
        val (artist,title)=split(query)?:return null
        if(artist.length !in 2..48||title.length !in 1..90)return null
        return Probe(artist,normalizePercent(title),SystemClock.elapsedRealtime()+minOf(budget,6000L),alive)
            .also { it.start() }
    }
    internal inner class Probe(private val spoken:String, private val title:String,private val end:Long,
                               private val alive:()->Boolean) {
        private val stopped=AtomicBoolean(false)
        private val missed=AtomicBoolean(false)
        private val retryStarted=AtomicBoolean(false)
        private val found=AtomicReference<Artist?>()
        private val ready=AtomicReference<MelonWebLogic.Track?>()
        private val current=AtomicReference<Call?>()
        fun result():MelonWebLogic.Track?=ready.get()
        fun originalMissed(){missed.set(true);maybeRetry()}
        fun cancel(){stopped.set(true);current.getAndSet(null)?.cancel()}
        private fun active()=!stopped.get()&&alive()&&SystemClock.elapsedRealtime()+220<end
        private fun submit(action:()->Unit){
            try { pool.execute { if(active())runCatching{action()} } } catch(_:RejectedExecutionException) {}
        }
        fun start()=submit {
            val entry=identify()?:return@submit
            if(active()){found.set(entry);maybeRetry()}
        }
        private fun maybeRetry(){
            if(!missed.get()||!active())return
            val p=found.get()?:return
            if(!retryStarted.compareAndSet(false,true))return
            submit { val hit=retry(p);if(hit!=null&&active())ready.set(hit) }
        }
        private fun get(req:Request,cap:Long,max:Long):String?{
            val ms=minOf(cap,end-SystemClock.elapsedRealtime())
            if(ms<220||!active())return null
            val c=http.newCall(req)
            current.set(c)
            return try{
                if(!active())null else {
                    c.timeout().timeout(ms,TimeUnit.MILLISECONDS)
                    c.execute().use{ r ->
                        if(!r.isSuccessful||!active())return@use null
                        val body=r.body?.source()?:return@use null
                        if(body.request(max+1))null else body.readUtf8()
                    }
                }
            }catch(_:Exception){null}finally{current.compareAndSet(c,null)}
        }
        private fun hits(q:String):List<String> {
            val req=Request.Builder().url(kakao.newBuilder().addQueryParameter("query",q.take(200))
                .addQueryParameter("size","6").build()).header("Authorization","KakaoAK "+key)
                .header("Accept","application/json").build()
            val json=get(req,1300,384_000L)?.let{JSONObject(it)}?:return emptyList()
            val docs=json.optJSONArray("documents")?:return emptyList()
            return (0 until minOf(docs.length(),6)).mapNotNull { docs.optJSONObject(it)?.optString("url") }
        }
        private fun identify():Artist?{
            val urls=hits("site:melon.com/artist "+spoken)
            val ids=urls.mapNotNull{artistId(it)}.distinct()
            if(ids.isEmpty()||ids.size>3)return null
            val all=ids.map{id->
                val req=Request.Builder().url("https://www.melon.com/artist/detail.htm".toHttpUrl().newBuilder()
                    .addQueryParameter("artistId",id).build()).build()
                val raw=get(req,850,850_000L)?:return null
                val page=Jsoup.parse(raw)
                val canonical=page.selectFirst("meta[property=og:url],link[rel=canonical]")
                    ?.let{ it.attr("content").ifBlank{it.attr("href")} }.orEmpty()
                if(artistId(canonical.replaceFirst("http://","https://"))?.let{it!=id}==true)return null
                val label=page.selectFirst(".title_atist,.artist_name,.section_atistinfo .title")
                    ?.clone()?.apply{select(".none,script,style").remove()}?.text()?.trim()
                    ?.takeIf{it.length in 2..100}?:return null
                val aliases=mutableSetOf(label)
                for(row in page.select(".section_atistinfo dl, .wrap_dtl_atist dl, dl.list_define")){
                    for(dt in row.select("dt")){
                        if(dt.text().trim() in setOf("이전 활동명","다른 이름","영문명","활동명","예명","본명","별명")){
                            val dd=dt.nextElementSibling()
                            if(dd?.tagName()=="dd")aliases.add(dd.text())
                        }
                    }
                }
                val known=aliases.flatMap{MelonCleanSearch.parts(it)}.toSet()
                val heard=MelonWebLogic.compact(spoken)
                val exact=heard in known
                // One editing mistake never establishes identity from song results alone.
                val typo=heard.length>=4 && known.any { name -> name.length>=4 &&
                    dist(Normalizer.normalize(heard,Normalizer.Form.NFD),
                         Normalizer.normalize(name,Normalizer.Form.NFD))==1 }
                Triple(Artist(id,label.substringBefore('(').trim().ifBlank{label},title),exact,typo)
            }
            val exact=all.filter{it.second}
            if(exact.isNotEmpty())return exact.singleOrNull()?.first
            return all.singleOrNull()?.takeIf{it.third}?.first
        }
        private fun retry(p:Artist):MelonWebLogic.Track?{
            val ids=hits("site:melon.com/song/detail.htm "+p.name+" "+p.title)
                .mapNotNull{MelonWebLogic.idFromUrl(it)}.distinct()
            if(ids.isEmpty()||ids.size>3)return null
            val verified=ids.mapNotNull{id->
                val req=Request.Builder().url("https://www.melon.com/song/detail.htm".toHttpUrl().newBuilder()
                    .addQueryParameter("songId",id).build()).build()
                val raw=get(req,900,1_000_000L)?:return null
                val track=MelonWebLogic.metadata(id,raw)?:return null
                val page=Jsoup.parse(raw)
                val artistIds=page.select("div.entry div.artist a, .artist a").flatMap { a ->
                    listOfNotNull(artistId(a.absUrl("href")),artistId(a.attr("href"))) +
                        artistJs.findAll(a.attr("onclick")+" "+a.attr("href")).map{it.groupValues[1]}.toList()
                }.toSet()
                track.takeIf{p.id in artistIds}
            }
            val t=titleNorm(p.title)
            if(t.isBlank())return null
            val exact=verified.filter{titleNorm(it.title)==t}
            if(exact.isNotEmpty())return exact.singleOrNull()
            if(MelonWebLogic.compact(p.title).length<5)return null
            return verified.filter{item ->
                val candidate=titleNorm(item.title)
                val longest=maxOf(t.length,candidate.length)
                MelonWebLogic.compact(item.title).length>=5 && longest>0 && dist(t,candidate)*5<=longest
            }.singleOrNull()
        }
    }
}
