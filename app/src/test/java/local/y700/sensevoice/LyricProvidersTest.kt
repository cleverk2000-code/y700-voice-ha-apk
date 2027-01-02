package local.y700.sensevoice

import java.io.IOException
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class LyricProvidersTest{
    private val track=LyricTrack("Demo","Singer","Album",180000,"1")
    private val bugsSearch="""{"ret_code":0,"list":[{"track_id":99,"track_title":"Demo","artists":[{"artist_nm":"Wrong"}],"album":{"title":"Album"},"len":"03:00"},{"track_id":12,"track_title":"Demo","artists":[{"artist_nm":"Singer"}],"album":{"title":"Album"},"len":"03:00"}]}"""
    private val neteaseSearch="""{"code":200,"result":{"songs":[{"id":22,"name":"Demo","artists":[{"name":"Singer"}],"album":{"name":"Album"},"duration":180000}]}}"""
    private val lyricsDbId="01234567-89ab-cdef-0123-456789abcdef"
    private val compact="""[[[1,1000,300,"Hello "],[1,1300,300,"world"],"translation","romanization"],[[3,2000,500,"Again"],[4,2150,100,"echo"],"translated"]]"""
    private fun reply(s:String)=LyricProviders.Reply(s)

    @Test fun lrclibMatchStopsAllLaterRequests(){
        val calls=mutableListOf<String>()
        val result=LyricProviders({url,_->
            calls.add(url)
            reply("""{"trackName":"Demo","artistName":"Singer","albumName":"Album","duration":180,"syncedLyrics":"[00:01]one\n[00:02]two"}""")
        },{0L},{true}).lookup(track)
        assertEquals(LyricProviders.Source.LRCLIB,result.source)
        assertEquals(1,calls.size)
        assertEquals(listOf("one","two"),result.lines.map{it.words})
    }

    @Test fun lrclibFailureDoesNotBlockBugsAndWrongArtistIsRejected(){
        val calls=mutableListOf<String>()
        val result=LyricProviders({url,_->
            calls.add(url)
            when{
                "lrclib.net" in url->throw IOException("offline")
                "getSearchList" in url->reply(bugsSearch)
                url.endsWith("/12")->reply("""{"lyrics":"1.25|one＃2.5|two"}""")
                else->error("Unexpected URL "+url)
            }
        },{0L},{true}).lookup(track)
        assertTrue(result.hadError)
        assertEquals(LyricProviders.Source.BUGS,result.source)
        assertEquals(listOf(1250L,2500L),result.lines.map{it.time})
        assertFalse(calls.any{it.endsWith("/99")})
        assertFalse(calls.any{"163.com" in it})
    }

    @Test fun bugsMissThenNeteaseUsesOriginalLrcAndSkipsTranslation(){
        val result=LyricProviders({url,_->
            when{
                "lrclib.net" in url->null
                "getSearchList" in url->reply("""{"ret_code":0,"list":[]}""")
                "/api/search/get" in url->reply(neteaseSearch)
                "/api/song/lyric" in url->reply("""{"code":200,"lrc":{"lyric":"[00:01]one\n[00:02]two"},"tlyric":{"lyric":"[00:01]translation"}}""")
                else->error("Unexpected URL "+url)
            }
        },{0L},{true}).lookup(track)
        assertEquals(LyricProviders.Source.NETEASE,result.source)
        assertEquals(listOf("one","two"),result.lines.map{it.words})
    }

    @Test fun lyricsDbUsesVerifiedNeteaseIdWhenDirectLyricsAreAbsent(){
        val calls=mutableListOf<String>()
        val result=LyricProviders({url,_->
            calls.add(url)
            when{
                "lrclib.net" in url->null
                "getSearchList" in url->reply("""{"ret_code":0,"list":[]}""")
                "/api/search/get" in url->reply(neteaseSearch)
                "/api/song/lyric" in url->reply("""{"code":200,"lrc":{"lyric":"not timed"}}""")
                "/api/lyrics?" in url&&"platform=netease" in url&&"id=22" in url->reply(compact)
                else->error("Unexpected URL "+url)
            }
        },{0L},{true}).lookup(track)
        assertEquals(LyricProviders.Source.LYRICSDB,result.source)
        assertEquals(listOf("Hello world","Again"),result.lines.map{it.words})
        assertTrue(calls.any{"translation=none" in it})
    }

    @Test fun fuzzyRequiresMatchingReturnedMetadata(){
        fun lookup(artist:String)=LyricProviders({url,_->
            when{
                "lrclib.net" in url->null
                "getSearchList" in url->reply("""{"ret_code":0,"list":[]}""")
                "/api/search/get" in url->reply("""{"code":200,"result":{"songs":[]}}""")
                "/api/lyrics/fuzzy" in url->LyricProviders.Reply(compact,lyricsDbId,0.99)
                "/api/tracks/" in url->reply("""{"title":"Demo","artists":["$artist"],"durationMs":180000}""")
                else->null
            }
        },{0L},{true}).lookup(track)
        assertEquals(LyricProviders.Source.LYRICSDB,lookup("Singer").source)
        assertNull(lookup("Wrong").source)
    }

    @Test fun missingAndFailedProvidersCompleteBeforeNativeFallback(){
        val calls=mutableListOf<String>()
        val result=LyricProviders({url,_->
            calls.add(url)
            throw IOException("offline")
        },{0L},{true}).lookup(track)
        assertTrue(result.lines.isEmpty())
        assertTrue(result.hadError)
        assertEquals(4,calls.size)
        assertTrue("lrclib.net" in calls[0])
        assertTrue("bugs.co.kr" in calls[1])
        assertTrue("163.com" in calls[2])
        assertTrue("lyricsdb.kollod.dev" in calls[3])
    }

    @Test fun cancelPreventsSubmittingOtherProviders(){
        var active=true
        var calls=0
        val result=LyricProviders({_,_->
            calls++;active=false;null
        },{0L},{active}).lookup(track)
        assertTrue(result.lines.isEmpty())
        assertEquals(1,calls)
    }

    @Test fun parserKeepsOriginalWordsAndRealTiming(){
        assertEquals(listOf(LyricLine(1250,"first"),LyricLine(2500,"second")),
            LyricProviders.parseBugs("1.25|first＃invalid|bad＃2.5|second"))
        assertEquals(235.0,LyricProviders.bugsDuration("03:55"),0.0)
        assertEquals(listOf(LyricLine(1000,"Hello world"),LyricLine(2000,"Again")),
            LyricProviders.parseLyricsDb(JSONArray(compact)))
    }

    @Test fun neteaseInstrumentalNoticeWithCreditsStopsFallbackForExactRecording(){
        val calls=mutableListOf<String>()
        val jazz=LyricTrack("Autumn Leaves","Eddie Higgins Trio","Essential Standards Best",180000,"1")
        val result=LyricProviders({url,_->
            calls.add(url)
            when{
                "lrclib.net" in url->null
                "getSearchList" in url->reply("""{"ret_code":0,"list":[]}""")
                "/api/search/get" in url->reply("""{"code":200,"result":{"songs":[{"id":22,"name":"Autumn Leaves","artists":[{"name":"Eddie Higgins Trio"}],"duration":180000}]}}""")
                "/api/song/lyric" in url->reply("""{"code":200,"lrc":{"lyric":"[00:01]作曲 : J Kosma\n[00:02]纯音乐，请欣赏"}}""")
                else->error("Unexpected lower-priority fetch")
            }
        },{0L},{true}).lookup(jazz)
        assertEquals(LyricProviders.Source.NETEASE,result.source)
        assertTrue(result.instrumental)
        assertTrue(result.lines.isEmpty())
        assertFalse(calls.any{"lyricsdb" in it})
    }

    @Test fun explicitLrclibFlagRequiresMatchingRecording(){
        fun lookup(artist:String,seconds:Int,duration:Long)=LyricProviders({url,_->
            if("/api/get?" in url)reply("""{"trackName":"Demo","artistName":"$artist","duration":$seconds,"instrumental":true}""") else null
        },{0L},{true}).lookup(track.copy(duration=duration))
        assertTrue(lookup("Singer",180,180000).instrumental)
        assertFalse(lookup("Wrong",180,180000).instrumental)
        assertFalse(lookup("Singer",200,180000).instrumental)
        assertFalse(lookup("Singer",180,0).instrumental)
    }

    @Test fun realChineseLyricsSurviveAnInstrumentalInterlude(){
        val result=LyricProviders({url,_->
            if("/api/get?" in url)reply("""{"trackName":"Demo","artistName":"Singer","duration":180,"syncedLyrics":"[00:01]作曲：小明\n[00:02]純音樂，請欣賞\n[00:03]窗外的雨慢慢落下\n[00:04]我們一起走回家"}""") else null
        },{0L},{true}).lookup(track)
        assertFalse(result.instrumental)
        assertEquals(listOf("窗外的雨慢慢落下","我們一起走回家"),result.lines.map{it.words})
    }

    @Test fun onlyExplicitCurrentRecordingTitleTagCanSkipProviderSearch(){
        var calls=0
        val engine=LyricProviders({_,_->calls++;null},{0L},{true})
        assertTrue(engine.lookup(track.copy(title="Demo (Inst.)")).instrumental)
        assertEquals(0,calls)
        assertFalse(engine.lookup(track.copy(title="Instrumental Love")).instrumental)
        assertTrue(calls>0)
    }
    @Test fun temporarySearchAndDownloadFailuresRetryOnlyThatStep(){
        var search=0
        var downloads=0
        val trace=mutableListOf<String>()
        val result=LyricProviders({url,_->
            when{
                "lrclib.net" in url->null
                "getSearchList" in url->{
                    if(++search==1)throw java.net.SocketException("connection reset")
                    reply(bugsSearch)
                }
                url.endsWith("/12")->{
                    if(++downloads==1)throw java.io.EOFException()
                    reply("""{"lyrics":"1.2|first＃3|second"}""")
                }
                else->throw AssertionError("unexpected provider")
            }
        },{0L},{true},{trace.add(it)}).lookup(track)
        assertEquals(LyricProviders.Source.BUGS,result.source)
        assertEquals(2,search)
        assertEquals(2,downloads)
        assertEquals(2,trace.count{"retry=true" in it})
        assertFalse(result.hadError)
    }

    @Test fun noRetryOnThrottlingCancellationOrExpiredBudget(){
        var attempts=0
        val throttled=LyricProviders({url,_->
            if("lrclib.net" in url){attempts++;throw LyricProviders.HttpFailure(429)}
            null
        },{0L},{true}).lookup(track)
        assertTrue(throttled.hadError)
        assertEquals(1,attempts)
        var live=true
        var cancelled=0
        LyricProviders({_,_->cancelled++;live=false;throw java.net.SocketException()},{0L},{live}).lookup(track)
        assertEquals(1,cancelled)
        var clock=0L
        var spent=0
        LyricProviders({url,_->
            if("getSearchList" in url){
                spent++
                clock+=LyricProviders.Source.BUGS.budget
                throw java.net.SocketTimeoutException()
            }
            null
        },{clock},{true}).lookup(track)
        assertEquals(1,spent)
    }

    @Test fun failedDownloadCanUseAnotherVerifiedCandidate(){
        val duplicate=bugsSearch.replace("99,","7,").replace("Wrong","Singer")
        var attempts=0
        val r=LyricProviders({url,_->
            when{
                "getSearchList" in url->reply(duplicate)
                url.endsWith("/7")->{attempts++;throw LyricProviders.HttpFailure(503)}
                url.endsWith("/12")->reply("""{"lyrics":"2|a#3|b"}""")
                else->null
            }
        },{0L},{true}).lookup(track)
        assertEquals(2,attempts)
        assertEquals(LyricProviders.Source.BUGS,r.source)
    }

    @Test fun compactTitleFindsLyricsButRequiresVerifiedArtistAndLength(){
        val t=track.copy(title="Demo (Feat. Guest)",artist="가수 (Singer)")
        val r=LyricProviders({url,_->
            when{
                "query=Demo&" in url->reply(bugsSearch)
                url.endsWith("/12")->reply("""{"lyrics":"1|a#2|b"}""")
                else->null
            }
        },{0L},{true}).lookup(t)
        assertEquals(LyricProviders.Source.BUGS,r.source)
    }

    @Test fun lyricsDbCanOmitAlbumButNeverBypassMetadataChecks(){
        fun lookup(score:Double)=LyricProviders({url,_->
            when{
                "/lyrics/fuzzy" in url&&"album=" !in url->LyricProviders.Reply(compact,lyricsDbId,score)
                "/tracks/" in url->reply("""{"title":"Demo","artists":["Singer"],"durationMs":180000}""")
                else->null
            }
        },{0L},{true}).lookup(track)
        assertEquals(LyricProviders.Source.LYRICSDB,lookup(0.92).source)
        assertNull(lookup(Double.NaN).source)
        assertNull(lookup(0.1).source)
    }

    @Test fun parallelFirstTwoReturnsFastBugsWhileSlowLrclibIsStillRunning(){
        val result=LyricProviders({url,_->
            when{
                "lrclib.net" in url->{
                    Thread.sleep(600)
                    null
                }
                "getSearchList" in url->reply(bugsSearch)
                url.endsWith("/12")->reply("""{"lyrics":"1.0|fast bugs＃2.5|second line"}""")
                else->null
            }
        },{System.currentTimeMillis()},{true},parallelFirstTwo=true).lookup(track)
        assertEquals(LyricProviders.Source.BUGS,result.source)
        assertEquals(listOf("fast bugs","second line"),result.lines.map{it.words})
    }

    @Test fun parallelFirstTwoFallsThroughToNeteaseWhenBothMiss(){
        val result=LyricProviders({url,_->
            when{
                "lrclib.net" in url->null
                "getSearchList" in url->reply("""{"ret_code":0,"list":[]}""")
                "/api/search/get" in url->reply(neteaseSearch)
                "/api/song/lyric" in url->reply("""{"code":200,"lrc":{"lyric":"[00:01]net1\n[00:02]net2"}}""")
                else->null
            }
        },{0L},{true},parallelFirstTwo=true).lookup(track)
        assertEquals(LyricProviders.Source.NETEASE,result.source)
        assertEquals(listOf("net1","net2"),result.lines.map{it.words})
    }

    @Test fun diskCacheStoresReadsAndExpiresEntries(){
        val dir=java.nio.file.Files.createTempDirectory("lyrics-cache-test").toFile()
        try{
            val now=1_700_000_000_000L
            val rows=listOf(LyricLine(1000L,"line one"),LyricLine(3000L,"line two"))
            LyricsDiskCache.putInDir(dir,track,rows,false,"BUGS",now)
            val hit=LyricsDiskCache.getFromDir(dir,track.copy(title=" Demo ",id="other"),now+1000L)
            assertNotNull(hit)
            assertEquals("BUGS",hit!!.source)
            assertFalse(hit.instrumental)
            assertEquals(rows,hit.lines)
            assertNull(LyricsDiskCache.getFromDir(dir,track,now+31L*24L*3600L*1000L))

            val instTrack=track.copy(title="Piano Solo")
            LyricsDiskCache.putInDir(dir,instTrack,emptyList(),true,"NETEASE",now)
            val instHit=LyricsDiskCache.getFromDir(dir,instTrack,now+1000L)
            assertNotNull(instHit)
            assertTrue(instHit!!.instrumental)
        }finally{dir.deleteRecursively()}
    }
}
