package com.televault.app.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class StoredCredentials(
    val apiId: Int,
    val apiHash: String,
    val isSessionActive: Boolean
) {
    val hasValidApiKeys: Boolean get() = apiId > 0 && apiHash.isNotBlank()
}

/**
 * Hardware/Keystore-backed encrypted local storage for Telegram api_id, api_hash,
 * and persistent session state using AES-256-GCM via AndroidKeyStore.
 *
 * Avoids deprecated EncryptedSharedPreferences while keeping credentials strictly
 * encrypted at rest and never backed up (android:allowBackup="false").
 */
class SecureCredentialStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private val _credentials = MutableStateFlow(readCredentials())
    val credentials: StateFlow<StoredCredentials?> = _credentials.asStateFlow()

    @Synchronized
    fun saveApiCredentials(apiId: Int, apiHash: String, sessionActive: Boolean = false) {
        val cleanHash = apiHash.trim()
        prefs.edit()
            .putString(KEY_API_ID, encrypt(apiId.toString()))
            .putString(KEY_API_HASH, encrypt(cleanHash))
            .putBoolean(KEY_SESSION_ACTIVE, sessionActive)
            .commit()
        _credentials.value = StoredCredentials(apiId, cleanHash, sessionActive)
    }

    @Synchronized
    fun setSessionActive(active: Boolean) {
        val current = readCredentials() ?: return
        prefs.edit()
            .putBoolean(KEY_SESSION_ACTIVE, active)
            .commit()
        _credentials.value = current.copy(isSessionActive = active)
    }

    @Synchronized
    fun readCredentials(): StoredCredentials? {
        return try {
            val encId = prefs.getString(KEY_API_ID, null) ?: return null
            val encHash = prefs.getString(KEY_API_HASH, null) ?: return null
            val apiId = decrypt(encId).toIntOrNull() ?: return null
            val apiHash = decrypt(encHash)
            if (apiId <= 0 || apiHash.isBlank()) return null
            val active = prefs.getBoolean(KEY_SESSION_ACTIVE, false)
            StoredCredentials(apiId = apiId, apiHash = apiHash, isSessionActive = active)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Wipes api_id, api_hash, and session state from encrypted local storage.
     * Also removes the Keystore key alias so no residual key material remains.
     */
    @Synchronized
    fun clearAll() {
        prefs.edit().clear().commit()
        try {
            if (keyStore.containsAlias(KEY_ALIAS)) {
                keyStore.deleteEntry(KEY_ALIAS)
            }
        } catch (_: Exception) {
            // Best-effort keystore cleanup
        }
        _credentials.value = null
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLen = combined[0].toInt() and 0xFF
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val KEY_ALIAS = "televault_master_key_v1"
        private const val PREFS_NAME = "televault_secure_credentials"
        private const val KEY_API_ID = "enc_api_id"
        private const val KEY_API_HASH = "enc_api_hash"
        private const val KEY_SESSION_ACTIVE = "session_active"
    }
}
