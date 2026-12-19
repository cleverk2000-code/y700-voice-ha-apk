package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class LyricLogicTest{
    @Test fun hybridAndExternalUseSyncedLyricsButNativeDoesNot(){
        assertTrue(LyricLogic.usesLrc(LyricLogic.HYBRID))
        assertTrue(LyricLogic.usesLrc(LyricLogic.EXTERNAL))
        assertFalse(LyricLogic.usesLrc(LyricLogic.NATIVE))
        assertTrue(LyricLogic.parse("plain lyrics").isEmpty())
    }
    @Test fun parsingAndWindow(){
        val lines=LyricLogic.parse("[offset:100]\n[00:01.20]one\n[00:02.300][00:03.40]two\n[00:04]three\n[00:05.000]four")
        assertEquals(listOf(1300L,2400L,3500L,4100L,5100L),lines.map{it.time})
        assertEquals(listOf("one","two","two","three","four"),LyricLogic.window(lines,3500))
        assertEquals("",LyricLogic.window(lines,0)[2])
        assertEquals("four",LyricLogic.window(lines,7000)[2])
        assertTrue(LyricLogic.parse("plain lyrics").isEmpty())
    }
    @Test fun internationalAliases(){
        val t=LyricTrack("캐치 캐치","YENA (최예나)","",180000,"")
        assertTrue(LyricLogic.matches(t,"Catch Catch","YENA",180.0))
        assertFalse(LyricLogic.matches(t,"Catch Catch","Other artist",180.0))
        assertFalse(LyricLogic.matches(t,"Catch Catch","YENA",189.0))
        assertFalse(LyricLogic.matches(t,"Catch Catch (Sped Up)","YENA",180.0))
        assertEquals("Catch Catch" to "YENA",LyricLogic.searchPairs(t).first())
        assertTrue(LyricLogic.matches(LyricTrack("밤편지","아이유","",240000,""),"밤 편지","IU",240.0))
    }
    @Test fun metadataAndPlayback(){
        val track=LyricTrack("밤편지","아이유","앨범",240000,"1")
        assertTrue(LyricLogic.matches(track,"밤 편지","아이유",241.0))
        assertFalse(LyricLogic.matches(track,"밤편지","다른 가수",240.0))
        assertFalse(LyricLogic.matches(track,"밤편지","아이유",220.0))
        assertEquals(12000L,LyricLogic.position(10000,1000,3000,1f,240000))
        assertEquals(240000L,LyricLogic.position(239000,1000,3000,1f,240000))
    }
    @Test fun distinguishesMissingFromWaitingAndError(){
        assertEquals("lookup pending; native visible=false",LyricLogic.nativeStatus(LyricLogic.LookupState.WAITING,false))
        assertEquals("no matching synced lyrics; native visible=true",LyricLogic.nativeStatus(LyricLogic.LookupState.NO_SYNCED_LYRICS,true))
        assertEquals("lookup error; native visible=false",LyricLogic.nativeStatus(LyricLogic.LookupState.HTTP_ERROR,false))
    }
}
