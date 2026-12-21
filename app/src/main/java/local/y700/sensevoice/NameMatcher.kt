package local.y700.sensevoice

import java.text.Normalizer
import java.util.Locale

internal data class NamedTarget(val id:String,val name:String,val domain:String,val aliases:List<String> = emptyList(),val areaId:String?=null,val available:Boolean=true,val originalName:String?=null)
internal data class NameChoice(val target:NamedTarget,val command:String,val score:Int)
internal object NameMatcher {
    private val suffix=Regex("""\s*(?:을|를|은|는|이|가|에|의)?\s*(?:(?:온도(?:를|는)?|밝기(?:를|는)?|풍량(?:을|은)?)\s*)?(?:켜(?:\s*(?:줘|주세요|줘요|라))?|꺼(?:\s*(?:줘|주세요|줘요|라))?|켜기|끄기|틀어(?:\s*(?:줘|주세요))?|열어(?:\s*(?:줘|주세요))?|닫아(?:\s*(?:줘|주세요))?|정지(?:해\s*(?:줘|주세요)?)?|시작(?:해\s*(?:줘|주세요)?)?|(?:[+-]?\d+(?:\.\d+)?\s*(?:도|%|퍼센트)?(?:로|으로)?\s*(?:설정|맞춰|올려|내려)(?:\s*(?:해)?\s*(?:줘|주세요))?)|(?:몇\s*도(?:야|인지)?|상태(?:\s*알려\s*줘)?))\s*[.!?]?$""")
    private val areaTail=Regex("""(?:\s*)(?:의\s*)?(?:불|조명|전등|난방|보일러|공기\s*청정기|환기|팬|창문|온도|습도)$""")
    private val digits=Regex("""\d+""")
    fun norm(s:String)=Normalizer.normalize(s,Normalizer.Form.NFC).lowercase(Locale.ROOT).filterNot{it.isWhitespace()}
    fun similarity(a:String,b:String):Int{
        val x=norm(a);val y=norm(b)
        if(x==y)return 100
        if(x.isEmpty()||y.isEmpty())return 0
        var row=IntArray(y.length+1){it}
        for(i in x.indices){
            val next=IntArray(y.length+1);next[0]=i+1
            for(j in y.indices)next[j+1]=minOf(next[j]+1,row[j+1]+1,row[j]+if(x[i]==y[j])0 else 1)
            row=next
        }
        return (100.0*(1.0-row.last().toDouble()/maxOf(x.length,y.length))).toInt()
    }
    private fun numberKey(s:String)=digits.findAll(s).map{it.value}.toList()
    private fun kind(s:String):String?{
        val n=norm(s)
        return when{
            n.endsWith("난방")||n.endsWith("보일러")||n.endsWith("온도조절기")->"climate"
            n.endsWith("조명")||n.endsWith("전등")||n.endsWith("불")||n.endsWith("무드등")->"light"
            n.endsWith("공기청정기")||n.endsWith("환기")||n.endsWith("팬")||n.endsWith("환풍기")->"fan"
            n.endsWith("창문")||n.endsWith("커튼")||n.endsWith("블라인드")->"cover"
            n.endsWith("콘센트")||n.endsWith("스위치")->"switch"
            else->null
        }
    }
    private fun fuzzyAllowed(spoken:String,name:String,target:NamedTarget):Boolean{
        val a=norm(spoken);val b=norm(name)
        if(minOf(a.length,b.length)<4||numberKey(a)!=numberKey(b))return false
        if(target.domain !in setOf("light","climate","fan","cover","switch","sensor","humidifier","media_player","vacuum","area"))return false
        val k=kind(spoken);val n=kind(name)
        if(target.domain!="area"&&k!=null&&k!=target.domain)return false
        if(k!=null&&n!=null&&k!=n)return false
        return true
    }
    private fun matches(spoken:String,tail:String,targets:List<NamedTarget>,threshold:Int):List<NameChoice>{
        val a=norm(spoken)
        if(a.isBlank())return emptyList()
        val exact=targets.filter{t->(listOf(t.name)+t.aliases).any{norm(it)==a}}
            .map{NameChoice(it,it.name+tail,100)}
        if(exact.isNotEmpty())return exact.distinctBy{it.target.id}
        // If no number was spoken, present every matching numbered sibling. Never change an explicit number.
        if(numberKey(spoken).isEmpty()){
            val numbered=targets.filter{t->t.domain!="area"&&(listOf(t.name)+t.aliases).any{n->n.matches(Regex(".*\\s+\\d+$"))&&norm(n.replace(Regex("\\s+\\d+$"),""))==a}}
                .map{NameChoice(it,it.name+tail,100)}.distinctBy{it.target.id}.sortedBy{it.target.name}
            if(numbered.size>1)return numbered
        }
        return targets.mapNotNull{t->
            val score=(listOf(t.name)+t.aliases).filter{fuzzyAllowed(spoken,it,t)}
                .maxOfOrNull{similarity(spoken,it)}?:0
            // Four-character names require >= 75%; three or fewer must be exact.
            if(score>=threshold.coerceIn(70,95))NameChoice(t,t.name+tail,score) else null
        }.distinctBy{it.target.id}.sortedWith(compareByDescending<NameChoice>{it.score}.thenBy{it.target.name})
    }
    fun splitCommand(text:String):Pair<String,String>?{
        val command=text.trim()
        val match=suffix.find(command)?:return null
        val prefix=command.substring(0,match.range.first).trimEnd()
        if(prefix.isEmpty())return null
        val rest=command.substring(prefix.length).let{if(it.firstOrNull()?.isWhitespace()==true)it else " "+it}
        return prefix to rest
    }
    fun choices(text:String,targets:List<NamedTarget>,threshold:Int):List<NameChoice>{
        val (prefix,rest)=splitCommand(text)?:return emptyList()
        val full=matches(prefix,rest,targets.filter{it.domain!="area"},threshold)
        if(full.any{it.score==100})return full
        val areaMatch=areaTail.find(prefix)
        if(areaMatch!=null&&areaMatch.range.first>0){
            val area=prefix.substring(0,areaMatch.range.first).trimEnd()
            val tail=prefix.substring(area.length).let{if(it.firstOrNull()?.isWhitespace()==true)it else " "+it}+rest
            val areas=matches(area,tail,targets.filter{it.domain=="area"},threshold)
            if(areas.any{it.score==100})return areas
            if(full.isEmpty())return areas
        }
        return full
    }
    fun canonicalReply(reply:String,name:String):String{
        val key=norm(name)
        if(key.isBlank())return reply
        val pattern=key.map{Regex.escape(it.toString())}.joinToString("\\s*")
        val regex=Regex(pattern,RegexOption.IGNORE_CASE)
        return if(regex.containsMatchIn(reply))regex.replace(reply){name} else name+": "+reply
    }
    fun selection(answer:String,choices:List<NameChoice>):Int?{
        val a=norm(answer).trim('.','!','?').removeSuffix("요").removeSuffix("선택해주세요").removeSuffix("선택해줘").removeSuffix("선택").removeSuffix("으로").removeSuffix("번")
        val variants=listOf(setOf("a","에이","첫번째","첫째","1","일","하나","첫"),setOf("b","비","삐","두번째","둘째","2","이","둘"),setOf("c","씨","시","세번째","셋째","3","삼","셋"),setOf("d","디","네번째","넷째","4","사","넷"),setOf("e","이","다섯번째","다섯째","5","오","다섯"))
        val byLetter=choices.indices.filter{it<variants.size&&a in variants[it]}
        if(byLetter.size==1)return byLetter.single()
        if(byLetter.size>1)return null
        val byName=choices.indices.filter{norm(choices[it].target.name)==a}
        return byName.singleOrNull()
    }
}
