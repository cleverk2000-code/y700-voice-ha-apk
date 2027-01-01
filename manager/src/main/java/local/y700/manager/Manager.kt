package local.y700.manager

import android.app.*
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.*
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.*
import android.net.Uri
import android.provider.Settings
import android.widget.*
import android.graphics.Color
import androidx.core.content.FileProvider
import java.io.File
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.*
import javax.net.ssl.*
import okhttp3.*
import org.json.JSONObject

private const val APP="local.y700.googlevoice"
private const val SIGNER="5a65d5e44d55932b3ac6b7827c9546dd71abe47ca090b10a8a3a468ec5a1bcda"
private const val ACTION_INSTALL_STATUS="local.y700.manager.INSTALL_STATUS"
private fun ByteArray.sha()=MessageDigest.getInstance("SHA-256").digest(this).joinToString(""){"%02x".format(it)}
private fun Context.pref()=getSharedPreferences("link",0)
private fun Context.startLink()=startForegroundService(Intent(this,Link::class.java))
private fun Context.forget(){
    pref().edit().clear().commit()
    stopService(Intent(this,Link::class.java))
    pending().delete()
}
private fun Context.pending()=File(cacheDir,"update/voice.apk")
private fun Context.voice(method:String="status",key:String="",value:String=""):JSONObject {
    val result=checkNotNull(contentResolver.call(Uri.parse("content://local.y700.googlevoice.manager"),method,key,
        Bundle().apply{putString("value",value)}))
    return JSONObject().also{out->result.keySet().forEach{out.put(it,result.get(it))}}
}
private fun Context.isDeviceOwner():Boolean=
    runCatching{getSystemService(DevicePolicyManager::class.java).isDeviceOwnerApp(packageName)}.getOrDefault(false)
private fun Context.hasSecureSettings():Boolean=
    checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)==PackageManager.PERMISSION_GRANTED
private fun Context.installerMatches():Boolean=runCatching{
    if(Build.VERSION.SDK_INT>=30) packageManager.getInstallSourceInfo(APP).installingPackageName==packageName
    else @Suppress("DEPRECATION") packageManager.getInstallerPackageName(APP)==packageName
}.getOrDefault(false)
private fun Context.installMode():String=
    ManagerUpdateLogic.installMode(isDeviceOwner(),Build.VERSION.SDK_INT,installerMatches())
private fun Context.enroll(code:String){
    val (ip,pin,key)=code.trim().split("|").also{require(it.size==3)}
    require(ip.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) && java.net.InetAddress.getByName(ip).isSiteLocalAddress)
    require(pin.matches(Regex("[a-f0-9]{64}"))&&key.matches(Regex("[a-f0-9]{64}")))
    check(pref().edit().putString("ip",ip).putString("pin",pin).putString("key",key).putBoolean("enabled",true).commit())
    startLink()
}

private object FotooAccessGuard {
    private const val KEY_WAS_ENABLED="fotoo_was_enabled"
    private const val KEY_WAS_GLOBAL="fotoo_was_global"

    fun isEnabled(c:Context):Boolean=runCatching{
        ManagerUpdateLogic.hasAccessibilityComponent(
            Settings.Secure.getString(c.contentResolver,Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        )
    }.getOrDefault(false)

    fun captureBeforeUpdate(c:Context){
        runCatching{
            val enabled=isEnabled(c)
            val global=Settings.Secure.getString(c.contentResolver,Settings.Secure.ACCESSIBILITY_ENABLED)=="1"
            c.pref().edit().putBoolean(KEY_WAS_ENABLED,enabled).putBoolean(KEY_WAS_GLOBAL,global).commit()
        }
    }

    /** Restore FotooDateService only if it was enabled before our update and WRITE_SECURE_SETTINGS is granted. */
    fun restoreAfterUpdate(c:Context,forceIfAllowed:Boolean=false):String{
        val p=c.pref()
        val wanted=forceIfAllowed||p.getBoolean(KEY_WAS_ENABLED,false)
        if(!wanted)return "not_needed"
        if(!c.hasSecureSettings())return "no_permission"
        val comp=ComponentName.unflattenFromString(ManagerUpdateLogic.FOTOO_COMPONENT)?:return "invalid"
        if(runCatching{c.packageManager.getServiceInfo(comp,0)}.isFailure)return "missing_service"
        return runCatching{
            val current=Settings.Secure.getString(c.contentResolver,Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            val merged=ManagerUpdateLogic.mergeAccessibilityService(current)
            if(merged!=null){
                check(Settings.Secure.putString(c.contentResolver,Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,merged))
            }
            val restoreGlobal=forceIfAllowed||p.getBoolean(KEY_WAS_GLOBAL,false)
            if(restoreGlobal&&Settings.Secure.getString(c.contentResolver,Settings.Secure.ACCESSIBILITY_ENABLED)!="1"){
                Settings.Secure.putString(c.contentResolver,Settings.Secure.ACCESSIBILITY_ENABLED,"1")
            }
            if(isEnabled(c)){
                p.edit().remove(KEY_WAS_ENABLED).remove(KEY_WAS_GLOBAL).apply()
                if(merged!=null)"restored" else "already_active"
            }else "failed"
        }.getOrElse{"error"}
    }
}

class AdminReceiver : DeviceAdminReceiver()

class Enroll:Activity(){
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        if(!pref().contains("key"))runCatching{enroll(intent.getStringExtra("code").orEmpty())}
        finish()
    }
}
class Boot:BroadcastReceiver(){
    override fun onReceive(c:Context,i:Intent){
        if(c.pref().getBoolean("enabled",false))runCatching{
            if(i.action==Intent.ACTION_BOOT_COMPLETED)c.pref().edit().putBoolean("afterBoot",true).apply()
            c.startLink()
        }
    }
}

class InstallReceiver:BroadcastReceiver(){
    override fun onReceive(c:Context,intent:Intent){
        if(intent.action!=ACTION_INSTALL_STATUS)return
        val status=intent.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE)
        val interactive=intent.getBooleanExtra("interactive",false)
        when(status){
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm=if(Build.VERSION.SDK_INT>=33) intent.getParcelableExtra(Intent.EXTRA_INTENT,Intent::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                if(interactive&&confirm!=null){
                    runCatching{c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}
                }else{
                    Link.onInstallNeedsUser(c.applicationContext)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                c.pending().delete()
                Link.onInstallSuccess(c.applicationContext)
            }
            else -> {
                Link.onInstallFailed(c.applicationContext,status)
            }
        }
    }
}

private fun Context.checked(file:File):String{
    val pm=packageManager
    val flag=PackageManager.GET_SIGNING_CERTIFICATES
    val installed=pm.getPackageInfo(APP,flag)
    val candidate=requireNotNull(pm.getPackageArchiveInfo(file.path,flag))
    for(info in listOf(installed,candidate)){
        require(info.packageName==APP)
        require(info.signingInfo!!.apkContentsSigners.single().toByteArray().sha()==SIGNER)
    }
    require(candidate.longVersionCode>installed.longVersionCode)
    return requireNotNull(candidate.versionName)
}
private fun Context.download(version:String){
    require(version.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){2}")))
    val url="https://github.com/cleverk2000-code/y700-voice-ha-apk/releases/download/google-v$version/Y700-GoogleVoice-$version.apk"
    val target=pending()
    target.parentFile!!.mkdirs()
    val tmp=File.createTempFile("voice",".apk",target.parentFile)
    try{
        OkHttpClient.Builder().followSslRedirects(false).callTimeout(3,TimeUnit.MINUTES).build()
            .newCall(Request.Builder().url(url).build()).execute().use{res->
                check(res.isSuccessful)
                res.body!!.byteStream().use{input->tmp.outputStream().use{out->
                    val buf=ByteArray(65536)
                    var total=0
                    while(true){
                        val n=input.read(buf)
                        if(n<0)break
                        total+=n
                        require(total<=128*1024*1024)
                        out.write(buf,0,n)
                    }
                }}
            }
        check(checked(tmp)==version && pref().getBoolean("enabled",false))
        check(tmp.renameTo(target))
    }finally{tmp.delete()}
}

private fun Context.commitPackageInstall(file:File,interactive:Boolean):String{
    val version=checked(file)
    FotooAccessGuard.captureBeforeUpdate(this)
    val installer=packageManager.packageInstaller
    val params=PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply{
        setAppPackageName(APP)
        setSize(file.length())
        if(Build.VERSION.SDK_INT>=31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        if(Build.VERSION.SDK_INT>=34) setRequestUpdateOwnership(true)
    }
    val sessionId=installer.createSession(params)
    try{
        installer.openSession(sessionId).use{session->
            file.inputStream().use{input->
                session.openWrite("base.apk",0,file.length()).use{out->
                    input.copyTo(out,65536)
                    session.fsync(out)
                }
            }
            val callback=Intent(this,InstallReceiver::class.java).setAction(ACTION_INSTALL_STATUS)
                .putExtra("interactive",interactive)
            val flags=PendingIntent.FLAG_UPDATE_CURRENT or if(Build.VERSION.SDK_INT>=31) PendingIntent.FLAG_MUTABLE else 0
            val sender=PendingIntent.getBroadcast(this,sessionId,callback,flags).intentSender
            session.commit(sender)
        }
    }catch(e:Exception){
        runCatching{installer.abandonSession(sessionId)}
        throw e
    }
    return version
}

class MainActivity:Activity(){
    private val handler=Handler(Looper.getMainLooper())
    override fun onDestroy(){handler.removeCallbacksAndMessages(null);super.onDestroy()}
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        val body=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(48,100,48,90);setBackgroundColor(Color.rgb(12,19,30))}
        setContentView(ScrollView(this).apply{addView(body)})
        fun label(s:String,size:Float=17f)=TextView(this).apply{
            text=s;textSize=size;setTextColor(Color.rgb(191,222,248));setPadding(8,16,8,16);body.addView(this)
        }
        fun button(s:String,click:()->Unit)=Button(this).apply{text=s;setOnClickListener{click()};body.addView(this)}
        label("Y700 Manager",28f)
        val status=label("")
        val diag=label("")
        val input=EditText(this).apply{hint="HA에서 발급한 연결 코드";inputType=129;setSingleLine(true);body.addView(this)}
        val connect=button("연결"){
            runCatching{enroll(input.text.toString());input.text.clear()}.onFailure{input.error="연결 코드를 확인하세요"}
        }
        val restart=button("관리 연결 다시 시도"){startLink()}
        val update=button("Voice 업데이트 검토 및 설치"){
            runCatching{
                val file=pending()
                val version=checked(file)
                if(!isDeviceOwner()&&!packageManager.canRequestPackageInstalls()){
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:$packageName")))
                }else{
                    Link.markInteractiveInstall()
                    Toast.makeText(this,"Voice $version 설치를 준비합니다.",Toast.LENGTH_SHORT).show()
                    Thread({
                        val ok=runCatching{commitPackageInstall(file,interactive=true);true}.getOrDefault(false)
                        if(!ok){
                            handler.post{
                                runCatching{
                                    val uri=FileProvider.getUriForFile(this,"local.y700.manager.files",file)
                                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                                }.onFailure{Toast.makeText(this,"설치 화면을 열지 못했습니다.",Toast.LENGTH_LONG).show()}
                            }
                        }
                    },"y700-manager-install").start()
                }
            }.onFailure{Toast.makeText(this,"설치 가능한 새 버전이 없습니다.",Toast.LENGTH_LONG).show()}
        }
        val clearOwner=button("Device Owner 해제"){
            AlertDialog.Builder(this)
                .setTitle("Device Owner 해제")
                .setMessage("무인 기기 관리(Device Owner) 권한을 해제할까요? 해제 후에는 ADB 없는 자동 설치가 제한됩니다.")
                .setNegativeButton("취소",null)
                .setPositiveButton("해제"){_,_->
                    runCatching{
                        @Suppress("DEPRECATION")
                        getSystemService(DevicePolicyManager::class.java).clearDeviceOwnerApp(packageName)
                        Toast.makeText(this,"Device Owner를 해제했습니다.",Toast.LENGTH_LONG).show()
                    }.onFailure{Toast.makeText(this,"Device Owner 해제에 실패했습니다.",Toast.LENGTH_LONG).show()}
                }.show()
        }
        val disconnect=button("연결 해제 및 인증 정보 삭제"){forget()}
        handler.post(object:Runnable{
            override fun run(){
                val on=pref().getBoolean("enabled",false)
                val owner=isDeviceOwner()
                val secure=hasSecureSettings()
                val modeLabel=when(installMode()){
                    "device_owner" -> "Device Owner (완전 무인)"
                    "store_silent" -> "스토어 무인 (설치자 일치)"
                    else -> "수동 승인 필요"
                }
                status.text=if(on)Link.state else "연결 해제됨"
                diag.text=runCatching{
                    val s=voice()
                    val power=getSystemService(PowerManager::class.java)
                    val exempt=listOf(APP,"local.y700.capture",packageName).count{power.isIgnoringBatteryOptimizations(it)}
                    "Voice "+s.getString("version")+"   ·   음성 "+(if(s.getBoolean("voice"))"실행 중" else "중지")+
                    "\n민감도 "+s.getInt("sensitivity")+"%   ·   게인 "+s.getInt("gain")+" dB   ·   "+s.getString("speaker")+" / "+s.getInt("rate")+"%"+
                    "\n배터리 최적화 예외 "+exempt+"/3  ·  대기 감시 "+(if(on&&s.optBoolean("wakeWanted"))"사용" else "중지")+
                    "\n설치 모드: "+modeLabel+"  ·  접근성 자동복구: "+(if(secure)"허용" else "미허용")+
                    "\nFotoo 접근성: "+(if(FotooAccessGuard.isEnabled(this@MainActivity))"활성" else "비활성")+"  ·  설치 상태: "+Link.installResult
                }.getOrDefault("Voice 연결 확인 필요")
                input.visibility=if(on)8 else 0;connect.visibility=input.visibility
                restart.visibility=if(on)0 else 8;disconnect.visibility=restart.visibility
                update.visibility=if(on&&pending().isFile)0 else 8
                clearOwner.visibility=if(owner)0 else 8
                handler.postDelayed(this,2500)
            }
        })
    }
}

// Only the enrolled LAN server can use the management channel.
// Update downloads use the normal platform trust store, never the LAN client.
class Link:Service(){
    companion object {
        @Volatile var state="연결 준비 중"
        @Volatile var installResult="idle"
        @Volatile var fotooRestore="idle"
        @Volatile private var activeInstance:Link?=null
        private val postInstall=Executors.newSingleThreadScheduledExecutor()

        internal fun markInteractiveInstall(){
            installResult="installing"
            activeInstance?.let{it.updateState="installing"}
        }

        internal fun onInstallNeedsUser(c:Context){
            installResult="needs_user"
            activeInstance?.let{svc->
                svc.updateState="ready"
                svc.enqueue{svc.notifyState("업데이트 준비됨 · 눌러서 설치 승인")}
            }
        }

        internal fun onInstallFailed(c:Context,status:Int){
            installResult="failed:$status"
            activeInstance?.let{svc->
                svc.updateState=if(c.pending().isFile)"ready" else "rejected"
                svc.enqueue{svc.notifyState("업데이트 실패 ($status) · 수동 확인 필요")}
            }
        }

        internal fun onInstallSuccess(c:Context){
            installResult="installed"
            activeInstance?.let{svc->
                svc.updateState="idle"
                svc.enqueue{svc.notifyState("Voice 업데이트 완료 · 복구 확인 중")}
            }
            postInstall.schedule({
                val restored=FotooAccessGuard.restoreAfterUpdate(c)
                fotooRestore=restored
                android.util.Log.i("Y700Manager","Post-install Fotoo accessibility="+restored)
                runCatching{c.voice("ensure","resume")}
                activeInstance?.let{svc->svc.enqueue{svc.notifyState("HA 연결됨")}}
            },2500,TimeUnit.MILLISECONDS)
        }
    }
    private val worker=Executors.newSingleThreadScheduledExecutor()
    private val updates=Executors.newSingleThreadExecutor()
    @Volatile private var ws:WebSocket?=null
    @Volatile private var closed=false
    @Volatile internal var updateState="idle"
    private var backoff=1
    private var retry:ScheduledFuture<*>?=null
    private var client:OkHttpClient?=null
    private var reconnects=0
    private var misses=0
    private var nextTry=0L
    private var attempts=0
    private var prompted=false
    private fun prompt(on:Boolean){
        if(prompted==on)return
        val nm=getSystemService(NotificationManager::class.java)
        if(!on){nm.cancel(710);prompted=false;return}
        val open=packageManager.getLaunchIntentForPackage(APP)?:return
        val action=PendingIntent.getActivity(this,10,open,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(710,Notification.Builder(this,"link").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Y700 음성 대기 복구").setContentText("음성 호출을 재개하려면 누르세요.")
            .setContentIntent(action).setAutoCancel(true).build())
        prompted=true
    }
    // Local only, independent of the network. Never restart merely because an
    // audio frame counter stalls during speech, music, trials or a model reload.
    private fun monitor(){
        if(closed||!pref().getBoolean("enabled",false)||!getSystemService(UserManager::class.java).isUserUnlocked)return
        val info=packageManager.getApplicationInfo(APP,0)
        if(!info.enabled || (info.flags and android.content.pm.ApplicationInfo.FLAG_STOPPED)!=0)return
        val state=voice()
        if(!state.optBoolean("wakeWanted")||state.optBoolean("voice")||state.optBoolean("paused")){
            if(misses>0)android.util.Log.i("Y700Standby","Monitor cleared voice="+state.optBoolean("voice"))
            misses=0;attempts=0;nextTry=0L;prompt(false)
            if(pref().getBoolean("afterBoot",false))pref().edit().remove("afterBoot").apply()
            return
        }
        val now=SystemClock.elapsedRealtime()
        if(++misses<2||now<nextTry||closed||!pref().getBoolean("enabled",false))return
        if(attempts>=4){prompt(true);return}
        val boot=pref().getBoolean("afterBoot",false)
        nextTry=now+when(attempts){0->30000L;1->60000L;else->180000L}
        attempts++
        val result=voice("ensure",if(boot)"boot" else "resume").optString("result")
        android.util.Log.i("Y700Standby","Missing listener recovery="+result)
        if(result=="needs_user"||attempts>1)prompt(true)
    }
    internal fun notifyState(s:String){
        state=s
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val n=Notification.Builder(this,"link").setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Y700 Manager").setContentText(s).setContentIntent(open).setOngoing(true).build()
        if(!closed)startForeground(709,n)
    }
    override fun onBind(i:Intent?)=null
    override fun onCreate(){
        super.onCreate()
        activeInstance=this
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("link","HA 연결",NotificationManager.IMPORTANCE_LOW))
        notifyState("연결 준비 중")
        getSystemService(NotificationManager::class.java).cancel(710)
        worker.scheduleWithFixedDelay({
            runCatching{monitor()}.onFailure{android.util.Log.w("Y700Standby","Monitor "+it.javaClass.simpleName)}
        },12,20,TimeUnit.SECONDS)
    }
    override fun onStartCommand(i:Intent?,flags:Int,id:Int):Int{
        if(!pref().getBoolean("enabled",false)){stopSelf();return START_NOT_STICKY}
        worker.execute{
            retry?.cancel(false)
            ws?.cancel();ws=null
            client?.connectionPool?.evictAll()
            client=null
            connect()
        }
        return START_STICKY
    }
    internal fun enqueue(task:()->Unit){if(!closed)runCatching{worker.execute{if(!closed)task()}}}
    private fun lost(){
        ws=null
        if(closed || !pref().getBoolean("enabled",false))return
        notifyState("연결 복구 중")
        retry=worker.schedule({connect()},backoff.toLong(),TimeUnit.SECONDS)
        backoff=(backoff*2).coerceAtMost(30)
        reconnects++
    }
    private fun connect(){
        if(closed||!pref().getBoolean("enabled",false))return
        try{
            val ip=pref().getString("ip",null)!!
            val pin=pref().getString("pin",null)!!
            val key=pref().getString("key",null)!!
            if(client==null){
                val trust=object:X509TrustManager{
                    override fun getAcceptedIssuers()=emptyArray<X509Certificate>()
                    override fun checkClientTrusted(chain:Array<X509Certificate>,type:String){throw java.security.cert.CertificateException()}
                    override fun checkServerTrusted(chain:Array<X509Certificate>,type:String){
                        val cert=chain.first()
                        cert.checkValidity()
                        if(cert.encoded.sha()!=pin)throw java.security.cert.CertificateException()
                    }
                }
                val tls=SSLContext.getInstance("TLS").apply{init(null,arrayOf<TrustManager>(trust),null)}
                client=OkHttpClient.Builder().sslSocketFactory(tls.socketFactory,trust)
                    .hostnameVerifier{host,session->host==ip&&session.peerCertificates.first().encoded.sha()==pin}
                    .followRedirects(false).followSslRedirects(false).pingInterval(15,TimeUnit.SECONDS)
                    .connectTimeout(7,TimeUnit.SECONDS).readTimeout(10,TimeUnit.SECONDS).build()
            }
            val req=Request.Builder().url("wss://$ip:18765/manager").header("Authorization","Bearer $key").build()
            ws=client!!.newWebSocket(req,object:WebSocketListener(){
                override fun onOpen(w:WebSocket,r:Response)=enqueue{
                    if(ws===w){backoff=1;notifyState("HA 연결됨");reply(w,JSONObject().put("op","status"))}
                }
                override fun onFailure(w:WebSocket,t:Throwable,r:Response?)=enqueue{if(ws===w)lost()}
                override fun onClosing(w:WebSocket,code:Int,reason:String){w.close(1000,null)}
                override fun onClosed(w:WebSocket,code:Int,reason:String)=enqueue{if(ws===w)lost()}
                override fun onMessage(w:WebSocket,text:String)=enqueue{
                    if(ws===w&&text.length<=1024)runCatching{reply(w,JSONObject(text))}
                }
            })
        }catch(_:Exception){lost()}
    }
    private fun triggerSilentInstall(){
        val file=pending()
        check(file.isFile)
        updateState="installing"
        installResult="installing"
        enqueue{notifyState("Voice 업데이트 자동 설치 중")}
        commitPackageInstall(file,interactive=false)
    }
    private fun reply(w:WebSocket,q:JSONObject){
        if(closed||!pref().getBoolean("enabled",false))return
        val data=runCatching{
            when(val op=q.getString("op")){
                "status","restart" -> voice(op)
                "set" -> voice("set",q.getString("key"),q.getString("value"))
                "restore_fotoo" -> {
                    fotooRestore=FotooAccessGuard.restoreAfterUpdate(this,forceIfAllowed=true)
                    voice().put("fotooRestore",fotooRestore)
                }
                "install_now" -> {
                    check(updateState!="downloading"&&updateState!="installing"&&pending().isFile)
                    updates.execute{
                        runCatching{triggerSilentInstall()}.onFailure{
                            installResult="failed:commit"
                            updateState="ready"
                            enqueue{notifyState("업데이트 준비됨 · 눌러서 설치 승인")}
                        }
                    }
                    voice()
                }
                "update" -> {
                    check(updateState!="downloading"&&updateState!="installing")
                    val version=q.getString("version")
                    updateState="downloading"
                    installResult="downloading"
                    updates.execute{
                        val ok=runCatching{download(version);true}.getOrDefault(false)
                        if(!ok){
                            updateState="rejected"
                            installResult="rejected"
                        }else if(ManagerUpdateLogic.shouldAutoCommit(isDeviceOwner(),Build.VERSION.SDK_INT,installerMatches())){
                            runCatching{triggerSilentInstall()}.onFailure{
                                updateState="ready"
                                installResult="staged"
                                enqueue{notifyState("업데이트 준비됨 · 눌러서 설치 승인")}
                            }
                        }else{
                            updateState="ready"
                            installResult="staged"
                            enqueue{notifyState("업데이트 준비됨 · 눌러서 설치 승인")}
                        }
                    }
                    voice()
                }
                else -> error("unsupported")
            }
        }.getOrElse{JSONObject().put("result","rejected")}
        w.send(data.put("id",q.optString("id")).put("update",updateState).put("reconnects",reconnects)
            .put("manager",packageManager.getPackageInfo(packageName,0).versionName)
            .put("deviceOwner",isDeviceOwner())
            .put("secureSettings",hasSecureSettings())
            .put("installerMatches",installerMatches())
            .put("installMode",installMode())
            .put("installResult",installResult)
            .put("fotooAccessibility",FotooAccessGuard.isEnabled(this))
            .put("fotooRestore",fotooRestore)
            .toString())
    }
    override fun onDestroy(){
        if(activeInstance===this)activeInstance=null
        closed=true;getSystemService(NotificationManager::class.java).cancel(710);ws?.cancel();worker.shutdownNow();updates.shutdownNow()
        client?.dispatcher?.cancelAll()
        state="연결 해제됨"
        super.onDestroy()
    }
}
