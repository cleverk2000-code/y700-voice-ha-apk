package local.y700.sensevoice

internal data class AreaLightCommand(val area:String,val turnOn:Boolean)
internal object AreaControl{
    private val command=Regex("""^(.+?)(?:의)?(?:전체|모든)?(?:전등|조명|불)(?:을|를|은|는)?(?:전부|모두|다|전체)?(켜|꺼|켜기|끄기)(?:줘|주세요|줘요|라)?$""")
    fun parse(text:String):AreaLightCommand?{
        val m=command.matchEntire(NameMatcher.norm(text).trimEnd('.','!','?','。'))?:return null
        val area=m.groupValues[1].removeSuffix("의").removeSuffix("전체").removeSuffix("모든")
        if(area.isBlank()||area in setOf("모든","전체","집","우리집","집안"))return null
        return AreaLightCommand(area,m.groupValues[2] in setOf("켜","켜기"))
    }
    fun exact(spoken:String,area:NamedTarget)=(listOf(area.name)+area.aliases).any{NameMatcher.norm(it)==NameMatcher.norm(spoken)}
    fun candidates(spoken:String,targets:List<NamedTarget>,threshold:Int):List<NamedTarget>{
        val areas=targets.filter{it.domain=="area"}
        val n=NameMatcher.norm(spoken)
        val exact=areas.filter{exact(n,it)}.distinctBy{it.id}
        if(exact.isNotEmpty())return exact
        if(n.length<4||n.any{it.isDigit()})return emptyList()
        return areas.mapNotNull{a->
            val score=(listOf(a.name)+a.aliases).filter{
                val x=NameMatcher.norm(it)
                x.length>=4&&kotlin.math.abs(x.length-n.length)<=1&&!x.contains(n)&&!n.contains(x)&&x.none{c->c.isDigit()}
            }.maxOfOrNull{NameMatcher.similarity(n,it)}?:0
            if(score>=threshold.coerceIn(80,95))a to score else null
        }.sortedByDescending{it.second}.map{it.first}.distinctBy{it.id}
    }
    fun lights(area:NamedTarget,targets:List<NamedTarget>)=targets.filter{
        it.domain=="light"&&!HaIntent.isIndicatorLight(it)&&it.available&&it.areaId!=null&&it.areaId==(area.areaId?:area.id.removePrefix("area:"))
    }.map{it.id}.distinct().sorted()
    fun highlight(text:String,areas:List<NamedTarget>):String?{
        val n=NameMatcher.norm(text)
        val matches=areas.flatMap{a->(listOf(a.name)+a.aliases).map{NameMatcher.norm(it) to a.id}}
            .filter{it.first.isNotBlank()&&n.startsWith(it.first)}
        val max=matches.maxOfOrNull{it.first.length}?:return null
        return matches.filter{it.first.length==max}.map{it.second}.distinct().singleOrNull()
    }
    fun sorted(targets:List<NamedTarget>):List<NamedTarget>{
        val order=listOf("거실","주방","안방","복도","복도화장실","안방화장실","안방드레스룸","드레스룸","세탁실")
        return targets.filter{it.domain=="area"}.distinctBy{it.id}.sortedWith(compareBy<NamedTarget>{
            val name=NameMatcher.norm(it.name)
            val index=order.indexOf(name)
            when { index in 0..2 -> index*10; index>=3 -> index*10+10; name.endsWith("방") || name.endsWith("침실") -> 30; else -> Int.MAX_VALUE }
        }.thenBy{it.name})
    }
}
