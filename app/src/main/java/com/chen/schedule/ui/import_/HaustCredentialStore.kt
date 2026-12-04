package com.chen.schedule.ui.import_

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 参考 kexiaomiao 的 SchoolCredentialsPlugin：
 * 使用 AndroidKeyStore AES-256-GCM 在本机加密保存/读取教务凭据，不落明文。
 */
internal class HaustCredentialStore(private val context: Context) {
    data class Credential(val username: String, val password: String)

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun prefs() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun read(): Credential? = runCatching {
        val p = prefs()
        val ciphertext = p.getString(CIPHERTEXT, null) ?: return null
        val ivEncoded = p.getString(IV, null) ?: return null
        val key = keyStore().getKey(KEY_ALIAS, null) as? SecretKey
            ?: throw GeneralSecurityException("Credential key unavailable")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val iv = Base64.decode(ivEncoded, Base64.NO_WRAP)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plain = cipher.doFinal(Base64.decode(ciphertext, Base64.NO_WRAP))
        val payload = JSONObject(String(plain, StandardCharsets.UTF_8))
        val username = payload.optString("username", "")
        val password = payload.optString("password", "")
        if (username.isBlank() || password.isBlank()) null else Credential(username, password)
    }.getOrNull()

    @Synchronized
    fun write(username: String, password: String): Boolean {
        if (username.isBlank() || password.isBlank()) return false
        return runCatching {
            val store = keyStore()
            val key = (store.getKey(KEY_ALIAS, null) as? SecretKey) ?: run {
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
                generator.init(
                    KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
                generator.generateKey()
            }
            val payload = JSONObject().put("username", username).put("password", password)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val encrypted = cipher.doFinal(payload.toString().toByteArray(StandardCharsets.UTF_8))
            prefs().edit()
                .putString(CIPHERTEXT, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .putString(IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .commit()
        }.getOrDefault(false)
    }

    @Synchronized
    fun clear(): Boolean = runCatching {
        val cleared = prefs().edit().clear().commit()
        val store = keyStore()
        if (store.containsAlias(KEY_ALIAS)) {
            store.deleteEntry(KEY_ALIAS)
        }
        cleared
    }.getOrDefault(false)

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "haust.school-credentials.v1"
        const val PREFS = "haust_school_credentials"
        const val CIPHERTEXT = "ciphertext"
        const val IV = "iv"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
    }
}
