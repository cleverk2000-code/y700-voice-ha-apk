package local.y700.sensevoice
import org.junit.Assert.*
import org.junit.Test
class AreaControlTest{
    private val room=NamedTarget("area:a","가온이방","area",areaId="a")
    private val bath=NamedTarget("area:b","안방화장실","area",areaId="b")
    private val bed=NamedTarget("area:c","안방","area",areaId="c")
    private val hallway=NamedTarget("area:d","복도화장실","area",areaId="d")
    private val all=listOf(room,bath,bed,hallway,NamedTarget("light.a","가온이방 전등1","light",areaId="a"),
        NamedTarget("light.b","가온이방 전등2","light",areaId="a"),
        NamedTarget("light.c","가온이방 전등3","light",areaId="a",available=false),
        NamedTarget("light.d","안방화장실 전등","light",areaId="b"),
        NamedTarget("switch.a","가온이방 스위치","switch",areaId="a"))
    @Test fun areaCommands(){
        assertEquals(AreaLightCommand("가온이방",false),AreaControl.parse("가온이방 전등꺼줘"))
        assertEquals(AreaLightCommand("복도화장실",false),AreaControl.parse("복도화장실 전등 꺼 줘"))
        assertEquals(AreaLightCommand("안방화장실",false),AreaControl.parse("안방 화장실전등꺼줘"))
        assertEquals(AreaLightCommand("가온이방",true),AreaControl.parse("가온이방 전체 조명 켜 줘"))
        assertNull(AreaControl.parse("가온이방 전등1 꺼 줘"))
        assertNull(AreaControl.parse("가온이방 무드등 꺼 줘"))
        assertEquals(listOf("light.a","light.b"),AreaControl.lights(room,all))
        assertEquals(listOf("light.d"),AreaControl.lights(bath,all))
        assertTrue(AreaControl.lights(bed,all).isEmpty())
        assertEquals(listOf(bath),AreaControl.candidates("안방화장실",all,80))
        assertEquals(listOf(bed),AreaControl.candidates("안방",all,80))
        assertEquals("area:b",AreaControl.highlight("안방 화장실 전등 꺼",all.filter{it.domain=="area"}))
    }
}
