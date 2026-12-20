package local.y700.sensevoice

import android.content.Context
import android.graphics.*
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.*
import android.text.TextPaint
import android.text.TextUtils
import android.text.Layout
import android.text.StaticLayout
import android.util.Log
import android.view.*
import okhttp3.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors

/** One Fotoo-only lyric card, independent of the music metadata and weather cards. */
internal class LyricsOverlay(private val context:Context){
    private val main=Handler(Looper.getMainLooper())
    private val wm=context.getSystemService(WindowManager::class.java)
    private val http=OkHttpClient.Builder().connectTimeout(6,TimeUnit.SECONDS).readTimeout(8,TimeUnit.SECONDS).callTimeout(12,TimeUnit.SECONDS).followRedirects(false).build()
    private val worker=Executors.newSingleThreadExecutor()
    private data class Cache(val lines:List<LyricLine>,val state:LyricLogic.LookupState,val expires:Long)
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
            lookupState=LyricLogic.LookupState.WAITING
            status("track changed duration_ms="+current.duration)
            hideWindow()
            val cached=cache[current]
            if(cached!=null&&cached.expires>SystemClock.elapsedRealtime()){
                lines=cached.lines;lookupState=cached.state;nextFetch=cached.expires
            }
        }
        if(lookupState!=LyricLogic.LookupState.INSTRUMENTAL&&lines.isEmpty()&&!pending&&SystemClock.elapsedRealtime()>=nextFetch){
            pending=true;lookupState=LyricLogic.LookupState.WAITING
            status("lookup started")
            val id=generation
            worker.execute{
                val result=runCatching{lookup(current,id)}
                main.post{
                    if(closed||generation!=id||track!=current)return@post
                    pending=false;request=null
                    lines=result.getOrNull()?.lines.orEmpty()
                    lookupState=when {
                        lines.isNotEmpty()->LyricLogic.LookupState.MATCHED
                        result.getOrNull()?.instrumental==true->LyricLogic.LookupState.INSTRUMENTAL
                        result.isSuccess&&result.getOrNull()?.hadError!=true->LyricLogic.LookupState.NO_SYNCED_LYRICS
                        else->LyricLogic.LookupState.HTTP_ERROR
                    }
                    status(when(lookupState){
                        LyricLogic.LookupState.MATCHED->"lookup matched source="+result.getOrNull()?.source?.name+" lines="+lines.size
                        LyricLogic.LookupState.INSTRUMENTAL->"instrumental lyrics hidden source="+(result.getOrNull()?.source?.name?:"TRACK_TITLE")
                        LyricLogic.LookupState.NO_SYNCED_LYRICS->"all lyric providers returned no matching synced lyrics"
                        else->"all lyric providers exhausted with errors"
                    })
                    nextFetch=SystemClock.elapsedRealtime()+when{
                        lines.isNotEmpty()||lookupState==LyricLogic.LookupState.INSTRUMENTAL->3600000L
                        lookupState==LyricLogic.LookupState.NO_SYNCED_LYRICS->900000L
                        else->60000L
                    }
                    // Keep only validated results in the existing process-local cache.
                    if(lines.isNotEmpty()||lookupState==LyricLogic.LookupState.INSTRUMENTAL)
                        cache[current]=Cache(lines,lookupState,nextFetch)
                }
            }
        }
        if(lines.isEmpty()){
            hideWindow()
            if(lookupState==LyricLogic.LookupState.INSTRUMENTAL)return
            if(hybrid){
                val box=if(Build.VERSION.SDK_INT>=30)wm.currentWindowMetrics.bounds else null
                val metrics=context.resources.displayMetrics
                val native=FotooDateService.nativeLyricBounds(box?.width()?:metrics.widthPixels,
                    box?.height()?:metrics.heightPixels,allowWide=true)!=null
                geometryLog(LyricLogic.nativeStatus(lookupState,native))
                // An existing floating window can stay. Never open the player on a lookup miss or error.
            }
            return
        }
        val position=LyricLogic.position(state.position,state.lastPositionUpdateTime,SystemClock.elapsedRealtime(),state.playbackSpeed,current.duration)+offset
        show(LyricLogic.window(lines,position),transparency,musicVisible,hybrid)
    }
    @Volatile private var activeGeneration=0L
    private fun fetch(url:String,id:Long,timeoutMs:Long):LyricProviders.Reply?{
        if(activeGeneration!=id||closed)return null
        val call=http.newCall(Request.Builder().url(url).header("User-Agent","Y700 Slideshow/2.7.31 (https://github.com/cleverk2000-code/y700-voice-ha-apk)").header("Accept","application/json").build())
        call.timeout().timeout(timeoutMs,TimeUnit.MILLISECONDS)
        synchronized(this){
            if(activeGeneration!=id||closed){call.cancel();return null}
            request=call
        }
        return call.execute().use{r->
            if(r.code==404||r.code==204)return@use null
            if(!r.isSuccessful)throw LyricProviders.HttpFailure(r.code,r.header("Retry-After")!=null)
            val body=r.body?:return@use null
            val src=body.source()
            if(src.request(2000001L))error("Lyric response too large")
            LyricProviders.Reply(src.readUtf8(),r.header("X-Match-Track-Id"),r.header("X-Match-Score")?.toDoubleOrNull())
        }
    }
    // A fresh instance lets the permission-gated diagnostic use the same provider chain,
    // without creating a window, altering playback, or reading or writing the overlay cache.
    internal fun checkSelectedTrack(controller:MediaController):LyricProviders.Result?{
        val trackInfo=read(controller)?:return null
        return lookup(trackInfo,activeGeneration)
    }
    private fun lookup(t:LyricTrack,id:Long):LyricProviders.Result =
        LyricProviders(
            fetch={url,timeout->fetch(url,id,timeout)},
            now={SystemClock.elapsedRealtime()},
            active={activeGeneration==id&&!closed},
            report={Log.i("Y700Lyrics",it)}
        ).lookup(t)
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
            val lp=FrameInfoOverlay.overlayParams(box.width,box.height).apply{
                gravity=Gravity.TOP or Gravity.LEFT;x=box.left;y=box.top
                if(useTrusted){
                    type=WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                    // Keep the same window opacity as the ordinary weather/calendar cards.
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
        generation++;activeGeneration=generation;pending=false
        synchronized(this){request?.cancel();request=null}
    }
    fun hide(){
        hideWindow()
        geometryLog("inactive")
        if(pending){invalidateRequest();nextFetch=0L}
    }
    fun close(){
        closed=true;invalidateRequest();hideWindow();main.removeCallbacksAndMessages(null)
        worker.shutdownNow();http.dispatcher.cancelAll();http.connectionPool.evictAll();http.dispatcher.executorService.shutdown()
    }
}
private class LyricView(c:Context):View(c){
    var rows=List(FotooLayout.LYRIC_SLOTS){""}
    var transparency=84
    private val cardPaint=Paint(Paint.ANTI_ALIAS_FLAG)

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
        // Identical surface, radius, border and transparency to the calendar card.
        val inset=0.7f*unit
        FrameInfoOverlay.drawCard(canvas,cardPaint,inset,inset,width-inset,height-inset,transparency,unit)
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
