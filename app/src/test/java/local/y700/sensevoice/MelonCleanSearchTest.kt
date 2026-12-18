package local.y700.sensevoice

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test

class MelonCleanSearchTest {
    @Test fun explicitArtistTitlePrefersOriginalOverRemaster() {
        val hits=listOf(
            MelonCleanSearch.Track("444444","HELLO (2011 Remastered)",listOf("Adele")),
            MelonCleanSearch.Track("555555","Hello",listOf("Adele")),
            MelonCleanSearch.Track("666666","Hello",listOf("Lionel Richie"))
        )
        assertEquals("555555",MelonCleanSearch.exact("Adele의 Hello",hits)?.id)
        assertNull(MelonCleanSearch.exact("Sia의 Hello",hits))
    }

    @Test fun scoreMarginDoesNotSelectAmbiguousSongs() {
        assertNull(MelonCleanSearch.selectRank(listOf("111111" to 90,"222222" to 88),76,3))
        assertEquals("111111",MelonCleanSearch.selectRank(listOf("111111" to 90,"222222" to 87),76,3))
        assertNull(MelonCleanSearch.selectRank(listOf("111111" to 75),76,3))
    }

    @Test fun phoneticLexiconSegmentsAndRetainsEnglish() {
        val stream=ByteArrayOutputStream()
        GZIPOutputStream(stream).use{it.write("hello\t헬로\t4.9\t1\nworld\t월드\t5.2\t1\n".toByteArray())}
        val lex=MelonLightLexicon(ByteArrayInputStream(stream.toByteArray()))
        assertEquals("hello world",lex.reverse("헬로월드",3){true}.first())
        assertEquals("hello world",lex.reverse("헬로 world",3){true}.first())
        assertTrue(lex.reverse("헬로월드",3){false}.isEmpty())
    }
}
