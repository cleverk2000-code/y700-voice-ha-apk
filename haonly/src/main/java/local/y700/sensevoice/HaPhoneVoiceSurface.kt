package local.y700.sensevoice

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.widget.FrameLayout
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal data class VoiceFrame(
    val stage:String,
    val transcript:String="",
    val reply:String="",
    val test:Boolean=false,
    val error:Boolean=false,
    val choosing:Boolean=false,
    val areas:List<NamedTarget> = emptyList(),
    val showAreas:Boolean=false,
    val selectedArea:String?=null
)

internal interface VoiceSurface {
    fun show(frame:VoiceFrame)
    fun hide()
}

internal class HaPhoneVoiceSurface(private val host:FrameLayout,private val retry:()->Unit):VoiceSurface{
    private val c=host.context
    private val wm=c.getSystemService(WindowManager::class.java)
    private var root:LinearLayout?=null
    private var stageView:TextView?=null
    private var transcriptLabel:TextView?=null
    private var transcriptView:TextView?=null
    private var replyLabel:TextView?=null
    private var replyView:TextView?=null
    private var roomList:LinearLayout?=null
    private var areaViews=emptyMap<String,TextView>()
    private var renderedAreas=emptyList<NamedTarget>()
    private var lastHighlight:String?=null
    private var wide=false
    private fun dp(n:Int)=(n*c.resources.displayMetrics.density).roundToInt()
    private fun bg(color:Int,radius:Int)=GradientDrawable().apply{setColor(color);cornerRadius=dp(radius).toFloat()}
    private fun label(text:String,size:Float,color:Int,bold:Boolean=false)=TextView(c).apply{
        this.text=text;textSize=size;setTextColor(color)
        if(bold)setTypeface(Typeface.DEFAULT,Typeface.BOLD)
        setPadding(dp(8),dp(3),dp(8),dp(3))
        maxLines=5;ellipsize=android.text.TextUtils.TruncateAt.END
    }
    private fun create(showAreas:Boolean){
        val panel=LinearLayout(c).apply{
            orientation=LinearLayout.VERTICAL
            setPadding(dp(16),dp(12),dp(16),dp(12))
            background=bg(Color.rgb(18,26,42),20)
            elevation=dp(8).toFloat()
        }
        val available=if(android.os.Build.VERSION.SDK_INT>=30)wm.currentWindowMetrics.bounds.width() else c.resources.displayMetrics.widthPixels
        wide=showAreas&&available>=dp(600)
        val width=minOf(dp(if(wide)900 else 560),(available-dp(32)).coerceAtLeast(dp(160)))
        val content=LinearLayout(c).apply{orientation=if(wide)LinearLayout.HORIZONTAL else LinearLayout.VERTICAL}
        panel.addView(content)
        val left=LinearLayout(c).apply{orientation=LinearLayout.VERTICAL}
        content.addView(left,if(wide)LinearLayout.LayoutParams(0,-2,1.55f) else LinearLayout.LayoutParams(-1,-2))
        val title=label("◉  Home Assistant",14f,Color.rgb(101,203,255),true)
        left.addView(title)
        stageView=label("",16f,Color.rgb(212,224,239),true).also{left.addView(it)}
        transcriptLabel=label("나",12f,Color.rgb(139,210,255),true).also{left.addView(it)}
        transcriptView=label("",21f,Color.WHITE,true).apply{background=bg(Color.rgb(35,64,92),12)}.also{left.addView(it)}
        replyLabel=label("Home Assistant",12f,Color.rgb(158,220,190),true).also{left.addView(it)}
        replyView=label("",20f,Color.WHITE).apply{background=bg(Color.rgb(36,52,66),12)}.also{left.addView(it)}
        if(showAreas){
            val divider=View(c).apply{setBackgroundColor(Color.rgb(51,68,88))}
            content.addView(divider,if(wide)LinearLayout.LayoutParams(dp(1),-1).apply{marginStart=dp(12);marginEnd=dp(12)} else LinearLayout.LayoutParams(-1,dp(1)).apply{topMargin=dp(8);bottomMargin=dp(5)})
            val right=LinearLayout(c).apply{orientation=LinearLayout.VERTICAL}
            content.addView(right,if(wide)LinearLayout.LayoutParams(0,-2,1f) else LinearLayout.LayoutParams(-1,-2))
            right.addView(label("HA 구역",15f,Color.rgb(101,203,255),true))
            roomList=LinearLayout(c).apply{orientation=LinearLayout.VERTICAL}
            right.addView(roomList)
        }
        val lp=FrameLayout.LayoutParams(width,-2,Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply{bottomMargin=dp(24)}
        panel.background=bg(Color.argb(233,18,26,42),20)
        panel.isClickable=true
        panel.setOnClickListener{retry()}
        val scroll=android.widget.ScrollView(c).apply{isFillViewport=false;isVerticalScrollBarEnabled=false;addView(panel)}
        val height=if(android.os.Build.VERSION.SDK_INT>=30)wm.currentWindowMetrics.bounds.height() else c.resources.displayMetrics.heightPixels
        val cap=(height-dp(100)).coerceAtLeast(dp(130))
        panel.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
        if(panel.measuredHeight>cap)lp.height=cap
        root=panel
        host.addView(scroll,lp)
    }
    override fun show(frame:VoiceFrame){
        if(root==null)create(frame.showAreas)
        updateAreas(frame)
        stageView?.text=frame.stage
        stageView?.setTextColor(if(frame.error)Color.rgb(255,174,174) else Color.rgb(212,224,239))
        transcriptView?.text=frame.transcript
        replyView?.maxLines=if(frame.choosing)12 else 5
        replyView?.text=frame.reply
        replyLabel?.text=if(frame.test)"시험 모드" else "Home Assistant"
        val t=if(frame.transcript.isBlank())View.GONE else View.VISIBLE
        val r=if(frame.reply.isBlank())View.GONE else View.VISIBLE
        transcriptLabel?.visibility=t;transcriptView?.visibility=t
        replyLabel?.visibility=r;replyView?.visibility=r
    }
    private fun updateAreas(frame:VoiceFrame){
        val list=roomList?:return
        val areas=frame.areas
        val highlight=frame.selectedArea?:AreaControl.highlight(frame.transcript,areas)
        if(renderedAreas!=areas||list.childCount==0){
            list.removeAllViews()
            val cells=linkedMapOf<String,TextView>()
            val columns=if(wide)2 else 3
            val max=if(wide)16 else 12
            val visible=areas.take(max)
            if(visible.isEmpty())list.addView(label("구역 조회 중 · 연결 확인",12f,Color.rgb(155,174,196)))
            else{
                visible.chunked(columns).forEach{group->
                    val row=LinearLayout(c).apply{orientation=LinearLayout.HORIZONTAL}
                    list.addView(row)
                    group.forEach{area->
                        val cell=label(area.name,if(wide)14f else 12f,Color.rgb(222,232,244),true).apply{
                            maxLines=1;setPadding(dp(5),dp(6),dp(4),dp(6))
                        }
                        row.addView(cell,LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(3)})
                        cells[area.id]=cell
                    }
                    repeat(columns-group.size){row.addView(View(c),LinearLayout.LayoutParams(0,1,1f))}
                }
                if(areas.size>visible.size)list.addView(label("외 "+(areas.size-visible.size)+"개 구역",12f,Color.rgb(155,174,196)))
            }
            areaViews=cells;renderedAreas=areas;lastHighlight=null
        }
        if(lastHighlight!=highlight||highlight!=null){
            areaViews.forEach{(id,cell)->
                val active=id==highlight
                cell.setTextColor(if(active)Color.rgb(101,227,255) else Color.rgb(222,232,244))
                cell.background=if(active)bg(Color.rgb(29,65,88),8).apply{setStroke(dp(1),Color.rgb(101,203,255))} else null
            }
            lastHighlight=highlight
        }
    }
    override fun hide(){
        val view=root;root=null
        roomList=null;areaViews=emptyMap();renderedAreas=emptyList();lastHighlight=null
        stageView=null;transcriptLabel=null;transcriptView=null;replyLabel=null;replyView=null
        if(view!=null)host.removeAllViews()
    }
}
