package local.y700.sensevoice

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File
import java.util.Locale

internal interface LocalWakeDetector: AutoCloseable {
    fun detect(pcm:ShortArray):Boolean
    fun reset()
    override fun close()
}

internal class SherpaWakeDetector(context:Context,phrase:String,sensitivity:Int):LocalWakeDetector {
    companion object {
        private const val ROOT="wake-ko"
        fun tokens(context:Context,phrase:String)=context.assets.open("$ROOT/pieces.tsv")
            .bufferedReader(Charsets.UTF_8).use{HangulWakeTokens(it.lineSequence()).encode(phrase)}
    }
    private val processor=run {
        val pieces=requireNotNull(tokens(context,phrase)){"호출어를 한국어 모델에 등록할 수 없습니다."}
        val folder=File(context.noBackupFilesDir,"sherpa-ko-kws-c2430dd").apply{mkdirs()}
        fun model(name:String):String{
            val out=File(folder,name)
            if(!out.isFile||out.length()==0L){
                val temp=File.createTempFile("wake-",null,folder)
                try{
                    context.assets.open("$ROOT/$name").use{input->temp.outputStream().use{input.copyTo(it)}}
                    require(temp.length()>0&&temp.renameTo(out)){"호출어 모델을 저장하지 못했습니다."}
                }finally{temp.delete()}
            }
            return out.path
        }
        val keywords=File(folder,"keyword.txt")
        val cutoff=WakeTuning.sherpaThreshold(sensitivity)
        keywords.writeText(pieces.joinToString(" ")+" :1.0 #"+String.format(Locale.US,"%.3f",cutoff)+" @WAKE\n")
        KeywordSpotter(config=KeywordSpotterConfig(
            featConfig=FeatureConfig(sampleRate=16000,featureDim=80),
            modelConfig=OnlineModelConfig(
                transducer=OnlineTransducerModelConfig(
                    encoder=model("encoder.int8.onnx"),decoder=model("decoder.int8.onnx"),joiner=model("joiner.int8.onnx")
                ),
                tokens=model("tokens.txt"),numThreads=1,provider="cpu"
            ),
            keywordsFile=keywords.path,keywordsScore=1f,keywordsThreshold=cutoff,numTrailingBlanks=1
        ))
    }
    private var stream=try{processor.createStream()}catch(e:Throwable){processor.release();throw e}
    private val buffer=FloatArray(320)
    override fun detect(pcm:ShortArray):Boolean{
        check(pcm.size==buffer.size)
        for(i in pcm.indices)buffer[i]=pcm[i]/32768f
        stream.acceptWaveform(buffer,16000)
        while(processor.isReady(stream)){
            processor.decode(stream)
            if(processor.getResult(stream).keyword.isNotEmpty()){
                reset()
                return true
            }
        }
        return false
    }
    override fun reset(){stream.release();stream=processor.createStream()}
    override fun close(){stream.release();processor.release()}
}
