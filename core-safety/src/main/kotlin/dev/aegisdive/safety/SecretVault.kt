package dev.aegisdive.safety

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Zero-dependency Android Keystore AES-256-GCM vault (adapted from FlowLite-Android).
 *
 * - Keys are generated inside AndroidKeyStore and never exported to disk or RAM in raw form.
 * - Ciphertext + fresh random GCM IV are persisted in MODE_PRIVATE preferences.
 * - Provides generic [encryptString] / [decryptString] helpers for encrypted Skill Memory.
 * - Separate storage slots prevent accidental cross-provider key reuse (icode-dive pattern).
 */
class SecretVault(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "aegisdive_secret_vault"
        private const val KEY_ALIAS = "aegisdive_master_aes256_key"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128

        const val SLOT_GEMINI_API_KEY = "enc_gemini_api_key"
        const val SLOT_OPENAI_COMPAT_API_KEY = "enc_openai_compat_api_key"
        const val SLOT_CUSTOM_BASE_URL = "enc_custom_base_url"
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setKeySize(256)
            .build()
        kg.init(spec)
        return kg.generateKey()
    }

    fun encryptString(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ciphertext, Base64.NO_WRAP)
    }

    fun decryptString(encoded: String): String? {
        val parts = encoded.split(":")
        if (parts.size != 2) return null
        return runCatching {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ct = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()
    }

    fun saveSecret(slot: String, rawValue: String) {
        val trimmed = rawValue.trim()
        if (trimmed.isEmpty()) {
            clearSecret(slot)
            return
        }
        prefs.edit().putString(slot, encryptString(trimmed)).apply()
    }

    fun getSecret(slot: String): String? {
        val encoded = prefs.getString(slot, null) ?: return null
        return decryptString(encoded)
    }

    fun hasSecret(slot: String): Boolean = !getSecret(slot).isNullOrBlank()

    fun clearSecret(slot: String) {
        prefs.edit().remove(slot).apply()
    }

    fun clearAllSecrets() {
        prefs.edit().clear().apply()
    }
}
