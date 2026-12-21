package local.y700.sensevoice

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object GroqKeyVault {
    private const val ALIAS="y700_groq_information_v1"
    private const val PREF="voice_groq_cipher"
    private fun key(create:Boolean):SecretKey? {
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (store.getKey(ALIAS,null) as? SecretKey)?.let{return it}
        if(!create)return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    @Synchronized fun save(c:Context,value:String){
        require(value.length in 20..256 && value.startsWith("gsk_") && value.all{it.isLetterOrDigit()||it=='_'||it=='-'})
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,checkNotNull(key(true)))
        val encoded=Base64.encodeToString(cipher.iv,Base64.NO_WRAP)+":"+
            Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)),Base64.NO_WRAP)
        check(prefs(c).edit().putString(PREF,encoded).commit())
    }
    @Synchronized fun get(c:Context):String?=runCatching{
        val parts=prefs(c).getString(PREF,null)?.split(':')?:return null
        val secret=key(false)?:return null
        if(parts.size!=2)return null
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,secret,GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)),Charsets.UTF_8)
    }.getOrNull()
    fun configured(c:Context)=prefs(c).contains(PREF)
    @Synchronized fun clear(c:Context){
        check(prefs(c).edit().remove(PREF).commit())
    }
}
