package local.y700.sensevoice

import android.app.Notification
import android.app.PendingIntent
import android.content.*
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.MediaMetadata
import android.media.session.*
import android.net.Uri
import android.os.*
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import okhttp3.*
import org.jsoup.Jsoup
import org.json.JSONObject
import java.util.concurrent.*

internal data class MusicInfo(val title:String,val artist:String,val art:Bitmap?)
internal data class MusicReply(val text:String,val ok:Boolean=true,val destination:String="keep")
class MelonListener:NotificationListenerService(){
    companion object{
        @Volatile var bound84=false
        @Volatile internal var playerIntent:PendingIntent?=null
    }
    private fun refresh(){
        playerIntent=try{activeNotifications?.firstOrNull{
            it.packageName==MelonController.PACKAGE&&
                (it.notification.category==Notification.CATEGORY_TRANSPORT||
                 it.notification.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION)==true)
        }?.notification?.contentIntent}catch(_:Exception){null}
    }
    override fun onListenerConnected(){bound84=true;refresh()}
    override fun onNotificationPosted(sbn:StatusBarNotification?){if(sbn?.packageName==MelonController.PACKAGE)refresh()}
    override fun onNotificationRemoved(sbn:StatusBarNotification?){if(sbn?.packageName==MelonController.PACKAGE)refresh()}
    override fun onListenerDisconnected(){bound84=false;playerIntent=null}
}
internal class MelonController(private val c:Context){
    companion object{
        const val PACKAGE="com.iloen.melon"
        const val ENABLED="melon_enabled"
        const val OVERLAY="melon_overlay"
        const val TRANSPARENCY="melon_transparency"
        const val DUCK="melon_pause_for_voice"
        fun enabled(c:Context)=prefs(c).getBoolean(ENABLED,false)
        fun installed(c:Context)=c.packageManager.getLaunchIntentForPackage(PACKAGE)!=null
        fun access(c:Context):Boolean=try{
            c.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(c,MelonListener::class.java));true
        }catch(_:Exception){false}
        fun session(c:Context):MediaController?=try{
            val list=c.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(c,MelonListener::class.java)).filter{it.packageName==PACKAGE}
            list.firstOrNull{it.playbackState?.state==PlaybackState.STATE_PLAYING}?:list.firstOrNull()
        }catch(_:Exception){null}
        fun info(c:Context):MusicInfo?=info(session(c))
        fun info(controller:MediaController?):MusicInfo?{
            val s=controller?:return null
            if(!MusicRouter.isPlaying(s.playbackState?.state?:0))return null
            val m=s.metadata?:return null
            val title=m.getString(MediaMetadata.METADATA_KEY_TITLE)?:m.description.title?.toString()?:return null
            val artist=m.getString(MediaMetadata.METADATA_KEY_ARTIST)?:m.description.subtitle?.toString()?:""
            val art=m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)?:m.getBitmap(MediaMetadata.METADATA_KEY_ART)?:m.description.iconBitmap
            return MusicInfo(title,artist,art)
        }
    }
    private val http=OkHttpClient.Builder().connectTimeout(3,TimeUnit.SECONDS).readTimeout(4,TimeUnit.SECONDS).callTimeout(4,TimeUnit.SECONDS).followRedirects(false).build()
    private val cleanSearch=MelonCleanSearch(c,http)
    private val webFallback=MelonWebFallback(c,http)
    private var paused:MediaController?=null
    private var pausedId:String?=null
    private var suppressResume=false
    @Volatile private var audioFocus:AudioFocusRequest?=null
    @Synchronized private fun releaseDuck(){
        val request=audioFocus?:return
        audioFocus=null
        runCatching{c.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(request)}
    }
    @Synchronized private fun requestDuck():Boolean{
        val am=c.getSystemService(AudioManager::class.java)?:return false
        if(!am.isMusicActive)return false
        return runCatching{
            val request=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener({},Handler(Looper.getMainLooper())).build()
            if(am.requestAudioFocus(request)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED){audioFocus=request;true}else false
        }.getOrDefault(false)
    }
    fun beginVoice(){
        MelonThemeQueue.beginVoice()
        suppressResume=false;paused=null;pausedId=null
        if(!prefs(c).getBoolean(DUCK,true))return
        if(prefs(c).getBoolean(WakeFeatures.MEDIA_DUCK,true)&&requestDuck())return
        if(!enabled(c))return
        val s=session(c)?:return
        if(s.playbackState?.state==PlaybackState.STATE_PLAYING&&supports(s,PlaybackState.ACTION_PAUSE)){
            try{s.transportControls.pause();paused=s;pausedId=identity(s)}catch(_:Exception){}
        }
    }
    private fun identity(s:MediaController)=s.metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)?:s.metadata?.description?.title?.toString()
    fun yieldToVideo(){
        releaseDuck()
        suppressResume=true
        MelonThemeQueue.clear()
        val s=session(c)
        if(s?.playbackState?.state==PlaybackState.STATE_PLAYING){
            try{s.transportControls.pause()}catch(_:Exception){}
        }
    }
    fun preventResume84(){suppressResume=true}
    fun finishVoice(){
        releaseDuck()
        val old=paused;paused=null
        if(!suppressResume&&old!=null&&session(c)?.sessionToken==old.sessionToken&&identity(old)==pausedId&&old.playbackState?.state==PlaybackState.STATE_PAUSED){
            try{old.transportControls.play()}catch(_:Exception){}
        }
        pausedId=null;suppressResume=false
        MelonThemeQueue.finishVoice()
    }
    private val previewWorker=Executors.newSingleThreadExecutor()
    private data class Preview(val term:String,val future:Future<List<MelonCleanSearch.Track>>)
    private var preview:Preview?=null
    fun prewarm(){
        runCatching{previewWorker.execute{runCatching{cleanSearch.prewarm()}}}
    }
    @Synchronized fun preview(query:String){
        val term=MelonWebLogic.lookupText(query)
        if(term.isBlank())return
        val existing=preview
        if(existing!=null){
            if(existing.term==term)return
            existing.future.cancel(true)
            preview=null
        }
        preview=Preview(term,previewWorker.submit(Callable {
            MelonCleanSearch(c,http).exactRows(term,1550L){!Thread.currentThread().isInterrupted}
        }))
    }
    @Synchronized fun clearPreview(){preview?.future?.cancel(true);preview=null}
    @Synchronized private fun takePreview(term:String):Future<List<MelonCleanSearch.Track>>?{
        val p=preview?:return null
        preview=null
        if(p.term==term)return p.future
        p.future.cancel(true)
        return null
    }
    fun close(){releaseDuck();clearPreview();previewWorker.shutdownNow();http.dispatcher.cancelAll();http.connectionPool.evictAll();http.dispatcher.executorService.shutdown()}
    private fun supports(s:MediaController,action:Long)=((s.playbackState?.actions?:0L) and action)!=0L
    private fun open(intent:Intent):Boolean=try{c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));true}catch(_:Exception){false}
    private fun launch()=c.packageManager.getLaunchIntentForPackage(PACKAGE)?.let{open(it)}?:false
    private fun waitFor(alive:()->Boolean,ms:Long,condition:()->Boolean):Boolean{
        val end=SystemClock.elapsedRealtime()+ms
        while(alive()&&SystemClock.elapsedRealtime()<end){
            if(condition())return true
            Thread.sleep(200)
        }
        return alive()&&condition()
    }
    private data class Song(val id:String,val title:String,val artist:String)
    private fun norm(s:String)=MelonSearchLogic.norm(s)
    private fun songs(query:String?,chart:Boolean,timeout:Long=4000):List<Song>{
        val url=if(chart)Uri.parse("https://www.melon.com/chart/index.htm") else Uri.parse("https://www.melon.com/search/song/index.htm").buildUpon().appendQueryParameter("q",query).appendQueryParameter("section","song").build()
        val req=Request.Builder().url(url.toString()).header("User-Agent","Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36").header("Referer","https://www.melon.com/").header("Accept","text/html").build()
        return http.newCall(req).apply{this.timeout().timeout(timeout,TimeUnit.MILLISECONDS)}.execute().use{r->
            if(!r.isSuccessful)error("멜론 검색 HTTP "+r.code)
            val html=r.body?.string()?:error("멜론 검색 응답 없음")
            Jsoup.parse(html).select("tr").mapNotNull{row->
                val id=row.selectFirst("input.input_check")?.attr("value")?.takeIf{it.matches(Regex("[0-9]{3,12}"))}
                    ?:Regex("goSongDetail\\(['\"]([0-9]+)").find(row.html())?.groupValues?.get(1)?:return@mapNotNull null
                val title=(row.selectFirst(".rank01 a")?:row.select("a[href*=playSong], a[onclick*=playSong]").firstOrNull{it.text().isNotBlank()})?.text()?.trim().orEmpty()
                val artist=row.selectFirst(".checkEllipsis, .rank02, .artistName")?.text()?.trim().orEmpty()
                if(title.isBlank()||artist.isBlank())null else Song(id,title,artist)
            }.distinctBy{it.id}.take(100)
        }
    }
    private fun suggestions(query:String,timeout:Long=4000):List<Song>{
        val url=Uri.parse("https://www.melon.com/search/keyword/index.json").buildUpon()
            .appendQueryParameter("query",query).appendQueryParameter("jscallback","melonResult").build()
        val req=Request.Builder().url(url.toString()).header("Referer","https://www.melon.com/")
            .header("User-Agent","Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36").build()
        return http.newCall(req).apply{this.timeout().timeout(timeout,TimeUnit.MILLISECONDS)}.execute().use{res->
            if(!res.isSuccessful)error("검색 HTTP "+res.code)
            val raw=res.body?.string().orEmpty()
            val start=raw.indexOf('{');val end=raw.lastIndexOf('}')
            if(start<0||end<start)return@use emptyList()
            val array=JSONObject(raw.substring(start,end+1)).optJSONArray("SONGCONTENTS")?:return@use emptyList()
            (0 until array.length()).mapNotNull{i->
                val o=array.optJSONObject(i)?:return@mapNotNull null
                val id=o.optString("SONGID")
                val title=Jsoup.parse(o.optString("SONGNAME")).text()
                val artist=Jsoup.parse(o.optString("ARTISTNAME")).text()
                if(id.matches(Regex("[0-9]{3,12}"))&&title.isNotBlank()&&artist.isNotBlank())Song(id,title,artist) else null
            }.distinctBy{it.id}
        }
    }
    private data class CatalogArtist(val id:String,val name:String)
    private data class CachedCatalog(val tracks:List<Song>,val time:Long)
    private val artistCatalogCache=object:LinkedHashMap<String,CachedCatalog>(8,0.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,CachedCatalog>?)=size>8
    }
    private fun artistCandidates(query:String,timeout:Long):List<CatalogArtist>{
        val url=Uri.parse("https://www.melon.com/search/keyword/index.json").buildUpon()
            .appendQueryParameter("query",query).appendQueryParameter("jscallback","melonResult").build()
        val req=Request.Builder().url(url.toString()).header("Referer","https://www.melon.com/")
            .header("User-Agent","Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36").build()
        return http.newCall(req).apply{this.timeout().timeout(timeout,TimeUnit.MILLISECONDS)}.execute().use{res->
            if(!res.isSuccessful)return@use emptyList()
            val raw=res.body?.string().orEmpty();val a=raw.indexOf('{');val b=raw.lastIndexOf('}')
            if(a<0||b<a)return@use emptyList()
            val json=JSONObject(raw.substring(a,b+1))
            listOf("ARTISTCONTENTS","SONGCONTENTS").flatMap{key->
                val arr=json.optJSONArray(key)
                (0 until (arr?.length()?:0)).mapNotNull{i->
                    val o=arr?.optJSONObject(i)?:return@mapNotNull null
                    val id=o.optString("ARTISTID");val name=Jsoup.parse(o.optString("ARTISTNAME")).text()
                    if(id.matches(Regex("[0-9]{1,12}"))&&MelonSearchLogic.artistMatches(query,name))CatalogArtist(id,name)else null
                }
            }.distinctBy{it.id}.take(2)
        }
    }
    private fun artistTracks(a:CatalogArtist,timeout:Long):List<Song>{
        val cached=synchronized(artistCatalogCache){artistCatalogCache[a.id]}
        if(cached!=null&&SystemClock.elapsedRealtime()-cached.time<3600000L)return cached.tracks
        val url=Uri.parse("https://www.melon.com/artist/songPaging.htm").buildUpon()
            .appendQueryParameter("artistId",a.id).appendQueryParameter("startIndex","1")
            .appendQueryParameter("pageSize","500").appendQueryParameter("orderBy","LIKE")
            .appendQueryParameter("listType","0").build()
        val req=Request.Builder().url(url.toString()).header("Referer","https://www.melon.com/artist/timeline.htm?artistId="+a.id)
            .header("User-Agent","Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36").build()
        val tracks=http.newCall(req).apply{this.timeout().timeout(timeout,TimeUnit.MILLISECONDS)}.execute().use{res->
            if(!res.isSuccessful)return@use emptyList()
            val html=res.body?.string().orEmpty()
            Jsoup.parse(html).select("tr").mapNotNull{row->
                val id=row.selectFirst("input.input_check")?.attr("value")?.takeIf{it.matches(Regex("[0-9]{3,12}"))}
                    ?:row.selectFirst("[data-song-no]")?.attr("data-song-no")?.takeIf{it.matches(Regex("[0-9]{3,12}"))}
                    ?:Regex("goSongDetail\\(['\"]([0-9]+)").find(row.html())?.groupValues?.get(1)
                    ?:return@mapNotNull null
                val title=(row.selectFirst(".rank01 a, .songname12 a, .ellipsis.rank01 a")?:row.select("a[href*=goSongDetail]").firstOrNull{it.text().isNotBlank()&&it.text()!="곡정보"})?.text()?.trim().orEmpty()
                val artist=row.selectFirst(".checkEllipsis, .rank02, .wrapArtistName, .artistName")?.text()?.trim().orEmpty()
                if(title.isBlank()||artist.isBlank())null else Song(id,title,artist)
            }.distinctBy{it.id}.take(500)
        }
        if(tracks.isNotEmpty())synchronized(artistCatalogCache){artistCatalogCache[a.id]=CachedCatalog(tracks,SystemClock.elapsedRealtime())}
        return tracks
    }
    private fun find(query:String,artist:Boolean,alive:()->Boolean,budget:Long,alternates:List<String> = emptyList()):List<Song>{
        runCatching{MusicPhonetics.load{c.assets.open("cmudict.dict")}}.onFailure{android.util.Log.w(MelonBackground.TAG,"pronunciation dictionary unavailable")}
        val end=SystemClock.elapsedRealtime()+budget
        val original=if(artist)query.trim().removeSuffix("의") else query.trim()
        val alt=if(artist)emptyList() else alternates.filter{MelonSearchLogic.alternateCompatible(original,it)}.distinct().take(2)
        val primary=MelonSearchLogic.queries(original)
        val alternative=alt.flatMap{MelonSearchLogic.queries(it).take(2)}
        val queries=(primary.take(2)+alternative+primary.drop(2)).distinct()
        fun remaining()=(end-SystemClock.elapsedRealtime()).coerceIn(0,4000)
        val candidates=linkedMapOf<String,Pair<Song,Int>>()
        fun select(all:List<Song>):List<Song>{
            if(artist)return all.filter{MelonSearchLogic.artistMatches(original,it.artist)}.take(20)
            for(song in all){
                val first=MelonSearchLogic.matchRank(original,song.title,song.artist)
                val other=alt.maxOfOrNull{MelonSearchLogic.matchRank(it,song.title,song.artist)}?:0
                val rank=maxOf(first,if(other>=88)other-14 else 0)
                if(rank>0&&rank>(candidates[song.id]?.second?:0))candidates[song.id]=song to rank
            }
            return candidates.values.filter{it.second>=91}.sortedByDescending{it.second}.take(1).map{it.first}
        }
        for(q in queries.take(if(artist)queries.size else 2)){
            if(!alive()||remaining()<150)break
            val keyword=runCatching{suggestions(q,remaining().coerceAtMost(if(artist)3500 else 1600))}.onFailure{android.util.Log.w(MelonBackground.TAG,"keyword search failed: "+it.javaClass.simpleName)}.getOrDefault(emptyList())
            select(keyword).takeIf{it.isNotEmpty()}?.let{android.util.Log.i(MelonBackground.TAG,"search resolved source=keyword");return it}
            if(!alive()||remaining()<150)break
            val fallback=runCatching{songs(q,false,remaining().coerceAtMost(if(artist)3500 else 1800))}.onFailure{android.util.Log.w(MelonBackground.TAG,"HTML search failed: "+it.javaClass.simpleName)}.getOrDefault(emptyList())
            select(fallback).takeIf{it.isNotEmpty()}?.let{android.util.Log.i(MelonBackground.TAG,"search resolved source=html");return it}
        }
        if(!alive()||artist)return emptyList()
        // Search the actual artist's catalog, independent of whether the title was transliterated by Melon.
        for(name in MelonSearchLogic.artistLookups(original)){
            if(!alive()||remaining()<250)break
            val people=runCatching{artistCandidates(name,remaining().coerceAtMost(1800))}.getOrDefault(emptyList())
            for(person in people){
                if(!alive()||remaining()<250)break
                val tracks=runCatching{artistTracks(person,remaining().coerceAtMost(3000))}.getOrDefault(emptyList())
                android.util.Log.i(MelonBackground.TAG,"artist catalog candidates="+tracks.size)
                select(tracks).takeIf{it.isNotEmpty()}?.let{return it}
            }
            // Once a catalog provided a plausible phonetic match, compare all its candidates before choosing.
            if(candidates.values.any{it.second>=72})break
            // A normal artist-only song search is a secondary retrieval path if paging is unavailable.
            if(alive()&&remaining()>=250){
                val tracks=runCatching{songs(name,false,remaining().coerceAtMost(1800))}.getOrDefault(emptyList())
                select(tracks).takeIf{it.isNotEmpty()}?.let{return it}
            }
        }
        for(q in queries.drop(2)){
            if(!alive()||remaining()<250)break
            val list=runCatching{suggestions(q,remaining().coerceAtMost(1500))}.getOrDefault(emptyList())
            select(list).takeIf{it.isNotEmpty()}?.let{return it}
        }
        if(!alive())return emptyList()
        val ranked=candidates.values.sortedByDescending{it.second}.distinctBy{MelonSearchLogic.norm(it.first.title)+"|"+MelonSearchLogic.norm(it.first.artist)}
        val best=ranked.firstOrNull()
        if(best!=null&&best.second>=72&&(ranked.size==1||best.second-ranked[1].second>=5)){
            android.util.Log.i(MelonBackground.TAG,"search resolved source=bounded_fallback")
            return listOf(best.first)
        }
        android.util.Log.i(MelonBackground.TAG,"search no unambiguous matching result")
        return emptyList()
    }
    /** Use the same standard transport for the first song only if Melon exposes it.
     * Never open a confirmation dialog or simulate input. */
    private fun coldStart(song:Song,queue:List<Song>,label:String,timeout:Long,alive:()->Boolean):MusicReply{
        val query=MelonColdStart.searchQuery(song.title,song.artist)
            ?:return MusicReply("멜론에서 재생할 곡 정보를 확인하지 못했습니다.",false)
        val browser=MelonMediaBrowser.open(c,2800,alive)
            ?:return MusicReply("멜론의 재생 연결이 아직 없습니다. 멜론에서 한 번 재생한 뒤 다시 말씀해 주세요.",false)
        try {
            val s=browser.controller
            if(!alive())return MusicReply("취소했습니다.",false)
            if(!supports(s,PlaybackState.ACTION_PLAY_FROM_SEARCH)){
                android.util.Log.i(MelonBackground.TAG,"BROWSER_SEARCH not_available")
                return MusicReply("멜론의 현재 연결에서 음악 검색 재생을 지원하지 않습니다.",false)
            }
            val extras=Bundle().apply{
                putString("android.intent.extra.artist",song.artist)
                putString("android.intent.extra.title",song.title)
                putString("android.intent.extra.focus","vnd.android.cursor.item/audio")
            }
            val started=SystemClock.elapsedRealtime()
            try{s.transportControls.playFromSearch(query,extras)}
            catch(_:Exception){return MusicReply("멜론이 재생 요청을 받아들이지 않았습니다.",false)}
            val proof=MelonColdStart.Proof()
            val track=ThemeTrack(song.id,song.title,song.artist)
            val played=waitFor(alive,timeout.coerceIn(1800L,9000L)){
                val active=session(c)?:s
                val state=MelonBackground.snapshot(active)
                proof.observe(active.sessionToken,MelonBackground.matches(track,active)&&
                    state.state==PlaybackState.STATE_PLAYING,state.position,state.speed,state.updated,
                    started,SystemClock.elapsedRealtime())
            }
            if(!alive())return MusicReply("취소했습니다.",false)
            android.util.Log.i(MelonBackground.TAG,"BROWSER_SEARCH verified="+played)
            if(!played)return MusicReply("멜론에서 요청한 곡의 재생을 확인하지 못했습니다.",false)
            if(queue.size>=2){
                MelonThemeQueue.start(c,queue.map{ThemeTrack(it.id,it.title,it.artist)},label.ifBlank{"음악 검색"})
                return MusicReply(label.ifBlank{"음악 검색"}+" "+queue.size+"곡을 연속 재생합니다.",true,"keep")
            }
            return MusicReply(song.artist+"의 "+song.title+MelonSearchLogic.objectParticle(song.title)+" 재생합니다.",true,"keep")
        } finally{browser.close()}
    }
    private fun playSongs(list:List<Song>,alive:()->Boolean,timeout:Long,label:String="",verifyTrack:Boolean=false):MusicReply{
        if(list.isEmpty())return MusicReply("멜론에서 일치하는 곡을 찾지 못했습니다.",false,"keep")
        if(!alive())return MusicReply("취소했습니다.",false,"keep")
        if(session(c)==null){
            android.util.Log.i(MelonBackground.TAG,"RESOLVE_STAGE cold_start")
            val queue=list.distinctBy{norm(it.title)+"|"+norm(it.artist)}.take(50)
            MelonThemeQueue.clear()
            return coldStart(queue.first(),queue,label,timeout,alive)
        }
        MelonThemeQueue.clear()
        val songs=list.distinctBy{norm(it.title)+"|"+norm(it.artist)}.take(50)
        val deadline=SystemClock.elapsedRealtime()+if(songs.size>1)maxOf(timeout,18000L)else timeout
        for((index,song) in songs.take(if(songs.size>1)3 else 1).withIndex()){
            val remaining=deadline-SystemClock.elapsedRealtime()
            if(!alive()||remaining<400)break
            val attempt=if(songs.size>1)remaining.coerceAtMost(10500L)else remaining
            val result=if(songs.size>1||verifyTrack)MelonBackground.requestTrack(c,ThemeTrack(song.id,song.title,song.artist),alive,attempt)
                else MelonBackground.request(c,song.title,song.artist,alive,attempt)
            if(!result.ok)android.util.Log.i(MelonBackground.TAG,"RESOLVE_PLAY ok=false reason="+result.reason)
            if(result.ok){
                val queue=songs.drop(index).map{ThemeTrack(it.id,it.title,it.artist)}
                if(queue.size>=2){
                    MelonThemeQueue.start(c,queue,label.ifBlank{"음악 검색"})
                    return MusicReply(label.ifBlank{"음악 검색"}+" "+queue.size+"곡을 연속 재생합니다.",true,"keep")
                }
                return MusicReply(song.artist+"의 "+song.title+MelonSearchLogic.objectParticle(song.title)+" 재생합니다.",true,"keep")
            }
        }
        return MusicReply("멜론 백그라운드 곡 재생을 확인하지 못했습니다. 화면은 유지합니다.",false,"keep")
    }
    private data class Resolved(val songs:List<Song> = emptyList(),val ambiguous:Boolean=false,val choices:List<Song> = emptyList())

    private fun logSearchError(stage:String,error:Exception){
        // No exception text or query: networking exceptions may contain URLs.
        val frame=error.stackTrace.firstOrNull{it.className.startsWith("local.y700.sensevoice.")}
        val location=frame?.let{it.className.substringAfterLast('.')+"."+it.methodName+":"+it.lineNumber}?:"none"
        android.util.Log.w(MelonBackground.TAG,"RESOLVE_ERROR stage="+stage+" type="+error.javaClass.simpleName+" at="+location)
    }

    private fun resolveSearch(query:String,budget:Long,alive:()->Boolean):Resolved {
        val start=SystemClock.elapsedRealtime()
        fun left()=(budget-(SystemClock.elapsedRealtime()-start)).coerceAtLeast(0)
        val artist=runCatching {
            if(alive()&&left()>1000L) MelonArtistAlias(http,MusicSearchKeys.read(c).kakao)
                .begin(query,left(),alive) else null
        }.getOrNull()
        fun corrected():Resolved? {
            if(!alive())return null
            val hit=artist?.result()?:return null
            android.util.Log.i(MelonBackground.TAG,"RESOLVE_FOUND stage=artist_parallel id="+hit.id)
            return Resolved(listOf(Song(hit.id,hit.title,hit.artist)))
        }
        val parallel=Executors.newFixedThreadPool(3)
        fun searching()=alive()&&!Thread.currentThread().isInterrupted
        fun resolveRows(words:String,ms:Long)=cleanSearch.exactRows(words,ms,::searching)
            .map{MelonWebLogic.Track(it.id,it.title,it.artists.joinToString(", "),it.album)}
        fun songs(hit:MelonWebLogic.Track)=Resolved(listOf(Song(hit.id,hit.title,hit.artist)))
        try {
            val done=ExecutorCompletionService<Pair<String,List<MelonWebLogic.Track>>>(parallel)
            val exactRaw=java.util.concurrent.atomic.AtomicReference<List<MelonCleanSearch.Track>>(emptyList())
            val pronStarted=java.util.concurrent.atomic.AtomicBoolean(false)
            fun submit(stage:String,work:()->List<MelonWebLogic.Track>){
                done.submit(Callable {
                    stage to try{work()}catch(e:InterruptedException){throw e}
                        catch(e:Exception){logSearchError(stage,e);emptyList()}
                })
            }
            fun launchPronunciation():Boolean {
                if(left()<=900L||!pronStarted.compareAndSet(false,true))return false
                android.util.Log.i(MelonBackground.TAG,"RESOLVE_STAGE pronunciation_parallel")
                submit("pronunciation"){
                    val hit=cleanSearch.search(query,left().coerceAtMost(7500L),{
                        searching()&&artist?.result()==null
                    },exactRaw.get())
                    if(hit==null)emptyList()
                    else {
                        val track=MelonWebLogic.Track(hit.id,hit.title,hit.artists.joinToString(", "),hit.album)
                        if(MelonConsensus.safeNumber(query,track.title)&&MelonConsensus.standard(query,track))listOf(track)
                        else emptyList()
                    }
                }
                return true
            }
            submit("exact"){
                val term=MelonWebLogic.lookupText(query)
                if(term.isBlank()||!searching()||left()<600L)emptyList()
                else {
                    val pending=takePreview(term)
                    val warmed=if(pending==null)null else try {
                        pending.get(minOf(1550L,left()),TimeUnit.MILLISECONDS).takeIf{it.isNotEmpty()}
                    }catch(e:InterruptedException){throw e}
                    catch(_:Exception){null}finally{pending.cancel(true)}
                    if(warmed!=null)android.util.Log.i(MelonBackground.TAG,"RESOLVE_PREVIEW hit")
                    val rawRows=warmed?:if(searching()&&left()>100L)cleanSearch.exactRows(term,minOf(1550L,left()),::searching) else emptyList()
                    exactRaw.set(rawRows)
                    rawRows.map{MelonWebLogic.Track(it.id,it.title,it.artists.joinToString(", "),it.album)}
                        .filter{MelonWebLogic.matchesLookup(query,it.title,it.artist)}
                }
            }
            submit("kakao"){
                if(!searching()||left()<=600L||MusicSearchKeys.read(c).kakao.isBlank())emptyList()
                else webFallback.search(query,left(),::searching,false,::resolveRows).candidates.also { if(it.isEmpty())artist?.originalMissed() }
            }
            val rows=ArrayList<MelonWebLogic.Track>()
            var pronTrack:MelonWebLogic.Track?=null
            var exactDone=false
            var kakaoDone=false
            var expected=2
            var received=0
            var earlyAt=Long.MAX_VALUE
            var pronReadyAt=Long.MAX_VALUE
            while(received<expected&&alive()&&left()>0){
                val nowMs=SystemClock.elapsedRealtime()
                if(!exactDone&&!pronStarted.get()&&rows.isEmpty()&&nowMs-start>=1150L){
                    if(launchPronunciation())expected++
                }
                val nextWake=minOf(earlyAt,pronReadyAt)
                val wait=minOf(100L,left(),(nextWake-nowMs).coerceAtLeast(1L))
                val completed=done.poll(wait,TimeUnit.MILLISECONDS)
                if(completed!=null){
                    received++
                    var direct=false
                    var stage=""
                    var list=emptyList<MelonWebLogic.Track>()
                    try{
                        val result=completed.get()
                        stage=result.first
                        list=result.second
                        direct=stage=="exact"
                    }catch(e:ExecutionException){logSearchError("parallel",e)}
                    when(stage){
                        "exact" -> {
                            exactDone=true
                            rows.addAll(list)
                            if(list.isEmpty()&&launchPronunciation())expected++
                        }
                        "kakao" -> {
                            kakaoDone=true
                            rows.addAll(list)
                        }
                        "pronunciation" -> {
                            if(list.isNotEmpty()){
                                pronTrack=list.first()
                                if(pronReadyAt==Long.MAX_VALUE)pronReadyAt=SystemClock.elapsedRealtime()+450L
                            }
                        }
                    }
                    if(stage!="pronunciation"){
                        val pick=MelonConsensus.choose(query,rows).track
                        if(direct&&pick!=null&&rows.distinctBy{it.id}.size==1&&
                            MelonWebLogic.matches(query,pick.title,pick.artist)&&
                            norm(MelonWebLogic.lookupText(query))==norm(pick.artist+" "+pick.title))return songs(pick)
                        if(pick!=null&&MelonWebLogic.matches(query,pick.title,pick.artist)&&earlyAt==Long.MAX_VALUE)
                            earlyAt=SystemClock.elapsedRealtime()+220L
                    }
                    if(exactDone&&kakaoDone){
                        val pick=MelonConsensus.choose(query,rows)
                        if(pick.ambiguous)return Resolved(ambiguous=true,choices=pick.choices.map{Song(it.id,it.title,it.artist)})
                        pick.track?.let{return songs(it)}
                        artist?.originalMissed()
                        corrected()?.let{return it}
                        pronTrack?.let{
                            android.util.Log.i(MelonBackground.TAG,"RESOLVE_FOUND stage=pronunciation_parallel id="+it.id)
                            return songs(it)
                        }
                        if(launchPronunciation())expected++
                    }
                }
                val tickNow=SystemClock.elapsedRealtime()
                if(tickNow>=earlyAt){
                    val pick=MelonConsensus.choose(query,rows).track
                    if(pick!=null&&MelonWebLogic.matches(query,pick.title,pick.artist))return songs(pick)
                    earlyAt=Long.MAX_VALUE
                }
                if(exactDone&&pronTrack!=null&&tickNow>=pronReadyAt&&rows.isEmpty()){
                    android.util.Log.i(MelonBackground.TAG,"RESOLVE_FOUND stage=pronunciation_fast id="+pronTrack.id)
                    return songs(pronTrack)
                }
            }
            if(!alive())return Resolved()
            val pick=MelonConsensus.choose(query,rows)
            if(pick.ambiguous)return Resolved(ambiguous=true,choices=pick.choices.map{Song(it.id,it.title,it.artist)})
            pick.track?.let{return songs(it)}
            artist?.originalMissed()
            corrected()?.let{return it}
            pronTrack?.let{return songs(it)}
            return corrected()?:Resolved()
        } finally { parallel.shutdownNow();artist?.cancel() }
    }

    /** Read-only fixed diagnostic; caller must be the DUMP-protected receiver. */
    internal fun probeRetirement(query:String,alive:()->Boolean){
        try{
            val old=cleanSearch.search(query,10000L,alive)
            android.util.Log.i(MelonBackground.TAG,"ORIGINAL_RESOLVER ok="+(old?.id=="602862199"))
        }catch(error:Exception){logSearchError("original",error)}
        val result=resolveSearch(query,8500L,alive)
        android.util.Log.i(MelonBackground.TAG,"RECOVERY_RESOLVER ok="+(result.songs.singleOrNull()?.id=="602862199"))
    }

    fun playBoxMatch(hit:JSONObject,alive:()->Boolean):MusicReply {
        val song=Song(hit.getString("id"),hit.getString("title"),hit.getString("artist"))
        if(!alive() || session(c)==null) return MusicReply("스피커 연결을 확인해 주세요.",false)
        return playSongs(listOf(song),alive,8500L,verifyTrack=true)
    }
    fun boxMatch(query:String,alive:()->Boolean):JSONObject? {
        val match=resolveSearch(query,10000L,alive)
        if(match.ambiguous) return null
        val song=match.songs.firstOrNull() ?: return null
        return JSONObject().put("id",song.id).put("title",song.title).put("artist",song.artist)
    }
    fun execute(command:MusicCommand,searchBudget:Long=15000,playBudget:Long=9200,alternateQueries:List<String> = emptyList(),choose:((List<String>)->Int?)?=null,alive:()->Boolean):MusicReply{
        val a=command.action
        // End a transient duck before an explicit stop/pause so a subsequent focus gain
        // cannot undo that particular user-requested playback action.
        if(a==MusicAction.STOP||a==MusicAction.PAUSE)releaseDuck()
        if(a==MusicAction.FRAME)return MusicReply("사진 액자로 돌아갑니다.",true,"frame")
        if(a==MusicAction.LYRICS_OFF){
            prefs(c).edit().putBoolean(LyricLogic.SHOW,false).apply()
            return if(prefs(c).getString(LyricLogic.MODE,LyricLogic.EXTERNAL)==LyricLogic.NATIVE)
                MusicReply("Slideshow 가사를 숨겼습니다. 멜론 자체 플로팅 가사는 멜론에서 꺼 주세요.")
            else MusicReply("가사를 숨겼습니다.")
        }
        if(a==MusicAction.VOLUME){
            val am=c.getSystemService(AudioManager::class.java)
            val max=am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val old=am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val target=when(command.query){"up"->old+1;"down"->old-1;else->((command.query.toIntOrNull()?:0).coerceIn(0,100)*max+50)/100}.coerceIn(0,max)
            am.setStreamVolume(AudioManager.STREAM_MUSIC,target,0)
            return MusicReply("볼륨을 "+(if(max==0)0 else target*100/max)+"퍼센트로 설정했습니다.")
        }
        if(!installed(c))return MusicReply("멜론 앱을 먼저 설치해 주세요.",false)
        if(!access(c))return MusicReply("Slideshow의 알림 접근 권한을 허용해 주세요.",false)
        val s=session(c)
        if(a==MusicAction.INFO){
            val m=s?.metadata
            val title=m?.getString(MediaMetadata.METADATA_KEY_TITLE)?:m?.description?.title?.toString()
            val artist=m?.getString(MediaMetadata.METADATA_KEY_ARTIST)?:m?.description?.subtitle?.toString().orEmpty()
            return if(title.isNullOrBlank())MusicReply("현재 곡 정보를 확인할 수 없습니다.",false) else MusicReply(title+" · "+artist)
        }
        if(a==MusicAction.LYRICS){
            prefs(c).edit().putBoolean(LyricLogic.SHOW,true).apply()
            if(prefs(c).getString(LyricLogic.MODE,LyricLogic.EXTERNAL)==LyricLogic.NATIVE)
                return MusicReply("멜론 자체 플로팅 가사를 사용합니다. 멜론에서 플로팅을 켜고 위치와 투명도를 설정해 주세요.")
            return MusicReply(if(s==null)"음악이 재생되면 가사를 표시합니다." else "싱크 가사가 있으면 사진 액자에 표시합니다.")
        }
        if(a==MusicAction.OPEN){
            val ok=launch();return MusicReply(if(ok)"멜론을 실행했습니다." else "멜론을 열 수 없습니다.",ok)
        }
        if(a in setOf(MusicAction.SEARCH,MusicAction.ARTIST,MusicAction.THEME,MusicAction.CHART)){
            var label=""
            var uncertainWeb=false
            var choices=emptyList<Song>()
            val list=try{
                when(a){
                    MusicAction.CHART->{label="멜론 TOP100";songs(null,true).take(30)}
                    MusicAction.THEME->{
                        val found=MelonThemeCatalog.find(http,command.query,alive,searchBudget)
                        label=found?.name.orEmpty()
                        found?.tracks?.map{Song(it.id,it.title,it.artist)}.orEmpty()
                    }
                    else->{
                        val artist=a==MusicAction.ARTIST
                        val possibleTheme=artist||ThemeSearchLogic.isTheme(command.query)
                        val budget=if(possibleTheme)searchBudget.coerceAtMost(4000L)else searchBudget
                        val exact=if(artist)find(command.query,true,alive,budget,alternateQueries)
                            else if(possibleTheme)cleanSearch.search(command.query,budget,alive)?.let{track->
                                listOf(Song(track.id,track.title,track.artists.joinToString(", ")))
                            }.orEmpty()
                            else resolveSearch(command.query,searchBudget,alive).let{r->
                                uncertainWeb=r.ambiguous
                                choices=r.choices
                                r.songs
                            }
                        if(exact.isNotEmpty()){if(artist)label=command.query;exact}
                        else if(possibleTheme&&alive()){
                            val found=MelonThemeCatalog.find(http,if(artist)command.query+" 음악" else command.query,alive,(searchBudget-4000L).coerceAtLeast(2000L))
                            label=found?.name.orEmpty()
                            found?.tracks?.map{Song(it.id,it.title,it.artist)}.orEmpty()
                        }else emptyList()
                    }
                }
            }catch(error:Exception){
                logSearchError("command",error)
                return MusicReply("멜론 곡 검색에 실패했습니다. 잠시 후 다시 말씀해 주세요.",false)
            }
            val selected=if(uncertainWeb){
                if(choose==null||choices.size !in 2..3)
                    return MusicReply("맞는 곡이 여러 개라 재생하지 않았습니다. 가수와 곡 제목을 다시 말씀해 주세요.",false,"keep")
                val index=choose(choices.map{it.artist+" · "+it.title})
                    ?:return MusicReply("재생할 곡을 선택하지 않아 종료했습니다.",false,"keep")
                listOfNotNull(choices.getOrNull(index))
            }else list
            if(selected.isEmpty())return MusicReply("멜론 검색 결과를 확인하지 못했습니다.",false,"keep")
            val result=playSongs(selected,alive,playBudget,label,a==MusicAction.SEARCH)
            if(result.ok)suppressResume=true
            return result
        }
        if(a==MusicAction.PLAYLIST){
            return MusicReply("저장한 재생목록 직접 재생은 현재 멜론에서 확인되지 않았습니다.",false)
        }
        if(a==MusicAction.STOP)MelonThemeQueue.clear()
        if(a==MusicAction.NEXT||a==MusicAction.PREVIOUS){
            val queued=MelonThemeQueue.move(if(a==MusicAction.NEXT)1 else -1,alive,playBudget)
            if(queued!=null){if(queued.ok)suppressResume=true;return queued}
        }
        if(s==null){
            if(a==MusicAction.STOP||a==MusicAction.PAUSE)return MusicReply("재생 중인 멜론 음악이 없습니다.")
            return MusicReply("멜론에서 먼저 음악을 선택해 주세요.",false)
        }
        suppressResume=true
        val t=s.transportControls
        when(a){
            MusicAction.STOP->{if(supports(s,PlaybackState.ACTION_STOP))t.stop() else t.pause()}
            MusicAction.PAUSE->t.pause()
            MusicAction.PLAY->t.play()
            MusicAction.NEXT->{
                t.skipToNext();if(paused!=null)t.play()
            }
            MusicAction.PREVIOUS->{
                t.skipToPrevious();if(paused!=null)t.play()
            }
            else->return MusicReply("지원하지 않는 음악 명령입니다.",false)
        }
        if(a==MusicAction.STOP||a==MusicAction.PAUSE){
            val ok=waitFor(alive,1800){session(c)?.playbackState?.state in listOf(null,PlaybackState.STATE_PAUSED,PlaybackState.STATE_STOPPED,PlaybackState.STATE_NONE)}
            return MusicReply(if(ok)if(a==MusicAction.STOP)"음악을 껐습니다." else "음악을 일시정지했습니다." else "멜론의 정지 상태를 확인하지 못했습니다.",ok)
        }
        if(a==MusicAction.PLAY){
            val ok=waitFor(alive,3500){info(c)!=null}
            return MusicReply(if(ok)"음악을 재생합니다." else "멜론 재생을 확인하지 못했습니다.",ok)
        }
        return MusicReply(if(a==MusicAction.NEXT)"다음 곡을 요청했습니다." else "이전 곡을 요청했습니다.")
    }
}
