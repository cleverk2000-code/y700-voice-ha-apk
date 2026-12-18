package local.y700.sensevoice

internal object ThemeSearchLogic {
    private val groups=listOf(
        listOf("분위기","분위기좋은","분위기있는","무드"),listOf("카페","홈카페","커피"),
        listOf("잔잔한","잔잔","차분한","차분","조용한","편안한"),listOf("신나는","신나","흥겨운","업템포"),
        listOf("기분좋은","기분전환","기분좋게"),listOf("감성","센치"),listOf("힐링","휴식","편안"),
        listOf("드라이브","운전"),listOf("운동","러닝","헬스"),listOf("공부","집중","독서"),
        listOf("비오는날","비올때","비오는"),listOf("크리스마스","캐럴","캐롤"),listOf("겨울"),listOf("여름"),
        listOf("봄"),listOf("가을"),listOf("수면","잠잘때","잠들기"),listOf("산책"),listOf("출근","퇴근"),
        listOf("파티","클럽"),listOf("사랑","설렘"),listOf("이별","슬픈","슬픔"),listOf("추억","옛날"),
        listOf("발라드"),listOf("재즈","jazz"),listOf("클래식","classic"),listOf("피아노","piano"),
        listOf("힙합","hiphop"),listOf("인디"),listOf("알앤비","r&b","rnb"),listOf("뉴에이지"),
        listOf("댄스"),listOf("팝송","팝","pop"),listOf("트로트"),listOf("록","락","rock"),
        listOf("ost"),listOf("edm"),listOf("ccm"),listOf("jpop","제이팝"),listOf("케이팝","kpop"),
        listOf("블루스"),listOf("컨트리"),listOf("어쿠스틱"),listOf("연주곡","연주음악","연주"),
        listOf("90년대","1990년대"),listOf("80년대","1980년대"),listOf("2000년대"),listOf("2010년대"))
    private fun n(s:String)=MelonSearchLogic.norm(s)
    private fun strip(s:String)=s.trim().replace(Regex("^\\s*(?:태그\\s*|#)"),"")
        .replace(Regex("(?:\\s*(?:플레이리스트|재생목록|추천|모음|음악|노래|곡))+$"),"").trim()
    private fun tags(s:String):List<List<String>> {
        val q=n(s)
        // Single-syllable season/genre names must be whole words, not parts of an artist/title.
        return groups.filter { aliases->aliases.any { alias->
            val a=n(alias)
            if(a.length==1) s.split(Regex("[\\s#]+")).any{n(it)==a}
            else q.contains(a)
        }}
    }
    fun isTheme(s:String)=s.trim().startsWith("#")||s.trim().startsWith("태그 ")||
        s.contains("플레이리스트")||s.contains("재생목록")||tags(s).isNotEmpty()
    fun isStandaloneTheme(s:String):Boolean{
        val q=s.trim()
        if(q.startsWith("#")||q.startsWith("태그 ")||q.endsWith("플레이리스트")||q.endsWith("재생목록"))return true
        val words=q.split(Regex("\\s+")).filter{it.isNotBlank()}
        val aliases=groups.flatten().map{n(it)}.toSet()
        return words.isNotEmpty()&&words.all{n(it) in aliases}
    }
    fun queries(s:String):List<String>{
        val raw=s.trim().replace(Regex("\\s+")," ")
        val short=strip(raw)
        val canonical=tags(short).map{it.first()}.distinct().joinToString(" ")
        return listOf(raw.removePrefix("#"),short,canonical).filter{it.isNotBlank()}.distinct().take(3)
    }
    fun relevant(query:String,candidate:String):Boolean{
        val text=n(candidate)
        val known=tags(strip(query))
        if(known.isNotEmpty())return known.all{aliases->aliases.any{ text.contains(n(it)) }}
        val words=strip(query).split(Regex("\\s+")).map{n(it)}.filter{it.length>=2&&it !in setOf("듣는","좋은","듣기","위한","추천","음악","노래","때")}
        return words.isNotEmpty()&&words.all{text.contains(it)}
    }
    fun trackChanged(matchesTitleArtist:Boolean,previousIdentity:String,currentIdentity:String):Boolean =
        !matchesTitleArtist || (previousIdentity.isNotEmpty() && currentIdentity.isNotEmpty() && previousIdentity!=currentIdentity)
    // Only advance automatically on an observed end of the selected track.
    fun naturalEnd(lastPosition:Long,duration:Long,elapsed:Long,lastPlaying:Boolean,matching:Boolean,currentPosition:Long,currentPlaying:Boolean,currentStopped:Boolean):Boolean{
        if(!lastPlaying||duration<=0||lastPosition<0||elapsed>4000L)return false
        val near=lastPosition+elapsed.coerceIn(0L,2200L)>=duration-1500L
        return near&&(!matching||currentStopped||(currentPlaying&&currentPosition<2000L&&lastPosition>duration/2)||
            (currentPlaying&&currentPosition>=duration))
    }
}
