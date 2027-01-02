package local.y700.sensevoice
import org.junit.Test
import org.junit.Assert.*

class Voice84Test {
    private val t=listOf("거실","안방","주방").flatMapIndexed{i,name->listOf(
        NamedTarget("area:r$i",name,"area",areaId="r$i"),
        NamedTarget("light.l$i",name+" 조명","light",areaId="r$i"),
        NamedTarget("climate.c$i",name+" 난방","climate",areaId="r$i"))}+
        listOf(
            NamedTarget("light.sink","주방 싱크대","light",areaId="r2"),
            NamedTarget("light.table","주방 식탁","light",areaId="r2")
        )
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
        // New 2.7.85 local cases: fixture-only lists, sequential conjunctions, climate, weather+music, music+weather
        val fixtures=plan("싱크대랑 식탁만 켜줘")
        assertEquals(listOf("light.sink","light.table"),fixtures.flatMap{it.group!!.ids})
        assertTrue(fixtures.all{it.group!!.on})
        val seq=plan("거실 불 꺼줘 그리고 아이유 노래 틀어줘")
        assertEquals(2,seq.size)
        assertEquals(false,seq[0].group?.on)
        assertNotNull(seq[1].music)
        val sim=plan("거실 불 끄면서 아이유 노래 틀어줘")
        assertEquals(2,sim.size)
        val temp=plan("안방 불 끄고 온도 23도로 해줘")
        assertEquals(false,temp[0].group?.on)
        assertTrue(temp[1].temperature!!.contains("23도"))
        val dualTemp=plan("거실 24도 안방 23도")
        assertEquals(2,dualTemp.size)
        val infoMusic=plan("오늘 날씨 알려주고 음악 틀어줘")
        assertEquals(InfoKind.WEATHER,infoMusic[0].info?.kind)
        assertEquals(MusicAction.PLAY,infoMusic[1].music?.action)
        val musicInfo=plan("음악 끄고 내일 날씨 알려줘")
        assertEquals(MusicAction.STOP,musicInfo[0].music?.action)
        assertEquals(true,musicInfo[1].info?.tomorrow)
        // Positive media negation including 1-word artist
        assertEquals("뉴진스 노래 틀어줘",CompoundCommandPlanner.positiveMedia("아이유 말고 뉴진스 틀어줘"))
        assertEquals("뉴진스 노래 틀어줘",CompoundCommandPlanner.positiveMedia("아이유 노래 말고 뉴진스 틀어줘"))
        assertNull(CompoundCommandPlanner.positiveMedia("거실 불 끄지 말고 음악 틀어줘"))
        for(s in listOf("너하고 나 틀어줘","사랑하고 싶어 틀어줘","거실 불 끄고 모르는동작","거실 불 끄고 현관 열어줘","거실 불 끄지 말고 음악 틀어줘"))
            assertNull(CompoundCommandPlanner.plan(s,t))
        // Early cancellation stops execution
        var done=0
        CommandExecutor.run(a,{done<1}){done++;MusicReply("ok")}
        assertEquals(1,done)
    }

    @Test fun retriesOnlyFailedStepAndNeverReRunsSucceededStep(){
        val steps=requireNotNull(CompoundCommandPlanner.plan("거실 불 끄고 아이유 노래 틀어줘",t))
        val calls=mutableListOf<Int>()
        var failMusicOnce=true
        val out=CommandExecutor.run(steps,{true}){step->
            val idx=if(step.group!=null) 0 else 1
            calls.add(idx)
            if(idx==1&&failMusicOnce){failMusicOnce=false;MusicReply("멜론 실패",false)}
            else MusicReply("성공-$idx",true)
        }
        assertTrue(out.ok)
        assertEquals(listOf(0,1,1),calls)
    }

    @Test fun groqPlannerValidatesAmbiguousIntentAndBlocksHallucinatedDeviceControl(){
        // Ambiguous utterance with mood complaint + explicit jazz request -> valid music-only step accepted
        val ok=GroqIntentPlanner.validateParsedSteps("좀 어두운데 잔잔한 재즈 좀 틀어줘",listOf("melon" to "잔잔한 재즈 틀어줘"),t)
        assertNotNull(ok)
        assertEquals(1,ok!!.size)
        assertNotNull(ok[0].music)
        // Hallucinated HA light action when user did NOT ask to turn on light -> hard rejected
        assertNull(GroqIntentPlanner.validateParsedSteps("좀 어두운데 잔잔한 재즈 좀 틀어줘",
            listOf("ha" to "거실 불 켜줘","melon" to "잔잔한 재즈 틀어줘"),t))
        // Explicit compound light + music accepted
        val explicit=GroqIntentPlanner.validateParsedSteps("거실 불 좀 꺼주고 잔잔한 재즈 틀어줘",
            listOf("ha" to "거실 불 꺼줘","melon" to "잔잔한 재즈 틀어줘"),t)
        assertNotNull(explicit)
        assertEquals(2,explicit!!.size)
        assertEquals(false,explicit[0].group?.on)
        assertNotNull(explicit[1].music)
        // Doorlock / security always rejected
        assertNull(GroqIntentPlanner.validateParsedSteps("거실 불 끄고 문 열어줘",listOf("ha" to "현관 도어락 열어줘"),t))
    }

    @Test fun reply84DownsampleSuppressesHighFrequencyAliasing(){
        // 48kHz stereo alternating +10000/-10000 Nyquist wave (24kHz) should be strongly attenuated at 16kHz
        val frames=96
        val pcm=ByteArray(frames*4)
        for(i in 0 until frames){
            val v=if(i%2==0) 10000 else -10000
            val lo=(v and 0xff).toByte()
            val hi=((v shr 8) and 0xff).toByte()
            pcm[i*4]=lo;pcm[i*4+1]=hi;pcm[i*4+2]=lo;pcm[i*4+3]=hi
        }
        var maxOut=0
        for(k in 2L until 28L){
            val s=kotlin.math.abs(Reply84.downsampleMono(pcm,48000,k).toInt())
            if(s>maxOut)maxOut=s
        }
        assertTrue("Expected Nyquist suppression < 2000, got $maxOut",maxOut<2000)
    }

    @Test fun groqModelDefaultsAndFallbackCodes(){
        assertEquals("openai/gpt-oss-120b",GroqIntentPlanner.DEFAULT_MODEL)
        assertEquals("openai/gpt-oss-20b",GroqIntentPlanner.DEFAULT_FALLBACK)
        assertTrue(GroqIntentPlanner.shouldFallbackCode(429))
        assertTrue(GroqIntentPlanner.shouldFallbackCode(503))
        assertTrue(GroqIntentPlanner.shouldFallbackCode(404))
        assertFalse(GroqIntentPlanner.shouldFallbackCode(200))
        assertFalse(GroqIntentPlanner.shouldFallbackCode(401))
    }
}