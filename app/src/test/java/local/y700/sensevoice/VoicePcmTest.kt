package local.y700.sensevoice
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import android.media.AudioDeviceInfo
class VoicePcmTest{
    private fun wav(bits:Int,pcm:ByteArray):ByteArray{
        val b=ByteBuffer.allocate(44+pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray());b.putInt(36+pcm.size);b.put("WAVEfmt ".toByteArray());b.putInt(16)
        b.putShort(1);b.putShort(1);b.putInt(24000);b.putInt(24000*bits/8);b.putShort((bits/8).toShort());b.putShort(bits.toShort())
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
    @Test fun routing(){
        assertTrue(RoutedVoiceAudio.routeMatches("internal",AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,1,1))
        assertFalse(RoutedVoiceAudio.routeMatches("internal",AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,1,2))
        assertFalse(RoutedVoiceAudio.routeMatches("bluetooth",AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,1,2))
        assertTrue(RoutedVoiceAudio.routeMatches("bluetooth",AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,1,1))
        assertFalse(RoutedVoiceAudio.routeMatches("system",null,null,null))
    }
}
