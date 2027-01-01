package local.y700.sensevoice

internal object VoiceUpgrade {
    const val NOISE="command_band_mask_v1"
    const val ECHO="reply_echo_mask_v1"
    const val LIGHTS="ha_light_consensus_v1"

    // Only complete light requests. Keep media, queries, brightness and timers
    // on their existing routes. No inferred room when a fixture is missing.
    private val natural=Regex("""^([가-힣0-9]+?)(?:에서|의)?(설거지하는쪽|설거지하는곳|싱크대|씽크대|식탁|인덕션)?(?:쪽)?(?:조명|전등|불)?(?:만|을|를)?(?:좀)?(밝혀|켜|꺼)(?:줘|줘요|주세요|줄래|줄래요)$""")
    private val specific=Regex("""설거지하는쪽|설거지하는곳|싱크대|씽크대|식탁|인덕션""")
    private val unsafe=Regex("말고|빼고|제외|끄지|켜지|하지마|말아|취소|예약|분뒤|시간뒤|하고|그리고")
    private val ordinary=Regex("""^(.+?)(불|풀|볼|전등|조명)(?:을|를|은|는)?(켜|꺼|켜기|끄기)(?:줘요?|주세요|줄래요?|라)?$""")
    private fun norm(s:String)=NameMatcher.norm(s).trimEnd('.','!','?','。','…')
    fun naturalLight(raw:String,phrase:String):String?{
        val n=norm(raw).removePrefix(norm(phrase))
        if(unsafe.containsMatchIn(n)||(!specific.containsMatchIn(n)&&!n.contains("밝혀")))return null
        val m=natural.matchEntire(n)?:return null
        if(m.groupValues[3]!="밝혀"&&!n.contains("설거지")&&!Regex("불|전등|조명").containsMatchIn(n))return null
        val noun=(m.groupValues[1]+m.groupValues[2]).replace("설거지하는쪽","싱크대")
            .replace("설거지하는곳","싱크대").replace("씽크대","싱크대")
        return noun+" 불 "+if(m.groupValues[3]=="꺼")"꺼 줘" else "켜 줘"
    }

    data class Decision(val plan:HaGroup?=null,val conflict:Boolean=false)
    private fun exact(text:String,targets:List<NamedTarget>):HaGroup?{
        val p=HaIntent.power(text)?:return null
        val room=AreaControl.parse(text)?.area?:return null
        val areas=targets.filter{it.domain=="area"&&AreaControl.exact(room,it)}.distinctBy{it.id}
        if(areas.size==1)return HaIntent.group(text,targets)?.takeIf{it.ids.isNotEmpty()}
        if(areas.isNotEmpty())return null
        val t=HaIntent.fixture(text,targets)?.singleOrNull()?.target?:return null
        return HaGroup(t.name,listOf(t.id),if(t.available)setOf(t.id) else emptySet(),p.on)
    }
    fun decide(first:String,alternatives:List<String>,phrase:String,targets:List<NamedTarget>,strict:Boolean):Decision{
        val m=ordinary.matchEntire(norm(first))?:return Decision(conflict=strict)
        if(unsafe.containsMatchIn(norm(first)))return Decision(conflict=true)
        val typo=m.groupValues[2] in setOf("풀","볼")
        val noun=m.groupValues[1]
        val on=m.groupValues[3].startsWith("켜")
        val goal=exact(noun+" 불 "+(if(on)"켜 줘" else "꺼 줘"),targets)
        if(goal==null){
            if(strict||typo||alternatives.isEmpty()||HaIntent.fixture(first,targets)!=null||
                targets.any{t->(t.aliases+t.name).any{norm(it)==noun}})return Decision(conflict=strict||typo)
            var agreed:HaGroup?=null
            for(alt in alternatives.distinct().take(4)){
                val command=HaIntent.lightCommand(alt,phrase)?:return Decision()
                val other=ordinary.matchEntire(norm(command))?:return Decision()
                if(unsafe.containsMatchIn(norm(alt))||other.groupValues[3].startsWith("켜")!=on)return Decision(conflict=true)
                if(!RecentLight.near(noun,other.groupValues[1]))return Decision()
                val plan=exact(command,targets)?:return Decision()
                if(plan.ids.size!=1||!plan.ids.single().startsWith("light."))return Decision()
                if(agreed!=null&&agreed.ids!=plan.ids)return Decision(conflict=true)
                agreed=plan
            }
            return Decision(agreed)
        }
        if(typo&&targets.any{t->(t.aliases+t.name).any{norm(it)==noun+m.groupValues[2]}})return Decision()
        var votes=0
        for(alt in alternatives.distinct().take(4)){
            val n=norm(alt)
            if(!n.contains("불")&&!n.contains("전등")&&!n.contains("조명")&&!n.contains("밝혀")&&!n.contains("풀")&&!n.contains("볼"))continue
            if(unsafe.containsMatchIn(n)||HaIntent.power(alt)?.on == !on)return Decision(conflict=true)
            val parsed=HaIntent.lightCommand(alt,phrase)?:naturalLight(alt,phrase)?:continue
            val candidate=exact(parsed,targets)?:return Decision(conflict=true)
            if(candidate.on!=on||candidate.ids.toSet()!=goal.ids.toSet())return Decision(conflict=true)
            votes++
        }
        // A valid first hypothesis retains the original dispatch path.
        if(strict||typo&&votes>=2)return Decision(goal)
        return Decision(conflict=typo)
    }
}
