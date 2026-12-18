package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class MelonConsensusTest {
    private fun row(id:String,title:String,artist:String,album:String="")=MelonWebLogic.Track(id,title,artist,album)
    @Test fun artistTitleDuplicatesAcrossAlbums() {
        val result=MelonConsensus.choose("blue",listOf(row("1","blue","yung kai","Single"),row("2","blue","yung kai","Album")))
        assertEquals("1",result.track?.id)
        assertFalse(result.ambiguous)
    }
    @Test fun sameTitleDifferentArtistsRequiresClarification() {
        val result=MelonConsensus.choose("Blue",listOf(row("1","Blue","BIGBANG"),row("2","blue","yung kai")))
        assertTrue(result.ambiguous)
        assertNull(result.track)
    }
    @Test fun excludeLiveByAlbumAndPreservePercent() {
        val result=MelonConsensus.choose("200%",listOf(row("1","200%","AKMU","Tour Live"),row("2","200","Mark Lee"),row("3","200%","AKMU","Play")))
        assertEquals("3",result.track?.id)
    }
    @Test fun explicitArtistDefaultsToUnfeaturedRecording() {
        val result=MelonConsensus.choose("Taylor Swift Bad Blood",listOf(row("1","Bad Blood (Feat. Kendrick Lamar)","Taylor Swift"),row("2","Bad Blood","Taylor Swift")))
        assertEquals("2",result.track?.id)
    }
    @Test fun avoidConfusingFeaturedVariantsWhenTitleOnly() {
        val result=MelonConsensus.choose("Bad Blood",listOf(row("1","Bad Blood (Feat. Kendrick Lamar)","Taylor Swift"),row("2","Bad Blood","Taylor Swift")))
        assertTrue(result.ambiguous)
    }
    @Test fun bareNumericPercentTitleDoesNotLoseItsQualifier() {
        assertTrue(MelonWebLogic.matchesLookup("200%","200%","AKMU"))
        assertFalse(MelonWebLogic.matchesLookup("200%","200","Mark Lee"))
        assertTrue(MelonWebLogic.matchesLookup("이백퍼센트","200%","AKMU"))
    }
    @Test fun ordinaryWordsInSongTitlesAreNotVersionFlags() {
        assertTrue(MelonConsensus.standard("Live and Let Die",row("1","Live and Let Die","Paul McCartney","Wingspan")))
        assertTrue(MelonConsensus.standard("Cover Me",row("2","Cover Me","Bruce Springsteen","Born In The U.S.A.")))
        assertFalse(MelonConsensus.standard("Blue",row("3","Blue (Live)","Singer")))
        assertFalse(MelonConsensus.standard("Live and Let Die",row("4","Live and Let Die (Live)","Paul McCartney")))
    }
}
