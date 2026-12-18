package local.y700.sensevoice

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/** Track only explicit video sessions started by this assistant. Never intercept the system Home key. */
internal object VideoReturn {
    private val videos=setOf("app.morphe.android.youtube","kids.youtube.morphe","com.google.android.youtube")
    private var fromFrame=false
    private var active=false
    private var seenVideo=false
    private var startedAt=0L
    fun isVideo(pkg:String?)=pkg in videos
    fun framePackage(c:Context)=prefs(c).getString("frame_package",PhotoFrameController.DEFAULT_FRAME)?:PhotoFrameController.DEFAULT_FRAME
    fun foreground(c:Context):String?{
        if(!PhotoFrameController.usageAllowed(c))return null
        return try{
            val now=System.currentTimeMillis()
            val events=c.getSystemService(UsageStatsManager::class.java).queryEvents((now-3600000L).coerceAtLeast(0),now+1)
            val e=UsageEvents.Event()
            var p:String?=null;var cls:String?=null
            while(events.hasNextEvent()){
                events.getNextEvent(e)
                when(e.eventType){
                    UsageEvents.Event.ACTIVITY_RESUMED->{p=e.packageName;cls=e.className}
                    UsageEvents.Event.ACTIVITY_PAUSED,UsageEvents.Event.ACTIVITY_STOPPED->if(p==e.packageName&&cls==e.className){p=null;cls=null}
                }
            }
            p
        }catch(_:Exception){null}
    }
    @Synchronized fun started(origin:String?,frame:String){
        // Searches or new videos within the same video session retain its original source.
        if(!(active&&isVideo(origin))){
            fromFrame=origin==frame
            seenVideo=false
        }
        active=true;startedAt=SystemClock.elapsedRealtime()
    }
    @Synchronized fun inVideoSession()=active
    internal fun shouldReturn(active:Boolean,fromFrame:Boolean,home:Boolean)=active&&fromFrame&&home
    @Synchronized fun stopDestination():Boolean{
        val result=shouldReturn(active,fromFrame,true)
        clear()
        return result
    }
    @Synchronized private fun clear(){active=false;fromFrame=false;seenVideo=false;startedAt=0}
    @Synchronized fun observe(pkg:String?,home:Boolean,ownPackage:String):Boolean{
        if(!active||pkg==null)return false
        if(isVideo(pkg)){seenVideo=true;return false}
        if(!seenVideo){
            if(SystemClock.elapsedRealtime()-startedAt>15000L)clear()
            return false
        }
        if(pkg==ownPackage)return false
        val back=shouldReturn(active,fromFrame,home)
        clear()
        return back
    }
    fun isHome(c:Context,pkg:String?):Boolean{
        if(pkg==null)return false
        return try{
            val i=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            c.packageManager.queryIntentActivities(i,0).any{it.activityInfo.packageName==pkg}
        }catch(_:Exception){false}
    }
    fun goHome(c:Context):Boolean=runCatching{
        c.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
    fun goFrame(c:Context):Boolean=PhotoFrameController.launchIntent(c,framePackage(c))?.let{
        runCatching{c.startActivity(it);true}.getOrDefault(false)
    }?:false
}
