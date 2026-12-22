package local.y700.sensevoice
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import android.media.AudioDeviceInfo
class VoicePcmTest{
    private fun wav(bits:Int,pcm:ByteArray,channels:Int=1,rate:Int=24000):ByteArray{
        val b=ByteBuffer.allocate(44+pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray());b.putInt(36+pcm.size);b.put("WAVEfmt ".toByteArray());b.putInt(16)
        b.putShort(1);b.putShort(channels.toShort());b.putInt(rate);b.putInt(rate*channels*bits/8);b.putShort((channels*bits/8).toShort());b.putShort(bits.toShort())
        b.put("data".toByteArray());b.putInt(pcm.size);b.put(pcm);return b.array()
    }
    @Test fun cueAndWave(){
        val cue=VoicePcmCodec.cue(true,120)
        assertEquals(2880,cue.frames);assertEquals(16,cue.bits)
        val parsed=VoicePcmCodec.wave(wav(16,byteArrayOf(1,2,3,4)))
        assertArrayEquals(byteArrayOf(1,2,3,4),parsed.data)
        val converted=VoicePcmCodec.wave(wav(8,byteArrayOf(0,128.toByte())))
        assertArrayEquals(byteArrayOf(0,128.toByte(),0,0),converted.data)
    }
    private fun samples(vararg values:Int):ByteArray{
        val b=ByteBuffer.allocate(values.size*2).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach{b.putShort(it.toShort())}
        return b.array()
    }
    @Test fun readyAndEndCuesHaveEqualLeftRight(){
        listOf(true to 120,false to 90).forEach{(start,duration)->
            val source=VoicePcmCodec.cue(start,duration)
            val stereo=source.balancedStereo()
            assertEquals(24000,stereo.rate)
            assertEquals(2,stereo.channels)
            assertEquals(16,stereo.bits)
            assertEquals(source.frames,stereo.frames)
            val mono=ByteBuffer.wrap(source.data).order(ByteOrder.LITTLE_ENDIAN)
            val output=ByteBuffer.wrap(stereo.data).order(ByteOrder.LITTLE_ENDIAN)
            var nonZero=false
            repeat(source.frames){
                val sample=mono.getShort()
                if(sample.toInt()!=0)nonZero=true
                assertEquals(sample,output.getShort())
                assertEquals(sample,output.getShort())
            }
            assertTrue(nonZero)
        }
    }
    @Test fun monoSpeechWavePreservesRateSizeAndAmplitudeInBothChannels(){
        val source=VoicePcmCodec.wave(wav(16,samples(-32768,-12345,0,12345,32767),rate=22050))
        val stereo=source.balancedStereo()
        assertEquals(22050,stereo.rate)
        assertEquals(5,stereo.frames)
        assertEquals(2,stereo.channels)
        assertArrayEquals(samples(-32768,-32768,-12345,-12345,0,0,12345,12345,32767,32767),stereo.data)
    }
    @Test fun stereoSpeechWaveCentersBothInputsWithoutClipping(){
        val source=VoicePcmCodec.wave(wav(16,samples(-32768,-32768,32767,32767,30000,-20000,-3000,1000),channels=2,rate=48000))
        val stereo=source.balancedStereo()
        assertEquals(48000,stereo.rate)
        assertEquals(4,stereo.frames)
        assertEquals(2,stereo.channels)
        assertArrayEquals(samples(-32768,-32768,32767,32767,5000,5000,-1000,-1000),stereo.data)
    }
    @Test fun pcm8SpeechWaveFirstConvertsToPcm16ThenBalances(){
        val source=VoicePcmCodec.wave(wav(8,byteArrayOf(0,128.toByte(),255.toByte(),128.toByte()),channels=2,rate=16000))
        val stereo=source.balancedStereo()
        assertEquals(16000,stereo.rate)
        assertEquals(16,stereo.bits)
        assertEquals(2,stereo.frames)
        assertArrayEquals(samples(-16384,-16384,16256,16256),stereo.data)
    }
    @Test fun routing(){
        assertTrue(RoutedVoiceAudio.routeMatches("internal",AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,1,1))
        assertFalse(RoutedVoiceAudio.routeMatches("internal",AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,1,2))
        assertFalse(RoutedVoiceAudio.routeMatches("bluetooth",AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,1,2))
        assertTrue(RoutedVoiceAudio.routeMatches("bluetooth",AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,1,1))
        assertFalse(RoutedVoiceAudio.routeMatches("system",null,null,null))
    }
}
