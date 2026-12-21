package local.y700.sensevoice

internal enum class InfoKind { GENERAL, WEATHER, NEWS }
internal data class InfoQuestion(val kind:InfoKind,val tomorrow:Boolean = false)

internal object InfoQuestionRouter {
    private val mediaPrefix=Regex("^(?:유튜브|youtube|모르페|morphe|멜론)(?:에서|으로|로|에|을|를|$)",RegexOption.IGNORE_CASE)
    private val action=Regex("틀어|재생|(?:켜|꺼|열어|닫아|켜기|끄기|켜라|꺼라)(?:줘|주세요|요|줄래|달라|봐|[?,.!]|$)|실행해|(?:온도|밝기|볼륨|풍량|습도).{0,18}(?:맞춰|올려|낮춰|설정해|줄여|높여)")
    private val devices=Regex("조명|전등|난방|에어컨|보일러|공기청정기|가습기|제습기|환풍기|선풍기|현관문|엘리베이터|배터리|센서|플러그|스위치|커튼|블라인드|무드등|전구|서모스탯|(?:^|\\s)불(?:이|은|을|\\s|$)|(?:^|\\s)TV(?:\\s|$)",RegexOption.IGNORE_CASE)
    private val general=Regex("알려|설명|번역|뜻|의미|발음|검색|찾아|뭐야|뭐예요|뭐지|무엇|몇|왜|어떻게|언제|누구|어디|어느|무슨|비교|얼마|정의|인가|이야|있어|[?？]$",RegexOption.IGNORE_CASE)
    private val live=Regex("오늘|내일|지금|현재|최신|실시간|방금|요즘|뉴스|검색")
    private val home=Regex("우리집|집안|집에|실내|집온도|집습도|우리기기|우리태블릿|y700|homeassistant",RegexOption.IGNORE_CASE)
    private val weather=Regex("날씨|일기예보|강수|(?:오늘|내일|오늘은|내일은|지금)비(?:가)?(?:와|오|올|옴)|(?:오늘|내일)눈(?:이)?(?:와|오|올)|(?:오늘|내일)(?:기온|기상|춥|덥|몇도)|바깥(?:기온|온도)")
    fun parse(text:String, isArea:(String)->Boolean):InfoQuestion? {
        val raw=text.trim()
        val n=raw.replace(Regex("\\s+"),"")
        if(n.isBlank()||n.length>300||mediaPrefix.containsMatchIn(n)||action.containsMatchIn(n))return null
        if(isArea(raw)||home.containsMatchIn(n)||devices.containsMatchIn(raw))return null
        if(weather.containsMatchIn(n)) return InfoQuestion(InfoKind.WEATHER,n.contains("내일"))
        if(n.contains("뉴스")||n.contains("헤드라인"))return InfoQuestion(InfoKind.NEWS)
        if(live.containsMatchIn(n))return null
        return if(general.containsMatchIn(n))InfoQuestion(InfoKind.GENERAL) else null
    }
}
