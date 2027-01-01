package local.y700.sensevoice
import org.junit.Test
import org.junit.Assert.*

class Voice84Test {
    private val t=listOf("거실","안방","주방").flatMapIndexed{i,name->listOf(
        NamedTarget("area:r$i",name,"area",areaId="r$i"),
        NamedTarget("light.l$i",name+" 조명","light",areaId="r$i"))}
    @Test fun split(){
        fun plan(s:String)=requireNotNull(CompoundCommandPlanner.plan(s,t)){s}
        val a=plan("거실 불 끄고 아이유 노래 틀어줘")
        assertEquals(false,a.first().group?.on)
        assertTrue(a.last().music!!.query.contains("아이유"))
        assertNotNull(plan("아이유 노래 틀고 거실 불 꺼줘").first().music)
        assertEquals(2,plan("거실이랑 안방 불 꺼줘").size)
        assertEquals(2,plan("거실 불 끄고 주방도").size)
        assertEquals(true,plan("거실 불은 끄고 주방은 켜줘").last().group?.on)
        assertEquals(MusicAction.NEXT,plan("볼륨 줄이고 다음곡 틀어줘").last().music?.action)
        assertEquals(true,plan("거실 불 끄기 전에 안방 불 켜줘").first().group?.on)
        for(s in listOf("너하고 나 틀어줘","사랑하고 싶어 틀어줘","거실 불 끄고 모르는동작","거실 불 끄고 현관 열어줘","거실 불 끄지 말고 음악 틀어줘"))
            assertNull(CompoundCommandPlanner.plan(s,t))
        var done=0
        CommandExecutor.run(a,{done<1}){done++;MusicReply("ok")}
        assertEquals(1,done)
    }
}