package local.y700.sensevoice

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.media.ImageReader
import android.os.*
import android.util.Size
import android.util.Log
import java.time.*
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/** Explicitly started from the visible activity. Frames are sampled in memory and never stored. */
class MotionService:Service(){
    companion object{
        @Volatile var running=false
            private set
        @Volatile var status="중지"
            private set
        @Volatile var scorePercent=0
            private set
        @Volatile var lastMotion=0L
            private set
        @Volatile private var instance:MotionService?=null
        internal fun alarmTick(){instance?.let{it.worker.post{it.evaluate()}}}
        internal fun settingsChanged(){instance?.let{
            it.scheduleRevision.incrementAndGet()
            it.worker.post{it.nightOff.reset();it.resetMotion();it.evaluate()}
        }}
    }
    private lateinit var thread:HandlerThread
    private lateinit var worker:Handler
    private val main=Handler(Looper.getMainLooper())
    private lateinit var power:PowerManager
    private lateinit var manager:CameraManager
    private lateinit var alarm:AlarmManager
    private var camera:CameraDevice?=null
    private var session:CameraCaptureSession?=null
    private var reader:ImageReader?=null
    private var opening=false
    private var epoch=0L
    private var selectedBack:Boolean?=null
    private var previous:IntArray?=null
    private var previousAt=0L
    private val nightOff=MotionLogic.NightOffGate()
    private val scheduleRevision=AtomicLong()
    private var nightStatus:String?=null
    private var consecutive=0
    private var lastSample=0L
    private var lastFrame=0L
    private var failures=0
    private var lastHealthy=0L
    private var warmUntil=0L
    private var retryAfter=0L
    private var cpu:PowerManager.WakeLock?=null
    private var display:PowerManager.WakeLock?=null
    private var lastWake=0L
    private var lastRenew=0L
    private var registered=false
    @Volatile private var closed=false
    private val tick=Runnable{evaluate()}
    private val receiver=object:BroadcastReceiver(){
        override fun onReceive(c:Context,i:Intent){
            if(closed)return
            val timeChanged=i.action==Intent.ACTION_TIME_CHANGED||i.action==Intent.ACTION_TIMEZONE_CHANGED
            if(timeChanged)scheduleRevision.incrementAndGet()
            worker.post{
                if(timeChanged)nightOff.reset()
                if(i.action==Intent.ACTION_SCREEN_ON||i.action==Intent.ACTION_SCREEN_OFF){
                    resetMotion()
                    warmUntil=maxOf(warmUntil,SystemClock.elapsedRealtime()+1200L)
                }
                evaluate()
            }
        }
    }
    override fun onBind(i:Intent?)=null
    override fun onCreate(){
        super.onCreate()
        power=getSystemService(PowerManager::class.java)
        manager=getSystemService(CameraManager::class.java)
        alarm=getSystemService(AlarmManager::class.java)
        thread=HandlerThread("Slideshow-motion",Process.THREAD_PRIORITY_BACKGROUND).apply{start()}
        worker=Handler(thread.looper)
        instance=this
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("motion_camera","카메라 움직임 감지",NotificationManager.IMPORTANCE_LOW))
        val filter=IntentFilter().apply{
            addAction(Intent.ACTION_TIME_CHANGED);addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON);addAction(Intent.ACTION_SCREEN_OFF)
        }
        try{
            if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED) else @Suppress("DEPRECATION") registerReceiver(receiver,filter)
            registered=true
        }catch(_:Exception){}
    }
    private fun notification():Notification{
        val open=PendingIntent.getActivity(this,31,Intent(this,DirectVoiceActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop=PendingIntent.getService(this,32,Intent(this,MotionService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this,"motion_camera").setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Slideshow · 움직임 감지").setContentText(status).setOngoing(true)
            .setOnlyAlertOnce(true).setContentIntent(open).addAction(Notification.Action.Builder(null,"중지",stop).build()).build()
    }
    private fun report(s:String){
        if(status==s)return
        status=s
        Log.i("Y700Motion",s)
        prefs(this).edit().putString(MotionLogic.LAST_STATUS,s).apply()
        if(running)try{getSystemService(NotificationManager::class.java).notify(10304,notification())}catch(_:Exception){}
    }
    override fun onStartCommand(i:Intent?,flags:Int,startId:Int):Int{
        if(MasterPause.paused(this)){stopSelf();return START_NOT_STICKY}
        if(i?.action=="stop"||!prefs(this).getBoolean(MotionLogic.ENABLED,false)){
            prefs(this).edit().putBoolean(MotionLogic.ENABLED,false).apply();stopSelf();return START_NOT_STICKY
        }
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){
            report("카메라 권한 필요");stopSelf();return START_NOT_STICKY
        }
        try{
            status="카메라 준비 중"
            if(Build.VERSION.SDK_INT>=34)startForeground(10304,notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
            else startForeground(10304,notification())
            running=true
        }catch(e:Exception){
            recordFault("foreground_start",e)
            report("카메라 시작 제한 · 앱 화면에서 다시 시작")
            stopSelf();return START_NOT_STICKY
        }
        if(i?.action=="restart")scheduleRevision.incrementAndGet()
        worker.post{
            if(i?.action=="restart"){nightOff.reset();closeCamera();retryAfter=0;failures=0}
            if(i==null)Log.i("Y700Motion","SYSTEM_STICKY_RESTART")
            evaluate()
        }
        // Android may restart an already running sticky service. The camera permission
        // gate remains enforced by the OS; a denied restart is recovered on visible UI.
        return START_STICKY
    }
    private fun quietNow(now:ZonedDateTime=ZonedDateTime.now(),p:SharedPreferences=prefs(this))=
        p.getBoolean(MotionLogic.NIGHT,true)&&MotionLogic.quiet(now.hour*60+now.minute,
            p.getInt(MotionLogic.START,MotionLogic.DEFAULT_START),p.getInt(MotionLogic.END,MotionLogic.DEFAULT_END))

    private fun requestScheduledScreenOff(plan:MotionLogic.NightOff,nightStart:Int,nightEnd:Int,zone:ZoneId,revision:Long){
        val p=prefs(this)
        if(scheduleRevision.get()!=revision||p.getString(MotionLogic.LAST_NIGHT_OFF,null)==plan.date)return
        if(!p.edit().putString(MotionLogic.LAST_NIGHT_OFF,plan.date).commit())return
        main.post{
            val now=ZonedDateTime.now()
            val wall=now.toInstant().toEpochMilli()
            if(closed||scheduleRevision.get()!=revision||MasterPause.paused(this)||!p.getBoolean(MotionLogic.ENABLED,false)||
                now.zone!=zone||!quietNow(now,p)||wall !in plan.at..plan.expires||
                p.getInt(MotionLogic.START,MotionLogic.DEFAULT_START)!=nightStart||
                p.getInt(MotionLogic.END,MotionLogic.DEFAULT_END)!=nightEnd)return@post
            val keyguard=getSystemService(KeyguardManager::class.java)
            val result=when{
                !power.isInteractive->"야간 중지 · 화면 꺼짐"
                FrameService.voiceActive()->"야간 중지 · 음성 사용 중 화면 유지"
                keyguard.isKeyguardSecure->"야간 중지 · 보안 잠금으로 화면 유지"
                FotooDateService.requestNightScreenOff()->"야간 중지 · 화면 끄기 요청"
                else->"야간 중지 · 화면 끄기 접근성 필요"
            }
            worker.post{if(!closed&&quietNow()){nightStatus=result;report(result)}}
        }
    }
    private fun alarmIntent()=PendingIntent.getBroadcast(this,33,Intent(this,MotionScheduleReceiver::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private var alarmAt=0L
    private fun scheduleMorning(){
        val end=prefs(this).getInt(MotionLogic.END,MotionLogic.DEFAULT_END).coerceIn(0,1439)
        val now=ZonedDateTime.now()
        var next=now.toLocalDate().atTime(end/60,end%60).atZone(now.zone)
        if(!next.isAfter(now))next=next.plusDays(1)
        val at=next.toInstant().toEpochMilli()
        if(alarmAt==at)return
        alarmAt=at
        try{alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,alarmIntent())}catch(_:Exception){}
    }
    private fun cancelAlarm(){
        if(alarmAt!=0L){alarmAt=0L;try{alarm.cancel(alarmIntent())}catch(_:Exception){}}
    }
    private fun recordFault(where:String,e:Throwable?=null){
        val reason=where+(e?.let{": "+it.javaClass.simpleName}.orEmpty())
        Log.w("Y700Motion",reason,e)
        prefs(this).edit().putString(MotionLogic.LAST_FAULT,reason).apply()
    }
    private fun evaluate(){
        if(closed)return
        try{evaluateOnce()}catch(e:Exception){
            recordFault("evaluate",e)
            fail(epoch,"감시 오류 · 재시도")
            worker.removeCallbacks(tick);worker.postDelayed(tick,1000)
        }
    }
    private fun evaluateOnce(){
        if(closed)return
        worker.removeCallbacks(tick)
        val p=prefs(this)
        if(!p.getBoolean(MotionLogic.ENABLED,false)){closeCamera();releaseCpu();releaseDisplay();main.post{stopSelf()};return}
        val revision=scheduleRevision.get()
        val z=ZonedDateTime.now()
        val wall=z.toInstant().toEpochMilli()
        val start=p.getInt(MotionLogic.START,MotionLogic.DEFAULT_START)
        val end=p.getInt(MotionLogic.END,MotionLogic.DEFAULT_END)
        val plan=nightOff.observe(z,SystemClock.elapsedRealtime(),p.getBoolean(MotionLogic.NIGHT,true),start,end,revision)
        if(quietNow(z,p)){
            closeCamera();releaseDisplay()
            if(plan==null||wall>=plan.at)releaseCpu()
            if(plan!=null&&wall>=plan.at){
                nightOff.finish()
                requestScheduledScreenOff(plan,start,end,z.zone,revision)
            }
            report(nightStatus?:"야간 중지 · 카메라 해제")
            scheduleMorning()
            worker.postDelayed(tick,if(plan!=null&&wall<plan.at)(plan.at-wall).coerceAtLeast(1) else 15000)
            return
        }
        nightStatus=null
        cancelAlarm()
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){
            closeCamera();releaseCpu();releaseDisplay();report("카메라 권한 필요");worker.postDelayed(tick,15000);return
        }
        val back=p.getBoolean(MotionLogic.BACK,false)
        if(selectedBack!=null&&selectedBack!=back){closeCamera();retryAfter=0}
        if(cpu?.isHeld!=true){
            try{cpu=power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Slideshow:motion-cpu").apply{setReferenceCounted(false);acquire()}}catch(_:Exception){}
        }
        val now=SystemClock.elapsedRealtime()
        if(MotionLogic.stalled(now,lastFrame,session!=null))fail(epoch,"프레임 10초 미수신 · 카메라 재연결")
        if(camera==null&&!opening&&now>=retryAfter)openCamera(back)
        if(FrameService.voiceActive()||!FrameService.running||
            (display?.isHeld==true&&power.isInteractive&&SystemClock.elapsedRealtime()-lastWake>4000L&&!isFrameForeground()))releaseDisplay()
        worker.postDelayed(tick,1000)
    }
    @Suppress("MissingPermission")
    private fun openCamera(back:Boolean){
        val token=++epoch;opening=true;selectedBack=back
        try{
            val ids=manager.cameraIdList
            val facing=if(back)CameraCharacteristics.LENS_FACING_BACK else CameraCharacteristics.LENS_FACING_FRONT
            val id=ids.firstOrNull{manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING)==facing}?:error("선택한 카메라 없음")
            val characteristics=manager.getCameraCharacteristics(id)
            val sizes=characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888)?:error("카메라 영상 형식 없음")
            val size=sizes.filter{it.width>=64&&it.height>=48}.minByOrNull{abs(it.width-320)+abs(it.height-240)}?:Size(320,240)
            val input=ImageReader.newInstance(size.width,size.height,ImageFormat.YUV_420_888,2)
            reader=input
            input.setOnImageAvailableListener({r->consume(r,token)},worker)
            manager.openCamera(id,object:CameraDevice.StateCallback(){
                override fun onOpened(c:CameraDevice){
                    if(closed||epoch!=token||quietNow()){c.close();if(epoch==token)closeCamera();return}
                    opening=false;camera=c
                    try{
                        @Suppress("DEPRECATION")
                        c.createCaptureSession(listOf(input.surface),object:CameraCaptureSession.StateCallback(){
                            override fun onConfigured(s:CameraCaptureSession){
                                if(closed||epoch!=token||quietNow()){s.close();if(epoch==token)closeCamera();return}
                                session=s
                                try{
                                    val request=c.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply{
                                        addTarget(input.surface)
                                        val fps=characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                                            ?.filter{it.upper>=5}?.minWithOrNull(compareBy<android.util.Range<Int>>{it.upper}.thenBy{it.lower})
                                        if(fps!=null)set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,fps)
                                    }.build()
                                    s.setRepeatingRequest(request,null,worker)
                                    lastFrame=SystemClock.elapsedRealtime()
                                    lastHealthy=lastFrame
                                    warmUntil=lastFrame+2500L
                                    report("카메라 프레임 대기 중")
                                }catch(_:Exception){fail(token,"카메라 프레임 시작 실패")}
                            }
                            override fun onConfigureFailed(s:CameraCaptureSession){s.close();fail(token,"카메라 초기화 실패")}
                        },worker)
                    }catch(_:Exception){fail(token,"카메라 세션 실패")}
                }
                override fun onDisconnected(c:CameraDevice){runCatching{c.close()};fail(token,"카메라 연결 해제 · 재시도")}
                override fun onError(c:CameraDevice,error:Int){runCatching{c.close()};fail(token,"카메라 사용 불가 · 재시도 ("+error+")")}
            },worker)
        }catch(e:Exception){recordFault("openCamera",e);fail(token,"카메라 사용 불가 · 재시도")}
        worker.postDelayed({if(epoch==token&&(opening||session==null))fail(token,"카메라 응답 지연 · 재시도")},12000)
    }
    private fun fail(token:Long,message:String){
        if(epoch!=token||closed)return
        recordFault(message)
        closeCamera();failures=(failures+1).coerceAtMost(6)
        retryAfter=SystemClock.elapsedRealtime()+(2000L shl (failures-1)).coerceAtMost(60000L)
        report(message)
    }
    private fun consume(r:ImageReader,token:Long){
        if(closed||epoch!=token)return
        val image=try{r.acquireLatestImage()}catch(_:Exception){null}?:return
        try{
            if(quietNow()){
                worker.removeCallbacks(tick);worker.post(tick);return
            }
            val p=prefs(this)
            if(!p.getBoolean(MotionLogic.ENABLED,false))return
            val now=SystemClock.elapsedRealtime()
            lastFrame=now
            if(now-lastHealthy>=30000L)failures=0
            report("움직임 감지 중")
            val interval=p.getInt(MotionLogic.INTERVAL,MotionLogic.DEFAULT_INTERVAL).coerceIn(200,2000)
            if(now-lastSample<interval)return
            lastSample=now
            val plane=image.planes[0];val buffer=plane.buffer
            val sample=IntArray(32*24)
            for(y in 0 until 24)for(x in 0 until 32){
                val px=(x*image.width/32+image.width/64).coerceAtMost(image.width-1)
                val py=(y*image.height/24+image.height/48).coerceAtMost(image.height-1)
                val at=py*plane.rowStride+px*plane.pixelStride
                if(at>=buffer.limit())return
                sample[y*32+x]=buffer.get(at).toInt() and 255
            }
            val old=previous
            val priorAt=previousAt
            previous=sample;previousAt=now
            if(old==null||!MotionLogic.canCompare(priorAt,now,interval,warmUntil)){consecutive=0;scorePercent=0;return}
            val sensitivity=p.getInt(MotionLogic.SENSITIVITY,MotionLogic.DEFAULT_SENSITIVITY).coerceIn(1,100)
            val score=MotionLogic.score(old,sample,sensitivity)
            scorePercent=(score*100).toInt()
            if(score>=MotionLogic.cutoff(sensitivity))consecutive++ else consecutive=0
            val need=p.getInt(MotionLogic.CONFIRM,MotionLogic.DEFAULT_CONFIRM).coerceIn(1,5)
            if(consecutive>=need){
                consecutive=0;lastMotion=System.currentTimeMillis()
                onMotion(now,p.getInt(MotionLogic.HOLD,MotionLogic.DEFAULT_HOLD).coerceIn(15,300))
            }
        }catch(e:Exception){recordFault("consume",e)}finally{runCatching{image.close()}}
    }
    @Suppress("DEPRECATION")
    private fun onMotion(now:Long,hold:Int){
        if(closed||quietNow()||FrameService.voiceActive()||!FrameService.running)return
        val interactive=power.isInteractive
        if(interactive){
            // Also acquire a new bright hold when Fotoo is already visible but the
            // previous hold expired (including the system's pre-timeout dim state).
            if(!isFrameForeground()){releaseDisplay();return}
            if(!MotionLogic.canRefresh(true,true,now-lastRenew,now-lastWake))return
        }else{
            if(!MotionLogic.canRefresh(false,false,now-lastRenew,now-lastWake))return
            lastWake=now
        }
        try{
            releaseDisplay()
            val flags=PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP
            display=power.newWakeLock(flags,"Slideshow:motion-display").apply{setReferenceCounted(false);acquire(hold*1000L)}
            lastRenew=now
            if(!interactive){
                val km=getSystemService(KeyguardManager::class.java)
                if(!km.isKeyguardSecure)main.post{
                    if(!closed&&!quietNow()&&!FrameService.voiceActive())try{
                        startActivity(Intent(this,ScreenWakeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
                    }catch(_:Exception){}
                }
            }
        }catch(_:Exception){releaseDisplay()}
    }
    private fun isFrameForeground():Boolean{
        if(!PhotoFrameController.usageAllowed(this))return false
        return try{
            val now=System.currentTimeMillis()
            val usage=getSystemService(android.app.usage.UsageStatsManager::class.java)
            val events=usage.queryEvents((now-3600000L).coerceAtLeast(0),now+1)
            val e=android.app.usage.UsageEvents.Event();var pkg:String?=null;var cls:String?=null
            while(events.hasNextEvent()){
                events.getNextEvent(e)
                when(e.eventType){
                    android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED->{pkg=e.packageName;cls=e.className}
                    android.app.usage.UsageEvents.Event.ACTIVITY_PAUSED,android.app.usage.UsageEvents.Event.ACTIVITY_STOPPED->if(pkg==e.packageName&&cls==e.className){pkg=null;cls=null}
                }
            }
            pkg!=null&&pkg==prefs(this).getString("frame_package",PhotoFrameController.DEFAULT_FRAME)
        }catch(_:Exception){false}
    }
    private fun resetMotion(){
        previous=null;previousAt=0L;consecutive=0;lastSample=0L;scorePercent=0
    }
    private fun closeCamera(){
        ++epoch;opening=false;selectedBack=null;resetMotion();lastFrame=0;lastHealthy=0
        try{session?.close()}catch(_:Exception){};session=null
        try{camera?.close()}catch(_:Exception){};camera=null
        try{reader?.close()}catch(_:Exception){};reader=null
    }
    private fun releaseCpu(){try{cpu?.let{if(it.isHeld)it.release()}}catch(_:Exception){};cpu=null}
    private fun releaseDisplay(){try{display?.let{if(it.isHeld)it.release()}}catch(_:Exception){};display=null}
    override fun onDestroy(){
        closed=true;running=false;instance=null
        if(registered)try{unregisterReceiver(receiver)}catch(_:Exception){}
        worker.removeCallbacksAndMessages(null)
        worker.post{closeCamera();releaseDisplay();releaseCpu();cancelAlarm();thread.quitSafely()}
        status=if(prefs(this).getBoolean(MotionLogic.ENABLED,false))"감시 중단 · 재시작 대기" else "중지";scorePercent=0
        Log.i("Y700Motion","SERVICE_DESTROYED enabled="+prefs(this).getBoolean(MotionLogic.ENABLED,false))
        super.onDestroy()
    }
}
class MotionScheduleReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){MotionService.alarmTick()}
}
