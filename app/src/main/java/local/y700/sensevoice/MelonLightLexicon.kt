package local.y700.sensevoice

import java.io.InputStream
import java.text.Normalizer
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.abs

/** Android implementation of the compact lexicon beam from clean_asr_melon.py. */
internal class MelonLightLexicon(input: InputStream) {
    private data class Entry(val folded: String, val phonetic: String, val word: String,
                             val frequency: Double, val official: Boolean)
    private data class Arc(val word: String, val cost: Double)
    private val buckets=HashMap<Int, MutableList<Entry>>()
    private val exact=HashMap<String,MutableList<Entry>>()
    private val foldedGroups=listOf("ᄀᄁᄏ","ᄃᄄᄐ","ᄇᄈᄑ","ᄉᄊ","ᄌᄍᄎ","ᅢᅦ","ᅤᅨ","ᅬᅫᅰ","ᆨᆩᆿ","ᆮᆺᆻᆽᆾᇀᇂ","ᆸᇁ")
    private val folds=foldedGroups.flatMap{g->g.map{it to g[0]}}.toMap()
    init {
        GZIPInputStream(input).bufferedReader().useLines { lines ->
            lines.forEach { line ->
                val fields=line.split('\t')
                if(fields.size==4 && fields[1].isNotEmpty()){
                    val p=jamo(fields[1])
                    val e=Entry(folded(p),p,fields[0],fields[2].toDoubleOrNull()?:0.0,fields[3]=="1")
                    buckets.getOrPut(fields[1].length){ArrayList()}.add(e)
                    exact.getOrPut(e.folded){ArrayList()}.add(e)
                }
            }
        }
    }

    private fun jamo(s:String)=Normalizer.normalize(MelonSearchLogic.norm(s),Normalizer.Form.NFD)
    private fun folded(s:String)=s.map{folds[it]?:it}.joinToString("")
    private fun osa(a:String,b:String,row0:IntArray,row1:IntArray,row2:IntArray):Int {
        var older=row0;var prev=row1;var current=row2
        for(j in 0..b.length)prev[j]=j
        for(i in 1..a.length){
            current[0]=i
            for(j in 1..b.length){
                var d=minOf(prev[j]+1,current[j-1]+1,prev[j-1]+if(a[i-1]==b[j-1])0 else 1)
                if(i>1&&j>1&&a[i-1]==b[j-2]&&a[i-2]==b[j-1])d=minOf(d,older[j-2]+1)
                current[j]=d
            }
            val tmp=older;older=prev;prev=current;current=tmp
        }
        return prev[b.length]
    }
    private fun ratio(a:String,b:String):Double {
        var row=IntArray(b.length+1)
        for(x in a){
            val next=IntArray(b.length+1)
            for(j in b.indices)next[j+1]=if(x==b[j])row[j]+1 else maxOf(row[j+1],next[j])
            row=next
        }
        return 2.0*row.last()/(a.length+b.length).coerceAtLeast(1)
    }
    private fun arcs(span:String,approx:Boolean,alive:()->Boolean):List<Arc> {
        val p=jamo(span);val key=folded(p);val best=HashMap<String,Double>()
        fun add(e:Entry, similarity:Double) {
            val cost=(1-similarity)*span.length*2.7+(1-ratio(p,e.phonetic))*span.length*.55+.85-.10*e.frequency-
                (if(e.official).16 else 0.0)
            if(cost<(best[e.word]?:Double.POSITIVE_INFINITY))best[e.word]=cost
        }
        exact[key]?.forEach{add(it,1.0)}
        if(approx)for(n in maxOf(1,span.length-1)..span.length+1) {
            val rows=buckets[n]?:continue
            val work=Array(3){IntArray(n*3+1)}
            val cutoff=if(span.length>=3).62 else .76
            val nearest=java.util.PriorityQueue<Pair<Double,Int>>(compareBy<Pair<Double,Int>>{it.first}.thenByDescending{it.second})
            for((i,e) in rows.withIndex()){
                if(i%512==0&&!alive())break
                val max=maxOf(key.length,e.folded.length)
                if(abs(key.length-e.folded.length)>max*(1-cutoff))continue
                val score=1.0-osa(key,e.folded,work[0],work[1],work[2]).toDouble()/max
                if(score>=cutoff){
                    if(nearest.size<24)nearest.add(score to i)
                    else if(score>nearest.peek().first){nearest.remove();nearest.add(score to i)}
                }
            }
            nearest.forEach{(score,i)->add(rows[i],score)}
        }
        return best.entries.sortedWith(compareBy<Map.Entry<String,Double>>{it.value}.thenBy{it.key})
            .take(7).map{Arc(it.key,it.value)}
    }
    fun reverse(text:String,limit:Int,alive:()->Boolean):List<String>{
        val chunks=Regex("[가-힣]+|[A-Za-z0-9']+").findAll(text).take(12).map{it.value}.toList()
        if(chunks.isEmpty())return emptyList()
        val cache=HashMap<Pair<String,Boolean>,List<Arc>>()
        var beam=listOf(Arc("",0.0))
        for(chunk in chunks){
            if(!alive())return emptyList()
            val opts=if(chunk.all{it in '가'..'힣'} && chunk.length<=30){
                val len=chunk.length
                val paths=Array(len+1){ArrayList<Arc>()}
                paths[0].add(Arc("",0.0))
                for(i in chunk.indices)if(paths[i].isNotEmpty()) {
                    if(!alive())return emptyList()
                    for(j in i+1..minOf(len,i+12)){
                        val span=chunk.substring(i,j)
                        val approximate=(i==0&&j==len)||(span.length>=3&&len>=5)
                        val options=cache.getOrPut(span to approximate){arcs(span,approximate,alive)}
                        if(options.isEmpty())continue
                        val merged=paths[j]+paths[i].take(8).flatMap{a->
                            options.take(5).map{b->Arc((a.word+" "+b.word).trim(),a.cost+b.cost+(if(i>0).12 else 0.0))}
                        }
                        paths[j].clear()
                        paths[j].addAll(merged.sortedBy{it.cost}.distinctBy{it.word}.take(10))
                    }
                }
                paths[len].take(8).ifEmpty{listOf(Arc(chunk,2.5))}
            }else listOf(Arc(chunk,0.0))
            beam=beam.flatMap{a->opts.map{b->Arc((a.word+" "+b.word).trim(),a.cost+b.cost)}}.sortedBy{it.cost}.take(12)
        }
        return beam.map{it.word}.filter{MelonSearchLogic.norm(it)!=MelonSearchLogic.norm(text)}.take(limit)
    }
}
