package local.y700.sensevoice

internal enum class MusicAction { SEARCH, ARTIST, THEME, CHART, PLAYLIST, PLAY, PAUSE, STOP, NEXT, PREVIOUS, INFO, LYRICS, LYRICS_OFF, FRAME, OPEN, VOLUME }
internal data class MusicCommand(val action:MusicAction,val query:String="")
internal object MusicRouter{
    // Room labels are resolved from the current HA registry, not bundled user data.
    internal fun areaPrefix(input:String,areaNames:List<String> = emptyList()):Boolean {
        val n=NameMatcher.norm(input)
        val common=listOf("거실","안방","주방","복도","세탁실","화장실","드레스룸","침실","아이방","작은방","큰방")
        val first=input.trim().substringBefore(' ')
        return common.any{n.startsWith(it)} ||
            areaNames.map{NameMatcher.norm(it)}.any{it.isNotBlank()&&n.startsWith(it)} ||
            (first.length in 2..12 && first.endsWith("방"))
    }
    // Incomplete speech is eligible only with an explicit streaming-service prefix.
    fun previewQuery(text:String,areas:List<String>):String?{
        val s=text.trim()
        if(!Regex("""^멜론(?:에서|으로)?\s+""").containsMatchIn(s))return null
        val command=parse(s,areas)?:parse("$s 틀어줘",areas)?:return null
        val q=command.query
        if(command.action!=MusicAction.SEARCH||q.length !in 3..100||areaPrefix(q,areas)||
            ThemeSearchLogic.isTheme(q)||Regex("유튜브|뉴스|날씨|틀$|재생해$").containsMatchIn(q))return null
        return q
    }
    fun parse(input:String,areaNames:List<String> = emptyList()):MusicCommand?{
        val raw=input.trim().trimEnd('.','!','?','。').trim()
        val n=raw.replace(Regex("\\s+"),"").removeSuffix("주세요").removeSuffix("줘요").removeSuffix("줘").removeSuffix("요")
        fun exact(vararg s:String)=n in s
        fun cmd(a:MusicAction,q:String="")=MusicCommand(a,q)
        if(exact("사진액자보여","사진액자","액자로돌아가","포투보여","포투로돌아가"))return cmd(MusicAction.FRAME)
        if(exact("가사꺼","가사닫아","가사숨겨"))return cmd(MusicAction.LYRICS_OFF)
        if(exact("가사보여","가사보기","가사켜","노래가사보여","가사띄워"))return cmd(MusicAction.LYRICS)
        if(exact("노래꺼","음악꺼","멜론꺼","노래종료","음악종료","재생종료","음악그만","노래그만"))return cmd(MusicAction.STOP)
        if(exact("노래멈춰","음악멈춰","멜론멈춰","일시정지","노래일시정지","음악일시정지"))return cmd(MusicAction.PAUSE)
        if(exact("다음곡","다음노래","다음곡틀어","다음노래틀어","다음곡재생"))return cmd(MusicAction.NEXT)
        if(exact("이전곡","이전노래","이전곡틀어","이전노래틀어","이전곡재생"))return cmd(MusicAction.PREVIOUS)
        if(exact("지금무슨노래야","지금무슨곡이야","노래제목알려","노래제목","지금노래뭐야","이노래뭐야","무슨노래야"))return cmd(MusicAction.INFO)
        if(exact("노래틀어","음악틀어","노래다시틀어","음악다시틀어","계속재생","이어서재생","멜론재생","멜론틀어"))return cmd(MusicAction.PLAY)
        if(exact("멜론켜","멜론실행","멜론열어"))return cmd(MusicAction.OPEN)
        if(exact("최신인기곡틀어","인기곡틀어","멜론차트틀어","최신곡틀어","인기노래틀어","차트재생","탑100틀어","top100틀어"))return cmd(MusicAction.CHART)
        if(exact("아무노래나틀어","아무음악이나틀어","노래아무거나틀어","음악아무거나틀어"))return cmd(MusicAction.CHART)
        if(exact("내플레이리스트틀어","내재생목록틀어","플레이리스트틀어","저장한노래틀어"))return cmd(MusicAction.PLAYLIST)
        val volume=Regex("^(?:멜론|음악|미디어)?볼륨(?:을)?(\\d{1,3})(?:%|퍼센트)(?:로)?(?:설정해|맞춰|해)?$").matchEntire(n)
        if(volume!=null)return cmd(MusicAction.VOLUME,volume.groupValues[1])
        if(exact("볼륨줄여","소리줄여","음악볼륨줄여"))return cmd(MusicAction.VOLUME,"down")
        if(exact("볼륨높여","소리높여","음악볼륨높여"))return cmd(MusicAction.VOLUME,"up")
        // Do not steal ordinary HA device commands ending in 틀어.
        val explicit=Regex("^(?:멜론(?:에서|으로)?\\s+)?(.+?)\\s*(노래|음악|곡)\\s*(?:을|를)?\\s*(?:틀어|재생해|재생|들려)\\s*(?:줘|주세요|요)?$").matchEntire(raw)
        if(explicit!=null){
            val q=explicit.groupValues[1].trim()
            if(q.isNotBlank())return if(ThemeSearchLogic.isTheme(q))cmd(MusicAction.THEME,q+" "+explicit.groupValues[2]) else if(MelonSearchLogic.knownArtistTitle(q))cmd(MusicAction.SEARCH,q) else cmd(MusicAction.ARTIST,q)
        }
        val melon=Regex("^멜론(?:에서|으로)?\\s*(.+?)\\s*(?:틀어|재생해|재생|들려)\\s*(?:줘|주세요|요)?$").matchEntire(raw)
        if(melon!=null&&melon.groupValues[1].isNotBlank())return cmd(if(ThemeSearchLogic.isStandaloneTheme(melon.groupValues[1].trim()))MusicAction.THEME else MusicAction.SEARCH,melon.groupValues[1].trim())
        val track=Regex("^(.+?)\\s*(?:틀어|재생해|들려)\\s*(?:줘|주세요|요)?$").matchEntire(raw)
        if(track!=null){
            val q=track.groupValues[1].trim()
            val compact=q.replace(" ","")
            val device=Regex("전등|조명|난방|보일러|에어컨|선풍기|환기|공청기|공기청정기|가습기|제습기|전기장판|온수매트|온열|가전|텔레비전|티비|TV|라디오|유튜브|후드|온수|수도|스피커|냉방|히터|청소기|가스|창문|커튼|블라인드|거실등|방등|무드등|스탠드|간접등",RegexOption.IGNORE_CASE)
            if(ThemeSearchLogic.isStandaloneTheme(q)&&!device.containsMatchIn(compact))return cmd(MusicAction.THEME,q)
            // Two-word title/artist phrases are eligible; bare ambiguous names stay HA.
            if((q.contains(' ')||MelonSearchLogic.knownArtistTitle(q))&&!device.containsMatchIn(compact)&&!areaPrefix(q,areaNames)&&!compact.endsWith("불")&&!compact.endsWith("등"))return cmd(MusicAction.SEARCH,q)
        }
        return null
    }
    fun isPlaying(state:Int)=state==3 // PlaybackState.STATE_PLAYING
    fun restoresPaused(a:MusicAction?)=a==null||a in setOf(MusicAction.INFO,MusicAction.LYRICS,MusicAction.LYRICS_OFF,MusicAction.FRAME,MusicAction.VOLUME,MusicAction.OPEN)
}
