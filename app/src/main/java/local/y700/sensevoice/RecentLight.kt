package local.y700.sensevoice

internal class RecentLight {
    private var last:HaGroup?=null
    private var at=0L
    fun remember(group:HaGroup,now:Long){
        last=group.takeIf{it.ids.isNotEmpty()&&it.ids.all{v->v.startsWith("light.")}}
        at=now
    }
    fun take(now:Long):HaGroup?=last.also{last=null}?.takeIf{now-at in 0L..15000L}
    companion object{
        private val short=Regex("^(그거|그것|거기)(?:불|조명|전등)?(?:을|를|도)?(켜|꺼)(?:줘요?|주세요|줄래)?$")
        fun action(s:String):Boolean?=short.matchEntire(NameMatcher.norm(s).trimEnd('.','!','?'))?.groupValues?.get(2)?.let{it=="켜"}
        fun resolve(previous:HaGroup?,on:Boolean,targets:List<NamedTarget>,alternatives:List<String>):HaGroup?{
            if(previous==null||alternatives.any{action(it)!=on})return null
            if(!previous.ids.all{id->targets.any{it.id==id&&it.available&&it.domain=="light"&&!HaIntent.isIndicatorLight(it)}})return null
            return previous.copy(on=on,available=previous.ids.toSet())
        }
        // One onset, vowel or coda variation only. Never approximate digits.
        fun near(a:String,b:String):Boolean{
            if(a.length!=b.length||a.length<3)return false
            var cost=0
            for(i in a.indices){
                if(a[i]==b[i])continue
                if(a[i] !in '가'..'힣'||b[i] !in '가'..'힣')return false
                val x=a[i]-'가';val y=b[i]-'가'
                if(x/588!=y/588)cost++
                if(x/28%21!=y/28%21)cost++
                if(x%28!=y%28)cost++
            }
            return cost==1
        }
    }
}