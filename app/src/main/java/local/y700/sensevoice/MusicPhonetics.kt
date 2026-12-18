package local.y700.sensevoice

import java.io.InputStream
import java.util.Locale
import java.text.Normalizer

/** General English/Korean phoneme comparison, no artist or song title lookup table. */
internal object MusicPhonetics{
    @Volatile private var lexicon:Map<String,List<String>>?=null
    private val cache=object:LinkedHashMap<String,List<List<String>>>(1024,0.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,List<List<String>>>?)=size>1024
    }
    @Synchronized fun load(open:()->InputStream){
        if(lexicon!=null)return
        val map=HashMap<String,MutableList<String>>(160000)
        open().bufferedReader().useLines{lines->lines.forEach{line->
            val clean=line.substringBefore(" #").trim()
            val space=clean.indexOf(' ')
            if(space>0&&!clean.startsWith(";;;")){
                val word=clean.substring(0,space).substringBefore('(').lowercase(Locale.ROOT)
                val pron=clean.substring(space+1).trim()
                if(pron.isNotBlank())map.getOrPut(word){mutableListOf()}.let{if(it.size<3)it.add(pron)}
            }
        }}
        require(map.size>100000){"Incomplete English pronunciation dictionary"}
        lexicon=map
        synchronized(cache){cache.clear()}
    }
    private val onset=listOf("K","K","N","D","D","R","M","B","B","S","S","","J","J","CH","K","T","P","H")
    private val vowel=listOf("A","E","Y A","Y E","U","E","Y U","Y E","O","W A","W E","W E","Y O","V","W U","W E","W I","Y V","X","X I","I")
    private val coda=listOf("","K","K","K S","N","N J","N H","T","L","L K","L M","L B","L S","L T","L P","L H","M","P","P S","S","S","NG","J","CH","K","T","P","H")
    private val vowels=setOf("A","E","I","O","U","V","X")
    private fun add(out:MutableList<String>,s:String){out.addAll(s.split(' ').filter{it.isNotBlank()})}
    private fun korean(s:String):List<String>{
        val out=mutableListOf<String>()
        for(c in s){
            if(c !in '가'..'힣')continue
            val n=c-'가';add(out,onset[n/588]);add(out,vowel[(n%588)/28]);add(out,coda[n%28])
        }
        return out
    }
    private fun arpa(s:String):List<String>{
        val out=mutableListOf<String>()
        for(p in s.split(Regex("\\s+"))){
            val q=p.trimEnd('0','1','2')
            add(out,when(q){
                "AA","AE"->"A";"AH","AX"->"U";"AO","OW"->"O";"AW"->"A V";"AY"->"A I"
                "EH"->"E";"EY"->"E I";"ER"->"U R";"IH","IY"->"I";"OY"->"O I";"UH","UW"->"V"
                "F"->"P";"V"->"B";"G"->"K";"HH"->"H";"JH"->"J";"DH"->"D";"TH"->"T"
                "Z"->"S";"SH","ZH"->"SH";else->q
            })
        }
        return out
    }
    private fun spelling(s:String):List<String>{
        val out=mutableListOf<String>();var i=0
        val rules=listOf("tion" to "SH U N","sion" to "SH U N","tch" to "CH","sch" to "S K","ch" to "CH","sh" to "SH","ph" to "P","th" to "T","ng" to "NG","ck" to "K","qu" to "K W","ee" to "I","ea" to "I","oo" to "V","ai" to "E I","ay" to "E I","ou" to "A V","ow" to "O","oi" to "O I","oy" to "O I")
        while(i<s.length){
            val r=rules.firstOrNull{s.startsWith(it.first,i)}
            if(r!=null){add(out,r.second);i+=r.first.length;continue}
            val c=s[i];val next=s.getOrNull(i+1)
            if(i>0&&s[i-1]==c&&c !in "aeiou"){i++;continue}
            if(c=='e'&&i==s.lastIndex&&i>2){i++;continue}
            add(out,when(c){
                'a'->"A";'e'->"E";'i'->"I";'o'->"O";'u'->"V";'y'->if(i==0)"Y" else "I"
                'b','v'->"B";'p','f'->"P";'c'->if(next!=null&&next in "eiy")"S" else "K";'k','q'->"K"
                'g'->if(next!=null&&next in "eiy")"J" else "K";'d'->"D";'t'->"T";'s','z'->"S"
                'j'->"J";'x'->"K S";'h'->"H";'l'->"L";'r'->"R";'m'->"M";'n'->"N";'w'->"W";else->""
            });i++
        }
        return out
    }
    private fun english(word:String):List<List<String>>{
        val w=word.lowercase(Locale.ROOT).replace("’","'")
        val dict=lexicon
        val actual=dict?.get(w).orEmpty().map(::arpa)
        // Unknown closed compounds (e.g. a new English title) often combine ordinary words.
        // Try dictionary-backed constituent pronunciations before the spelling heuristic.
        val compounds=mutableListOf<List<String>>()
        if(actual.isEmpty()&&dict!=null&&w.length in 6..32&&w.all{it in 'a'..'z'}){
            val splits=(3..w.length-3).filter{i->dict.containsKey(w.substring(0,i))&&dict.containsKey(w.substring(i))}
                .sortedByDescending{i->minOf(i,w.length-i)}
            for(i in splits.take(3)){
                for(left in dict[w.substring(0,i)].orEmpty().take(2)){
                    for(right in dict[w.substring(i)].orEmpty().take(2)){
                        compounds.add(arpa(left)+arpa(right))
                    }
                }
            }
        }
        return (actual+compounds.distinct().take(3)+listOf(spelling(w))).filter{it.isNotEmpty()}.distinct().take(4)
    }
    private fun variants(input:String):List<List<String>>{
        synchronized(cache){cache[input]}?.let{return it}
        val result=computeVariants(input)
        synchronized(cache){cache[input]=result}
        return result
    }
    private fun computeVariants(input:String):List<List<String>>{
        val s=Normalizer.normalize(input,Normalizer.Form.NFKD).replace(Regex("\\p{M}"),"")
        // NFKD decomposes Hangul too; NFC recomposes the syllables before extracting them.
        val text=Normalizer.normalize(s,Normalizer.Form.NFC)
        var all=listOf(emptyList<String>())
        for(m in Regex("[가-힣]+|[A-Za-z]+(?:['’][A-Za-z]+)*|[0-9]+").findAll(text)){
            val v=m.value
            val options=when{
                v.first() in '가'..'힣'->listOf(korean(v))
                v.first().isDigit()->listOf(listOf("#"+v))
                else->english(v)
            }
            if(options.isEmpty())continue
            all=all.flatMap{a->options.map{a+it}}.distinct().take(12)
        }
        return all.filter{it.isNotEmpty()}
    }
    private fun gap(a:String)=when(a){"X"->0.18;"R"->0.40;"W","Y"->0.45;in vowels->0.72;else->1.0}
    private fun sub(a:String,b:String):Double{
        if(a==b)return 0.0
        if(a.startsWith("#")||b.startsWith("#"))return 2.0
        if(a in vowels&&b in vowels){
            if(a=="X"||b=="X")return 0.55
            return if(setOf(a,b) in listOf(setOf("A","U"),setOf("E","I"),setOf("O","V"),setOf("U","O"),setOf("A","E")))0.25 else 0.65
        }
        return if(setOf(a,b) in listOf(setOf("D","T"),setOf("B","P"),setOf("R","L"),setOf("S","SH"),setOf("J","CH"),setOf("S","J"),setOf("N","NG")))0.22 else 1.0
    }
    private fun distance(a:List<String>,b:List<String>):Double{
        var row=DoubleArray(b.size+1)
        for(j in b.indices)row[j+1]=row[j]+gap(b[j])
        for(i in a.indices){
            val next=DoubleArray(b.size+1);next[0]=row[0]+gap(a[i])
            for(j in b.indices){
                val extra=if(a[i]=="I"&&i>0&&a[i-1] in setOf("CH","J","SH","S"))0.30 else gap(a[i])
                val extraB=if(b[j]=="I"&&j>0&&b[j-1] in setOf("CH","J","SH","S"))0.30 else gap(b[j])
                next[j+1]=minOf(row[j+1]+extra,next[j]+extraB,row[j]+sub(a[i],b[j]))
            }
            row=next
        }
        return row.last()
    }
    fun score(a:String,b:String):Int{
        if(a.length>160||b.length>160)return 0
        if(Regex("\\d+").findAll(a).map{it.value}.toList()!=Regex("\\d+").findAll(b).map{it.value}.toList())return 0
        val x=variants(a);val y=variants(b)
        var best=0.0
        for(p in x)for(q in y){
            val weight=maxOf(p.sumOf(::gap),q.sumOf(::gap))
            if(weight<3.0||minOf(p.size,q.size)<3)continue
            val consonantsP=p.count{it !in vowels&&it !in setOf("W","Y","R")}
            val consonantsQ=q.count{it !in vowels&&it !in setOf("W","Y","R")}
            if(minOf(consonantsP,consonantsQ)<2)continue
            val score=(1.0-distance(p,q)/weight).coerceIn(0.0,1.0)
            best=maxOf(best,score)
        }
        return (best*100).toInt()
    }
}
