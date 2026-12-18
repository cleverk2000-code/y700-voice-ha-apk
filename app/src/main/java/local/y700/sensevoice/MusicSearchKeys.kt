package local.y700.sensevoice

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Separate from the HA/authenticated playback credentials. Never writes a cleartext provider key. */
internal object MusicSearchKeys {
    private const val alias="slideshow_music_search_keys_v1"
    private const val slot="music_search_keys_encrypted_v1"
    private val keyForm=Regex("[A-Za-z0-9._~+/=-]{5,220}")
    data class Keys(val kakao:String="")
    @Synchronized private fun key():SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        return (store.getKey(alias,null) as? SecretKey)?:KeyGenerator.getInstance("AES","AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    @Synchronized fun read(c:Context):Keys=runCatching {
        val parts=prefs(c).getString(slot,null)?.split(":")?:return@runCatching Keys()
        require(parts.size==2)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)))
        val json=JSONObject(String(cipher.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)),Charsets.UTF_8))
        val kakao=json.optString("kakao").takeIf{keyForm.matches(it)}.orEmpty()
        // Strip previously stored providers on first access; retain the existing Kakao key.
        if(json.length()>1)runCatching{write(c,kakao)}
        Keys(kakao)
    }.getOrDefault(Keys())
    @Synchronized fun save(c:Context,provided:String):Boolean=runCatching{
        val kakao=provided.trim().ifEmpty{read(c).kakao}
        require(kakao.isEmpty()||keyForm.matches(kakao))
        write(c,kakao)
    }.getOrDefault(false)
    @Synchronized private fun write(c:Context,kakao:String):Boolean {
        if(kakao.isEmpty())return clear(c)
        val json=JSONObject().put("kakao",kakao)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        val encrypted=Base64.encodeToString(cipher.iv,Base64.NO_WRAP)+":"+Base64.encodeToString(cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8)),Base64.NO_WRAP)
        return prefs(c).edit().putString(slot,encrypted).commit()
    }
    @Synchronized fun clear(c:Context)=prefs(c).edit().remove(slot).commit()
}
