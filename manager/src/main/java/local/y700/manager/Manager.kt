package local.y700.manager

import android.app.*
import android.content.*
import android.os.*
import android.net.Uri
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
private fun Context.enroll(code:String){
    val (ip,pin,key)=code.trim().split("|").also{require(it.size==3)}
    require(ip.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) && java.net.InetAddress.getByName(ip).isSiteLocalAddress)
    require(pin.matches(Regex("[a-f0-9]{64}"))&&key.matches(Regex("[a-f0-9]{64}")))
    check(pref().edit().putString("ip",ip).putString("pin",pin).putString("key",key).putBoolean("enabled",true).commit())
    startLink()
}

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

private fun Context.checked(file:File):String{
    val pm=packageManager
    val flag=android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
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
                if(!packageManager.canRequestPackageInstalls()){
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:$packageName")))
                }else{
                    val uri=FileProvider.getUriForFile(this,"local.y700.manager.files",file)
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            }.onFailure{Toast.makeText(this,"설치 가능한 새 버전이 없습니다.",Toast.LENGTH_LONG).show()}
        }
        val disconnect=button("연결 해제 및 인증 정보 삭제"){forget()}
        handler.post(object:Runnable{
            override fun run(){
                val on=pref().getBoolean("enabled",false)
                status.text=if(on)Link.state else "연결 해제됨"
                diag.text=runCatching{
                    val s=voice()
                    val power=getSystemService(PowerManager::class.java)
                    val exempt=listOf(APP,"local.y700.capture",packageName).count{power.isIgnoringBatteryOptimizations(it)}
                    "Voice "+s.getString("version")+"   ·   음성 "+(if(s.getBoolean("voice"))"실행 중" else "중지")+
                    "\n민감도 "+s.getInt("sensitivity")+"%   ·   게인 "+s.getInt("gain")+" dB   ·   "+s.getString("speaker")+" / "+s.getInt("rate")+"%"+
                    "\n배터리 최적화 예외 "+exempt+"/3  ·  대기 감시 "+(if(on&&s.optBoolean("wakeWanted"))"사용" else "중지")
                }.getOrDefault("Voice 연결 확인 필요")
                input.visibility=if(on)8 else 0;connect.visibility=input.visibility
                restart.visibility=if(on)0 else 8;disconnect.visibility=restart.visibility
                update.visibility=if(on&&pending().isFile)0 else 8
                handler.postDelayed(this,2500)
            }
        })
    }
}

// Only the enrolled LAN server can use the management channel.
// Update downloads use the normal platform trust store, never the LAN client.
class Link:Service(){
    companion object { @Volatile var state="연결 준비 중" }
    private val worker=Executors.newSingleThreadScheduledExecutor()
    private val updates=Executors.newSingleThreadExecutor()
    @Volatile private var ws:WebSocket?=null
    @Volatile private var closed=false
    @Volatile private var updateState="idle"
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
    private fun notifyState(s:String){
        state=s
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val n=Notification.Builder(this,"link").setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Y700 Manager").setContentText(s).setContentIntent(open).setOngoing(true).build()
        if(!closed)startForeground(709,n)
    }
    override fun onBind(i:Intent?)=null
    override fun onCreate(){
        super.onCreate()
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
    private fun enqueue(task:()->Unit){if(!closed)runCatching{worker.execute{if(!closed)task()}}}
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
    private fun reply(w:WebSocket,q:JSONObject){
        if(closed||!pref().getBoolean("enabled",false))return
        val data=runCatching{
            when(val op=q.getString("op")){
                "status","restart" -> voice(op)
                "set" -> voice("set",q.getString("key"),q.getString("value"))
                "update" -> {
                    check(updateState!="downloading")
                    val version=q.getString("version")
                    updateState="downloading"
                    updates.execute{
                        updateState=runCatching{download(version);"ready"}.getOrDefault("rejected")
                        enqueue{if(updateState=="ready")notifyState("업데이트 준비됨 · 눌러서 설치 승인")}
                    }
                    voice()
                }
                else -> error("unsupported")
            }
        }.getOrElse{JSONObject().put("result","rejected")}
        w.send(data.put("id",q.optString("id")).put("update",updateState).put("reconnects",reconnects)
            .put("manager",packageManager.getPackageInfo(packageName,0).versionName).toString())
    }
    override fun onDestroy(){
        closed=true;getSystemService(NotificationManager::class.java).cancel(710);ws?.cancel();worker.shutdownNow();updates.shutdownNow()
        client?.dispatcher?.cancelAll()
        state="연결 해제됨"
        super.onDestroy()
    }
}
