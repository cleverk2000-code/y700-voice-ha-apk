package local.y700.sensevoice

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.os.Build
import android.provider.Settings

/** Separate, opt-in foreground service; no microphone and no extra wake lock. */
class FrameService:Service(){
    companion object{
        @Volatile var running=false
            private set
        @Volatile var status="중지"
            private set
        @Volatile private var controller:PhotoFrameController?=null
        @Volatile private var inVoice=false
        internal fun voiceActive()=inVoice
        @Synchronized internal fun frameForProbe():Boolean { val c=controller?:return false;c.requestFrameForProbe();return true }
        @Synchronized fun voiceBegin(){
            inVoice=true
            FrameOverlayHost.voiceBegin()
            controller?.beginVoice()
        }
        @Synchronized fun voiceDestination(destination:String){controller?.voiceDestination(destination)}
        @Synchronized fun voiceFinish(){
            if(!inVoice)return
            inVoice=false
            FrameOverlayHost.voiceFinish()
            controller?.finishVoice()
        }
        @Synchronized private fun attach(c:PhotoFrameController){
            controller=c
            if(inVoice)c.beginVoice()
        }
        @Synchronized private fun detach(c:PhotoFrameController?){
            if(controller===c)controller=null
        }
    }
    private var frame:PhotoFrameController?=null
    override fun onBind(i:Intent?)=null
    override fun onCreate(){
        super.onCreate()
        NightScreenSchedule.rearm(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("photo_frame","디지털 액자 모드",NotificationManager.IMPORTANCE_LOW))
    }
    private fun note():Notification{
        val open=PendingIntent.getActivity(this,21,Intent(this,DirectVoiceActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop=PendingIntent.getService(this,22,Intent(this,FrameService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this,"photo_frame").setSmallIcon(android.R.drawable.ic_menu_gallery)
            .setContentTitle("Y700 · 디지털 액자").setContentText("화면 켜짐 시 사진 액자 표시")
            .setOngoing(true).setContentIntent(open).addAction(Notification.Action.Builder(null,"액자 중지",stop).build()).build()
    }
    override fun onStartCommand(i:Intent?,flags:Int,startId:Int):Int{
        if(MasterPause.paused(this)){stopSelf();return START_NOT_STICKY}
        if(i?.action=="stop"){
            prefs(this).edit().putBoolean("frame_enabled",false).apply()
            stopSelf();return START_NOT_STICKY
        }
        if(!PhotoFrameController.enabled(this)||!Settings.canDrawOverlays(this)){
            status="중지 · 설정 또는 표시 권한 확인"
            stopSelf();return START_NOT_STICKY
        }
        try{
            if(Build.VERSION.SDK_INT>=34)startForeground(10303,note(),ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(10303,note())
            if(i?.action=="restart"||frame==null){
                detach(frame);frame?.close()
                frame=PhotoFrameController(this).also{it.start();attach(it)}
            }
            running=true;status="대기 중 · 다음 화면 켜짐부터"
        }catch(_:Exception){
            status="액자 서비스 시작 제한 · 앱에서 다시 시작"
            stopSelf();return START_NOT_STICKY
        }
        return START_STICKY
    }
    override fun onDestroy(){
        detach(frame);frame?.close();frame=null;running=false
        if(status.startsWith("대기"))status="중지"
        super.onDestroy()
    }
}
