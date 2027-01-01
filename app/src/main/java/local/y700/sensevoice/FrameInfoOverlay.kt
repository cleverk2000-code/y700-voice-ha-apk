package local.y700.sensevoice

import android.app.KeyguardManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.widget.ImageButton
import android.graphics.drawable.GradientDrawable
import android.graphics.*
import android.os.*
import android.provider.Settings
import android.view.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

/** One non-touchable overlay window. Only visible while the Fotoo package is foreground. */
internal class FrameInfoOverlay(private val context:Context,private val automaticFrame:()->Boolean={true}){
    companion object{
        const val WEATHER_KEY="frame_weather_show"
        const val CALENDAR_KEY="frame_calendar_show"
        const val WEATHER_TRANSPARENCY="frame_weather_transparency"
        const val CALENDAR_TRANSPARENCY="frame_calendar_transparency"
        const val DEFAULT_TRANSPARENCY=84
        const val ATTACH_SETTLE_MS=1200L
        fun readyToAttach(elapsed:Long)=elapsed>=ATTACH_SETTLE_MS
        // Keep a non-interactive overlay edge-to-edge, without reserving system bar insets.
        @Suppress("DEPRECATION")
        fun overlayParams(width:Int,height:Int)=WindowManager.LayoutParams(width,height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
            PixelFormat.TRANSLUCENT).apply{
            gravity=Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            title="Slideshow:FotooInfo"
            alpha=0.8f
            if(Build.VERSION.SDK_INT>=30)setFitInsetsTypes(0)
        }
        @Suppress("DEPRECATION")
        fun immersiveUiFlags()=View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        @Suppress("DEPRECATION")
        fun prepareImmersive(v:View){v.systemUiVisibility=immersiveUiFlags()}
        // Request fullscreen consistently without stealing focus or blocking gestures.
        fun reassertImmersive(v:View){
            val apply=Runnable{
                if(!v.isAttachedToWindow)return@Runnable
                prepareImmersive(v)
                if(Build.VERSION.SDK_INT>=30)try{v.windowInsetsController?.let{c->
                    c.systemBarsBehavior=WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    c.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                }}catch(_:Exception){}
            }
            v.post(apply);v.postDelayed(apply,250);v.postDelayed(apply,1000)
        }
        fun shouldShow(enabled:Boolean,interactive:Boolean,locked:Boolean,allowed:Boolean,pkg:String?)=
            enabled&&interactive&&!locked&&allowed&&pkg==PhotoFrameController.DEFAULT_FRAME
        fun overlayForeground(focusedApp:String?,usageEventApp:String?)=focusedApp?:usageEventApp
        fun cardAlpha(transparency:Int)=((100-transparency.coerceIn(0,100))*255/100)
        /** Shared translucent card surface for weather, calendar and synchronized lyrics. */
        fun drawCard(c:Canvas,p:Paint,l:Float,t:Float,r:Float,b:Float,trans:Int,scale:Float=1f){
            p.style=Paint.Style.FILL;p.color=Color.argb(cardAlpha(trans),22,26,34)
            c.drawRoundRect(l,t,r,b,22f*scale,22f*scale,p)
            if(trans<100){
                p.style=Paint.Style.STROKE;p.strokeWidth=1.4f*scale;p.color=Color.argb(70,255,255,255)
                c.drawRoundRect(l,t,r,b,22f*scale,22f*scale,p);p.style=Paint.Style.FILL
            }
        }
        const val GEAR_SCALE=26f/44f
        // Anchor to the same 1600-unit width as the weather/calendar cards.
        // Center above the weather card's right end, left of the calendar.
        fun gearSize(density:Float)=(44f*density*GEAR_SCALE).toInt().coerceAtLeast(1)
        fun gearPadding(density:Float)=(gearSize(density)*0.25f).toInt()
        fun gearRightOffset(width:Int,size:Int)=(width*430f/1600f).toInt().coerceIn(0,(width-size).coerceAtLeast(0))
        fun gearBottomOffset(width:Int,size:Int)=(width*174f/1600f).toInt().coerceAtLeast(0)
        const val CALENDAR_BOTTOM=300f
        const val CALENDAR_PADDING=18f
        // Keep the bottom and width fixed. The top follows the actual number of weeks.
        fun calendarRowStep(rows:Int)=if(rows>=6)31f else 33f
        fun calendarContentBottom(rows:Int)=110f+(rows.coerceIn(4,6)-1)*calendarRowStep(rows)+9f
        fun calendarHeight(rows:Int)=calendarContentBottom(rows)-14f+2*CALENDAR_PADDING
        fun calendarTop(rows:Int)=CALENDAR_BOTTOM-calendarHeight(rows)
        fun calendarOffset(rows:Int)=calendarTop(rows)+CALENDAR_PADDING-14f
        // The normal current-weather group has approximate bounds 165..275.
        // Center it in the 154..300 card; reserve a little room for any warning.
        fun currentWeatherOffset(warning:Boolean)=if(warning)0f else 7f
    }
    private val main=Handler(Looper.getMainLooper())
    private val wm=context.getSystemService(WindowManager::class.java)
    private val power=context.getSystemService(PowerManager::class.java)
    private val keyguard=context.getSystemService(KeyguardManager::class.java)
    private val usage=context.getSystemService(UsageStatsManager::class.java)
    private val worker=Executors.newSingleThreadExecutor()
    private val source=FrameWeatherSource(context)
    private var view:FrameInfoView?=null
    private var gear:ImageButton?=null
    private val music=MusicOverlay(context)
    private val lyrics=LyricsOverlay(context)
    private val location=PhotoLocationOverlay(context)
    private var closed=false
    private var unknownSince:Long?=null
    private var foreground:String?=null
    private var foregroundActivity:String?=null
    private var scanAt=0L
    private var inputAt=System.currentTimeMillis()
    private var eventAt=0L
    private var foregroundSince=0L
    private var observedForeground:String?=null
    private var observedActivity:String?=null
    private var lyricGate=""
    private fun gate(value:String) {
        if(value!=lyricGate){lyricGate=value;android.util.Log.i("Y700LyricsGate",value)}
    }
    private var weather:FrameWeather?=null
    private var weatherError=false
    private var fetching=false
    private var nextFetch=0L
    private var weatherKey=""
    private var lyricConfig=""
    private var followTransitionUntil=0L
    private val poll=object:Runnable{
        override fun run(){
            if(closed)return
            try{tick()}catch(e:Exception){android.util.Log.w("Y700Frame","Overlay refresh failed",e)}
            if(power.isInteractive&&(automaticFrame()||observedForeground==PhotoFrameController.DEFAULT_FRAME||
                SystemClock.elapsedRealtime()<followTransitionUntil))main.postDelayed(this,600)
        }
    }
    fun resume(){
        if(closed)return
        main.removeCallbacks(poll)
        followTransitionUntil=SystemClock.elapsedRealtime()+3_000L
        if(power.isInteractive)main.post(poll)
    }
    fun screenOff(){
        FrameFade.leaveFrame()
        main.removeCallbacks(poll)
        followTransitionUntil=0L
        unknownSince=null
        scanAt=0;eventAt=0;foreground=null;foregroundActivity=null
        gate("screen off")
        // Keep the same Fotoo windows attached across display sleep. Do not
        // retain private cards over a secure lock screen or another app.
        if(observedForeground!=PhotoFrameController.DEFAULT_FRAME||keyguard.isKeyguardSecure)hide()
    }
    private fun foregroundPackage():String?{
        if(!PhotoFrameController.usageAllowed(context))return null
        val now=System.currentTimeMillis()
        if(scanAt>now){scanAt=0;eventAt=0;foreground=null;foregroundActivity=null}
        try{
            val start=if(scanAt==0L)(now-86400000L).coerceAtLeast(0) else (scanAt-3000L).coerceAtLeast(0)
            val events=usage.queryEvents(start,now+1)
            val e=UsageEvents.Event()
            while(events.hasNextEvent()){
                events.getNextEvent(e)
                if(e.eventType==UsageEvents.Event.USER_INTERACTION &&
                    e.packageName==PhotoFrameController.DEFAULT_FRAME && e.timeStamp>inputAt){
                    inputAt=e.timeStamp
                    if(now-inputAt in 0L..2000L)FrameFade.userActivity()
                }
                if(e.timeStamp<eventAt)continue
                when(e.eventType){
                    UsageEvents.Event.ACTIVITY_RESUMED->{foreground=e.packageName;foregroundActivity=e.className;eventAt=e.timeStamp}
                    UsageEvents.Event.ACTIVITY_PAUSED,UsageEvents.Event.ACTIVITY_STOPPED->{
                        if(foreground==e.packageName&&foregroundActivity==e.className){foreground=null;foregroundActivity=null}
                        eventAt=e.timeStamp
                    }
                }
            }
            scanAt=now
            return foreground
        }catch(_:Exception){scanAt=0;eventAt=0;foreground=null;foregroundActivity=null;return null}
    }
    private fun tick(){
        val p=prefs(context)
        val weatherOn=p.getBoolean(WEATHER_KEY,true)
        val calendarOn=p.getBoolean(CALENDAR_KEY,true)
        val allowed=Settings.canDrawOverlays(context)
        val interactive=power.isInteractive
        if(!interactive){screenOff();return}
        val locked=keyguard.isKeyguardLocked
        val focused=if(allowed&&interactive&&!locked)FotooDateService.focusedAppPackage() else null
        val fromUsage=if(allowed&&interactive&&!locked)foregroundPackage() else null
        val activeFotoo=focused==null&&allowed&&interactive&&!locked&&FotooDateService.hasActiveFotooWindow()
        val pkg=FotooOverlayPolicy.foreground(focused,activeFotoo,fromUsage,PhotoFrameController.DEFAULT_FRAME)
        val activity=if(focused==null&&pkg!=null)foregroundActivity else null
        val now=SystemClock.elapsedRealtime()
        if(pkg==null||locked){
            val since=unknownSince?:now.also{unknownSince=it}
            if(FotooOverlayPolicy.retain(observedForeground==PhotoFrameController.DEFAULT_FRAME,
                    pkg,locked,keyguard.isKeyguardSecure,allowed&&FrameOverlayHost.enabled(context),now-since))return
        }else unknownSince=null
        if(pkg==PhotoFrameController.DEFAULT_FRAME&&pkg==observedForeground)observedActivity=activity
        if(pkg!=observedForeground||activity!=observedActivity){
            observedForeground=pkg;observedActivity=activity
            foregroundSince=SystemClock.elapsedRealtime()
            hide()
        }
        if(automaticFrame()&&!FrameService.voiceActive()&&power.isInteractive&&!keyguard.isKeyguardLocked&&VideoReturn.inVideoSession()){
            if(VideoReturn.observe(pkg,VideoReturn.isHome(context,pkg),context.packageName)){
                VideoReturn.goFrame(context)
                hide();return
            }
        }
        val frameEnabled=FrameOverlayHost.enabled(context)
        if(!shouldShow(frameEnabled,interactive,locked,allowed,pkg)){
            FrameFade.leaveFrame()
            gate(when {
                !frameEnabled->"frame disabled"
                !interactive||locked->"screen inactive"
                !allowed->"overlay permission unavailable"
                pkg==null->"foreground unavailable"
                else->"not Fotoo"
            })
            foregroundSince=0L;hide();return
        }
        FrameFade.observeFrame(context)
        // Let the playback activity finish its own immersive transition before attaching.
        if(foregroundSince==0L)foregroundSince=SystemClock.elapsedRealtime()
        if(!readyToAttach(SystemClock.elapsedRealtime()-foregroundSince)){gate("Fotoo settling");return}
        gate(when {
            focused!=null->"Fotoo via focused window"
            activeFotoo->"Fotoo via active window"
            else->"Fotoo via usage event"
        })
        showGear()
        FotooDateService.refresh()
        location.update(FotooDateService.caption)
        try{
            val enabled=MelonController.enabled(context)
            val showMusic=p.getBoolean(MelonController.OVERLAY,true)
            val alpha=p.getInt(MelonController.TRANSPARENCY,DEFAULT_TRANSPARENCY)
            val controller=if(enabled)MelonController.session(context) else null
            val musicInfo=if(showMusic)MelonController.info(controller) else null
            music.update(musicInfo,alpha,enabled&&showMusic)
            val lyricOn=p.getBoolean(LyricLogic.SHOW,true)
            val mode=LyricLogic.mode(p)
            val config="enabled=$enabled show=$lyricOn mode=$mode"
            if(config!=lyricConfig){lyricConfig=config;android.util.Log.i("Y700Lyrics",config)}
            if(enabled&&lyricOn&&LyricLogic.usesLrc(mode))lyrics.update(controller,alpha,musicInfo!=null,p.getInt(LyricLogic.OFFSET,0),mode==LyricLogic.HYBRID)
            else lyrics.hide()
        }catch(e:Exception){android.util.Log.w("Y700Frame","Music refresh failed",e)}
        if(!weatherOn&&!calendarOn){hideBottom();return}
        if(weatherOn){
            val key=(p.getString("remote_url",DEFAULT_HA_URL)?:DEFAULT_HA_URL)+"|"+p.getString("frame_weather_entity","")+"|"+p.getBoolean("frame_open_meteo",true)
            if(key!=weatherKey){weatherKey=key;weather=null;weatherError=false;nextFetch=0L}
            if(!fetching&&SystemClock.elapsedRealtime()>=nextFetch){
                fetching=true
                val requested=key
                worker.execute{
                    val result=runCatching{source.load()}
                    main.post{
                        if(closed)return@post
                        fetching=false
                        if(requested==weatherKey){
                            result.onSuccess{weather=it;weatherError=!it.forecastOk}.onFailure{weatherError=true}
                            nextFetch=SystemClock.elapsedRealtime()+if(result.isSuccess)900000L else 120000L
                            view?.weather=weather;view?.weatherError=weatherError;view?.invalidate()
                        }else nextFetch=0L
                    }
                }
            }
        }
        show(weatherOn,calendarOn,p.getInt(WEATHER_TRANSPARENCY,DEFAULT_TRANSPARENCY),p.getInt(CALENDAR_TRANSPARENCY,DEFAULT_TRANSPARENCY))
    }
    private fun show(weatherOn:Boolean,calendarOn:Boolean,wa:Int,ca:Int){
        val width=if(Build.VERSION.SDK_INT>=30)wm.currentWindowMetrics.bounds.width() else context.resources.displayMetrics.widthPixels
        val height=(width*0.203f).toInt().coerceAtLeast(1)
        val existing=view
        if(existing!=null&&existing.width>0&&existing.width!=width)hideBottom()
        val v=view?:FrameInfoView(context).also{
            val lp=overlayParams(width,height)
            // Set before addView so the initial relayout does not request visible bars.
            prepareImmersive(it)
            try{
                wm.addView(it,lp);view=it
                android.util.Log.i("Y700Frame","CARDS_ATTACHED")
                reassertImmersive(it)
            }catch(_:Exception){return}
        }
        v.weatherOn=weatherOn;v.calendarOn=calendarOn;v.weatherTransparency=wa;v.calendarTransparency=ca
        v.weather=weather;v.weatherError=weatherError
        v.invalidate()
    }
    private fun showGear(){
        val density=context.resources.displayMetrics.density
        val width=if(Build.VERSION.SDK_INT>=30)wm.currentWindowMetrics.bounds.width() else context.resources.displayMetrics.widthPixels
        val size=gearSize(density)
        val right=gearRightOffset(width,size)
        val bottom=gearBottomOffset(width,size)
        gear?.let{existing->
            val lp=existing.layoutParams as? WindowManager.LayoutParams
            if(lp!=null&&(lp.x!=right||lp.y!=bottom||lp.width!=size||lp.height!=size)){
                lp.x=right;lp.y=bottom;lp.width=size;lp.height=size
                runCatching{wm.updateViewLayout(existing,lp)}
            }
            return
        }
        val g=ImageButton(context).apply{
            contentDescription="Slideshow 설정"
            setImageResource(android.R.drawable.ic_menu_preferences)
            scaleType=android.widget.ImageView.ScaleType.FIT_CENTER
            adjustViewBounds=false
            minimumWidth=0;minimumHeight=0
            setColorFilter(Color.WHITE)
            background=GradientDrawable().apply{shape=GradientDrawable.OVAL;setColor(Color.argb(100,22,26,34))}
            clipToOutline=true
            val pad=gearPadding(density)
            setPadding(pad,pad,pad,pad)
            setOnClickListener{
                try{context.startActivity(Intent(context,DirectVoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
                catch(_:Exception){}
            }
            prepareImmersive(this)
        }
        val lp=WindowManager.LayoutParams(size,size,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT).apply{
            gravity=Gravity.BOTTOM or Gravity.RIGHT;x=right;y=bottom;alpha=0.8f
            if(Build.VERSION.SDK_INT>=30)setFitInsetsTypes(0)
        }
        try{wm.addView(g,lp);gear=g;reassertImmersive(g)}catch(_:Exception){}
    }
    private fun hideGear(){val g=gear;gear=null;if(g!=null)try{wm.removeViewImmediate(g)}catch(_:Exception){}}
    private fun hideBottom(){val v=view;view=null;if(v!=null)try{wm.removeViewImmediate(v);android.util.Log.i("Y700Frame","CARDS_REMOVED")}catch(_:Exception){}}
    private fun hide(){hideGear();hideBottom();music.hide();lyrics.hide();location.hide()}
    fun close(){FrameFade.leaveFrame();closed=true;main.removeCallbacksAndMessages(null);hide();lyrics.close();source.close();worker.shutdownNow()}
}

private class FrameInfoView(context:Context):View(context){
    var weatherOn=true
    var calendarOn=true
    var weatherTransparency=84
    var calendarTransparency=84
    var weather:FrameWeather?=null
    var weatherError=false
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    private val white=Color.WHITE
    private val low=Color.rgb(213,220,230)
    private val blue=Color.rgb(103,168,255)
    private val red=Color.rgb(255,124,124)
    private val yellow=Color.rgb(255,201,71)
    private val korean=Locale.KOREAN
    private val dayNames=listOf("일","월","화","수","목","금","토")
    private fun dayName(d:LocalDate)=dayNames[d.dayOfWeek.value%7]
    private fun text(c:Canvas,s:String,x:Float,y:Float,size:Float,color:Int=white,center:Boolean=false,bold:Boolean=false,max:Float=0f){
        p.style=Paint.Style.FILL;p.color=color;p.typeface=Typeface.create("sans-serif",if(bold)Typeface.BOLD else Typeface.NORMAL)
        p.textAlign=if(center)Paint.Align.CENTER else Paint.Align.LEFT;p.textSize=size
        if(max>0f&&p.measureText(s)>max)p.textSize=size*max/p.measureText(s)
        p.setShadowLayer(2f,0f,1f,Color.argb(175,0,0,0));c.drawText(s,x,y,p);p.clearShadowLayer()
    }
    private fun card(c:Canvas,l:Float,t:Float,r:Float,b:Float,trans:Int){
        FrameInfoOverlay.drawCard(c,p,l,t,r,b,trans)
    }
    private fun line(c:Canvas,x:Float,y:Float,x2:Float,y2:Float,color:Int,width:Float=1.5f){
        p.color=color;p.strokeWidth=width;p.strokeCap=Paint.Cap.ROUND;p.style=Paint.Style.STROKE;c.drawLine(x,y,x2,y2,p);p.style=Paint.Style.FILL
    }
    private fun icon(c:Canvas,condition:String,x:Float,y:Float,size:Float){
        c.save();c.translate(x,y);c.scale(size/48f,size/48f)
        val sun=condition=="sunny"||condition=="clear-night"
        val partial=condition=="partlycloudy"
        val rain=condition in listOf("rainy","pouring","lightning-rainy","hail","snowy-rainy")
        val snow=condition=="snowy"||condition=="snowy-rainy"
        if(condition=="clear-night"){
            // Crescent silhouette: a closed outer and inner arc, no hollow circle.
            val moon=Path().apply{
                moveTo(4f,-17f)
                cubicTo(-9f,-18f,-19f,-8f,-18f,4f)
                cubicTo(-17f,18f,-1f,24f,12f,15f)
                cubicTo(16f,12f,18f,8f,19f,3f)
                cubicTo(7f,11f,-5f,4f,-5f,-6f)
                cubicTo(-5f,-11f,-1f,-15f,4f,-17f)
                close()
            }
            p.color=low;p.style=Paint.Style.STROKE;p.strokeWidth=2.5f;p.strokeJoin=Paint.Join.ROUND
            c.drawPath(moon,p)
        }else if(sun||partial){
            p.color=yellow;p.style=Paint.Style.STROKE;p.strokeWidth=2.5f
            val cx=if(partial)-8f else 0f;val cy=if(partial)-9f else 0f
            c.drawCircle(cx,cy,9f,p)
            for(i in 0..7){
                val a=i*Math.PI/4
                line(c,cx+(13*Math.cos(a)).toFloat(),cy+(13*Math.sin(a)).toFloat(),cx+(19*Math.cos(a)).toFloat(),cy+(19*Math.sin(a)).toFloat(),yellow,2.5f)
            }
        }
        if(!sun){
            val cloud=Path().apply{moveTo(-15f,9f);cubicTo(-28f,7f,-25f,-9f,-14f,-11f);cubicTo(-10f,-26f,10f,-26f,14f,-11f);cubicTo(30f,-12f,30f,9f,15f,9f);close()}
            p.color=if(rain)blue else white;p.style=Paint.Style.STROKE;p.strokeWidth=2.7f;p.strokeJoin=Paint.Join.ROUND;c.drawPath(cloud,p)
            if(rain)for(i in -1..1)line(c,i*11f,15f,i*11f-3f,22f,blue,2.7f)
            if(snow){p.style=Paint.Style.FILL;p.color=white;for(i in -1..1)c.drawCircle(i*11f,17f,2.2f,p)}
        }
        p.style=Paint.Style.FILL;c.restore()
    }
    private fun conditionLabel(s:String)=when(s){
        "sunny"->"맑음";"clear-night"->"맑음";"partlycloudy"->"구름 조금";"cloudy"->"흐림";"rainy"->"비";"pouring"->"강한 비";"snowy"->"눈";"snowy-rainy"->"눈·비";"fog"->"안개";"windy","windy-variant"->"강풍";"lightning","lightning-rainy"->"뇌우";"hail"->"우박";else->"날씨 미확인"
    }
    override fun onDraw(c:Canvas){
        super.onDraw(c)
        val scale=width/FotooLayout.BASE;c.save();c.translate(0f,height-324f*scale);c.scale(scale,scale)
        val now=LocalDateTime.now();val today=now.toLocalDate()
        if(weatherOn){
            val right=if(calendarOn)1174f else 1576f
            // Preserve the approved proportions; when calendar is disabled, retain the bar width rather than magnify.
            val barRight=minOf(right,1174f)
            card(c,24f,154f,barRight,300f,weatherTransparency)
            val data=weather
            val stale=data!=null&&System.currentTimeMillis()-data.updated>3600000L
            val warning=stale||weatherError&&data!=null
            val currentDy=FrameInfoOverlay.currentWeatherOffset(warning)
            if(data!=null){
                val daily=data.days.firstOrNull{it.date==today}
                icon(c,data.condition,82f,194f+currentDy,65f)
                text(c,data.temperature,128f,207f+currentDy,39f,bold=true,max=143f)
                text(c,conditionLabel(data.condition)+" · 강수확률 "+(daily?.precipitationProbability?:"—"),45f,242f+currentDy,21f,max=226f)
                text(c,"최고 "+(daily?.high?:"—")+" · 최저 "+(daily?.low?:"—"),45f,270f+currentDy,21f,max=226f)
            }else{
                text(c,"현재 날씨",45f,218f,23f,bold=true)
                text(c,if(weatherError)"HA 연결 확인" else "불러오는 중",45f,252f,18f)
            }
            if(warning)text(c,if(stale)"오래된 정보" else "예보 확인 필요",45f,289f,12f,color=yellow)
            line(c,282f,176f,282f,278f,Color.argb(80,255,255,255))
            line(c,930f,176f,930f,278f,Color.argb(80,255,255,255))
            for(i in 0..5){
                val d=today.plusDays(i.toLong());val x=337f+i*107f
                val day=data?.days?.firstOrNull{it.date==d}
                text(c,dayName(d),x,180f,20f,center=true)
                if(day!=null)icon(c,day.condition,x,208f,37f) else text(c,"—",x,218f,21f,center=true)
                text(c,day?.high?:"—",x,251f,23f,center=true)
                text(c,day?.low?:"—",x,277f,20f,low,true)
            }
            text(c,now.format(DateTimeFormatter.ofPattern("HH:mm")),1052f,234f,57f,center=true,max=210f)
            text(c,now.format(DateTimeFormatter.ofPattern("M월 d일 EEEE",korean)),1052f,269f,20f,center=true,max=210f)
        }
        if(calendarOn){
            val first=today.withDayOfMonth(1);val offset=first.dayOfWeek.value%7
            val rows=(offset+today.lengthOfMonth()+6)/7
            val dy=FrameInfoOverlay.calendarOffset(rows)
            card(c,FotooLayout.CALENDAR_LEFT,FrameInfoOverlay.calendarTop(rows),FotooLayout.CALENDAR_RIGHT,FrameInfoOverlay.CALENDAR_BOTTOM,calendarTransparency)
            text(c,today.format(DateTimeFormatter.ofPattern("yyyy년 M월",korean)),1384f,37f+dy,23f,center=true)
            for(i in 0..6)text(c,dayNames[i],1234f+i*50f,75f+dy,21f,when(i){0->red;6->blue;else->white},true)
            for(d in 1..today.lengthOfMonth()){
                val index=offset+d-1;val col=index%7;val row=index/7;val x=1234f+col*50f;val y=110f+row*FrameInfoOverlay.calendarRowStep(rows)+dy
                if(d==today.dayOfMonth){p.color=Color.rgb(73,117,230);p.style=Paint.Style.FILL;c.drawCircle(x,y-7f,16f,p)}
                text(c,d.toString(),x,y,21f,if(d==today.dayOfMonth)white else when(col){0->red;6->blue;else->white},true,d==today.dayOfMonth)
            }
        }
        c.restore()
    }
}
