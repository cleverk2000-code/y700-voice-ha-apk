package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class InfoQuestionTest {
    @Test fun speakOnceAcrossTokenBoundaries(){
        val parts=mutableListOf<String>()
        val s=SpokenStream{part,_->parts.add(part)}
        s.add("기온은 12.")
        s.add("5도입니다.")
        assertTrue(parts.isEmpty())
        s.add(" 비가")
        assertEquals(listOf("기온은 12.5도입니다."),parts)
        s.add(" 옵니다.")
        assertEquals("기온은 12.5도입니다. 비가 옵니다.",s.finish())
        assertEquals(listOf("기온은 12.5도입니다.","비가 옵니다."),parts)
    }
    private fun info(text:String)=InfoQuestionRouter.parse(text){MusicRouter.areaPrefix(it,listOf("독서실"))}

    @Test fun everydayQuestionsKeepTheirSource() {
        assertEquals(InfoQuestion(InfoKind.GENERAL),info("Description 영어 뜻이 뭐야?"))
        assertEquals(InfoQuestion(InfoKind.GENERAL),info("무지개는 왜 생겨?"))
        assertEquals(InfoQuestion(InfoKind.WEATHER),info("오늘날씨알려줘"))
        assertEquals(InfoQuestion(InfoKind.WEATHER,true),info("내일 비 올까?"))
        assertEquals(InfoQuestion(InfoKind.NEWS),info("오늘 경제 뉴스 알려줘"))
    }

    @Test fun generalKnowledgeIsNotRestrictedToOldTopics(){
        listOf("미국 19대 대통령은 누구냐","인상파 대표적 화가에 대해 설명해줘","에어컨의 원리가 뭐야?",
            "지금 미국 대통령이 누구야","오늘 환율이 얼마야").forEach{
            assertEquals(it,InfoQuestion(InfoKind.GENERAL),info(it))
        }
    }

    @Test fun durationLimitsAudioAndSummary(){
        val sample=VoicePcm(24000,2,16,ByteArray(24000*4*31))
        val limited=sample.limitedToMillis(InfoAnswerLimit.TTS_MS)
        assertEquals(24000*29,limited.frames)
        val source="인상파는 빛과 순간의 인상을 그리는 미술 운동입니다. ".repeat(10)
        val short=InfoAnswerLimit.short(source)
        assertTrue(short.length<=171)
        assertTrue(InfoAnswerLimit.forAudio(short,40_000).length<short.length)
    }

    @Test fun commandsNeverFallIntoGroq() {
        listOf("안방 불 꺼줘","독서실 온도 몇 도야","공기청정기 상태 알려줘","유튜브에서 고양이 틀어줘",
            "아이유의 밤편지 틀어줘","유튜브에서 최신 뉴스 검색해줘","멜론에서 내 재생목록 알려줘",
            "볼륨을 30퍼센트로 맞춰줘","선풍기 켜줄래","우리집 센서가 몇 개야?",
            "외출 모드","취침 모드 실행").forEach { assertNull(it,info(it)) }
    }
}
