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
import kotlin.math.abs
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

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
        internal fun alarmTick(done:()->Unit):Boolean {
            val service=instance?:return false
            return service.worker.post{try{service.evaluate()}finally{done()}}
        }
        internal fun voiceTransition(){
            instance?.let{ service -> service.worker.post{
                service.renewAfterVoice=true
                service.evaluate()
            }}
        }
        internal fun settingsChanged(){instance?.let{
            it.worker.post{it.resetMotion();it.evaluate()}
        }}
    }
    private lateinit var thread:HandlerThread
    private lateinit var worker:Handler
    private val main=Handler(Looper.getMainLooper())
    private lateinit var power:PowerManager
    private lateinit var manager:CameraManager
    private lateinit var alarm:AlarmManager
    private val personWorker=Executors.newSingleThreadExecutor()
    private val personBusy=AtomicBoolean(false)
    private var personModel:PersonPresenceModel?=null // person worker only
    private var lastPersonSample=0L
    private var lastPersonError=0L
    private var presenceRevision=0L
    private var sensorOrientation=0
    private var camera:CameraDevice?=null
    private var session:CameraCaptureSession?=null
    private var reader:ImageReader?=null
    private var opening=false
    private var epoch=0L
    private var selectedBack:Boolean?=null
    private var previous:IntArray?=null
    private var previousAt=0L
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
    private var frameVisible=false
    private var renewAfterVoice=false
    private var missingSince:Long?=null
    private var nextAudit=0L
    private var registered=false
    @Volatile private var closed=false
    private val tick=Runnable{evaluate()}
    private val receiver=object:BroadcastReceiver(){
        override fun onReceive(c:Context,i:Intent){
            if(closed)return
            if(i.action==Intent.ACTION_SCREEN_OFF)FrameFade.clear()
            if(i.action==Intent.ACTION_SCREEN_ON)FrameFade.screenOn(applicationContext)
            worker.post{
                if(i.action==Intent.ACTION_SCREEN_ON||i.action==Intent.ACTION_SCREEN_OFF){
                    frameVisible=false;missingSince=null
                    resetMotion()
                    val settling=if(i.action==Intent.ACTION_SCREEN_OFF)3000L else 1200L
                    warmUntil=maxOf(warmUntil,SystemClock.elapsedRealtime()+settling)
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
        worker.post{
            if(i?.action=="restart"){closeCamera();retryAfter=0;failures=0}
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

    private fun alarmIntent()=PendingIntent.getBroadcast(this,33,Intent(this,MotionScheduleReceiver::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private var alarmAt=0L
    private fun scheduleMorning(){
        val end=prefs(this).getInt(MotionLogic.END,MotionLogic.DEFAULT_END).coerceIn(0,1439)
        val now=ZonedDateTime.now()
        var next=now.toLocalDate().atTime(end/60,end%60).atZone(now.zone)
        if(!next.isAfter(now))next=next.plusDays(1)
        val at=next.toInstant().toEpochMilli()
        if(alarmAt==at)return
        val exact=Build.VERSION.SDK_INT<31||alarm.canScheduleExactAlarms()
        val pending=alarmIntent()
        // Wake the CPU for the schedule, not the display. Use the permission only if already granted.
        val armed=runCatching {
            if(exact)alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pending)
            else alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pending)
        }.recoverCatching{alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pending)}
        if(armed.isSuccess){
            alarmAt=at
            Log.i("Y700Motion","MORNING_ARMED atEpochMs="+at)
        }else recordFault("morning_alarm",armed.exceptionOrNull())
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
        if(!p.getBoolean(MotionLogic.ENABLED,false)||MasterPause.paused(this)){closeCamera();releaseCpu();releaseDisplay();main.post{stopSelf()};return}
        if(quietNow()){
            closeCamera();releaseDisplay();releaseCpu()
            report("야간 중지 · 카메라 해제")
            scheduleMorning()
            worker.postDelayed(tick,15000)
            return
        }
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
        // Music metadata changes never extend the display timeout. Only entry,
        // voice interaction and real motion/person detections renew the hold.
        val interactive=power.isInteractive
        val visible=interactive&&isFrameForeground()&&!getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if(visible){
            missingSince=null
            val hold=p.getInt(MotionLogic.HOLD,MotionLogic.DEFAULT_HOLD).coerceIn(15,300)
            val speaking=FrameService.voiceActive()
            if(!frameVisible||renewAfterVoice||(speaking&&now-lastRenew>=hold*500L)){
                if(!MotionFrameWake.pending()||display?.isHeld!=true||renewAfterVoice)
                    onMotion(now,hold,true)
                renewAfterVoice=false
            }
            frameVisible=true
        }else if(!interactive){
            frameVisible=false
            missingSince=null
        }else{
            val since=missingSince?:now.also{missingSince=it}
            if(now-since>=1500L&&!MotionFrameWake.pending()){
                frameVisible=false
                if(display?.isHeld==true)releaseDisplay()
            }
        }
        if(now>=nextAudit){
            Log.i("Y700Motion","FRAME_CHECK visible="+visible+" camera="+(session!=null)+
                " recent="+(lastFrame>0&&now-lastFrame<5000)+" hold="+(display?.isHeld==true)+
                " person="+personEnabled()+" voice="+FrameService.voiceActive())
            nextAudit=now+15000
        }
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
            sensorOrientation=characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION)?:0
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
            val previewTarget=MotionPreviewFeed.sink
            if(previewTarget?.accepts(now)==true){
                val front=selectedBack!=true
                val rotation=PersonPresenceLogic.uprightRotation(sensorOrientation,motionDisplayDegrees(this),front)
                MotionCameraFrame.read(image,rotation,front,now)?.let{previewTarget.accept(it,scorePercent)}
            }
            if(!personBusy.get()&&now-lastPersonSample>=(if(FrameFade.closing)100L else PersonPresenceLogic.INTERVAL_MS.toLong())&&now>=warmUntil&&
                PersonPresenceLogic.maySample(personEnabled(),power.isInteractive,isFrameForeground(),quietNow())){
                val front=selectedBack!=true
                val rotation=PersonPresenceLogic.uprightRotation(sensorOrientation,motionDisplayDegrees(this),front)
                MotionCameraFrame.read(image,rotation,front,now)?.let{queuePresence(it,token)}
            }
            val interval=p.getInt(MotionLogic.INTERVAL,MotionLogic.DEFAULT_INTERVAL).coerceIn(200,2000)
            if(now-lastSample<(if(FrameFade.closing)100 else interval))return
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
    private fun personEnabled()=prefs(this).getBoolean(PersonPresenceLogic.ENABLED,PersonPresenceLogic.DEFAULT_ENABLED)

    private fun queuePresence(frame:MotionCameraFrame,token:Long){
        if(!personBusy.compareAndSet(false,true))return
        lastPersonSample=frame.capturedAt
        val revision=presenceRevision
        try{personWorker.execute{
            try{
                if(closed)return@execute
                val engine=personModel?:PersonPresenceModel(applicationContext).also{personModel=it}
                val score=engine.score(frame)
                worker.post{
                    val now=SystemClock.elapsedRealtime()
                    if(!closed&&token==epoch&&revision==presenceRevision&&
                        PersonPresenceLogic.mayHold(score,now-frame.capturedAt,personEnabled(),
                            power.isInteractive,isFrameForeground(),quietNow())){
                        onMotion(now,prefs(this).getInt(MotionLogic.HOLD,MotionLogic.DEFAULT_HOLD).coerceIn(15,300),true)
                    }
                }
            }catch(e:Exception){
                worker.post{
                    val now=SystemClock.elapsedRealtime()
                    if(!closed&&(lastPersonError==0L||now-lastPersonError>=60000L)){
                        lastPersonError=now
                        recordFault("person_model",e)
                    }
                }
            }finally{personBusy.set(false)}
        }}catch(_:java.util.concurrent.RejectedExecutionException){personBusy.set(false)}
    }

    @Suppress("DEPRECATION")
    private fun onMotion(now:Long,hold:Int,holdOnly:Boolean=false){
        val p=prefs(this)
        val interactive=power.isInteractive
        val decision=MotionLogic.decide(p.getBoolean(MotionLogic.ENABLED,false)&&!closed&&!MasterPause.paused(this),quietNow(),
            FrameService.voiceActive(),interactive,interactive&&isFrameForeground(),now-lastRenew,now-lastWake)
        if(decision==MotionLogic.Wake.NONE)return
        if(holdOnly&&decision!=MotionLogic.Wake.HOLD_FRAME)return
        if(!holdOnly&&!PersonPresenceLogic.legacyHandlesMotion(personEnabled(),interactive))return
        val wake=decision==MotionLogic.Wake.WAKE_FRAME
        val request=if(wake){
            lastWake=now
            MotionFrameWake.begin()
        }else null
        try{
            releaseDisplay(false)
            if(wake){
                // Install the shade before asking Android to light the LCD.
                val ready=java.util.concurrent.CountDownLatch(1)
                main.post{try{if(!closed)FrameFade.prepare(applicationContext)}finally{ready.countDown()}}
                ready.await(180,java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            val flags=PowerManager.SCREEN_BRIGHT_WAKE_LOCK or (if(wake)PowerManager.ACQUIRE_CAUSES_WAKEUP else 0)
            display=power.newWakeLock(flags,"Slideshow:motion-display").apply{setReferenceCounted(false);acquire(hold*1000L)}
            lastRenew=now
            main.post{if(!closed)FrameFade.renew(applicationContext,hold*1000L)}
            if(request!=null)MotionFrameWake.complete(this,request)
        }catch(e:Exception){
            if(request!=null)MotionFrameWake.cancel(request)
            recordFault("motion_display",e)
            releaseDisplay()
        }
    }
    private fun isFrameForeground():Boolean {
        val target=prefs(this).getString("frame_package",PhotoFrameController.DEFAULT_FRAME)
        return PhotoFrameController.currentFrameForeground(this,target)
    }
    private fun resetMotion(){
        ++presenceRevision;lastPersonSample=0L
        previous=null;previousAt=0L;consecutive=0;lastSample=0L;scorePercent=0
    }
    private fun closeCamera(){
        ++epoch;opening=false;selectedBack=null;resetMotion();lastFrame=0;lastHealthy=0
        try{session?.close()}catch(_:Exception){};session=null
        try{camera?.close()}catch(_:Exception){};camera=null
        try{reader?.close()}catch(_:Exception){};reader=null
    }
    private fun releaseCpu(){try{cpu?.let{if(it.isHeld)it.release()}}catch(_:Exception){};cpu=null}
    private fun releaseDisplay(cancelFade:Boolean=true){
        if(cancelFade)main.post{FrameFade.stopMotion()}
        try{display?.let{if(it.isHeld)it.release()}}catch(_:Exception){};display=null}
    override fun onDestroy(){
        closed=true;running=false;instance=null
        if(registered)try{unregisterReceiver(receiver)}catch(_:Exception){}
        worker.removeCallbacksAndMessages(null)
        personWorker.execute{personModel?.close();personModel=null}
        personWorker.shutdown()
        worker.post{closeCamera();releaseDisplay();releaseCpu();cancelAlarm();thread.quitSafely()}
        status=if(prefs(this).getBoolean(MotionLogic.ENABLED,false))"감시 중단 · 재시작 대기" else "중지";scorePercent=0
        Log.i("Y700Motion","SERVICE_DESTROYED enabled="+prefs(this).getBoolean(MotionLogic.ENABLED,false))
        super.onDestroy()
    }
}
class MotionScheduleReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        val result=goAsync()
        if(!MotionService.alarmTick{result.finish()})result.finish()
    }
}
