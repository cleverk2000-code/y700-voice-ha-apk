package local.y700.sensevoice

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.Image
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter

internal data class MotionCameraFrame(val luma:ByteArray,val width:Int,val height:Int,val rotation:Int,
                                      val mirror:Boolean,val capturedAt:Long) {
    fun bitmap():Bitmap {
        val pixels=IntArray(luma.size){i->
            val y=luma[i].toInt() and 255
            (255 shl 24) or (y shl 16) or (y shl 8) or y
        }
        val raw=Bitmap.createBitmap(pixels,width,height,Bitmap.Config.ARGB_8888)
        if(rotation==0&&!mirror)return raw
        val m=Matrix().apply{postRotate(rotation.toFloat());if(mirror)postScale(-1f,1f)}
        return Bitmap.createBitmap(raw,0,0,width,height,m,false).also{if(it!==raw)raw.recycle()}
    }
    companion object {
        fun read(image:Image,rotation:Int,front:Boolean,at:Long):MotionCameraFrame? {
            val w=image.width;val h=image.height
            if(w !in 1..1920||h !in 1..1080)return null
            val p=image.planes[0]
            val src=p.buffer.duplicate()
            val y=ByteArray(w*h)
            if((h-1)*p.rowStride+(w-1)*p.pixelStride>=src.limit())return null
            for(row in 0 until h){
                val offset=row*p.rowStride
                if(p.pixelStride==1){src.position(offset);src.get(y,row*w,w)}
                else for(col in 0 until w)y[row*w+col]=src.get(offset+col*p.pixelStride)
            }
            return MotionCameraFrame(y,w,h,rotation,front,at)
        }
    }
}

/** The production classifier only reads greyscale. No box detector is loaded here. */
internal class PersonPresenceModel(context:Context):AutoCloseable {
    private val model=context.assets.openFd("motion/person-vww.tflite").use { fd ->
        FileInputStream(fd.fileDescriptor).use { stream ->
            stream.channel.map(FileChannel.MapMode.READ_ONLY,fd.startOffset,fd.declaredLength)
        }
    }
    private val interpreter=Interpreter(model,Interpreter.Options().setNumThreads(1))
    private val input=ByteBuffer.allocateDirect(96*96).order(ByteOrder.nativeOrder())
    private val output=ByteBuffer.allocateDirect(2).order(ByteOrder.nativeOrder())
    init {
        try {
            require(interpreter.getInputTensor(0).dataType()==DataType.INT8)
            require(interpreter.getInputTensor(0).shape().contentEquals(intArrayOf(1,96,96,1)))
            require(interpreter.getOutputTensor(0).dataType()==DataType.INT8)
            require(interpreter.getOutputTensor(0).shape().contentEquals(intArrayOf(1,2)))
        } catch(e:Exception){interpreter.close();throw e}
    }
    fun score(frame:MotionCameraFrame):Float {
        input.clear()
        for(y in 0 until 96)for(x in 0 until 96){
            val i=PersonPresenceLogic.grayIndex((x+.5)/96,(y+.5)/96,frame.width,frame.height,frame.rotation)
            input.put(((frame.luma[i].toInt() and 255)-128).toByte())
        }
        input.rewind();output.clear()
        interpreter.run(input,output)
        val person=output.get(1).toInt() // Model label index 1 is person.
        val q=interpreter.getOutputTensor(0).quantizationParams()
        return ((person-q.zeroPoint)*q.scale).coerceIn(0f,1f)
    }
    override fun close(){interpreter.close()}
}
