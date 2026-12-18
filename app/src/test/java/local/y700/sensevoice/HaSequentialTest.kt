package local.y700.sensevoice

import org.junit.Assert.*
import org.junit.Test

class HaSequentialTest{
    private fun area(id:String,name:String)=NamedTarget("area:"+id,name,"area",emptyList(),id)
    private fun light(id:String,name:String,area:String)=NamedTarget("light."+id,name,"light",emptyList(),area)
    private val targets=listOf(area("master","안방"),area("kid","가온이방"),area("study","서재"),
        light("a","안방조명1","master"),light("b","안방조명2","master"),light("k","가온이방 스마트 무드등 Switch","kid"),
        light("o","블루 무드등","study"),light("p","서재 펜던트 조명","study"))
    @Test fun roomPhrasesStayInsideRealRegistryArea(){
        assertEquals(listOf("light.a","light.b"),HaIntent.group("안방 전등 꺼 줘",targets)?.ids)
        assertEquals("light.k",HaIntent.scoped("가온이방 무드등 켜 줘",targets,95)?.single()?.target?.id)
        assertEquals("light.p",HaIntent.scoped("서재 펜던트 켜 줘",targets,90)?.single()?.target?.id)
        assertEquals("light.a",HaIntent.scoped("안방 조명1 꺼 줘",targets,80)?.single()?.target?.id)
        assertTrue(HaIntent.scoped("안방 무드등 켜 줘",targets,80).orEmpty().isEmpty())
        assertNull(HaIntent.group("메인 침실 전등 끄기",targets))
        assertEquals(5,HaIntent.group("집 전체 전등 꺼 줘",targets)?.ids?.size)
    }
    @Test fun groupOfNonLightGetsOwnDomainAndSelection(){
        val units=targets+listOf(NamedTarget("fan.a","안방 책상 공청기","fan",areaId="master"),
            NamedTarget("fan.b","안방 벽 공기청정기","fan",areaId="master"),
            NamedTarget("fan.k","가온이방 공청기","fan",areaId="kid"))
        assertEquals(listOf("fan.a","fan.b"),HaIntent.group("안방 공기청정기 모두 꺼 줘",units)?.ids)
        assertEquals(2,HaIntent.scoped("안방 공기청정기 꺼 줘",units,80)?.size)
        assertNull(HaIntent.group("안방 공기청정기 꺼 줘",units))
    }
    @Test fun retriesOnlyTheOneLeftAndChecksItsFinalState(){
        val events=mutableListOf<String>()
        val result=HaBatch.run(listOf("light.a","light.b","light.c","light.a"),setOf("light.a","light.b","light.c"),false,{true},
            {events.add("wait:"+it)},{id,on->events.add(id+":"+on)},{
                events.add("read")
                mapOf("light.a" to "off","light.b" to if(events.count{it=="read"}==1)"on" else "off","light.c" to "unavailable")
            })
        assertEquals(listOf("light.a:false","wait:500","light.b:false","wait:500","light.c:false","wait:500","read","light.b:false","wait:500","read"),events)
        assertEquals(setOf("light.a","light.b"),result.confirmed)
        assertEquals(listOf("light.b"),result.retried)
    }
    @Test fun noBlindRetryWhenReadFails(){
        var sends=0
        val ids=listOf("fan.a")
        val result=HaBatch.run(ids,ids.toSet(),true,{true},{},{_,_->sends++},{error("offline")})
        assertEquals(1,sends)
        assertNull(result.confirmed)
        assertFalse(result.reply("팬",true).contains("켰습니다"))
    }
    @Test fun retryPassAlsoHasHalfSecondBetweenDevices(){
        var count=0
        val events=mutableListOf<String>()
        val ids=listOf("light.a","light.b")
        val r=HaBatch.run(ids,ids.toSet(),true,{true},{events.add(it.toString())},{id,_->events.add(id)},{
            count++;events.add("read");ids.associateWith{if(count==1)"off" else "on"}
        })
        assertEquals(listOf("light.a","500","light.b","500","read","light.a","500","light.b","500","read"),events)
        assertEquals(ids.toSet(),r.confirmed)
    }
}
