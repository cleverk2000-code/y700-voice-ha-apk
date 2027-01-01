package local.y700.sensevoice

internal data class HaPower(val spoken:String,val on:Boolean)
internal data class HaGroup(val label:String,val ids:List<String>,val available:Set<String>,val on:Boolean)
internal object HaIntent {
    private val power=Regex("""^(.+?)(켜기|끄기|켜|꺼|틀어)(?:주세요|줘요|줘|라)?$""")
    private val all=Regex("전체|모든|모두|전부")
    private val stripTail=Regex("(?:을|를|은|는)$")
    private fun clean(s:String)=NameMatcher.norm(s).filter{it.isLetterOrDigit()}
    internal fun power(text:String):HaPower?{
        val n=NameMatcher.norm(text).trimEnd('.','!','?','。')
        val m=power.matchEntire(n)?:return null
        val k=stripTail.replace(m.groupValues[1],"")
        return HaPower(k,m.groupValues[2] !in setOf("꺼","끄기"))
    }
    internal val safeDomains=setOf("light","switch","fan","climate","humidifier","media_player","input_boolean")
    private val category=linkedMapOf(
        "무드등" to setOf("무드등","무드조명","분위기등","분위기조명"),
        "전등" to setOf("전등","조명","불"),
        "공기청정기" to setOf("공기청정기","공청기"),
        "환기" to setOf("환기","환풍","전열교환"),
        "선풍기" to setOf("선풍기","팬"),
        "난방" to setOf("난방","온도조절기","보일러"),
        "가습기" to setOf("가습기"),
        "콘센트" to setOf("콘센트","플러그"))
    private val domains=mapOf("무드등" to setOf("light","switch"),"전등" to setOf("light"),
        "공기청정기" to setOf("fan","switch"),"환기" to setOf("fan","switch"),"선풍기" to setOf("fan"),
        "난방" to setOf("climate"),"가습기" to setOf("humidifier","switch"),"콘센트" to setOf("switch"))
    private fun cat(k:String)=category.entries.firstOrNull{(key,variants)->k==key||k in variants}?.key
    private fun allowed(k:String,t:NamedTarget)=domains[k]?.contains(t.domain)==true
    private val indicatorLabel=Regex("""(?:^|[^a-z0-9])indicator(?:[\s_-]*(?:lights?|lamps?|leds?))?(?=$|[^a-z0-9])""",RegexOption.IGNORE_CASE)
    private val koreanIndicator=Regex("""표시\s*(?:등|led)|인디케이터""",RegexOption.IGNORE_CASE)
    // Device indicators are addressable by name, but not part of general lighting.
    internal fun isIndicatorLight(t:NamedTarget)=t.domain=="light"&&
        (listOfNotNull(t.id,t.name,t.originalName)+t.aliases).any{indicatorLabel.containsMatchIn(it)||koreanIndicator.containsMatchIn(it)}
    private fun names(t:NamedTarget)=listOf(t.name)+t.aliases
    private fun splitRoom(phrase:String,targets:List<NamedTarget>):Pair<NamedTarget,String>?{
        val n=clean(phrase)
        val scoped=targets.filter{it.domain=="area"}.flatMap{a->names(a).map{clean(it) to a}}
            .filter{(alias,_)->alias.isNotEmpty()&&n.startsWith(alias)&&n.length>alias.length}
        val longest=scoped.maxOfOrNull{it.first.length}?:return null
        val chosen=scoped.filter{it.first.length==longest}.distinctBy{it.second.id}.singleOrNull()?:return null
        return chosen.second to n.drop(longest).removePrefix("의")
    }
    private fun inRoom(t:NamedTarget,area:NamedTarget)=t.domain!="area"&&t.areaId==(area.areaId?:area.id.removePrefix("area:"))
    fun group(text:String,targets:List<NamedTarget>):HaGroup?{
        val p=power(text)?:return null
        val explicit=all.containsMatchIn(p.spoken)||p.spoken.endsWith("다")
        val scope=splitRoom(p.spoken,targets)
        val home=Regex("^(?:우리집|집안|집)(.+)$").matchEntire(p.spoken)?.groupValues?.get(1)
        if(scope==null&&(home==null||!explicit))return null
        val area=scope?.first
        val words=scope?.second?:home?:return null
        val key=cat(stripTail.replace(all.replace(words,"").removeSuffix("다"),""))?:return null
        if(key!="전등"&&!explicit)return null
        val matching=targets.filter{(area==null||inRoom(it,area))&&allowed(key,it)&&(key!="전등"||!isIndicatorLight(it))&&(key=="전등"||names(it).any{n->
            category.getValue(key).any{clean(n).contains(it)}
        })}.distinctBy{it.id}.sortedBy{it.id}
        return HaGroup((area?.name?:"집 전체")+" "+(if(key=="전등")"조명" else key),matching.map{it.id},matching.filter{it.available}.map{it.id}.toSet(),p.on)
    }
    // Normalize only a complete light command. Never turn a partial, a
    // negation, or a missing fixture into a room-wide action.
    private val lightPhrase=Regex("""^(.+?)(불|전등|조명)(?:을|를|은|는)?(켜기|끄기|켜|꺼)(?:줘요?|주세요|라|줄래요?)?$""")
    fun lightCommand(raw:String,phrase:String):String?{
        val n=NameMatcher.norm(raw).trimEnd('.','!','?','。','…',',')
        val wake=NameMatcher.norm(phrase)
        val body=if(wake.isNotEmpty()&&n.startsWith(wake))
            n.drop(wake.length).trimStart(',',':','!','·','…','.') else n
        val m=lightPhrase.matchEntire(body)?:return null
        val place=m.groupValues[1].replace("씽크대","싱크대")
        return place+m.groupValues[2]+if(m.groupValues[3].startsWith("켜"))" 켜 줘" else " 꺼 줘"
    }
    private val vendor=Regex("""^bestinlights?""")
    private val lightTail=Regex("""(?:전등|조명|불)$""")
    fun fixture(text:String,targets:List<NamedTarget>):List<NameChoice>?{
        val p=power(text)?:return null
        val noun=lightTail.replace(p.spoken,"")
        if(noun==p.spoken||noun.isBlank()||targets.any{it.domain=="area"&&AreaControl.exact(noun,it)})return null
        val scope=splitRoom(noun,targets)
        val requested=scope?.second?:noun
        if(requested.isBlank())return null
        val areas=targets.filter{it.domain=="area"}.associateBy{it.areaId?:it.id.removePrefix("area:")}
        val hits=targets.filter{t->
            t.domain=="light"&&!isIndicatorLight(t)&&(scope==null||inRoom(t,scope.first))&&
            names(t).any{label->
                val base=vendor.replace(clean(label),"").removeSuffix("switch").replace("씽크대","싱크대")
                val room=areas[t.areaId]?.let{names(it).map(::clean).filter{a->a.isNotEmpty()&&base.startsWith(a)}.maxByOrNull{it.length}}
                val local=if(room==null)base else base.drop(room.length).removePrefix("의")
                listOf(base,local).any{it==requested||lightTail.replace(it,"")==requested}
            }
        }.distinctBy{it.id}
        return hits.takeIf{it.isNotEmpty()}?.map{NameChoice(it,it.name+if(p.on)" 켜 줘" else " 꺼 줘",100)}
    }
    fun scoped(text:String,targets:List<NamedTarget>,threshold:Int):List<NameChoice>?{
        fixture(text,targets)?.let{return it}
        val match=NameMatcher.splitCommand(text)?:return null
        val (area,part)=splitRoom(match.first,targets)?:return null
        val scoped=targets.filter{inRoom(it,area)}
        val group=cat(part)
        val numbers=Regex("\\d+").findAll(part).map{it.value}.toList()
        val labels=names(area).map(::clean).sortedByDescending{it.length}
        fun local(s:String):String{val n=clean(s);val a=labels.firstOrNull{n.startsWith(it)};return if(a!=null)n.drop(a.length).removePrefix("의") else n}
        return scoped.mapNotNull{t->
            val score=names(t).maxOfOrNull{s->
                val n=local(s); val otherNumbers=Regex("\\d+").findAll(n).map{it.value}.toList()
                when{
                    n==part -> 100
                    numbers.isNotEmpty()&&numbers!=otherNumbers->0
                    group!=null&&allowed(group,t)&&category.getValue(group).any{n.contains(it)}->96
                    n.isNotEmpty()&&part.length>=2&&n.contains(part)&&t.domain in safeDomains+setOf("cover","sensor")->94
                    part.length>=4&&n.length>=4&&numbers==otherNumbers&&t.domain in safeDomains+setOf("cover","sensor")->NameMatcher.similarity(part,n)
                    else->0
                }
            }?:0
            if(score>=threshold.coerceIn(70,95))NameChoice(t,t.name+match.second,score) else null
        }.sortedWith(compareByDescending<NameChoice>{it.score}.thenBy{it.target.name}).distinctBy{it.target.id}
            .let{xs->if(xs.any{it.score==100})xs.filter{it.score==100} else xs}
    }
}

internal data class HaBatchResult(val ids:List<String>,val confirmed:Set<String>?,val retried:List<String>){
    fun reply(label:String,on:Boolean):String{
        if(confirmed==null)return "$label 명령 후 상태를 확인하지 못했습니다."
        val n=confirmed.size
        return if(n==ids.size) "$label ${ids.size}개를 "+(if(on)"켰습니다." else "껐습니다.")
        else "$label $n/${ids.size}개 상태 확인. 미확인 ${ids.size-n}개입니다."
    }
}

internal object HaBatch {
    // Absolute commands only. A missing/unknown state is not proof of the opposite.
    fun run(ids:List<String>,available:Set<String>,on:Boolean,active:()->Boolean,
            pause:(Long)->Unit,send:(String,Boolean)->Unit,states:()->Map<String,String>):HaBatchResult{
        val unique=ids.distinct()
        fun checkActive(){if(!active())throw java.util.concurrent.CancellationException()}
        val desired=if(on)"on" else "off"
        fun ok(id:String,state:String?)=if(on&&id.startsWith("climate."))state!=null&&state in setOf("heat","cool","heat_cool","auto","dry","fan_only","on") else state==desired
        fun pass(list:List<String>){list.forEachIndexed{i,id->
            if(i>0)pause(500)
            checkActive()
            runCatching{send(id,on)}
            checkActive()
        }}
        fun read():Map<String,String>?{checkActive();return runCatching{states()}.getOrNull().also{checkActive()}}
        pass(unique.filter{it in available})
        pause(500)
        val first=read()?:return HaBatchResult(unique,null,emptyList())
        val pending=unique.filter{id->
            val state=first[id]
            state!=null&&state !in setOf("unavailable","unknown","")&&!ok(id,state)
        }
        if(pending.isEmpty())return HaBatchResult(unique,unique.filter{ok(it,first[it])}.toSet(),pending)
        pass(pending)
        pause(500)
        val last=read()
        return HaBatchResult(unique,last?.let{unique.filter{id->ok(id,it[id])}.toSet()},pending)
    }
}
