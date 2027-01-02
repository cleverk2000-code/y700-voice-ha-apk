package local.y700.sensevoice

import android.content.Context
import android.graphics.*
import android.os.Build
import android.text.TextUtils
import android.text.TextPaint
import android.view.*

/** Separate small non-interactive top-right window; removed entirely when not playing. */
internal class MusicOverlay(private val c:Context){
    private val wm=c.getSystemService(WindowManager::class.java)
    private var view:MusicView?=null
    private var lastPlaying=0L
    fun update(info:MusicInfo?,transparency:Int,enabled:Boolean=true){
        val now=android.os.SystemClock.elapsedRealtime()
        // Session metadata can briefly vanish on ducking or a track change.
        if(enabled&&info==null&&view!=null&&now-lastPlaying<2000L)return
        if(info==null){hide();return}
        lastPlaying=now
        val metrics=c.resources.displayMetrics
        val bounds=if(Build.VERSION.SDK_INT>=30)wm.currentWindowMetrics.bounds else null
        val rail=FotooLayout.rail(bounds?.width()?:metrics.widthPixels,bounds?.height()?:metrics.heightPixels,true)
        val width=rail.width
        val height=rail.musicHeight
        val old=view?.layoutParams as? WindowManager.LayoutParams
        if(old!=null&&(old.width!=width||old.height!=height||old.x!=rail.left||old.y!=rail.top))hide()
        val v=view?:MusicView(c).also{
            val lp=FrameInfoOverlay.overlayParams(width,height).apply{
                gravity=Gravity.TOP or Gravity.LEFT;x=rail.left;y=rail.top
            }
            FrameInfoOverlay.prepareImmersive(it)
            try{wm.addView(it,lp);view=it}catch(_:Exception){return}
            FrameInfoOverlay.reassertImmersive(it)
        }
        if(v.info!=info||v.transparency!=transparency){v.info=info;v.transparency=transparency;v.invalidate()}
    }
    fun hide(){val v=view;view=null;if(v!=null)try{wm.removeViewImmediate(v)}catch(_:Exception){}}
}
private class MusicView(c:Context):View(c){
    var info:MusicInfo?=null
    var transparency=84
    private val p=TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    override fun onDraw(canvas:Canvas){
        val m=info?:return
        val scale=width/276f
        canvas.save();canvas.scale(scale,scale)
        val h=height/scale
        p.color=Color.argb(FrameInfoOverlay.cardAlpha(transparency),15,22,31)
        canvas.drawRoundRect(0f,0f,276f,h,13f,13f,p)
        val rect=RectF(8f,8f,h-8f,h-8f)
        p.color=Color.rgb(50,66,78)
        canvas.drawRoundRect(rect,8f,8f,p)
        val art=m.art
        if(art!=null&&!art.isRecycled){
            canvas.save();val path=Path();path.addRoundRect(rect,8f,8f,Path.Direction.CW);canvas.clipPath(path)
            canvas.drawBitmap(art,null,rect,p);canvas.restore()
        }else{p.color=Color.WHITE;p.textSize=25f;canvas.drawText("♫",20f,h/2+8f,p)}
        val x=h+3f
        val maxW=(266f-x).coerceAtLeast(24f)
        fun text(value:String,y:Float,size:Float,color:Int,bold:Boolean){
            p.textSize=size;p.color=color;p.typeface=Typeface.create("sans-serif",if(bold)Typeface.BOLD else Typeface.NORMAL)
            p.setShadowLayer(2f,0f,1f,Color.BLACK)
            canvas.drawText(TextUtils.ellipsize(value,p,maxW,TextUtils.TruncateAt.END).toString(),x,y,p);p.clearShadowLayer()
        }
        p.typeface=Typeface.create("sans-serif",Typeface.BOLD)
        p.textSize=16f
        val titleW=p.measureText(m.title)
        if(titleW<=maxW){
            text(m.title,h/2-3f,16f,Color.WHITE,true)
            text(m.artist,h/2+17f,12f,Color.rgb(220,231,236),false)
        }else{
            p.textSize=13.2f
            if(p.measureText(m.title)<=maxW){
                text(m.title,h/2-3f,13.2f,Color.WHITE,true)
                text(m.artist,h/2+16f,11.5f,Color.rgb(220,231,236),false)
            }else{
                p.textSize=11.8f;p.color=Color.WHITE;p.setShadowLayer(2f,0f,1f,Color.BLACK)
                val layout=android.text.StaticLayout.Builder.obtain(m.title,0,m.title.length,p,maxW.toInt().coerceAtLeast(1))
                    .setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false).build()
                val topY=(h*0.14f).coerceAtLeast(6f)
                canvas.save();canvas.translate(x,topY);layout.draw(canvas);canvas.restore();p.clearShadowLayer()
                text(m.artist,(topY+layout.height+12.5f).coerceAtMost(h-7f),11f,Color.rgb(220,231,236),false)
            }
        }
        canvas.restore()
    }
}
