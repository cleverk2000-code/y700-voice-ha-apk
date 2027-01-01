package local.y700.sensevoice

import org.junit.Test
import org.junit.Assert.*

class WakeInteractionTest {
    @Test fun fadeFinishesBeforeDisplayDeadline(){
        for(ms in listOf(15000L,30000L,60000L))for(speed in listOf(300,500,700)){
            assertEquals(ms-350L,FadeTiming.beforeOff(ms,speed)+FadeTiming.duration(speed,false))
        }
        assertEquals(0L,FadeTiming.beforeOff(100L,500))
    }
    @Test fun longVowelsStayOutOfCommands(){
        for(w in listOf("아리야","아리야아","아리야 아","아리야아아","아리야아아아")){
            assertNull(WakeTranscript.command(w,"아리야"))
            assertEquals("멜론에서 봄날 틀어 줘",WakeTranscript.command(w+"멜론에서 봄날 틀어 줘","아리야"))
            assertEquals("거실 불 켜줘",WakeTranscript.command(w+" 거실 불 켜줘","아리야"))
        }
        assertNull(WakeTranscript.command("아아아","아리야"))
        assertEquals("아이유 노래 틀어줘",WakeTranscript.command("아리야아 아이유 노래 틀어줘","아리야"))
    }
    @Test fun quietAndWakeTailKeepReadyBeep(){
        val silent=WakeSuffixGate()
        repeat(WakeSuffixGate.MAX_FRAMES){assertFalse(silent.push(false))}
        val tail=WakeSuffixGate()
        repeat(WakeSuffixGate.MAX_FRAMES){assertFalse(tail.push(it<6))}
    }
    @Test fun sustainedSpeechAndAPauseBothHaveDefinedPaths(){
        val immediate=WakeSuffixGate()
        repeat(8){assertFalse(immediate.push(true))}
        assertTrue(immediate.push(true))
        val afterBriefPause=WakeSuffixGate()
        repeat(10){assertFalse(afterBriefPause.push(false))}
        repeat(2){assertFalse(afterBriefPause.push(true))}
        assertTrue(afterBriefPause.push(true))
    }
    @Test fun boundedLeadPreservesOrderAndClears(){
        val rb=WakeLead(3)
        repeat(6){rb.append(ShortArray(320){_->it.toShort()})}
        val out=rb.take()
        assertEquals(listOf(3,4,5),out.map{it[0].toInt()})
        assertTrue(rb.take().isEmpty())
    }
    @Test fun removesOnlyWakePrefixAndRoutesAllKinds(){
        assertEquals("멜론에서 봄날 틀어 줘",WakeTranscript.command("아리야, 멜론에서 봄날 틀어 줘","아리야"))
        assertEquals("거실 불 켜 줘",WakeTranscript.command("아리야아 거실 불 켜 줘","아리야"))
        assertEquals("유튜브 열어 줘",WakeTranscript.command("유튜브 열어 줘","아리야"))
        assertEquals("내일 날씨",WakeTranscript.command("아리야 내일 날씨","아리야"))
        assertEquals("아리야나 그란데 노래",WakeTranscript.command("아리야나 그란데 노래","아리야"))
        assertEquals("야간 조명 켜 줘",WakeTranscript.command("야간 조명 켜 줘","아리야"))
        assertNull(WakeTranscript.command("아리야아!","아리야"))
        assertNull(WakeTranscript.command("아리야 아리야","아리야"))
        assertNull(WakeTranscript.command("야아","아리야"))
        assertEquals(WakeTranscript.FOLLOW_READY,WakeTranscript.explicit("아리야","아리야"))
        assertEquals("멜론 재생",WakeTranscript.explicit("아리야 멜론 재생","아리야"))
        assertNull(WakeTranscript.explicit("안방도","아리야"))
        assertEquals("멜론에서 재생",WakeTranscript.command("야 멜론에서 재생","아리야"))
        assertEquals("거실 불 켜 줘",WakeTranscript.command("리야 거실 불 켜 줘","아리야"))
        assertEquals("거실 불 켜 줘",WakeTranscript.command("아리야거실 불 켜 줘","아리야"))
        assertEquals("화장실 조명",WakeTranscript.command("아리야화장실 조명","아리야",listOf("화장실")))
    }
    @Test fun followUpRequiresExactAreaOrExplicitReversal(){
        val targets=listOf(NamedTarget("area:bed","안방","area"),NamedTarget("light:hall","복도","light"))
        val last=LightFollowUp("거실",true)
        assertEquals("안방 조명 켜 줘",LightFollowUpGrammar.resolve("안방도",last,targets))
        assertEquals("거실 조명 꺼 줘",LightFollowUpGrammar.resolve("다시 꺼줘",last,targets))
        assertNull(LightFollowUpGrammar.resolve("복도도",last,targets))
        assertNull(LightFollowUpGrammar.resolve("안방도 문 열어",last,targets))
        assertNull(LightFollowUpGrammar.resolve("꺼줘",last,targets))
        assertNull(LightFollowUpGrammar.resolve("안방도",last,targets+NamedTarget("area:bed2","안방","area")))
    }
    @Test fun backgroundAdaptationNeverReducesVoicedFrame(){
        val ambient=WakeAmbient()
        val noisy=ShortArray(320){600}
        repeat(100){ambient.observe(600.0,false);ambient.adapt(noisy,false)}
        assertTrue(ambient.noiseDb() > -50)
        assertTrue(noisy[0] < 600)
        val voice=ShortArray(320){1500}
        ambient.adapt(voice,true)
        assertTrue(voice.all{it==1500.toShort()})
    }
    @Test fun replyVolumeDoesNotRaiseSystemVolume(){
        assertEquals(1f,WakeReplyVolume.level(false,23,-25),0f)
        assertEquals(0.62f,WakeReplyVolume.level(true,23,-25),0f)
        assertTrue(WakeReplyVolume.level(true,12,-33)>=WakeReplyVolume.level(true,12,-62))
        assertTrue(WakeReplyVolume.level(true,12,-30)<=1f)
    }
    @Test fun finalPlaceholderDoesNotDiscardCommandAfterReadyBeep(){
        val utterance="멜론에서 소연의 퇴사할게요 틀어 줘"
        assertEquals(listOf(utterance),FinalRecognition.choices(listOf("", " ", null, utterance,utterance)){it})
    }
    @Test fun finalPlaceholderDoesNotDiscardContinuousCommand(){
        val utterance="멜론에서 소연의 퇴사할게요 틀어 줘"
        assertEquals(listOf(utterance),FinalRecognition.choices(listOf(" ","아리야 "+utterance)){
            WakeTranscript.command(it,"아리야")
        })
        assertEquals(listOf("거실 불 켜줘"),FinalRecognition.choices(listOf("","야 거실 불 켜줘")){
            WakeTranscript.command(it,"아리야")
        })
    }
    @Test fun unsafeFirstRealResultCannotBeReplacedByAlternative(){
        assertTrue(FinalRecognition.choices(listOf("","아리야","거실 불 켜줘")){
            WakeTranscript.command(it,"아리야")
        }.isEmpty())
        assertTrue(FinalRecognition.choices(listOf("","잘 모르겠어","안방도")){
            if(it=="안방도")"안방 조명 켜줘" else null
        }.isEmpty())
    }
    @Test fun emptyFinalCannotRunAnEarlierPartial(){
        val displayOnly="거실 불 켜줘"
        assertTrue(displayOnly.isNotBlank())
        assertTrue(FinalRecognition.choices(emptyList()){it}.isEmpty())
        assertTrue(FinalRecognition.choices(listOf(null,""," ")){it}.isEmpty())
    }
    @Test fun terminalEmptyFinalRecoversSingleCompleteSongOnlyAsMusic(){
        val p=FinalPartialHistory()
        val text="멜론에서 소연의 퇴사할게요 틀어 줘"
        p.observe("멜론에서 소연의",100)
        p.observe(text,300)
        assertTrue(p.recover(emptyList(),false,301,FinalRecoveryMode.COMMAND)?.musicOnly==true)
        p.observe(text,301)
        assertNull(p.recover(emptyList(),true,301,FinalRecoveryMode.NONE))
        assertEquals(text,p.recover(listOf(""),true,301,FinalRecoveryMode.COMMAND)?.text)
        assertTrue(FinalRecoveryPolicy.directMedia(text))
        assertNull(p.recover(listOf("아리야"),true,301,FinalRecoveryMode.COMMAND))
        assertNull(p.recover(emptyList(),true,8000,FinalRecoveryMode.COMMAND))
    }
    @Test fun incompleteAndInvalidLatestPartialCannotRun(){
        val p=FinalPartialHistory()
        p.observe("멜론에서 소연의",100)
        assertNull(p.recover(emptyList(),true,500,FinalRecoveryMode.COMMAND))
        p.observe("유튜브",600)
        assertNull(p.recover(emptyList(),true,900,FinalRecoveryMode.COMMAND))
        p.observe("거실 불 켜줘",1000)
        p.observe(null,1100)
        assertNull(p.recover(emptyList(),true,1200,FinalRecoveryMode.COMMAND))
    }
    @Test fun recoveredHomeCommandNeverBecomesAMediaCommand(){
        val p=FinalPartialHistory()
        p.observe("안방 창문 열어 줘",100)
        assertFalse(FinalRecoveryPolicy.directMedia("안방 창문 열어 줘"))
        assertNull(p.recover(emptyList(),true,150,FinalRecoveryMode.COMMAND))
        p.observe("안방 창문 열어 줘",140)
        val recovered=p.recover(emptyList(),true,150,FinalRecoveryMode.COMMAND)
        assertEquals("안방 창문 열어 줘",recovered?.text)
        assertTrue(recovered!!.stable)
        assertTrue(FinalRecoveryPolicy.affirmative("네 실행해"))
        assertFalse(FinalRecoveryPolicy.affirmative("아니요"))
        assertNull(p.recover(emptyList(),true,150,FinalRecoveryMode.REPLY))
    }
    @Test fun boundedReplyOnlyAcceptsExactAnswer(){
        val p=FinalPartialHistory()
        p.observe("네",100)
        assertNull(p.recover(emptyList(),true,110,FinalRecoveryMode.REPLY))
        p.observe("네",150)
        assertEquals("네",p.recover(emptyList(),true,200,FinalRecoveryMode.REPLY)?.text)
        p.observe("네 거실 불 켜줘",300)
        assertNull(p.recover(emptyList(),true,400,FinalRecoveryMode.REPLY))
        p.observe("2번",500)
        p.observe("2번",550)
        assertEquals("2번",p.recover(emptyList(),true,600,FinalRecoveryMode.REPLY)?.text)
    }
    @Test fun completedRecoveryRoutesUnprefixedMusicThroughExistingParser(){
        val utterance="소연의 퇴사할게요 틀어 줘"
        val p=FinalPartialHistory()
        p.observe(utterance,100)
        p.observe(utterance,110)
        val recovered=p.recover(emptyList(),true,120,FinalRecoveryMode.COMMAND)
        assertEquals(utterance,recovered?.text)
        val normal=MusicRouter.parse(utterance)
        assertNotNull(normal)
        assertEquals(MusicAction.SEARCH,normal!!.action)
        assertEquals(normal,MusicRouter.parse(recovered!!.text))
    }
    @Test fun completeRecoveredHomeAndQuestionStaySameAsNormalFinal(){
        val p=FinalPartialHistory()
        val light="거실 불 켜줘"
        p.observe(light,100)
        p.observe(light,110)
        val recovered=p.recover(emptyList(),true,120,FinalRecoveryMode.COMMAND)
        assertEquals(light,recovered?.text)
        assertEquals(AreaControl.parse(light),AreaControl.parse(recovered!!.text))
        assertNotNull(AreaControl.parse(recovered.text))
        val question="지금 몇 시야"
        p.observe(question,200)
        p.observe(question,210)
        assertEquals(question,p.recover(emptyList(),true,220,FinalRecoveryMode.COMMAND)?.text)
        assertEquals(question,p.recover(emptyList(),false,220,FinalRecoveryMode.COMMAND)?.text)
        assertNull(p.recover(emptyList(),true,220,FinalRecoveryMode.NONE))
    }

    @Test fun singleOrChangedPartialCannotActEvenAfterWaiting(){
        val p=FinalPartialHistory()
        val mode=FinalRecoveryMode.COMMAND
        p.observe("거실 불 켜줘",100)
        assertNull(p.recover(emptyList(),true,1200,mode))
        p.observe("거실 불 켜줘",1800)
        assertNull(p.recover(emptyList(),true,1850,mode))
        p.observe("거실 불 켜줘",1900)
        assertEquals("거실 불 켜줘",p.recover(listOf(" "),false,2000,mode)?.text)
        assertNull(p.recover(listOf("취소"),true,2000,mode))
        assertNull(p.recover(emptyList(),false,3500,mode))
        p.observe("거실 불 꺼줘",3600)
        assertNull(p.recover(emptyList(),true,4000,mode))
    }
    @Test fun weakSuffixKeepsEveryPostWakeFrameWithCue(){
        val gate=WakeSuffixGate()
        val frames=List(10+WakeSuffixGate.MAX_FRAMES){i->shortArrayOf((i+1).toShort())}
        repeat(WakeSuffixGate.MAX_FRAMES){assertFalse(gate.push(it==12||it==14))}
        val seed=gate.handoff(frames,false)
        assertTrue(seed.readyCue)
        assertEquals((11..28).toList(),seed.frames.map{it[0].toInt()})
        assertTrue(frames.take(10).all{it[0].toInt()==0})
        seed.clear()
        assertTrue(frames.all{it[0].toInt()==0})
    }
    @Test fun confirmedSuffixKeepsWarmLeadWithoutCue(){
        val frames=List(19){shortArrayOf(1)}
        val gate=WakeSuffixGate()
        repeat(8){assertFalse(gate.push(true))}
        val seed=gate.handoff(frames,gate.push(true))
        assertFalse(seed.readyCue)
        assertSame(frames,seed.frames)
    }

    @Test fun songWithOneCompleteObservationReachesNormalSearchOnBothRoutes(){
        val phrase="멜론에서 소연의 퇴사할게요 틀어 줘"
        val expected=MusicRouter.parse(phrase)!!
        assertEquals(MusicAction.SEARCH,expected.action)
        assertEquals("소연의 퇴사할게요",expected.query)
        for(value in listOf(phrase,WakeTranscript.command("아리야 "+phrase,"아리야"))){
            for(code in listOf<Int?>(null,7,6)){
                val p=FinalPartialHistory()
                p.observe("멜론에서 소연의",50)
                p.observe(value,100)
                val got=p.recover(emptyList(),false,2100,FinalRecoveryMode.COMMAND,code)!!
                assertTrue(got.musicOnly)
                assertEquals(expected,MusicRouter.parse(got.text))
            }
        }
    }
    @Test fun badOrSupersededRequestsDoNotLeakToOtherRoutes(){
        val p=FinalPartialHistory()
        val phrase="멜론에서 소연의 퇴사할게요 틀어 줘"
        val mode=FinalRecoveryMode.COMMAND
        p.observe(phrase,100)
        assertNull(p.recover(emptyList(),true,200,mode,3))
        assertNull(p.recover(emptyList(),true,200,mode,5))
        assertNull(p.recover(listOf("취소"),true,200,mode))
        assertNull(p.recover(emptyList(),true,200,FinalRecoveryMode.REPLY,7))
        assertNull(p.recover(emptyList(),true,5500,mode,7))
        for(v in listOf("멜론에서 소연의 퇴사할게요","거실 불 켜줘","거실 선풍기 틀어줘","멜론 볼륨 높여","취소",null)){
            p.observe(v,300)
            assertNull(p.recover(emptyList(),true,310,mode,7))
        }
    }
}
