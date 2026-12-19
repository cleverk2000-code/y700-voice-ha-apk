package local.y700.sensevoice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Connect only through Melon's published Android media-browser interface as this app. */
internal object MelonMediaBrowser {
    private const val ACTION = "android.media.browse.MediaBrowserService"
    class Link internal constructor(val controller:MediaController,private val disconnect:()->Unit):AutoCloseable {
        override fun close(){disconnect()}
    }

    fun open(context:Context,timeout:Long,alive:()->Boolean):Link? {
        if(Looper.myLooper()==Looper.getMainLooper()||!alive())return null
        val app=context.applicationContext
        val pkg=MelonController.PACKAGE
        val services=runCatching{
            app.packageManager.queryIntentServices(Intent(ACTION).setPackage(pkg),0)
                .mapNotNull{it.serviceInfo}
                .filter{it.packageName==pkg&&it.exported&&it.enabled&&
                    (it.permission.isNullOrEmpty()||app.checkSelfPermission(it.permission)==PackageManager.PERMISSION_GRANTED)}
                .map{ComponentName(it.packageName,it.name)}.distinct()
        }.getOrDefault(emptyList())
        val component=services.singleOrNull()?:return null
        val ui=Handler(Looper.getMainLooper())
        val open=AtomicBoolean(true)
        val result=AtomicReference<MediaController?>(null)
        val connected=CountDownLatch(1)
        var browser:MediaBrowser?=null  // Only read or written on the main thread.
        val disconnect:()->Unit={
            if(open.getAndSet(false))ui.post{
                runCatching{browser?.disconnect()}
                browser=null
            }
        }
        ui.post {
            if(!open.get()||!alive()){connected.countDown();return@post}
            val callbacks=object:MediaBrowser.ConnectionCallback(){
                override fun onConnected(){
                    if(open.get()){
                        result.set(runCatching{
                            browser?.sessionToken?.let{MediaController(app,it)}?.takeIf{it.packageName==pkg}
                        }.getOrNull())
                    }
                    connected.countDown()
                }
                override fun onConnectionFailed(){connected.countDown()}
                override fun onConnectionSuspended(){connected.countDown()}
            }
            runCatching{MediaBrowser(app,component,callbacks,null).also{browser=it}.connect()}
                .onFailure{connected.countDown()}
        }
        val end=SystemClock.elapsedRealtime()+timeout.coerceIn(500L,3500L)
        try {
            while(alive()&&SystemClock.elapsedRealtime()<end){
                val left=(end-SystemClock.elapsedRealtime()).coerceAtLeast(0)
                if(connected.await(minOf(120L,left),TimeUnit.MILLISECONDS)){
                    val ctl=result.get()
                    if(ctl!=null&&alive())return Link(ctl,disconnect)
                    break
                }
            }
        } catch(_:InterruptedException){Thread.currentThread().interrupt()}
        disconnect()
        return null
    }
}
