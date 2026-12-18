package local.y700.sensevoice

internal enum class YouTubeAction { SEARCH, PLAY, OPEN, STOP, PAUSE, RESUME }
internal data class YouTubeCommand(val action:YouTubeAction,val query:String="")
internal object YouTubeRouter {
    fun parse(input:String):YouTubeCommand?{
        val raw=input.trim().trimEnd('.','!','?','。').trim()
        val prefix=Regex("^(?:유\\s*튜\\s*브|youtube|모르페|morphe)\\s*(?:에서|으로|로|에|를|을)?\\s*",RegexOption.IGNORE_CASE).find(raw)?:return null
        val rest=raw.substring(prefix.range.last+1).trim().replace(Regex("\\s*(?:주세요|줘요|줘|요)$"),"").trim()
        val n=rest.replace(Regex("\\s+"),"")
        fun cmd(a:YouTubeAction,q:String="")=YouTubeCommand(a,q)
        if(n in setOf("","켜","열어","실행","실행해","보여"))return cmd(YouTubeAction.OPEN)
        if(n in setOf("꺼","종료","종료해","닫아","그만","재생종료"))return cmd(YouTubeAction.STOP)
        if(n in setOf("멈춰","일시정지","일시정지해"))return cmd(YouTubeAction.PAUSE)
        if(n in setOf("틀어","재생","재생해","다시틀어","계속재생","이어서재생"))return cmd(YouTubeAction.RESUME)
        val pattern=Regex("^(.+?)\\s*(검색해|검색|찾아|틀어|재생해|재생|보여)\\s*$")
        val m=pattern.matchEntire(rest)?:return null
        val q=m.groupValues[1].trim().replace(Regex("\\s+(?:을|를)$"),"").trim()
        if(q.isBlank()||q.length>160)return null
        return cmd(if(m.groupValues[2] in setOf("검색해","검색","찾아"))YouTubeAction.SEARCH else YouTubeAction.PLAY,q)
    }
    fun normalize(s:String)=s.lowercase(java.util.Locale.ROOT).filter{it.isLetterOrDigit()}
    fun matches(query:String,title:String):Boolean{
        val q=normalize(query)
        return q.isNotEmpty()&&normalize(title).contains(q)
    }
}
