package local.y700.sensevoice
import java.text.Normalizer
import java.io.InputStream
import java.util.Locale
import kotlin.math.max

/** Experimental joint candidate scoring. No song title dictionary. */
internal object JointMusicMatcher {
    private val normCache=HashMap<String,String>()
    private fun norm(s:String)=normCache.getOrPut(s){MelonSearchLogic.norm(s)}
    private var koLex:Map<String,List<String>> = emptyMap()
    fun loadKorean(open:()->InputStream){
        koLex=open().bufferedReader().useLines{lines->lines.mapNotNull{line->
            val a=line.split('\t');if(a.size<2)null else a[0] to a.drop(1)
        }.toMap()}
        require(koLex.size>100000){"Incomplete g2pK lexicon"}
    }
    private val translitCache=HashMap<String,List<String>>()
    private fun wordKo(word:String):List<String>{
        val w=word.lowercase(Locale.ROOT)
        koLex[w]?.let{return it}
        if(w.length in 6..32){
            val cuts=(2..w.length-2).filter{koLex.containsKey(w.substring(0,it))&&koLex.containsKey(w.substring(it))}
            if(cuts.isNotEmpty()){
                return cuts.sortedByDescending{minOf(it,w.length-it)}.take(2).flatMap{i->
                    koLex.getValue(w.substring(0,i)).take(2).flatMap{a->koLex.getValue(w.substring(i)).take(2).map{b->a+b}}
                }.distinct().take(4)
            }
        }
        return listOf(word)
    }
    private fun koreanForms(text:String):List<String> = translitCache.getOrPut(text){
        var variants=listOf("");var last=0
        for(m in Regex("[A-Za-z]+(?:['’][A-Za-z]+)*").findAll(text)){
            val prefix=text.substring(last,m.range.first)
            val options=wordKo(m.value.replace('’','\''))
            variants=variants.flatMap{a->options.map{a+prefix+it}}.distinct().take(6)
            last=m.range.last+1
        }
        variants.map{it+text.substring(last)}.distinct()
    }
    private val soundCache=HashMap<Pair<String,String>,Int>()
    private val aliasCache=HashMap<String,List<String>>()
    private val pairCache=HashMap<Pair<String,String>,Int>()
    private val artistCache=HashMap<Pair<String,String>,Int>()
    private fun phon(a:String,b:String)=soundCache.getOrPut(a to b){MusicPhonetics.score(a,b)}
    private fun aliases(s:String)=aliasCache.getOrPut(s){MelonSearchLogic.benchmarkArtistAliases(s).filter{norm(it).isNotEmpty()}}
    private fun jamo(s:String)=Normalizer.normalize(norm(s),Normalizer.Form.NFD)
    // Weighted optimal string alignment (restricted Damerau-Levenshtein).
    // Similar Korean onset/coda classes and merged vowels are cheaper than unrelated substitutions.
    private val groups=listOf("ᄀᄁᄏ","ᄃᄄᄐ","ᄇᄈᄑ","ᄉᄊ","ᄌᄍᄎ","ᅢᅦ","ᅤᅨ","ᅬᅫᅰ","ᅩᅮ","ᅥᅡ","ᅳᅵ","ᆨᆩᆿ","ᆮᆺᆻᆽᆾᇀᇂ","ᆸᇁ","ᆫᆼ","ᄅᆯ","ᄂᆫ","ᄆᆷ")
    private fun gap(c:Char)=if(c=='ᄋ'||c=='ᅳ')0.42 else if(c in '\u1161'..'\u1175')0.78 else 1.0
    private fun substitution(a:Char,b:Char):Double{
        if(a==b)return 0.0
        if(groups.any{a in it&&b in it})return 0.28
        if(a in '\u1161'..'\u1175'&&b in '\u1161'..'\u1175')return 0.58
        return 1.0
    }
    private fun edit(a:String,b:String):Double{
        if(a==b)return 0.0
        var older=DoubleArray(b.length+1)
        var row=DoubleArray(b.length+1)
        for(j in b.indices)row[j+1]=row[j]+gap(b[j])
        for(i in a.indices){
            val next=DoubleArray(b.length+1);next[0]=row[0]+gap(a[i])
            for(j in b.indices){
                var v=minOf(next[j]+gap(b[j]),row[j+1]+gap(a[i]),row[j]+substitution(a[i],b[j]))
                if(i>0&&j>0&&a[i]==b[j-1]&&a[i-1]==b[j])v=minOf(v,older[j-1]+0.75)
                next[j+1]=v
            }
            older=row;row=next
        }
        return row.last()
    }
    private fun similarity(a:String,b:String):Int{
        if(a.isBlank()||b.isBlank())return 0
        return (100.0*(1-edit(a,b)/maxOf(a.sumOf(::gap),b.sumOf(::gap)))).toInt().coerceIn(0,100)
    }
    private val digits=listOf("영","일","이","삼","사","오","육","칠","팔","구")
    private fun sino(n:Int):String{
        if(n==0)return "영"
        if(n>9999)return n.toString()
        var v=n;val out=StringBuilder()
        for((unit,label) in listOf(1000 to "천",100 to "백",10 to "십",1 to "")){
            val d=v/unit;v%=unit
            if(d>0){if(d!=1||unit==1)out.append(digits[d]);out.append(label)}
        }
        return out.toString()
    }
    private val letters=listOf("에이","비","씨","디","이","에프","지","에이치","아이","제이","케이","엘","엠","엔","오","피","큐","알","에스","티","유","브이","더블유","엑스","와이","제트")
    private val formsCache=HashMap<String,List<String>>()
    private fun forms(raw:String)=formsCache.getOrPut(raw){
        val s=raw.trim();val a=s.replace("%"," 퍼센트 ")
        val digit=Regex("[0-9]+")
        val individual=digit.replace(a){m->m.value.map{digits[it-'0']}.joinToString("")}
        val number=digit.replace(a){m->m.value.toIntOrNull()?.let(::sino)?:m.value}
        val acronym=Regex("(?<![A-Za-z])[A-Z]{2,5}(?![A-Za-z])").replace(individual){m->m.value.map{letters[it-'A']}.joinToString("")}
        listOf(s,individual,number,acronym).distinct().flatMap{listOf(it)+koreanForms(it)}.distinct().take(12)
    }
    private fun compare(x:String,y:String):Int{
        val a=norm(x);val b=norm(y)
        if(a.isEmpty()||b.isEmpty())return 0
        if(a==b)return 100
        if(a.filter{it.isDigit()}!=b.filter{it.isDigit()})return 0
        val ah=a.all{it in '가'..'힣'};val bh=b.all{it in '가'..'힣'}
        if(ah&&bh){
            val p=jamo(a);val q=jamo(b)
            if(maxOf(p.length,q.length)>minOf(p.length,q.length)*2+3)return 0
            val d=edit(p,q)
            return maxOf(similarity(p,q),if(d<=1.0&&minOf(a.length,b.length)>=2)86 else 0)
        }
        if(a.all{it in 'a'..'z'}&&b.all{it in 'a'..'z'})return similarity(a,b)
        // CMU phoneme comparison is a separate backstop for non-dictionary proper names.
        if(maxOf(a.length,b.length)>minOf(a.length,b.length)*5+6)return 0
        return phon(x,y)
    }
    private fun score(a:String,b:String)=pairCache.getOrPut(a to b){
        var best=0
        for(p in forms(a))for(q in forms(b)){
            best=max(best,compare(p,q))
            if(best==100)return@getOrPut 100
        }
        best
    }
    fun artistScore(a:String,b:String)=artistCache.getOrPut(a to b){
        var best=0
        for(p in aliases(a))for(q in aliases(b)){
            best=max(best,score(p,q))
            if(best==100)return@getOrPut 100
        }
        best
    }
    private val device=Regex("전등|조명|난방|보일러|에어컨|선풍기|환기|공청기|공기청정기|가습기|제습기|전기장판|온수매트|온열|가전|텔레비전|티비|TV|라디오|유튜브|후드|온수|수도|스피커|냉방|히터|청소기|가스|창문|커튼|블라인드|거실등|방등|무드등|스탠드|간접등",RegexOption.IGNORE_CASE)
    fun query(input:String):String?{
        val current=MusicRouter.parse(input)
        if(current?.action==MusicAction.SEARCH||current?.action==MusicAction.ARTIST)return current.query.trim().removeSuffix(" 의").trim()
        if(current!=null)return null
        val q=Regex("^(?:멜론(?:에서|으로)?\\s*)?(.+?)\\s*(?:틀어|재생해|재생|들려)\\s*(?:줘요|줘|주세요|요)?[.!?]?$").matchEntire(input.trim())?.groupValues?.get(1)?.trim()?:return null
        if(q.isBlank()||device.containsMatchIn(q.replace(" ",""))||MusicRouter.areaPrefix(q)||q.endsWith("불")||q.endsWith("등"))return null
        return q.takeIf{norm(it).length>=4}
    }
    fun clearRuntimeCaches(){
        normCache.clear();translitCache.clear();soundCache.clear();aliasCache.clear()
        pairCache.clear();artistCache.clear();formsCache.clear();splitCache.clear()
    }
    private val decimalInitials=Regex("(?<![A-Za-z])[A-Z](?:[.\\s]?[A-Z]){1,5}(?![A-Za-z])")
    fun artistDirectoryScore(a:String,b:String):Int{
        fun views(s:String):Set<String>{
            val converted=koreanForms(s).firstOrNull()?:s
            val initials=decimalInitials.replace(s){m->m.value.filter{it in 'A'..'Z'}.map{letters[it-'A']}.joinToString("")}
            return listOf(s,converted,initials).map(::jamo).filter{it.isNotEmpty()}.toSet()
        }
        fun ratio(x:String,y:String):Int {
            if(x==y)return 100
            var row=IntArray(y.length+1)
            for(c in x){
                val next=IntArray(y.length+1)
                for(j in y.indices)next[j+1]=if(c==y[j])row[j]+1 else maxOf(row[j+1],next[j])
                row=next
            }
            return 200*row.last()/(x.length+y.length).coerceAtLeast(1)
        }
        return views(a).maxOfOrNull{x->views(b).maxOfOrNull{y->ratio(x,y)}?:0}?:0
    }
    private val splitCache=HashMap<String,List<Pair<String,String>>>()
    fun splits(raw:String)=splitCache.getOrPut(raw){
        val q=raw.trim();val result=mutableListOf<Pair<String,String>>()
        MelonSearchLogic.qualified(q)?.let{result.add(it.artist to it.title)}
        Regex("^(.+?)의\\s*(.+)$").matchEntire(q)?.let{result.add(it.groupValues[1].trim() to it.groupValues[2].trim())}
        for(i in 1 until minOf(q.length,37)){
            val left=q.substring(0,i).trim().removeSuffix("의").trim()
            val right=q.substring(i).trim().removePrefix("의").trim()
            if(norm(left).length<1||norm(right).isEmpty())continue
            val boundary=q[i-1].isWhitespace()||q[i].isWhitespace()||(q[i-1] in '가'..'힣')!=(q[i] in '가'..'힣')
            if(boundary||((q[i-1] in '가'..'힣')&&(q[i] in '가'..'힣')&&q.none{it.isWhitespace()}))result.add(left to right)
        }
        result.distinct()
    }
    fun artistHint(q:String,a:String)=splits(q).maxOfOrNull{artistScore(it.first,a)}?:0
    fun ranks(q:String,title:String,artist:String):IntArray{
        val explicit=MelonSearchLogic.qualified(q)
        if(norm(q)==norm(title)&&explicit==null)return intArrayOf(100,100,100)
        var balanced=0;var rescue=0;var artistFirst=0
        for((name,spokenTitle) in splits(q)){
            val a=artistScore(name,artist)
            if(a<44)continue
            val t=score(spokenTitle,title)
            if(minOf(a,t)<48||maxOf(a,t)<83)continue
            balanced=max(balanced,(a*0.45+t*0.55).toInt())
            rescue=max(rescue,(minOf(a,t)*0.30+maxOf(a,t)*0.70).toInt())
            artistFirst=max(artistFirst,(a*0.58+t*0.42).toInt())
        }
        if(explicit==null){
            val t=score(q,title)
            if(t>=91){balanced=max(balanced,t-4);rescue=max(rescue,t-4);artistFirst=max(artistFirst,t-4)}
        }
        return intArrayOf(balanced,rescue,artistFirst)
    }
}
