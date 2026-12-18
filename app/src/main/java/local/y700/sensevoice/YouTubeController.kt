package local.y700.sensevoice

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.concurrent.TimeUnit

/** Explicit YouTube commands only. Public search metadata, no account cookies or video downloads. */
internal class YouTubeController(private val c:Context){
    companion object {
        const val MORPHE="app.morphe.android.youtube"
        const val STOCK="com.google.android.youtube"
        const val TAG="Y700YouTube"
        private val videoId=Regex("^[A-Za-z0-9_-]{11}$")
        internal data class Video(val id:String,val title:String)
        internal fun firstMatch(html:String,query:String):Video?{
            val marker=Regex("(?:var\\s+ytInitialData\\s*=|window\\[\"ytInitialData\"\\]\\s*=)\\s*")
                .find(html)?:return null
            val root=runCatching{JSONTokener(html.substring(marker.range.last+1)).nextValue()}.getOrNull() as? JSONObject?:return null
            var visited=0
            fun scan(value:Any?,depth:Int):Video?{
                if(depth>50||++visited>60000)return null
                if(value is JSONObject){
                    val v=value.optJSONObject("videoRenderer")
                    if(v!=null){
                        val id=v.optString("videoId")
                        val title=v.optJSONObject("title")
                        val runs=title?.optJSONArray("runs")
                        val name=if(runs==null)title?.optString("simpleText").orEmpty() else
                            (0 until runs.length()).joinToString(""){runs.optJSONObject(it)?.optString("text").orEmpty()}
                        if(videoId.matches(id)&&YouTubeRouter.matches(query,name))return Video(id,name.take(160))
                    }
                    val keys=value.keys()
                    while(keys.hasNext()){scan(value.opt(keys.next()),depth+1)?.let{return it}}
                }else if(value is JSONArray){
                    for(i in 0 until value.length()){scan(value.opt(i),depth+1)?.let{return it}}
                }
                return null
            }
            // Only search result content, not navigation or advertising metadata.
            return scan(root.optJSONObject("contents"),0)
        }
    }
    private val http=OkHttpClient.Builder().connectTimeout(4,TimeUnit.SECONDS).readTimeout(5,TimeUnit.SECONDS)
        .callTimeout(7,TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
    private fun installed(pkg:String)=c.packageManager.getLaunchIntentForPackage(pkg)!=null
    private fun pkg()=listOf(MORPHE,STOCK).firstOrNull{installed(it)}
    private fun start(intent:Intent,pkg:String):Boolean=try{
        intent.setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if(intent.resolveActivity(c.packageManager)==null)false
        else{c.startActivity(intent);true}
    }catch(_:Exception){false}
    private fun searchUrl(q:String)=Uri.parse("https://www.youtube.com/results").buildUpon().appendQueryParameter("search_query",q).build()
    private fun search(q:String,pkg:String):Boolean {
        val url=searchUrl(q)
        val candidates=mutableListOf<Pair<String,Intent>>()
        if(pkg==MORPHE){
            candidates.add("morphe_url" to Intent(Intent.ACTION_VIEW,url).setClassName(pkg,
                "com.google.android.apps.youtube.app.application.Shell_UrlActivity"))
        }
        candidates.add("web_url" to Intent(Intent.ACTION_VIEW,url))
        candidates.add("vnd_url" to Intent(Intent.ACTION_VIEW,
            Uri.parse("vnd.youtube://results").buildUpon().appendQueryParameter("search_query",q).build()))
        candidates.add("android_search" to Intent(Intent.ACTION_SEARCH).putExtra(SearchManager.QUERY,q))
        for((route,intent) in candidates){
            if(start(intent,pkg)){
                Log.i(TAG,"SEARCH_ROUTE_ACCEPTED "+route)
                return true
            }
        }
        return false
    }
    private fun find(q:String):Video?=try{
        val req=Request.Builder().url(searchUrl(q).toString())
            .header("User-Agent","Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
            .header("Accept","text/html").header("Accept-Language","ko-KR,ko;q=0.9,en;q=0.5").build()
        http.newCall(req).execute().use{r->
            if(!r.isSuccessful)return@use null
            val body=r.body?:return@use null
            val reader=body.charStream()
            val text=StringBuilder()
            val buf=CharArray(8192)
            while(text.length<4_000_000){
                val count=reader.read(buf)
                if(count<0)break
                text.append(buf,0,count)
            }
            firstMatch(text.toString(),q)
        }
    }catch(_:Exception){null}
    private fun sessions():List<MediaController>?=try{
        c.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(c,MelonListener::class.java))
            .filter{it.packageName in setOf(MORPHE,STOCK)}
    }catch(_:Exception){null}
    private fun playing(s:MediaController)=s.playbackState?.state in setOf(PlaybackState.STATE_PLAYING,PlaybackState.STATE_BUFFERING,PlaybackState.STATE_CONNECTING)
    private fun pauseOrStop(a:YouTubeAction,alive:()->Boolean):MusicReply{
        val active=sessions()?:return MusicReply("유튜브 재생 제어를 위해 앱의 알림 접근 권한을 허용해 주세요.",false,"keep")
        val chosen=active.filter{playing(it)}
        for(s in chosen){
            if(!alive())return MusicReply("취소했습니다.",false,"keep")
            val actions=s.playbackState?.actions?:0
            try{
                if((actions and PlaybackState.ACTION_PAUSE)!=0L)s.transportControls.pause()
                else if((actions and PlaybackState.ACTION_STOP)!=0L)s.transportControls.stop()
            }catch(_:Exception){}
        }
        val end=SystemClock.elapsedRealtime()+2000L
        while(alive()&&SystemClock.elapsedRealtime()<end){
            val now=sessions()?:break
            if(now.none{playing(it)})break
            Thread.sleep(150)
        }
        val ok=sessions()?.none{playing(it)}==true
        if(!ok)return MusicReply("유튜브 정지 상태를 확인하지 못했습니다.",false,"keep")
        if(a==YouTubeAction.STOP){
            val back=VideoReturn.stopDestination()
            val moved=if(back)VideoReturn.goFrame(c) else VideoReturn.goHome(c)
            return MusicReply(if(moved)if(back)"유튜브를 멈추고 액자로 돌아갑니다." else "유튜브를 멈추고 홈으로 돌아갑니다." else "유튜브 재생을 멈췄지만 화면 이동을 확인하지 못했습니다.",moved,"keep")
        }
        return MusicReply("유튜브를 일시정지했습니다.",true,"keep")
    }
    fun execute(command:YouTubeCommand,alive:()->Boolean):MusicReply{
        val a=command.action
        if(a==YouTubeAction.STOP||a==YouTubeAction.PAUSE)return pauseOrStop(a,alive)
        val pkg=pkg()?:return MusicReply("Morphe 또는 유튜브 앱을 설치해 주세요.",false,"keep")
        if(!alive())return MusicReply("취소했습니다.",false,"keep")
        if(a==YouTubeAction.RESUME){
            val s=sessions()?.firstOrNull{it.packageName==pkg}
            if(s!=null&&(s.playbackState?.actions?.and(PlaybackState.ACTION_PLAY)?:0L)!=0L){
                return try{s.transportControls.play();MusicReply("유튜브 재생을 요청했습니다.",true,"keep")}catch(_:Exception){MusicReply("유튜브 재생 요청에 실패했습니다.",false,"keep")}
            }
        }
        if(a==YouTubeAction.OPEN||a==YouTubeAction.RESUME){
            val ok=c.packageManager.getLaunchIntentForPackage(pkg)?.let{start(it,pkg)}==true
            return MusicReply(if(ok)"유튜브를 엽니다." else "유튜브를 열지 못했습니다.",ok,"keep")
        }
        if(a==YouTubeAction.PLAY){
            val hit=find(command.query)
            if(!alive())return MusicReply("취소했습니다.",false,"keep")
            if(hit!=null&&start(Intent(Intent.ACTION_VIEW,Uri.parse("https://www.youtube.com/watch?v="+hit.id)),pkg)){
                Log.i(TAG,"DIRECT_INTENT_ACCEPTED package="+pkg+" id="+hit.id)
                return MusicReply(hit.title+" 재생을 요청했습니다.",true,"keep")
            }
        }
        if(!alive())return MusicReply("취소했습니다.",false,"keep")
        val ok=search(command.query,pkg)
        Log.i(TAG,"SEARCH_INTENT accepted="+ok+" package="+pkg)
        return MusicReply(if(ok)command.query+" 검색 결과를 엽니다." else "유튜브 검색 화면을 열지 못했습니다.",ok,"keep")
    }
    fun close(){http.dispatcher.cancelAll();http.connectionPool.evictAll();http.dispatcher.executorService.shutdown()}
}
