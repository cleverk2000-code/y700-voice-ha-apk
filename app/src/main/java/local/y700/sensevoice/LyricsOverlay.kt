package local.y700.sensevoice

import android.content.Context
import android.graphics.*
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.net.Uri
import android.os.*
import android.text.TextPaint
import android.text.TextUtils
import android.text.Layout
import android.text.StaticLayout
import android.util.Log
import android.view.*
import android.graphics.drawable.GradientDrawable
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.util.TypedValue
import okhttp3.*
import org.json.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors

/** One Fotoo-only lyric card, independent of the music metadata and weather cards. */
internal class LyricsOverlay(private val context:Context){
    private val main=Handler(Looper.getMainLooper())
    private val wm=context.getSystemService(WindowManager::class.java)
    private val http=OkHttpClient.Builder().connectTimeout(6,TimeUnit.SECONDS).readTimeout(8,TimeUnit.SECONDS).callTimeout(12,TimeUnit.SECONDS).followRedirects(false).build()
    private val worker=Executors.newSingleThreadExecutor()
    private data class Cache(val lines:List<LyricLine>,val state:LyricLogic.LookupState,val expires:Long)
    private data class PlainCache(val rows:List<String>,val expires:Long)
    private val plainCache=object:LinkedHashMap<LyricTrack,PlainCache>(10,.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<LyricTrack,PlainCache>?)=size>8
    }
    private var plainPending=false
    private var plainNext=0L
    private var plainRows=emptyList<String>()
    private var small:LinearLayout?=null
    private var smallPlacement:FotooLayout.Rail?=null
    private var smallAlpha=-1
    private var lookupState=LyricLogic.LookupState.WAITING
    private var attachedRequestedTrusted=false
    private val cache=object:LinkedHashMap<LyricTrack,Cache>(16,.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<LyricTrack,Cache>?)=size>12
    }
    private var track:LyricTrack?=null
    private var lines=emptyList<LyricLine>()
    private var view:LyricView?=null
    private var viewManager:WindowManager?=null
    private var attachedHybrid=false
    private var attachedTrusted=false
    private var attachedBox:FotooLayout.Box?=null
    private var geometryStatus=""
    @Volatile private var request:Call?=null
    private var generation=0L
    private var pending=false
    private var nextFetch=0L
    @Volatile private var closed=false
    private var lastRows:List<String>?=null
    private var lastStatus=""
    private fun status(value:String){if(lastStatus!=value){lastStatus=value;Log.i("Y700Lyrics",value)}}
    private fun read(c:MediaController):LyricTrack?{
        val m=c.metadata?:return null
        val title=m.getString(MediaMetadata.METADATA_KEY_TITLE)?:m.description.title?.toString()?:return null
        val artist=m.getString(MediaMetadata.METADATA_KEY_ARTIST)?:m.description.subtitle?.toString()?:return null
        if(title.isBlank()||artist.isBlank())return null
        return LyricTrack(title,artist,m.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty(),
            m.getLong(MediaMetadata.METADATA_KEY_DURATION),m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty())
    }
    fun update(controller:MediaController?,transparency:Int,musicVisible:Boolean,offset:Int,hybrid:Boolean=false){
        if(closed)return
        val state=controller?.playbackState
        if(controller==null||state?.state!=PlaybackState.STATE_PLAYING){hide();return}
        val current=read(controller)?:run{hide();return}
        if(track!=current){
            invalidateRequest();track=current;lines=emptyList();nextFetch=0
            val prior=plainCache[current]?.takeIf{it.expires>SystemClock.elapsedRealtime()}
            plainRows=prior?.rows.orEmpty();plainNext=prior?.expires?:0L
            lookupState=LyricLogic.LookupState.WAITING
            status("track changed duration_ms="+current.duration)
            hideWindow();hideSmall()
            val cached=cache[current]
            if(cached!=null&&cached.expires>SystemClock.elapsedRealtime()){
                lines=cached.lines;lookupState=cached.state;nextFetch=cached.expires
            }
        }
        if(lines.isEmpty()&&!pending&&!plainPending&&SystemClock.elapsedRealtime()>=nextFetch){
            pending=true;lookupState=LyricLogic.LookupState.WAITING
            status("lookup started")
            val id=generation
            worker.execute{
                val result=runCatching{lookup(current,id)}
                main.post{
                    if(closed||generation!=id||track!=current)return@post
                    pending=false;request=null
                    lines=result.getOrDefault(emptyList())
                    lookupState=when {
                        lines.isNotEmpty()->LyricLogic.LookupState.MATCHED
                        result.isSuccess->LyricLogic.LookupState.NO_SYNCED_LYRICS
                        else->LyricLogic.LookupState.HTTP_ERROR
                    }
                    status(if(lines.isNotEmpty())"lookup matched lines="+lines.size else if(result.isSuccess)"lookup no matching synced lyrics" else "lookup error="+result.exceptionOrNull()?.javaClass?.simpleName)
                    nextFetch=SystemClock.elapsedRealtime()+when{
                        lines.isNotEmpty()->3600000L
                        result.isSuccess->900000L
                        else->60000L
                    }
                    cache[current]=Cache(lines,lookupState,nextFetch)
                }
            }
        }
        if(lines.isEmpty()){
            hideWindow()
            if(hybrid){
                if(lookupState!=LyricLogic.LookupState.WAITING){
                    requestPlain(current)
                    if(plainRows.isNotEmpty()){
                        showSmall(plainRows,transparency,musicVisible)
                        return
                    }
                }
                val box=if(Build.VERSION.SDK_INT>=30)wm.currentWindowMetrics.bounds else null
                val metrics=context.resources.displayMetrics
                val native=FotooDateService.nativeLyricBounds(box?.width()?:metrics.widthPixels,
                    box?.height()?:metrics.heightPixels)
                geometryLog(LyricLogic.nativeStatus(lookupState,native!=null))
            }
            hideSmall()
            return
        }
        hideSmall()
        val position=LyricLogic.position(state.position,state.lastPositionUpdateTime,SystemClock.elapsedRealtime(),state.playbackSpeed,current.duration)+offset
        show(LyricLogic.window(lines,position),transparency,musicVisible,hybrid)
    }
    @Volatile private var activeGeneration=0L
    private fun fetch(uri:Uri,id:Long,plain:Boolean=false):String?{
        if(activeGeneration!=id||closed)return null
        val call=http.newCall(Request.Builder().url(uri.toString()).header("User-Agent","Y700 Slideshow/2.7.20").header("Accept",if(plain)"text/html" else "application/json").build())
        // Cancellation is safe even if the previous call is already complete.
        synchronized(this){
            if(activeGeneration!=id||closed){call.cancel();return null}
            request=call
        }
        return call.execute().use{r->
            if(r.code==404)return@use null
            if(!r.isSuccessful)error("Lyrics HTTP "+r.code)
            val body=r.body?:return@use null
            val src=body.source()
            if(src.request(if(plain)524289L else 2000001L))error("Lyrics response too large")
            src.readUtf8()
        }
    }
    private fun requestPlain(t:LyricTrack) {
        val now=SystemClock.elapsedRealtime()
        if(plainPending||now<plainNext)return
        val songId=MelonSmallLyrics.songId(t,now)?:return
        plainPending=true
        val id=generation
        worker.execute{
            val u=Uri.parse("https://kkosvc.melon.com/mwk/song/lyric.htm").buildUpon()
                .appendQueryParameter("songId",songId).build()
            val result=runCatching{fetch(u,id,true)?.let{MelonSmallLyrics.parse(it,t)}.orEmpty()}
            main.post{
                if(closed||generation!=id||track!=t)return@post
                plainPending=false;request=null
                plainRows=result.getOrDefault(emptyList())
                plainNext=SystemClock.elapsedRealtime()+when {
                    plainRows.isNotEmpty()->3_600_000L
                    result.isSuccess->900_000L
                    else->120_000L
                }
                plainCache[t]=PlainCache(plainRows,plainNext)
                status(if(plainRows.isEmpty())"public lyric fallback unavailable" else "public lyric fallback verified")
            }
        }
    }
    private fun showSmall(rows:List<String>,transparency:Int,musicVisible:Boolean) {
        val bounds=if(Build.VERSION.SDK_INT>=30)wm.currentWindowMetrics.bounds else null
        val metrics=context.resources.displayMetrics
        val rail=FotooLayout.rail(bounds?.width()?:metrics.widthPixels,bounds?.height()?:metrics.heightPixels,musicVisible)
        if(rail.lyricsHeight<=0){hideSmall();return}
        if(smallPlacement!=rail)hideSmall()
        val unit=rail.width/384f
        val card=small?:run{
            val panel=LinearLayout(context).apply {
                orientation=LinearLayout.VERTICAL
                val horizontal=(19*unit).toInt()
                val vertical=(13*unit).toInt()
                setPadding(horizontal,vertical,horizontal,vertical)
            }
            val heading=TextView(context).apply {
                text="멜론 가사 · 싱크 없음"
                setTextColor(Color.rgb(190,205,219))
                setTextSize(TypedValue.COMPLEX_UNIT_PX,20f*unit)
                setPadding(0,0,0,(8*unit).toInt())
                setShadowLayer(2f,0f,1f,Color.BLACK)
            }
            val body=TextView(context).apply {
                text=rows.joinToString("\n")
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_PX,28f*unit)
                setLineSpacing(5f*unit,1f)
                setShadowLayer(2f,0f,1f,Color.BLACK)
            }
            val scroll=ScrollView(context).apply {
                addView(body)
                isFillViewport=true
                isVerticalScrollBarEnabled=true
                overScrollMode=View.OVER_SCROLL_NEVER
            }
            panel.addView(heading)
            panel.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
            val lp=FrameInfoOverlay.overlayParams(rail.width,rail.lyricsHeight).apply{
                gravity=Gravity.TOP or Gravity.LEFT;x=rail.left;y=rail.lyricsTop
                flags=flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                setTitle("Slideshow Small Melon Lyrics")
            }
            FrameInfoOverlay.prepareImmersive(panel)
            try{wm.addView(panel,lp)}catch(e:Exception){status("small lyric card attach failed "+e.javaClass.simpleName);return}
            small=panel;smallPlacement=rail
            FrameInfoOverlay.reassertImmersive(panel)
            geometryLog("small Melon lyrics attached")
            panel
        }
        if(smallAlpha!=transparency){
            card.background=GradientDrawable().apply{
                cornerRadius=22f*unit
                setColor(Color.argb(FrameInfoOverlay.cardAlpha(transparency),15,22,31))
            }
            smallAlpha=transparency
        }
    }
    private fun hideSmall(){
        val v=small?:return
        small=null;smallPlacement=null;smallAlpha=-1
        runCatching{wm.removeViewImmediate(v)}
    }
    private fun lookup(t:LyricTrack,id:Long):List<LyricLine>{
        val pairs=LyricLogic.searchPairs(t)
        val end=SystemClock.elapsedRealtime()+18000L
        fun active()=activeGeneration==id&&!closed&&SystemClock.elapsedRealtime()<end
        fun lines(o:JSONObject):List<LyricLine>{
            if(!LyricLogic.matches(t,o.optString("trackName"),o.optString("artistName"),o.optDouble("duration",0.0)))return emptyList()
            return LyricLogic.parse(o.optString("syncedLyrics","")).takeIf{it.size>=2}?:emptyList()
        }
        fun best(a:JSONArray):List<LyricLine>{
            val candidates=(0 until minOf(a.length(),100)).mapNotNull{i->a.optJSONObject(i)}
                .filter{LyricLogic.matches(t,it.optString("trackName"),it.optString("artistName"),it.optDouble("duration",0.0))}
                .sortedWith(compareByDescending<JSONObject>{
                    LyricLogic.matchRank(t,it.optString("trackName"),it.optString("artistName"),it.optDouble("duration",0.0))
                }.thenByDescending{
                    val album=LyricLogic.norm(t.album)
                    album.isNotEmpty()&&album==LyricLogic.norm(it.optString("albumName"))
                }.thenBy{if(t.duration>0)kotlin.math.abs(it.optDouble("duration",0.0)*1000-t.duration) else 0.0})
            for(o in candidates){val l=lines(o);if(l.isNotEmpty())return l}
            return emptyList()
        }
        if(pairs.isEmpty())return emptyList()
        val first=pairs.first()
        val u=Uri.parse("https://lrclib.net/api/get").buildUpon()
            .appendQueryParameter("track_name",first.first).appendQueryParameter("artist_name",first.second)
            .appendQueryParameter("album_name",t.album)
        if(t.duration>0)u.appendQueryParameter("duration",kotlin.math.round(t.duration/1000.0).toLong().toString())
        val exact=fetch(u.build(),id)?.let{JSONObject(it)}
        if(exact!=null){val l=lines(exact);if(l.isNotEmpty())return l}
        for((title,artist) in pairs){
            if(!active())throw IllegalStateException("LRCLIB lookup interrupted or timed out")
            val search=Uri.parse("https://lrclib.net/api/search").buildUpon().appendQueryParameter("track_name",title).appendQueryParameter("artist_name",artist).build()
            val a=fetch(search,id)?.let{JSONArray(it)}?:continue
            val l=best(a);if(l.isNotEmpty())return l
        }
        if(!active())throw IllegalStateException("LRCLIB lookup interrupted or timed out")
        val q=Uri.parse("https://lrclib.net/api/search").buildUpon().appendQueryParameter("q",first.first+" "+first.second).build()
        val a=fetch(q,id)?.let{JSONArray(it)}
        return if(a==null)emptyList() else best(a)
    }
    private fun geometryLog(value:String){
        if(geometryStatus!=value){geometryStatus=value;Log.i("Y700LyricHybrid",value)}
    }
    private fun show(rows:List<String>,transparency:Int,musicVisible:Boolean,hybrid:Boolean){
        val metrics=context.resources.displayMetrics
        val bounds=if(Build.VERSION.SDK_INT>=30)wm.currentWindowMetrics.bounds else null
        val screenWidth=bounds?.width()?:metrics.widthPixels
        val screenHeight=bounds?.height()?:metrics.heightPixels
        val rail=FotooLayout.rail(screenWidth,screenHeight,musicVisible)
        if(rail.lyricsHeight<=0){hideWindow();return}
        val service=if(hybrid)FotooDateService.lyricOverlayContext() else null
        val native=if(service!=null)FotooDateService.nativeLyricBounds(screenWidth,screenHeight) else null
        val box=FotooLayout.coverRail(screenWidth,screenHeight,rail,native)
        val trusted=service!=null
        if(view!=null&&(attachedBox!=box||attachedHybrid!=hybrid||attachedRequestedTrusted!=trusted))hideWindow()
        fun attach(useTrusted:Boolean):LyricView?{
            val owner=if(useTrusted)service?:return null else context
            val manager=if(useTrusted)owner.getSystemService(WindowManager::class.java) else wm
            val v=LyricView(owner)
            v.coverOpaque=hybrid
            val lp=FrameInfoOverlay.overlayParams(box.width,box.height).apply{
                gravity=Gravity.TOP or Gravity.LEFT;x=box.left;y=box.top
                if(useTrusted){
                    type=WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                    // A trusted, non-touchable window can be completely opaque over Melon.
                    alpha=1f
                }
                setTitle("Slideshow Lyrics Five Slots")
            }
            FrameInfoOverlay.prepareImmersive(v)
            try{manager.addView(v,lp)}catch(e:Exception){
                status("overlay attach failed="+e.javaClass.simpleName);return null
            }
            viewManager=manager;view=v;attachedBox=box;attachedHybrid=hybrid
            attachedTrusted=useTrusted;attachedRequestedTrusted=trusted
            FrameInfoOverlay.reassertImmersive(v)
            status("overlay attached")
            return v
        }
        val v=view?:attach(trusted)?:(if(trusted)attach(false) else null)?:return
        if(hybrid)geometryLog("LRC priority trusted="+attachedTrusted+" native_window="+(native!=null)+" covers="+(native!=null&&box.contains(native)))
        else geometryLog("external only")
        val visible=List(FotooLayout.LYRIC_SLOTS){ rows.getOrNull(it).orEmpty() }
        status("overlay visible: lyric slots="+visible.size+" populated="+visible.count{it.isNotBlank()})
        if(lastRows!=visible||v.transparency!=transparency){lastRows=visible;v.rows=visible;v.transparency=transparency;v.invalidate()}
    }
    private fun hideWindow(){
        val v=view;val manager=viewManager;view=null;viewManager=null;lastRows=null;attachedBox=null
        if(v!=null)try{manager?.removeViewImmediate(v)}catch(_:Exception){}
    }
    private fun invalidateRequest(){
        generation++;activeGeneration=generation;pending=false;plainPending=false
        synchronized(this){request?.cancel();request=null}
    }
    fun hide(){
        hideWindow();hideSmall()
        geometryLog("inactive")
        if(pending||plainPending){invalidateRequest();nextFetch=0L}
    }
    fun close(){
        closed=true;invalidateRequest();hideWindow();hideSmall();main.removeCallbacksAndMessages(null)
        worker.shutdownNow();http.dispatcher.cancelAll();http.connectionPool.evictAll();http.dispatcher.executorService.shutdown()
    }
}
private class LyricView(c:Context):View(c){
    var rows=List(FotooLayout.LYRIC_SLOTS){""}
    var transparency=84
    var coverOpaque=false
    private val p=TextPaint(Paint.ANTI_ALIAS_FLAG)

    /** Fit width and vertical space together; allow a second line before truncation is necessary. */
    private fun fitted(value:String, availableWidth:Int, availableHeight:Int, preferred:Float, color:Int, bold:Boolean):StaticLayout {
        val text=value.trim().replace(Regex("[\\r\\n\\t]+")," ").take(400)
        val paint=TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color=color
            typeface=Typeface.create("sans-serif",if(bold)Typeface.BOLD else Typeface.NORMAL)
            setShadowLayer(2f,0f,1f,Color.BLACK)
        }
        fun layout(size:Float,maxLines:Int, ellipsize:Boolean):StaticLayout {
            paint.textSize=size
            val b=StaticLayout.Builder.obtain(text,0,text.length,paint,availableWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .setMaxLines(maxLines)
                .setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE)
            if(ellipsize)b.setEllipsize(TextUtils.TruncateAt.END)
            return b.build()
        }
        // Typical lines stay single-line. Shrink long lines or fit them on two local lines.
        val high=preferred.coerceAtLeast(1f)
        val minimum=(high*0.48f).coerceAtLeast(1f)
        var lo=minimum
        var hi=high
        repeat(8) {
            val size=(lo+hi)/2f
            val probe=layout(size,3,false)
            if(probe.lineCount<=2&&probe.height<=availableHeight&&
                (probe.lineCount==0||probe.getLineEnd(probe.lineCount-1)>=text.length))lo=size else hi=size
        }
        val probe=layout(lo,3,false)
        if(probe.lineCount<=2&&probe.height<=availableHeight&&
            (probe.lineCount==0||probe.getLineEnd(probe.lineCount-1)>=text.length))return probe
        val oneSize=minOf(lo,availableHeight*0.64f).coerceAtLeast(1f)
        return layout(oneSize,1,true)
    }

    override fun onDraw(canvas:Canvas){
        val unit=width/384f
        if(coverOpaque)canvas.drawColor(Color.rgb(15,22,31))
        else {
            p.color=Color.argb(FrameInfoOverlay.cardAlpha(transparency),15,22,31)
            canvas.drawRoundRect(0f,0f,width.toFloat(),height.toFloat(),22*unit,22*unit,p)
        }
        val x=(18*unit).toInt().coerceAtLeast(1)
        val vpad=(11*unit).toInt().coerceAtLeast(1)
        val available=(width-2*x).coerceAtLeast(1)
        val usable=(height-2*vpad).coerceAtLeast(1)
        val weights=FotooLayout.lyricSlotWeights
        var y=vpad.toFloat()
        rows.take(FotooLayout.LYRIC_SLOTS).forEachIndexed{i,s->
            val current=i==FotooLayout.CURRENT_LYRIC_SLOT
            val slot=usable*weights[i]
            if(s.isNotBlank()){
                val color=if(current)Color.WHITE else Color.rgb(185,198,212)
                val line=fitted(s,available,(slot-4*unit).toInt().coerceAtLeast(1),(if(current)34f else 24f)*unit,color,current)
                canvas.save()
                canvas.clipRect(x.toFloat(),y,(x+available).toFloat(),y+slot)
                canvas.translate(x.toFloat(),y+(slot-line.height)/2f)
                line.draw(canvas)
                canvas.restore()
            }
            y+=slot
        }
    }
}
