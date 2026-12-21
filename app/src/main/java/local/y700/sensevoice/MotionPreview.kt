package local.y700.sensevoice

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.*
import android.hardware.camera2.*
import android.media.ImageReader
import android.os.*
import android.util.Size
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import java.time.LocalTime
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

@Suppress("DEPRECATION")
internal fun motionDisplayDegrees(c:Context):Int =
    when(c.getSystemService(WindowManager::class.java).defaultDisplay.rotation){
        Surface.ROTATION_90->90;Surface.ROTATION_180->180;Surface.ROTATION_270->270;else->0
    }

internal interface MotionPreviewSink {
    fun accepts(now:Long):Boolean
    fun accept(frame:MotionCameraFrame,liveScore:Int?)
}
internal object MotionPreviewFeed {
    @Volatile var sink:MotionPreviewSink?=null
}

/** Preview only: a bounded worker, two views of the same local frame, no persistence. */
internal class MotionPreview(private val activity:Activity):MotionPreviewSink {
    private val p=prefs(activity)
    private val app=activity.applicationContext
    private val main=Handler(Looper.getMainLooper())
    private val work=Executors.newSingleThreadExecutor()
    private val busy=AtomicBoolean(false)
    @Volatile private var closed=false
    @Volatile private var last=0L
    private var person:PersonPresenceModel?=null // work only
    private var detector:ObjectDetector?=null  // work only; never constructed by MotionService
    private var prior:IntArray?=null
    private var lastMotionFrame=0L
    private var estimatedScore:Int?=null
    private var cameraThread:HandlerThread?=null
    private var cameraHandler:Handler?=null
    private var camera:CameraDevice?=null
    private var reader:ImageReader?=null
    private var session:CameraCaptureSession?=null
    private var dialog:AlertDialog?=null
    private val quietCheck=object:Runnable{
        override fun run(){
            if(closed)return
            if(quiet()||MasterPause.paused(app)){close();return}
            main.postDelayed(this,1000)
        }
    }
    private val motionView=Panel(activity,true)
    private val personView=Panel(activity,false)
    private fun dp(n:Int)=(n*activity.resources.displayMetrics.density+.5f).toInt()
    private val motionText=TextView(activity)
    private val personText=TextView(activity)
    private fun quiet():Boolean {
        val now=LocalTime.now()
        return p.getBoolean(MotionLogic.NIGHT,true)&&MotionLogic.quiet(now.hour*60+now.minute,
            p.getInt(MotionLogic.START,MotionLogic.DEFAULT_START),p.getInt(MotionLogic.END,MotionLogic.DEFAULT_END))
    }
    fun open() {
        val root=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            setPadding(dp(14),dp(4),dp(14),dp(8))
        }
        root.addView(TextView(activity).apply{
            text="왼쪽: 움직임 감지  ·  오른쪽: 사람 감지\n초록 네모는 테스트용 위치 모델입니다. 유지 판단은 250KB 모델 점수로 표시됩니다."
        })
        val row=LinearLayout(activity).apply{orientation=LinearLayout.HORIZONTAL}
        fun place(title:String,panel:Panel,info:TextView){
            val col=LinearLayout(activity).apply{
                orientation=LinearLayout.VERTICAL
                setPadding(dp(3),dp(8),dp(3),0)
                addView(TextView(activity).apply{text=title})
                addView(panel,LinearLayout.LayoutParams(-1,dp(170)))
                addView(info)
            }
            row.addView(col,LinearLayout.LayoutParams(0,-2,1f))
        }
        place("기존 움직임",motionView,motionText)
        place("Google 사람 감지",personView,personText)
        root.addView(row,LinearLayout.LayoutParams(-1,-2))
        dialog=AlertDialog.Builder(activity).setTitle("카메라 감지 테스트")
            .setView(root).setPositiveButton("닫기",null).create().also{
                it.setOnDismissListener{close()};it.show()
            }
        if(quiet()||MasterPause.paused(app)){
            motionText.text="야간 중지 또는 전체 중지 중"
            personText.text="테스트 카메라를 열지 않았습니다."
            return
        }
        motionText.text="카메라 준비 중"
        personText.text="사람 모델은 첫 영상에서 준비합니다"
        main.postDelayed(quietCheck,1000)
        if(MotionService.running)MotionPreviewFeed.sink=this else openLocal()
    }
    override fun accepts(now:Long)=!closed&&now-last>=300L&&!busy.get()
    override fun accept(frame:MotionCameraFrame,liveScore:Int?){
        if(closed||!busy.compareAndSet(false,true))return
        last=frame.capturedAt
        try{work.execute{
            var bitmap:Bitmap?=null
            try{
                if(closed)return@execute
                val photo=frame.bitmap()
                bitmap=photo
                val rawSensitivity=p.getInt(MotionLogic.SENSITIVITY,MotionLogic.DEFAULT_SENSITIVITY)
                val wait=p.getInt(MotionLogic.INTERVAL,MotionLogic.DEFAULT_INTERVAL).coerceIn(200,2000)
                if(liveScore==null&&(lastMotionFrame==0L||frame.capturedAt-lastMotionFrame>=wait)){
                    val grid=IntArray(32*24){i->
                        val x=(i%32*frame.width/32+frame.width/64).coerceAtMost(frame.width-1)
                        val y=(i/32*frame.height/24+frame.height/48).coerceAtMost(frame.height-1)
                        frame.luma[y*frame.width+x].toInt() and 255
                    }
                    val old=prior
                    estimatedScore=if(old!=null&&(frame.capturedAt-lastMotionFrame)<=(wait*3L).coerceAtLeast(2000L))
                        (MotionLogic.score(old,grid,rawSensitivity)*100).toInt() else null
                    prior=grid;lastMotionFrame=frame.capturedAt
                }
                val effectiveScore=liveScore?:estimatedScore
                val hit=effectiveScore!=null&&effectiveScore/100.0>=MotionLogic.cutoff(rawSensitivity)
                val value=runCatching{
                    val engine=person?:PersonPresenceModel(app).also{person=it};engine.score(frame)
                }.getOrNull()
                val boxes=runCatching{
                    val engine=detector?:ObjectDetector.createFromOptions(app,
                        ObjectDetector.ObjectDetectorOptions.builder()
                            .setBaseOptions(BaseOptions.builder().setModelAssetPath("motion/preview-efficientdet.tflite").build())
                            .setRunningMode(RunningMode.IMAGE).setMaxResults(5)
                            .setCategoryAllowlist(listOf("person")).setScoreThreshold(.50f).build()).also{detector=it}
                    // MPImage owns and recycles its bitmap. The two live panels
                    // retain the original until a newer frame replaces it.
                    val input=photo.copy(Bitmap.Config.ARGB_8888,false)?:error("Preview bitmap copy failed")
                    BitmapImageBuilder(input).build().use{ image ->
                        engine.detect(image).detections().map{RectF(it.boundingBox())}
                    }
                }.getOrNull()
                val gridTurn=frame.rotation==90||frame.rotation==270
                main.post{
                    if(closed){photo.recycle();return@post}
                    motionView.put(photo,emptyList(),hit,gridTurn)
                    personView.put(photo,boxes.orEmpty(),false,false)
                    motionText.text=effectiveScore?.let{"변화량 ${it}% · "+if(hit)"기준 넘음" else "기준 미만"}?:"비교 프레임 대기"
                    personText.text=(value?.let{
                        (if(it>=PersonPresenceLogic.THRESHOLD)"250KB: 사람 있음" else "250KB: 사람 없음")+
                            " · "+String.format(Locale.US,"%.0f%%",it*100)
                    }?:"250KB 모델 미동작")+"\n"+(boxes?.let{"테스트 네모 ${it.size}개"}?:"테스트 위치 모델 미동작")
                }
                bitmap=null // The main-thread callback owns the image now.
            }catch(_:Exception){main.post{if(!closed)motionText.text="미리보기 처리 실패"}}
            finally{bitmap?.recycle();busy.set(false)}
        }}catch(_:java.util.concurrent.RejectedExecutionException){busy.set(false)}
    }

    /** Take no second camera when the normal motion service already owns it. */
    @Suppress("MissingPermission")
    private fun openLocal(){
        if(activity.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){
            motionText.text="카메라 권한을 허용해 주세요.";return
        }
        val thread=HandlerThread("MotionPreview-camera").apply{start()};cameraThread=thread
        val worker=Handler(thread.looper);cameraHandler=worker
        worker.post{
            if(closed)return@post
            try{
                val mgr=app.getSystemService(CameraManager::class.java)
                val front=!p.getBoolean(MotionLogic.BACK,false)
                val facing=if(front)CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
                val id=mgr.cameraIdList.first{mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING)==facing}
                val props=mgr.getCameraCharacteristics(id)
                val sensor=props.get(CameraCharacteristics.SENSOR_ORIENTATION)?:0
                val size=props.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888)
                    ?.filter{it.width>=64&&it.height>=48}?.minByOrNull{abs(it.width-320)+abs(it.height-240)}?:Size(320,240)
                val source=ImageReader.newInstance(size.width,size.height,ImageFormat.YUV_420_888,2)
                reader=source
                source.setOnImageAvailableListener({src->
                    runCatching {
                        src.acquireLatestImage()?.use { image ->
                            val now=SystemClock.elapsedRealtime()
                            if(!quiet()&&accepts(now)){
                                val rotation=PersonPresenceLogic.uprightRotation(sensor,motionDisplayDegrees(app),front)
                                MotionCameraFrame.read(image,rotation,front,now)?.let{accept(it,null)}
                            }
                        }
                    }
                },worker)
                mgr.openCamera(id,object:CameraDevice.StateCallback(){
                    override fun onOpened(c:CameraDevice){
                        if(closed){c.close();return}
                        camera=c
                        try{c.createCaptureSession(listOf(source.surface),object:CameraCaptureSession.StateCallback(){
                            override fun onConfigured(s:CameraCaptureSession){
                                if(closed){s.close();return}
                                session=s
                                try{s.setRepeatingRequest(c.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply{
                                    addTarget(source.surface)
                                }.build(),null,worker)}catch(_:Exception){message("카메라 미리보기를 시작하지 못했습니다.")}
                            }
                            override fun onConfigureFailed(s:CameraCaptureSession){s.close();message("카메라 설정 실패")}
                        },worker)}catch(_:Exception){message("카메라 설정 실패")}
                    }
                    override fun onDisconnected(c:CameraDevice){c.close();message("카메라 연결이 종료됐습니다.")}
                    override fun onError(c:CameraDevice,error:Int){c.close();message("카메라가 사용 중이거나 열 수 없습니다.")}
                },worker)
            }catch(_:Exception){message("카메라에 연결하지 못했습니다.")}
        }
    }
    private fun message(s:String){main.post{if(!closed)motionText.text=s}}
    fun close(){
        if(closed)return
        closed=true
        if(MotionPreviewFeed.sink===this)MotionPreviewFeed.sink=null
        dialog?.setOnDismissListener(null);dialog?.dismiss();dialog=null
        motionView.clear();personView.clear()
        main.removeCallbacks(quietCheck)
        cameraHandler?.post{
            runCatching{session?.close()}
            runCatching{camera?.close()}
            runCatching{reader?.close()}
            cameraThread?.quitSafely()
        }
        work.execute{detector?.close();person?.close()}
        work.shutdown()
    }

    private class Panel(context:Context,private val grid:Boolean):View(context){
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private var bitmap:Bitmap?=null
        private var boxes=emptyList<RectF>()
        private var hit=false
        private var turn=false
        fun put(value:Bitmap,regions:List<RectF>,threshold:Boolean,turned:Boolean){
            bitmap=value;boxes=regions;hit=threshold;turn=turned;invalidate()
        }
        fun clear(){bitmap=null;boxes=emptyList();invalidate()}
        override fun onDraw(canvas:Canvas){
            super.onDraw(canvas);canvas.drawColor(Color.rgb(14,20,28))
            val b=bitmap?:return
            if(b.isRecycled)return
            val scale=minOf(width.toFloat()/b.width,height.toFloat()/b.height)
            val w=b.width*scale;val h=b.height*scale
            val dx=(width-w)/2;val dy=(height-h)/2
            paint.style=Paint.Style.FILL;paint.color=Color.WHITE
            canvas.drawBitmap(b,null,RectF(dx,dy,dx+w,dy+h),paint)
            paint.style=Paint.Style.STROKE
            if(grid){
                paint.strokeWidth=1f
                paint.color=if(hit)0x90FFB86B.toInt() else 0x805D9FE8.toInt()
                val cols=if(turn)24 else 32;val rows=if(turn)32 else 24
                for(i in 0 until cols)for(j in 0 until rows)
                    canvas.drawCircle(dx+w*(i+.5f)/cols,dy+h*(j+.5f)/rows,1.25f,paint)
            }else{
                paint.color=Color.rgb(68,255,118);paint.strokeWidth=3f
                for(r in boxes)canvas.drawRect(dx+r.left*scale,dy+r.top*scale,dx+r.right*scale,dy+r.bottom*scale,paint)
            }
        }
    }
}
