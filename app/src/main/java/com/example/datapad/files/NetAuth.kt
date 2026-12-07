package com.example.datapad.files

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Sign-ins for network shares, one per server. Remembered ones are encrypted
 * with a key that never leaves Android's keystore; ZZZ destroys both. One the
 * user chose not to remember lives only as long as the process. Safe from any
 * thread.
 */
class NetAuth(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    private val session = HashMap<String, Login>()

    @Synchronized
    fun get(host: String): Login? {
        val h = host.lowercase()
        session[h]?.let { return it }
        val stored = sp.getString(h, null) ?: return null
        return try {
            val (iv, data) = stored.split(':').map { Base64.decode(it, Base64.NO_WRAP) }
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            val o = JSONObject(String(cipher.doFinal(data), Charsets.UTF_8))
            Login(o.getString("user"), o.getString("password"), o.optString("domain"))
        } catch (e: Exception) {
            Log.w(TAG, "cannot read the saved sign-in: $e")
            sp.edit().remove(h).apply()
            null
        }
    }

    @Synchronized
    fun put(host: String, login: Login, remember: Boolean) {
        val h = host.lowercase()
        session[h] = login
        if (!remember) {
            sp.edit().remove(h).apply()
            return
        }
        try {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val json = JSONObject().put("user", login.user).put("password", login.password).put("domain", login.domain)
            val data = cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
            sp.edit().putString(
                h, Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(data, Base64.NO_WRAP),
            ).apply()
        } catch (e: Exception) {
            Log.w(TAG, "cannot save the sign-in: $e")
        }
    }

    @Synchronized
    fun forget(host: String) {
        session.remove(host.lowercase())
        sp.edit().remove(host.lowercase()).apply()
    }

    /** ZZZ: every sign-in and the key that could read them. */
    @Synchronized
    fun wipe() {
        session.clear()
        sp.edit().clear().commit()
        try {
            keystore().deleteEntry(ALIAS)
        } catch (e: Exception) {
            Log.w(TAG, "cannot delete the key: $e")
        }
    }

    private fun keystore() = KeyStore.getInstance(STORE).apply { load(null) }

    private fun key(): SecretKey {
        (keystore().getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return gen.generateKey()
    }

    companion object {
        const val NAME = "netauth"
        private const val TAG = "NetAuth"
        private const val STORE = "AndroidKeyStore"
        private const val ALIAS = "datapad.netauth"
        private const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
