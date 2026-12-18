package local.y700.sensevoice

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

internal object MelonWebLogic {
    data class Track(val id:String,val title:String,val artist:String,val album:String="")
    data class Hit(val url:String,val title:String)
    private val ids=Regex("[0-9]{3,12}")
    private val split=Regex("""^(.{1,55}?)의\s+(.+)$""")
    private val credits=Regex("""\s*\((?:Narr\.?|feat\.?|featuring)\s+[^()]+\)\s*$""",RegexOption.IGNORE_CASE)

    fun compact(text:String)=MelonSearchLogic.norm(text)
    fun clean(value:String,max:Int=145):String = value.trim().replace(Regex("""\s+""")," ").take(max)
    fun lookupText(input:String):String {
        val normalized=clean(input)
        val parsed=split.matchEntire(normalized)?:return normalized
        return clean(parsed.groupValues[1]+" "+parsed.groupValues[2])
    }

    fun idFromUrl(raw:String):String? {
        val u=raw.trim().toHttpUrlOrNull()?:return null
        if(!u.isHttps||u.port!=443||u.username.isNotEmpty()||u.password.isNotEmpty()||
            u.host !in setOf("melon.com","www.melon.com")||u.encodedPath!="/song/detail.htm")return null
        return u.queryParameterValues("songId").singleOrNull()?.takeIf{ids.matches(it)}
    }

    private fun titleForms(s:String):Set<String> =
        setOf(compact(lookupText(credits.replace(s,"")))).filter(String::isNotEmpty).toSet()
    private fun artistForms(s:String):Set<String> =
        MelonCleanSearch.parts(s)+MelonCleanSearch.parts(Jsoup.parse(s).text())
    fun matches(input:String,title:String,artist:String):Boolean {
        val titles=titleForms(title)
        val artists=artistForms(artist)
        if(titles.isEmpty()||artists.isEmpty())return false
        val p=split.matchEntire(clean(input))
        if(p!=null){
            return artistForms(p.groupValues[1]).any{it in artists}&&titleForms(p.groupValues[2]).any{it in titles}
        }
        val command=compact(lookupText(input))
        return artists.any{a->titles.any{t->(a+t)==command||(t+a)==command}}
    }

    fun matchesLookup(input:String,title:String,artist:String):Boolean {
        if(matches(input,title,artist))return true
        val q=clean(input)
        // Keep percent as part of a numeric title, not punctuation or a short-title miss.
        val rawNumber=MelonConsensus.norm(MelonArtistAlias.normalizePercent(q))
        if(Regex("[0-9]+%").matches(rawNumber))
            return MelonConsensus.norm(MelonArtistAlias.normalizePercent(title))==rawNumber
        return split.matchEntire(q)==null && MelonSearchLogic.qualified(q)==null &&
            titleForms(q).any{it.length>=3&&it in titleForms(title)}
    }

    private fun oneTitleEditAtEightyPercent(input:String,title:String):Boolean {
        val left=titleForms(input).singleOrNull()?:return false
        val right=titleForms(title).singleOrNull()?:return false
        val longest=maxOf(left.length,right.length)
        if(left==right||longest<5||kotlin.math.abs(left.length-right.length)>1)return false
        if(left.length==right.length)return left.indices.count { left[it]!=right[it] }==1
        val short=if(left.length<right.length)left else right
        val long=if(left.length<right.length)right else left
        var i=0
        while(i<short.length&&short[i]==long[i])i++
        return short.substring(i)==long.substring(i+1)
    }

    /** Only apply near-title checks to fetched canonical Melon pages, never raw search snippets. */
    fun kakaoNearCandidates(input:String,verified:List<Track>):List<Track> {
        val normalized=clean(input)
        val explicit=split.matchEntire(normalized)?.destructured?.let { (a,t)->a to t }
        val words=normalized.split(" ")
        val parts=if(explicit!=null)listOf(explicit) else (1 until words.size).map { i->
            words.take(i).joinToString(" ") to words.drop(i).joinToString(" ")
        }
        return distinct(verified.filter { track->
            val artists=artistForms(track.artist)
            parts.any { (artist,title)->artistForms(artist).any { it in artists }&&
                oneTitleEditAtEightyPercent(title,track.title) }
        })
    }

    fun metadata(id:String,html:String):Track? {
        if(!ids.matches(id))return null
        val page=Jsoup.parse(html)
        val identity=page.selectFirst("meta[property=og:url]")?.attr("content").orEmpty()
        if(idFromUrl(identity.replaceFirst("http://","https://"))!=id)return null
        val title=page.selectFirst("div.entry div.song_name, .song_name")?.clone()?.apply {
            select(".none,script,style").remove()
        }?.text()?.let{clean(it)}.orEmpty()
        val artist=page.selectFirst("div.entry div.artist a, .artist a")?.text()?.let{clean(it)}.orEmpty()
        if(title.isBlank()||artist.isBlank())return null
        val album=page.selectFirst(".section_info dl.list dd a, .section_info dl dd a")?.text().orEmpty()
        return Track(id,title,artist,album)
    }

    /** Run the next provider when a preceding provider misses or throws. */
    fun <T:Any> firstAvailable(onFailure:(String,Exception)->Unit,
                              vararg stages:Pair<String,()->T?>):T? {
        for((name,stage) in stages){
            val found=try{stage()}catch(error:InterruptedException){throw error}
                catch(error:Exception){onFailure(name,error);null}
            if(found!=null)return found
        }
        return null
    }

    /** Only a trusted catalog song result may lend a title and artist to Melon re-search. */
    fun verifiedHint(hit:Hit):Pair<String,String>? {
        val u=hit.url.toHttpUrlOrNull()?:return null
        if(!u.isHttps||u.port!=443||u.username.isNotEmpty()||u.password.isNotEmpty()||
            u.host!="music.bugs.co.kr"||!Regex("/track/[0-9]{3,12}").matches(u.encodedPath))return null
        val name=clean(Jsoup.parse(hit.title).text()).removeSuffix(" - 벅스")
        val i=name.lastIndexOf('/')
        if(i<1)return null
        return name.substring(0,i).trim().takeIf(String::isNotEmpty)?.let{title->
            name.substring(i+1).trim().takeIf(String::isNotEmpty)?.let{artist->title to artist}
        }
    }

    fun distinct(rows:List<Track>):List<Track> = rows.distinctBy{it.id}
}
