package local.y700.sensevoice

import java.util.Locale
import java.text.Normalizer

internal object MelonSearchLogic{
    fun norm(s:String)=Normalizer.normalize(s,Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"),"")
    fun clean(s:String)=s.trim().replace(Regex("\\s+")," ").replace(Regex("^(\\S+?)의\\s+"),"$1 ")
    private val artists=listOf(
        "AKMU|악뮤|악동뮤지션|악동 뮤지션|악무|악뮤지션|AKMU (악뮤)",
        "YENA|최예나|예나|Choi Yena|YENA (최예나)", "IU|아이유", "BTS|방탄소년단|비티에스",
        "BLACKPINK|블랙핑크", "NewJeans|뉴진스", "IVE|아이브", "aespa|에스파",
        "LE SSERAFIM|르세라핌", "TWICE|트와이스", "BIGBANG|빅뱅", "DAY6|데이식스",
        "SEVENTEEN|세븐틴", "G-DRAGON|지드래곤|지디", "ROSÉ|ROSE|로제", "JENNIE|제니",
        "JUNG KOOK|정국|전정국", "V|뷔", "Jimin|지민", "Stray Kids|스트레이키즈|스키즈",
        "NMIXX|엔믹스", "ITZY|있지", "Red Velvet|레드벨벳", "Taeyeon|태연",
        "EXO|엑소", "NCT|엔시티", "PSY|싸이", "ZICO|지코", "BIBI|비비",
        "Bruno Mars|브루노 마스", "Taylor Swift|테일러 스위프트", "Ed Sheeran|에드 시런",
        "Adele|아델", "Coldplay|콜드플레이", "Maroon 5|마룬 파이브|마룬5",
        "The Weeknd|위켄드|더 위켄드", "Justin Bieber|저스틴 비버",
        "Billie Eilish|빌리 아일리시", "Charlie Puth|찰리 푸스", "Lady Gaga|레이디 가가",
        "Sia|시아", "Imagine Dragons|이매진 드래곤스", "Ariana Grande|아리아나 그란데",
        "One Direction|원 디렉션", "Beyoncé|Beyonce|비욘세", "Michael Jackson|마이클 잭슨",
        "Queen|퀸", "Oasis|오아시스", "Linkin Park|린킨 파크", "Eminem|에미넴",
        "John Legend|존 레전드", "Sam Smith|샘 스미스", "Dua Lipa|두아 리파",
        "10CM|십센치|십센티|10센치|10센티", "JANNABI|잔나비", "Sung Si Kyung|성시경",
        "DEAN|딘", "Crush|크러쉬|크러시", "Zion.T|자이언티", "Lee Hi|이하이",
        "HEIZE|헤이즈", "Paul Kim|폴킴", "BOL4|볼빨간사춘기", "MAMAMOO|마마무",
        "Girls Generation|소녀시대|SNSD", "2NE1|투애니원", "FIFTY FIFTY|피프티피프티",
        "AURORA|오로라", "Alan Walker|앨런 워커", "Avicii|아비치", "Sabrina Carpenter|사브리나 카펜터",
        "Olivia Rodrigo|올리비아 로드리고", "Doja Cat|도자 캣", "Katy Perry|케이티 페리"
    ).map{it.split('|')}
    private fun expanded(s:String,groups:List<List<String>>):List<String>{
        val key=norm(s)
        return (groups.filter{g->g.any{norm(it)==key}}.flatten()+s).filter{it.isNotBlank()}.distinctBy(::norm)
    }
    private val multiArtistDelimiter=Regex("""\s*(?:,|&|\bfeat\.?\b|\bft\.?\b|\bfeaturing\b|\bwith\b|\s+[xX×]\s+)\s*""",RegexOption.IGNORE_CASE)
    private fun artistParts(s:String):List<String>{
        val raw=s.trim()
        val out=LinkedHashSet<String>()
        fun addUnit(u:String){
            val t=u.trim()
            if(t.isEmpty())return
            out.add(t)
            val p=Regex("^(.+?)\\s*\\(([^()]+)\\)\\s*$").matchEntire(t)
            if(p!=null){
                val left=p.groupValues[1].trim()
                val right=p.groupValues[2].trim()
                if(left.isNotEmpty())out.add(left)
                if(right.isNotEmpty())out.add(right)
            }
        }
        addUnit(raw)
        if(multiArtistDelimiter.containsMatchIn(raw)){
            for(piece in multiArtistDelimiter.split(raw))addUnit(piece)
        }
        return out.toList()
    }
    private fun artistKeys(s:String)=artistParts(s).flatMap{expanded(it,artists)}.map(::norm).filter{it.isNotEmpty()}.toSet()
    private fun strictArtist(q:String,a:String)=artistKeys(q).intersect(artistKeys(a)).isNotEmpty()
    fun artistMatches(q:String,a:String)=strictArtist(q,a)||artistParts(q).any{x->artistParts(a).any{y->MusicPhonetics.score(x,y)>=88}}
    private fun titleMatches(q:String,t:String)=MusicPhonetics.score(q,t)>=78
    private fun artistQueries(s:String)=artistParts(s).flatMap{expanded(it,artists)}.distinctBy(::norm)
    internal fun benchmarkArtistAliases(s:String)=artistQueries(s)
    internal fun benchmarkArtistGroups()=artists
    private val known=artists.flatten().distinctBy(::norm).sortedByDescending{norm(it).length}
    internal data class Parts(val artist:String,val title:String)
    private fun afterPrefix(raw:String,name:String):String?{
        val key=norm(name);val all=norm(raw)
        if(key.isBlank()||!all.startsWith(key)||all.length<=key.length)return null
        var i=0
        while(i<raw.length&&norm(raw.substring(0,i)).length<key.length)i++
        while(i<raw.length&&raw[i] in listOf(')',']'))i++
        var rest=raw.substring(i)
        if(name.all{it.code<128}&&rest.firstOrNull()?.let{it.code<128&&it.isLetterOrDigit()}==true)return null
        rest=rest.trimStart()
        if(rest.startsWith("의"))rest=rest.drop(1).trimStart()
        return rest.takeIf{it.isNotBlank()}
    }
    fun splitKnown(s:String):Parts?{
        val raw=s.trim()
        return known.firstNotNullOfOrNull{a->afterPrefix(raw,a)?.let{Parts(a,it)}}
    }
    fun qualified(s:String):Parts?{
        val raw=s.trim()
        splitKnown(raw)?.let{return it}
        val p=Regex("^(.+?)의\\s+(.+)$").matchEntire(raw)?:return null
        return Parts(p.groupValues[1].trim(),p.groupValues[2].trim())
    }
    fun knownArtistTitle(s:String)=splitKnown(s)!=null
    fun knownArtist(s:String)=known.any{norm(it)==norm(s.trim().removeSuffix("의"))}
    fun alternateCompatible(primary:String,alternate:String):Boolean{
        val p=qualified(primary);val a=qualified(alternate)
        return if(p!=null)a!=null&&artistMatches(p.artist,a.artist) else a==null
    }
    fun queries(s:String):List<String>{
        val raw=s.trim().replace(Regex("\\s+")," ");val q=clean(raw)
        val words=q.split(" ").filter{it.isNotBlank()};val p=qualified(raw)
        val variants=if(p!=null)artistQueries(p.artist).take(3).map{it+" "+p.title}+p.title+artistQueries(p.artist).take(3)
            else if(knownArtist(raw))artistQueries(raw)else emptyList()
        return (listOf(raw,q)+variants+if(words.size>1)listOf(words.drop(1).joinToString(" "),words.first())else emptyList()).filter{it.isNotBlank()}.distinct().take(10)
    }
    fun artistLookups(query:String):List<String>{
        val p=qualified(query)
        if(p!=null)return artistQueries(p.artist).take(4)
        val w=query.trim().split(Regex("\\s+")).filter{it.isNotBlank()}
        return (1..minOf(3,w.size-1)).map{w.take(it).joinToString(" ")}.distinct()
    }
    private fun edit(a:String,b:String):Int{
        var row=IntArray(b.length+1){it}
        for(i in a.indices){
            val next=IntArray(b.length+1);next[0]=i+1
            for(j in b.indices)next[j+1]=minOf(next[j]+1,row[j+1]+1,row[j]+if(a[i]==b[j])0 else 1)
            row=next
        }
        return row.last()
    }
    private fun hangul(s:String)=s.any{it in '가'..'힣'}
    private fun closeTitle(a:String,b:String):Boolean{
        val x=norm(a);val y=norm(b)
        // One typo in a sufficiently long title; never fuzzy-match a short title or change digits.
        return minOf(x.length,y.length)>=4&&hangul(x)==hangul(y)&&
            x.filter{it.isDigit()}==y.filter{it.isDigit()}&&edit(x,y)<=1
    }
    private fun titleRank(q:String,t:String,qualified:Boolean):Int{
        if(norm(q)==norm(t))return 96
        if(qualified){val phon=MusicPhonetics.score(q,t);if(phon>=76)return 72+(phon-76)*2/3}
        if(qualified&&closeTitle(q,t))return 65
        return 0
    }
    // Keep literal song titles with 의; never ignore a supplied artist for approximate matches.
    fun matchRank(query:String,title:String,artist:String):Int{
        val raw=norm(query);val t=norm(title)
        if(raw.isBlank()||t.isBlank())return 0
        if(raw==t&&splitKnown(query)==null)return 100
        val p=qualified(query)
        if(p!=null)return if(artistMatches(p.artist,artist))titleRank(p.title,title,true)else 0
        for(a in artistQueries(artist)){
            val key=norm(a)
            if(key.isBlank())continue
            if(raw==key+t||raw==t+key)return 96
            afterPrefix(query.trim(),a)?.let{tail->titleRank(tail,title,true).takeIf{it>0}?.let{return it}}
        }
        val words=query.trim().split(Regex("\\s+")).filter{it.isNotBlank()}
        for(i in 1..minOf(4,words.size-1)){
            val name=words.take(i).joinToString(" ")
            if(artistMatches(name,artist)){
                val rank=titleRank(words.drop(i).joinToString(" "),title,true)
                if(rank>0)return rank
            }
        }
        return if(titleMatches(query,title)&&MusicPhonetics.score(query,title)>=90)76 else 0
    }
    fun matches(query:String,title:String,artist:String)=matchRank(query,title,artist)>0
    private val trackCredit=Regex("""\s*[(\[]\s*(?:feat(?:uring)?|ft|narr(?:ation)?|prod(?:uced by)?|prod\.?&?feat)\.?[^()\[\]]*[)\]]\s*$""",RegexOption.IGNORE_CASE)
    private val trackVariant=Regex("""\b(?:live|acoustic|instrumental|inst|karaoke|remix|cover|remaster(?:ed)?|mr)\b|라이브|어쿠스틱|반주|노래방|리믹스|커버""",RegexOption.IGNORE_CASE)
    // Catalog selection is tolerant; actual playback identity remains literal in the title.
    fun exactTrack(expectedTitle:String,expectedArtist:String,title:String,artist:String):Boolean{
        val actualNorm=norm(title)
        if(actualNorm.isBlank()||!strictArtist(expectedArtist,artist))return false
        if(norm(expectedTitle)==actualNorm)return true
        val expBase=norm(trackCredit.replace(expectedTitle,""))
        val actBase=norm(trackCredit.replace(title,""))
        if(expBase.isBlank()||expBase!=actBase)return false
        return trackVariant.containsMatchIn(expectedTitle)==trackVariant.containsMatchIn(title)
    }
    fun objectParticle(text:String):String{
        val cleaned=text.trim().trimEnd(')',']','"', '\'', '.', '!', '?')
        val last=cleaned.lastOrNull{it.isLetterOrDigit()}?:return "을"
        if(last in '가'..'힣')return if((last.code-0xAC00)%28!=0)"을" else "를"
        if(last in '0'..'9')return if(last in setOf('0','1','3','6','7','8'))"을" else "를"
        return when(last.lowercaseChar()){
            'l','m','n','r' -> "을"
            else -> "를"
        }
    }
}
