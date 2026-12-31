package local.y700.sensevoice

import android.content.*
import android.content.pm.PackageManager
import android.os.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class StereoInput private constructor(private val ctx:Context):ServiceConnection,AutoCloseable {
    private val latch=CountDownLatch(1)
    @Volatile private var remote:IBinder?=null
    private val bytes=ByteArray(3840)
    private val pcm=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    override fun onServiceConnected(name:ComponentName,binder:IBinder){ remote=binder; latch.countDown() }
    override fun onServiceDisconnected(name:ComponentName){ remote=null; latch.countDown() }
    override fun onNullBinding(name:ComponentName)=onServiceDisconnected(name)
    override fun onBindingDied(name:ComponentName)=onServiceDisconnected(name)
    private fun request(code:Int){
        val binder=checkNotNull(remote)
        val data=Parcel.obtain()
        val reply=Parcel.obtain()
        try{
            data.writeInterfaceToken("local.y700.capture.StereoV1")
            check(binder.transact(code,data,reply,0))
            reply.readException()
            if(code==1)reply.readByteArray(bytes)
        }finally{ reply.recycle(); data.recycle() }
    }
    fun read(frame:ShortArray){
        request(1)
        pcm.rewind()
        pcm.get(frame)
    }
    override fun close(){
        runCatching{ request(2) }
        runCatching{ ctx.unbindService(this) }
        bytes.fill(0)
    }
    companion object{
        private const val PKG="local.y700.capture"
        fun open(ctx:Context):StereoInput? {
            if(Build.VERSION.SDK_INT<30 ||
                ctx.packageManager.checkSignatures(ctx.packageName,PKG)!=PackageManager.SIGNATURE_MATCH)return null
            val input=StereoInput(ctx)
            try{
                val target=Intent().setClassName(PKG,PKG+".StereoService")
                check(ctx.bindService(target,input,Context.BIND_AUTO_CREATE or Context.BIND_INCLUDE_CAPABILITIES))
                check(input.latch.await(2,TimeUnit.SECONDS))
                input.request(1)
                return input
            }catch(e:Exception){
                android.util.Log.w("Y700AFE","Stereo service unavailable",e)
                input.close()
                return null
            }
        }
    }
}
