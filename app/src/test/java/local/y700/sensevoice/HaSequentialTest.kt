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

    @Test fun actualKitchenRouting(){
        val catalog=targets+listOf(area("kitchen","주방"),
            light("sink","BESTIN Lights 주방 싱크대","kitchen"),
            light("hob","BESTIN Lights 주방 인덕션","kitchen"),
            light("table","BESTIN Lights 주방 식탁","kitchen"),
            light("indicator_light","공기청정기 Indicator Light","kitchen"),
            NamedTarget("switch.hob","주방 인덕션","switch",areaId="kitchen"))
        fun parse(raw:String):String {
            val spoken=requireNotNull(WakeTranscript.command(raw,"아리야"))
            val text=requireNotNull(HaIntent.lightCommand(spoken,"아리야"))
            assertNull(YouTubeRouter.parse(text))
            assertNull(MusicRouter.parse(text,listOf("주방")))
            return text
        }
        for(raw in listOf("아리야 싱크대불켜줘","주방싱크대불켜줘","아리야싱크대 불 켜 줘",
            "주방 씽크대 불을 켜 주세요.","싱크대 전등 켜줄래요?")){
            val text=parse(raw)
            assertNull(HaIntent.group(text,catalog))
            assertTrue(requireNotNull(HaIntent.power(text)).on)
            assertEquals("light.sink",HaIntent.scoped(text,catalog,95)?.single()?.target?.id)
        }
        val kitchen=requireNotNull(HaIntent.group(parse("주방불켜줘"),catalog))
        assertEquals(setOf("light.sink","light.hob","light.table"),kitchen.ids.toSet())
        assertTrue(kitchen.on)
        for((place,id) in listOf("인덕션" to "hob","식탁" to "table","싱크대" to "sink")){
            val text=parse("아리야주방 "+place+" 조명 꺼 줘")
            assertFalse(requireNotNull(HaIntent.power(text)).on)
            assertEquals("light."+id,HaIntent.scoped(text,catalog,95)?.single()?.target?.id)
        }
        val duplicate=catalog+light("other","안방 싱크대","master")
        assertEquals(2,HaIntent.fixture("싱크대 불 켜줘",duplicate)?.size)
        assertEquals("light.sink",HaIntent.fixture("주방 싱크대 불 켜줘",duplicate)?.single()?.target?.id)
        assertNull(HaIntent.fixture("거실 싱크대 불 켜줘",catalog+area("living","거실")))
        assertNull(HaIntent.lightCommand("주방 불 켜지 마","아리야"))
        assertNull(HaIntent.lightCommand("싱크대 불 켜고 주방 불은 끄지마","아리야"))
    }

    @Test fun agreementMustPreserveScopeAndPower(){
        val devices=listOf(area("k","주방"),light("a","BESTIN Lights 주방 싱크대","k"),
            light("b","주방 식탁","k"),area("l","거실"),light("c","거실 전등","l"))
        fun check(first:String,vararg others:String)=VoiceUpgrade.decide(first,others.toList(),"아리야",devices,false)
        assertEquals(listOf("light.a","light.b"),check("주방 풀 켜줘","주방 불 켜줘","주방불 켜 줘").plan?.ids)
        assertTrue(check("주방 풀 켜줘","주방 불 켜줘").conflict)
        assertTrue(check("주방 불 켜줘","주방 불 꺼줘").conflict)
        assertTrue(check("주방 불 켜줘","거실 불 켜줘").conflict)
        assertTrue(check("싱크대 불 켜줘","주방 불 켜줘").conflict)
        assertFalse(check("주방 불 켜줘","주방 조명 켜줘").conflict)
        val semantic=requireNotNull(VoiceUpgrade.naturalLight("주방에서 설거지하는 쪽만 밝혀줘","아리야"))
        assertEquals(listOf("light.a"),VoiceUpgrade.decide(semantic,emptyList(),"아리야",devices,true).plan?.ids)
        assertTrue(VoiceUpgrade.decide(semantic,emptyList(),"아리야",devices.filterNot{it.id=="light.a"},true).conflict)
        assertNull(VoiceUpgrade.naturalLight("인덕션 켜줘","아리야"))
        assertNull(VoiceUpgrade.naturalLight("거실 불 켜지 마","아리야"))
        assertNull(VoiceUpgrade.naturalLight("멜론에서 음악 틀어 줘","아리야"))
    }
    @Test fun dspProtectsSpeechAndDetectsDelayedPitchShift(){
        val noise=VoiceEnhancer()
        val v=ShortArray(320){(it*33).toShort()}
        repeat(40){assertSame(v,noise.apply(v,90,true))}
        val raw=java.nio.ByteBuffer.allocate(640*100).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        repeat(100){i->repeat(320){j->raw.putShort((4000*kotlin.math.sin((i%17+3)*.045*j)).toInt().toShort())}}
        val echo=VoiceEnhancer(raw.array(),16000,1,16,110)
        var changed=0
        repeat(100){i->
            val frame=ShortArray(320){j->if(i<12)0.toShort() else (1000*kotlin.math.sin(((i-12)%17+3)*.045*j*1.1)).toInt().toShort()}
            val out=echo.apply(frame,80,true)
            if(i<12)assertTrue(out.contentEquals(frame))
            if(!out.contentEquals(frame))changed++
        }
        assertTrue(changed>40)
    }
}
