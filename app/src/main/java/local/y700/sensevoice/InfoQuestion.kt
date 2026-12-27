package local.y700.sensevoice

internal enum class InfoKind { GENERAL, WEATHER, NEWS }
internal data class InfoQuestion(val kind:InfoKind,val tomorrow:Boolean = false)

internal object InfoQuestionRouter {
    private val mediaPrefix=Regex("^(?:유튜브|youtube|모르페|morphe|멜론)(?:에서|으로|로|에|을|를|$)",RegexOption.IGNORE_CASE)
    private val action=Regex("틀어|재생해|재생시켜|일시정지|실행해|도어락.{0,10}(?:해제|열)|(?:켜|꺼|열어|닫아|잠가|잠궈|켜기|끄기|켜라|꺼라|멈춰|시작해|종료해|작동해)(?:줘|주세요|요|줄래|달라|봐|[?,.!]|$)|(?:온도|밝기|볼륨|풍량|습도).{0,18}(?:맞춰|올려|낮춰|설정해|줄여|높여)")
    private val devices=Regex("조명|전등|난방|에어컨|보일러|공기청정기|가습기|제습기|환풍기|선풍기|현관문|엘리베이터|배터리|센서|플러그|스위치|커튼|블라인드|무드등|전구|서모스탯|(?:^|\\s)불(?:이|은|을|\\s|$)|(?:^|\\s)TV(?:\\s|$)",RegexOption.IGNORE_CASE)
    private val state=Regex("상태|켜져|꺼져|열려|닫혀|몇도|몇퍼센트|남았|돌아가|작동중|지금|현재")
    private val question=Regex("알려|설명|번역|뜻|의미|발음|검색|찾아|뭐|무엇|몇|왜|어떻|언제|누구|어디|어느|무슨|비교|얼마|정의|인가|이야|있어|있나|되나|가능|추천|요약|정리|원리|대통령|대표작|대표적|[?？]$",RegexOption.IGNORE_CASE)
    private val privateHome=Regex("우리집|집안|집에|실내|집온도|집습도|우리기기|우리태블릿|y700|homeassistant",RegexOption.IGNORE_CASE)
    private val scene=Regex("^(?:외출|귀가|취침|일괄소등|난방끄기|전체소등)(?:모드)?(?:해줘|해|켜|실행|$)")
    private val forecast=Regex("오늘|내일|지금|현재|강수확률|우산|비와|비올|눈와|눈올|춥|덥|기온|온도")
    private val weather=Regex("날씨|일기예보|강수확률|(?:오늘|내일|오늘은|내일은|지금)비(?:가)?(?:와|오|올|옴)|(?:오늘|내일)눈(?:이)?(?:와|오|올)|(?:오늘|내일)(?:기온|기상|춥|덥|몇도)|바깥(?:기온|온도)")
    private val explain=Regex("원리|역사|뜻|의미|정의|발명|누가만들|어떻게만들|차이|예문")
    fun parse(text:String, isArea:(String)->Boolean):InfoQuestion? {
        val raw=text.trim()
        val n=raw.replace(Regex("\\s+"),"")
        if(n.isBlank()||n.length>300||mediaPrefix.containsMatchIn(n)||action.containsMatchIn(n)||scene.containsMatchIn(n))return null
        if(isArea(raw)||(devices.containsMatchIn(raw)&&state.containsMatchIn(n)))return null
        if(weather.containsMatchIn(n)&&!explain.containsMatchIn(n)&&(!privateHome.containsMatchIn(n)||forecast.containsMatchIn(n))) {
            return InfoQuestion(InfoKind.WEATHER,n.contains("내일"))
        }
        if(privateHome.containsMatchIn(n))return null
        if((n.contains("뉴스")||n.contains("헤드라인"))&&!explain.containsMatchIn(n))return InfoQuestion(InfoKind.NEWS)
        return if(question.containsMatchIn(n))InfoQuestion(InfoKind.GENERAL) else null
    }
}

internal object InfoAnswerLimit {
    const val TTS_MS=29_000L
    private const val TEXT_LIMIT=170
    fun short(text:String,cap:Int=TEXT_LIMIT):String {
        val clean=text.replace(Regex("\\s+")," ").trim()
        if(clean.length<=cap)return clean
        val prefix=clean.take(cap)
        val punctuation=Regex("[!?。！？]|\\.(?=\\s|$)").findAll(prefix).lastOrNull()?.range?.last?:-1
        if(punctuation>=cap/2)return prefix.take(punctuation+1)
        val word=prefix.lastIndexOf(' ')
        return (if(word>=cap/2)prefix.take(word) else prefix).trimEnd(' ',',',';',':','·','-')+"…"
    }
    fun forAudio(text:String,actualMs:Long):String {
        if(actualMs<=TTS_MS)return text
        val cap=((text.length*26_000L)/actualMs).toInt().coerceAtLeast(1)
        return short(text,cap)
    }
}

/** Hold an unfinished last sentence and decimal points until the next token. */
internal class SpokenStream(private val emit:(String,String)->Unit){
    private val raw=StringBuilder()
    var spoken=""
        private set
    fun add(fragment:String){
        raw.append(fragment)
        val s=raw.toString().replace(Regex("\\s+")," ").trimStart()
        val end=Regex("""[.!?。！？](?=\s)""").findAll(s).firstOrNull{
            val prefix=s.take(it.range.last+1)
            prefix.length>=6 && !Regex("""(?:\b[A-Za-z]|\bMr|\bMrs|\bDr|\bMs|\bProf)\.$""").containsMatchIn(prefix)
        }?.range?.last?:return
        if(spoken.isEmpty()&&end<170){
            spoken=s.take(end+1)
            emit(spoken,spoken)
        }
    }
    fun finish():String{
        val full=InfoAnswerLimit.short(raw.toString())
        if(full.isEmpty())return ""
        val rest=full.removePrefix(spoken).trim()
        if(rest.isNotEmpty()&&full.startsWith(spoken))emit(rest,full)
        return full
    }
}
