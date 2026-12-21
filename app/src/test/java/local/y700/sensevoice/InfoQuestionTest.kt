package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class InfoQuestionTest {
    private fun info(text:String)=InfoQuestionRouter.parse(text){MusicRouter.areaPrefix(it,listOf("독서실"))}

    @Test fun everydayQuestionsKeepTheirSource() {
        assertEquals(InfoQuestion(InfoKind.GENERAL),info("Description 영어 뜻이 뭐야?"))
        assertEquals(InfoQuestion(InfoKind.GENERAL),info("무지개는 왜 생겨?"))
        assertEquals(InfoQuestion(InfoKind.WEATHER),info("오늘날씨알려줘"))
        assertEquals(InfoQuestion(InfoKind.WEATHER,true),info("내일 비 올까?"))
        assertEquals(InfoQuestion(InfoKind.NEWS),info("오늘 경제 뉴스 알려줘"))
    }

    @Test fun commandsNeverFallIntoGroq() {
        listOf("안방 불 꺼줘","독서실 온도 몇 도야","공기청정기 상태 알려줘","유튜브에서 고양이 틀어줘",
            "아이유의 밤편지 틀어줘","유튜브에서 최신 뉴스 검색해줘","멜론에서 내 재생목록 알려줘",
            "볼륨을 30퍼센트로 맞춰줘","선풍기 켜줄래","우리집 센서가 몇 개야?",
            "오늘 환율이 얼마야","최신 주가 알려줘").forEach { assertNull(it,info(it)) }
    }
}
