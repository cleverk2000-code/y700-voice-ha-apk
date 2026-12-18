package local.y700.sensevoice

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.content.pm.PackageManager
import android.media.*
import android.os.*
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.InputType
import android.util.Base64
import android.view.WindowManager
import android.widget.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.KeyStore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// A separate user-authorized HA credential. The existing STT pairing key
// remains STT-only; it never acquires home-control privileges.
internal object AuthVault {
    private const val alias="y700_google_ha_text_v1"
    private fun key():SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (store.getKey(alias,null) as? SecretKey)?.let{return it}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun save(c:Context,origin:String,token:String){
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        cipher.updateAAD(origin.toByteArray(Charsets.UTF_8))
        val encrypted=cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        val encoded=Base64.encodeToString(cipher.iv,Base64.NO_WRAP)+":"+Base64.encodeToString(encrypted,Base64.NO_WRAP)
        check(prefs(c).edit().putString("direct_auth_origin",origin).putString("direct_auth_cipher",encoded).commit())
    }
    fun get(c:Context,origin:String):String?=try{
        val p=prefs(c)
        if(p.getString("direct_auth_origin","")!=origin)null else {
            val v=(p.getString("direct_auth_cipher","")?:"").split(":")
            if(v.size!=2)null else {
                val cipher=Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,Base64.decode(v[0],Base64.NO_WRAP)))
                cipher.updateAAD(origin.toByteArray(Charsets.UTF_8))
                String(cipher.doFinal(Base64.decode(v[1],Base64.NO_WRAP)),Charsets.UTF_8)
            }
        }
    }catch(_:Exception){null}
    fun clear(c:Context){prefs(c).edit().remove("direct_auth_origin").remove("direct_auth_cipher").apply()}
}

