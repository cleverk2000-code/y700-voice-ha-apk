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
        val encoder=context.assets.open("$ROOT/pieces.tsv").bufferedReader(Charsets.UTF_8)
            .use{HangulWakeTokens(it.lineSequence())}
        val pieces=requireNotNull(encoder.encode(phrase)){"호출어를 한국어 모델에 등록할 수 없습니다."}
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
        val ariya=phrase==WakeTuning.DEFAULT_PHRASE
        val cutoff=WakeTuning.keywordCutoff(phrase,sensitivity)
        val entries=(listOf(pieces)+WakeTuning.variants(phrase).drop(1).mapNotNull{encoder.encode(it)}).distinct()
        keywords.writeText(entries.mapIndexed{index,seq->
            val boost=when{!ariya->"1.0";index==0->"1.15";else->"1.20"}
            val threshold=WakeTuning.variantCutoff(phrase,sensitivity,index>0)
            seq.joinToString(" ")+" :"+boost+" #"+String.format(Locale.US,"%.3f",threshold)+" @WAKE"+index
        }.joinToString("\n",postfix="\n"))
        android.util.Log.i("Y700AFE","KWS_VARIANTS count="+entries.size+" cutoff="+cutoff+
            " long="+WakeTuning.variantCutoff(phrase,sensitivity,entries.size>1))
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
    private val tempo=WakeTempo()
    private var alternate:com.k2fsa.sherpa.onnx.OnlineStream?=null
    private var enabled=true

    private fun endAlternate(){
        val old=alternate
        alternate=null
        old?.release()
    }

    // Reuse the model, never the primary decoder state. Only the canonical
    // keyword can trigger via this path, with its original score threshold.
    private fun tempoHit():Boolean{
        if(!enabled)return false
        try{
            tempo.push(buffer)
            if(!tempo.active()){
                endAlternate()
                return false
            }
            if(tempo.start()){
                endAlternate()
                alternate=processor.createStream()
            }
            val other=alternate ?: return false
            // Bound catch-up work after opening a 960 ms history window.
            repeat(3){
                val frame=tempo.poll() ?: return false
                other.acceptWaveform(frame,16000)
                while(processor.isReady(other)){
                    processor.decode(other)
                    val keyword=processor.getResult(other).keyword
                    if(keyword=="WAKE0"){
                        android.util.Log.i("Y700AFE","KWS_TEMPO_HIT")
                        return true
                    }
                    if(keyword.isNotEmpty()){
                        endAlternate()
                        tempo.reset()
                        return false
                    }
                }
            }
        }catch(e:RuntimeException){
            enabled=false
            runCatching{endAlternate()}
            android.util.Log.w("Y700AFE","Tempo stream disabled: "+e.javaClass.simpleName)
        }
        return false
    }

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
        if(!tempoHit())return false
        reset()
        return true
    }
    override fun reset(){
        tempo.reset()
        endAlternate()
        stream.release()
        stream=processor.createStream()
    }
    override fun close(){endAlternate();stream.release();processor.release()}
}
