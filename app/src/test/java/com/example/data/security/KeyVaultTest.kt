package com.example.data.security

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KeyVaultTest {

    /**
     * JVM AES-256-GCM test cipher (since AndroidKeyStore hardware provider is absent in Robolectric).
     */
    private class JvmAesGcmCipher : AesGcmCipher {
        private val secretKey: SecretKey = KeyGenerator.getInstance("AES").apply {
            init(256)
        }.generateKey()

        override fun encrypt(plainText: String): String {
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(1 + iv.size + encrypted.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(encrypted, 0, combined, 1 + iv.size, encrypted.size)
            return Base64.getEncoder().encodeToString(combined)
        }

        override fun decrypt(cipherPayload: String): String {
            val combined = Base64.getDecoder().decode(cipherPayload)
            val ivLen = combined[0].toInt() and 0xFF
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val encrypted = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            return String(cipher.doFinal(encrypted), Charsets.UTF_8)
        }
    }

    @Test
    fun saveDecryptMaskAndDelete_roundTripWorksWithoutPlaintextStorage() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dsFile = File(context.filesDir, "test_vault_${System.nanoTime()}.preferences_pb")
        val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
            produceFile = { dsFile }
        )
        val cipher = JvmAesGcmCipher()
        val vault = DataStoreKeyVault(dataStore, cipher)

        val rawSecret = "sk-test-1234567890abcdef5678"
        vault.saveKey("alias_1", rawSecret)

        assertTrue(vault.hasKey("alias_1"))
        assertEquals(rawSecret, vault.getKey("alias_1"))
        assertEquals("••••5678", vault.getMaskedPreview("alias_1"))

        val fileContents = dsFile.readText(Charsets.ISO_8859_1)
        assertFalse("Raw key must never appear in DataStore file", fileContents.contains(rawSecret))
        assertNotEquals(rawSecret, cipher.encrypt(rawSecret))

        vault.deleteKey("alias_1")
        assertFalse(vault.hasKey("alias_1"))
        assertNull(vault.getKey("alias_1"))
        assertNull(vault.getMaskedPreview("alias_1"))
        dsFile.delete()
    }
}
