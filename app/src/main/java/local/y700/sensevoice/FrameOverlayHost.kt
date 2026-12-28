package local.y700.sensevoice

import android.content.Context
import android.os.Handler
import android.os.Looper

/** One overlay shared by automatic frame mode and manually opened Fotoo. No activity launch. */
internal object FrameOverlayHost {
    private val main=Handler(Looper.getMainLooper())
    private var frame:Any?=null
    private var accessibility:Any?=null
    private var overlay:FrameInfoOverlay?=null

    fun enabled(c:Context):Boolean {
        val p=prefs(c)
        return FotooOverlayPolicy.enabled(MasterPause.paused(c),
            p.getBoolean("frame_enabled",false),p.getBoolean(FotooOverlayPolicy.DIRECT_KEY,true))
    }

    private fun onMain(action:()->Unit) {
        if(Looper.myLooper()==Looper.getMainLooper())action() else main.post{action()}
    }

    private fun connect(c:Context) {
        if(overlay==null)overlay=FrameInfoOverlay(c.applicationContext){frame!=null}
        if(FrameService.voiceActive())overlay?.suspendForVoice() else overlay?.voiceEnded()
    }

    fun attachFrame(c:Context,owner:Any)=onMain { frame=owner;connect(c) }
    fun attachAccessibility(c:Context,owner:Any)=onMain { accessibility=owner;connect(c) }
    fun detachFrame(owner:Any)=onMain { if(frame===owner)frame=null;releaseIfIdle() }
    fun detachAccessibility(owner:Any)=onMain { if(accessibility===owner)accessibility=null;releaseIfIdle() }
    private fun releaseIfIdle() {
        if(FotooOverlayPolicy.hasOwner(frame!=null,accessibility!=null))return
        overlay?.close()
        overlay=null
    }

    fun refresh()=onMain { overlay?.resume() }
    fun screenOff()=onMain { FrameFade.clear();overlay?.screenOff() }
    fun voiceBegin()=onMain { FrameFade.clear();overlay?.suspendForVoice() }
    fun voiceFinish()=onMain { overlay?.voiceEnded() }
}
