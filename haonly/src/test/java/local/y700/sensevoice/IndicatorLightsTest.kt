package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class IndicatorLightsTest {
    private val living=NamedTarget("area:living","거실","area",areaId="living")
    private val bedroom=NamedTarget("area:bed","안방","area",areaId="bed")
    private val lamp=NamedTarget("light.ceiling","거실전등","light",areaId="living")
    private val indirect=NamedTarget("light.indirect","거실 간접등","light",areaId="living")
    private val mood=NamedTarget("light.mood","거실 무드등","light",areaId="living")
    private val fanLed=NamedTarget("light.fan_p11_indicator_light","거실 선풍기 LED","light",areaId="living",available=false)
    private val airLed=NamedTarget("light.device_led","공기청정기 LED","light",areaId="living",originalName="Indicator Light")
    private val koreanLed=NamedTarget("light.device_led_2","안방 선풍기 상태 표시등","light",areaId="bed")
    private val all=listOf(living,bedroom,lamp,indirect,mood,fanLed,airLed,koreanLed)
    private val lighting=listOf(lamp.id,indirect.id,mood.id).sorted()

    @Test fun roomAndHomeCommandsLeaveIndicatorsOutOfTheCountAndSendList(){
        val group=requireNotNull(HaIntent.group("거실전등꺼줘",all))
        assertEquals(lighting,group.ids)
        assertEquals(lighting.toSet(),group.available)
        assertEquals(lighting,HaIntent.group("집 전체 전등 꺼 줘",all)?.ids)
        assertEquals(emptyList<String>(),HaIntent.group("안방 전등 꺼 줘",all)?.ids)
        assertEquals(lighting,AreaControl.lights(living,all))
    }

    @Test fun actualUnavailableLightsStillCountAndIndicatorsRemainAddressable(){
        val actualOffline=indirect.copy(available=false)
        val group=requireNotNull(HaIntent.group("거실 전등 꺼 줘",listOf(living,actualOffline,fanLed,airLed)))
        assertEquals(listOf(indirect.id),group.ids)
        assertTrue(group.available.isEmpty())
        assertEquals(koreanLed.id,HaIntent.scoped("안방 선풍기 상태 표시등 꺼 줘",all,95)?.single()?.target?.id)
        assertFalse(HaIntent.isIndicatorLight(NamedTarget("light.shelf","LED 조명","light")))
    }
}
