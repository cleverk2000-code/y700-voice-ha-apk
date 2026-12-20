package local.y700.sensevoice

/** Known provider notices, not a language or genre filter. */
internal object InstrumentalLyrics {
    private val notices=setOf(
        "纯音乐请欣赏","純音樂請欣賞","纯音乐请欣赏此曲","純音樂請欣賞此曲",
        "纯音乐","純音樂","純音楽","音乐纯享","本曲为纯音乐","本曲為純音樂",
        "此歌曲为没有填词的纯音乐请您欣赏","此歌曲為沒有填詞的純音樂請您欣賞",
        "此歌曲为没有填词的纯音乐","此歌曲為沒有填詞的純音樂",
        "纯音乐无歌词","純音樂無歌詞","instrumental","instrumentaltrack","instrumentalonly",
        "thissongisinstrumental","연주곡","연주곡입니다","가사가없는연주곡입니다","インストゥルメンタル"
    )
    private val credit=Regex(
        """^\s*(?:作曲|作[词詞]|[编編]曲|制作人|製作人|演奏|[录錄]音|混音|작곡|작사|편곡|연주|composer|music(?:\s+by)?|lyrics(?:\s+by)?|lyricist|arrang(?:er|ed\s+by)|producer)\s*[:：].+$""",
        RegexOption.IGNORE_CASE
    )
    private val titleTag=Regex(
        """[（(\[]\s*(?:inst\.?|instrumental(?: version)?|연주곡|반주(?: 버전)?|인스트루멘탈|纯音乐|純音樂)\s*[)）\]]\s*$""",
        RegexOption.IGNORE_CASE
    )
    fun titledInstrumental(title:String)=titleTag.containsMatchIn(title)
    data class Content(val lines:List<LyricLine>,val instrumental:Boolean)
    fun classify(input:List<LyricLine>,explicit:Boolean=false):Content {
        val marker=input.any{LyricLogic.norm(it.words) in notices}
        if(!marker&&!explicit)return Content(input,false)
        val real=input.filterNot{LyricLogic.norm(it.words) in notices||credit.matches(it.words)}
        return Content(real,real.isEmpty())
    }
}
