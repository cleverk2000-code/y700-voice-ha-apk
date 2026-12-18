package local.y700.sensevoice

import android.accessibilityservice.AccessibilityService
import android.os.*
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Optional, explicit lyrics request only; never inspect another app or store screen text. */
class MelonLyricsService:AccessibilityService(){
    companion object{
        @Volatile private var active:MelonLyricsService?=null
        fun available()=active!=null
        fun request(){active?.startRequest()}
        fun cancel(){active?.stopRequest()}
    }
    private val h=Handler(Looper.getMainLooper())
    private var deadline=0L
    private val labels=setOf("가사","가사보기","가사보기버튼","가사열기")
    private val check=object:Runnable{
        override fun run(){
            if(SystemClock.elapsedRealtime()>deadline)return
            val root=rootInActiveWindow
            if(root!=null&&root.packageName?.toString()==MelonController.PACKAGE&&clickLyrics(root)){
                deadline=0L;return
            }
            h.postDelayed(this,300)
        }
    }
    private fun startRequest(){h.post{deadline=SystemClock.elapsedRealtime()+7000;h.removeCallbacks(check);h.post(check)}}
    private fun stopRequest(){h.post{deadline=0L;h.removeCallbacks(check)}}
    override fun onServiceConnected(){active=this}
    override fun onAccessibilityEvent(event:AccessibilityEvent?){}
    override fun onInterrupt(){stopRequest()}
    override fun onDestroy(){if(active===this)active=null;h.removeCallbacksAndMessages(null);super.onDestroy()}
    private fun clickLyrics(root:AccessibilityNodeInfo):Boolean{
        val queue=java.util.ArrayDeque<AccessibilityNodeInfo>();queue.add(root)
        var count=0
        while(queue.isNotEmpty()&&count++<250){
            val node=queue.removeFirst()
            val name=listOf(node.text,node.contentDescription).mapNotNull{it?.toString()?.replace(" ","")}
            if(node.isVisibleToUser&&name.any{it in labels}){
                var target:AccessibilityNodeInfo?=node
                repeat(4){
                    val x=target?:return@repeat
                    if(x.isClickable&&x.isEnabled&&x.performAction(AccessibilityNodeInfo.ACTION_CLICK))return true
                    target=x.parent
                }
            }
            for(i in 0 until node.childCount)node.getChild(i)?.let{queue.add(it)}
        }
        return false
    }
}
