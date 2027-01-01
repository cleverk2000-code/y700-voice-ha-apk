package local.y700.sensevoice

internal data class Step84(val text:String,val group:HaGroup?=null,val music:MusicCommand?=null,
    val video:YouTubeCommand?=null,val info:InfoQuestion?=null,val temperature:String?=null){
    val rank get()=when{video!=null->4;music!=null->3;info!=null->2;else->1}
}
internal object CompoundCommandSplitter {
    private val end=mapOf("켜" to "켜","꺼" to "꺼","끄" to "꺼","틀" to "틀어","멈추" to "멈춰",
        "줄이" to "줄여","올리" to "높여","높이" to "높여","내리" to "줄여","맞추" to "맞춰",
        "재생하" to "재생해","알려주" to "알려","켜주" to "켜","꺼주" to "꺼","틀어주" to "틀어","열" to "열어","닫" to "닫아")
    private val link=Regex("("+end.keys.joinToString("|")+")(고서?|면서|기\\s*전에)\\s*[,，]?\\s*")
    private val seqLink=Regex("\\s*(?:그리고|그런\\s*다음(?:에)?|그\\s*다음에|한\\s*다음에)\\s*")
    val unsafe=Regex("아니|말고|빼고|제외|하지마|지마|지말|말아|취소|분뒤|시간뒤|예약|도어락|잠금|현관|보안|가스|엘리베이터|비밀번호")
    fun candidate(s:String)=link.containsMatchIn(s)||seqLink.containsMatchIn(s)||
        Regex("이?랑|(?:하고|와|과).*(?:불|조명|전등|켜|꺼)|도\\s*[^ ]+\\s*\\d+도|는데|인데").containsMatchIn(s)
    fun split(s:String):List<String>{
        val seq=seqLink.split(s).map{it.trim()}.filter{it.isNotEmpty()}
        if(seq.size in 2..3)return seq
        val matches=link.findAll(s).toList()
        if(matches.size !in 1..2)return listOf(s)
        var pos=0
        val parts=matches.map{m->
            val a=s.substring(pos,m.range.first).trim()
            pos=m.range.last+1
            a+" "+end.getValue(m.groupValues[1])+"줘"
        }+s.substring(pos).trim()
        if(matches.any{it.groupValues[2].endsWith("전에")})return if(parts.size==2)parts.reversed() else listOf(s)
        return parts
    }
}
internal object KoreanContextResolver {
    val light=Regex("^(.+?)(불|전등|조명)(?:만|을|를|은|는)?(켜|꺼)(?:줘요?|주세요|줄래)?$")
    private val bareLight=Regex("^(.+?)(?:만|을|를|은|는)?(켜|꺼)(?:줘요?|주세요|줄래)?$")
    private val nounSep=Regex("이랑|랑|하고|와|과")
    fun expand(parts:List<String>,rooms:List<String>):List<String>{
        val temp=Regex("^(.+?)([0-9]{2}도)(.+?)([0-9]{2}도)$")
        if(parts.size==1)temp.matchEntire(NameMatcher.norm(parts[0]))?.let{m->
            return listOf(m.groupValues[1]+m.groupValues[2],m.groupValues[3]+m.groupValues[4])
        }
        var room=""
        var power=""
        val result=mutableListOf<String>()
        for(raw in parts){
            var n=NameMatcher.norm(raw).replace("씽크대","싱크대")
            if(power.isNotEmpty()&&n.endsWith("도")&&n.dropLast(1) in rooms)n=n.dropLast(1)+"불"+power+"줘"
            if(!light.matches(n)&&(power.isNotEmpty()||parts.any{light.matches(NameMatcher.norm(it))})&&n.matches(Regex(".+(은|는)(켜|꺼)줘?")))n=n.replace(Regex("(은|는)(켜|꺼)"),"불$2")
            if(room.isNotEmpty()&&Regex("^(온도|난방|[0-9]{2}도)").containsMatchIn(n))n=room+n
            val m=light.matchEntire(n)
            if(m!=null){
                val nouns=m.groupValues[1].split(nounSep).filter{it.isNotEmpty()}
                power=m.groupValues[3]
                room=nouns.singleOrNull()?.takeIf{it in rooms}.orEmpty()
                result.addAll(nouns.map{it+"불"+power+"줘"})
            }else{
                val bare=bareLight.matchEntire(n)
                val bareNouns=bare?.groupValues?.get(1)?.takeIf{nounSep.containsMatchIn(it)}?.split(nounSep)?.filter{it.isNotEmpty()}
                if(bare!=null&&bareNouns!=null&&bareNouns.size in 2..3){
                    power=bare.groupValues[2]
                    room=""
                    result.addAll(bareNouns.map{it+"불"+power+"줘"})
                }else{
                    result.add(if(n!=NameMatcher.norm(raw))n else raw)
                    power="";room=""
                }
            }
        }
        return result
    }
}
internal object ScoredIntentRouter {
    fun choose(s:String,t:List<NamedTarget>,rooms:List<String>):Step84?{
        val n=NameMatcher.norm(s)
        val candidates=mutableListOf<Pair<Int,Step84>>()
        if(KoreanContextResolver.light.matches(n)){
            val p=HaIntent.power(n)?:return null
            val g=HaIntent.group(n,t)?.takeIf{it.ids.isNotEmpty()}?:HaIntent.fixture(n,t)?.singleOrNull()?.target?.takeIf{it.available}?.let{
                HaGroup(it.name,listOf(it.id),setOf(it.id),p.on)
            }?:return null
            if(g.ids.isEmpty()||g.ids.any{!it.startsWith("light.")||it !in g.available})return null
            candidates.add(120 to Step84(s,group=g))
        }
        val temp=Regex("^(.+?)(?:난방|온도)?(?:를)?([0-9]{2})도(?:로)?(?:맞춰|설정해|해)?(?:줘요?|주세요)?$").matchEntire(n)
        if(temp!=null&&temp.groupValues[2].toInt() in 16..30){
            val area=t.singleOrNull{it.domain=="area"&&AreaControl.exact(temp.groupValues[1],it)}?:return null
            val id=area.areaId?:area.id.removePrefix("area:")
            val item=t.singleOrNull{it.domain=="climate"&&it.areaId==id&&it.available}?:return null
            candidates.add(120 to Step84(s,temperature=item.name+" 온도 "+temp.groupValues[2]+"도로 맞춰 줘"))
        }
        YouTubeRouter.parse(s)?.let{candidates.add(110 to Step84(s,video=it))}
        if(!Regex("(불|조명|전등)(켜|꺼)|유튜브").containsMatchIn(n)){
            MusicRouter.parse(s,rooms)?.let{m->
                if(m.action!=MusicAction.FRAME)candidates.add((if(n.contains("멜론")||n.contains("노래"))105 else 80) to Step84(s,music=m))
            }
        }
        InfoQuestionRouter.parse(s){MusicRouter.areaPrefix(it,rooms)}?.let{candidates.add(95 to Step84(s,info=it))}
        val sorted=candidates.sortedByDescending{it.first}
        return sorted.firstOrNull()?.takeIf{sorted.size==1||it.first-sorted[1].first>=10}?.second
    }
}
internal object CompoundCommandPlanner {
    private val mediaDevice=Regex("전등|조명|불|난방|보일러|에어컨|선풍기|환기|공청기|공기청정기|가습기|제습기|티비|TV|유튜브|커튼|블라인드",RegexOption.IGNORE_CASE)
    fun plan(raw:String,targets:List<NamedTarget>,segments:List<String>?=null):List<Step84>?{
        val text=raw.trim().trimEnd('!','.',',','?')
        val n=NameMatcher.norm(text)
        if(n.length>160||CompoundCommandSplitter.unsafe.containsMatchIn(n))return null
        val rooms=targets.filter{it.domain=="area"}.flatMap{listOf(it.name)+it.aliases}.map{NameMatcher.norm(it)}
        val parts=KoreanContextResolver.expand(segments?:CompoundCommandSplitter.split(text),rooms)
        if(parts.size !in 2..3||parts.any{it.isBlank()})return null
        val actions=parts.map{ScoredIntentRouter.choose(it,targets,rooms)?:return null}
        val used=mutableSetOf<String>()
        if(actions.any{step->step.group?.ids?.any{!used.add(it)}==true})return null
        if(actions.count{it.video!=null||it.music?.action in setOf(MusicAction.PLAY,MusicAction.ARTIST,MusicAction.SEARCH,MusicAction.THEME)}>1)return null
        return actions
    }
    fun positiveMedia(s:String,rooms:List<String> = emptyList()):String?{
        val parts=s.split("말고")
        if(parts.size!=2||!Regex("노래|음악|멜론|틀어|재생|들려").containsMatchIn(s)||Regex("불|조명|전등|난방|꺼|켜|열어|잠금").containsMatchIn(s))return null
        val right=parts.last().trim().trimEnd('.','!','?','。')
        val allowed=setOf(MusicAction.ARTIST,MusicAction.SEARCH,MusicAction.THEME)
        if(MusicRouter.parse(right,rooms)?.action in allowed)return right
        val bare=Regex("^(.+?)\\s*(?:틀어|재생해|재생|들려)\\s*(?:줘요?|주세요|요)?$").matchEntire(right)?:return null
        val q=bare.groupValues[1].trim()
        if(q.isBlank()||q.length>40||mediaDevice.containsMatchIn(q)||MusicRouter.areaPrefix(q,rooms))return null
        val normalized="$q 노래 틀어줘"
        return normalized.takeIf{MusicRouter.parse(it,rooms)?.action in allowed}
    }
}
internal object CommandExecutor {
    fun run(steps:List<Step84>,alive:()->Boolean,execute:(Step84)->MusicReply):MusicReply{
        val results=arrayOfNulls<MusicReply>(steps.size)
        for(i in steps.indices){
            if(!alive())break
            results[i]=try{execute(steps[i])}catch(_:Exception){MusicReply("요청을 완료하지 못했습니다.",false)}
        }
        // Retry only failed steps once; never re-execute already succeeded steps.
        for(i in steps.indices){
            if(!alive())break
            if(results[i]?.ok==false){
                results[i]=try{execute(steps[i])}catch(_:Exception){MusicReply("요청을 완료하지 못했습니다.",false)}
            }
        }
        var top=0
        var destination="keep"
        val good=mutableListOf<String>()
        val errors=mutableListOf<String>()
        for(i in steps.indices){
            val result=results[i]?:continue
            if(result.ok){
                if(steps[i].rank>=top){top=steps[i].rank;destination=result.destination}
                good.add(result.text)
            }else errors.add(result.text)
        }
        return MusicReply(errors.ifEmpty{good}.joinToString(" "),errors.isEmpty(),destination)
    }
}