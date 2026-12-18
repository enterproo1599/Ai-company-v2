package com.example.data.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface AesGcmCipher {
    fun encrypt(plainText: String): String
    fun decrypt(cipherPayload: String): String
}

/**
 * Hardware/OS-backed AES-256-GCM cipher using AndroidKeyStore.
 * Never logs keys or plaintext payloads.
 */
class AndroidKeyStoreCipher(
    private val keyAlias: String = DEFAULT_MASTER_KEY_ALIAS
) : AesGcmCipher {

    override fun encrypt(plainText: String): String {
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val encryptedBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + encryptedBytes.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(encryptedBytes, 0, combined, 1 + iv.size, encryptedBytes.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    override fun decrypt(cipherPayload: String): String {
        val combined = Base64.decode(cipherPayload, Base64.NO_WRAP)
        require(combined.size > 2) { "Corrupted encrypted payload" }
        val ivLength = combined[0].toInt() and 0xFF
        require(combined.size > 1 + ivLength) { "Invalid IV length in encrypted payload" }
        val iv = combined.copyOfRange(1, 1 + ivLength)
        val encryptedBytes = combined.copyOfRange(1 + ivLength, combined.size)
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        val decrypted = cipher.doFinal(encryptedBytes)
        return String(decrypted, Charsets.UTF_8)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEFAULT_MASTER_KEY_ALIAS = "ai_company_vault_master_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}

interface KeyVault {
    suspend fun saveKey(alias: String, plainKey: String)
    suspend fun getKey(alias: String): String?
    suspend fun deleteKey(alias: String)
    suspend fun hasKey(alias: String): Boolean
    suspend fun getMaskedPreview(alias: String): String?
}

class DataStoreKeyVault(
    private val dataStore: DataStore<Preferences>,
    private val cipher: AesGcmCipher
) : KeyVault {

    override suspend fun saveKey(alias: String, plainKey: String) {
        val trimmed = plainKey.trim()
        if (trimmed.isEmpty()) {
            deleteKey(alias)
            return
        }
        val encrypted = cipher.encrypt(trimmed)
        val mask = buildMask(trimmed)
        dataStore.edit { prefs ->
            prefs[encKey(alias)] = encrypted
            prefs[maskKey(alias)] = mask
        }
    }

    override suspend fun getKey(alias: String): String? {
        val prefs = dataStore.data.first()
        val encrypted = prefs[encKey(alias)] ?: return null
        return runCatching { cipher.decrypt(encrypted) }.getOrNull()
    }

    override suspend fun deleteKey(alias: String) {
        dataStore.edit { prefs ->
            prefs.remove(encKey(alias))
            prefs.remove(maskKey(alias))
        }
    }

    override suspend fun hasKey(alias: String): Boolean {
        val prefs = dataStore.data.first()
        return prefs.contains(encKey(alias))
    }

    override suspend fun getMaskedPreview(alias: String): String? {
        val prefs = dataStore.data.first()
        return prefs[maskKey(alias)]
    }

    private fun encKey(alias: String) = stringPreferencesKey("enc_$alias")
    private fun maskKey(alias: String) = stringPreferencesKey("mask_$alias")

    private fun buildMask(plainKey: String): String {
        return if (plainKey.length >= 8) {
            "••••${plainKey.takeLast(4)}"
        } else {
            "••••"
        }
    }
}
