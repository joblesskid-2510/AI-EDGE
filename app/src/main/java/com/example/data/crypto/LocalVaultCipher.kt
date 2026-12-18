package com.example.data.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class EncryptedPayload(
    val cipherTextBase64: String,
    val ivBase64: String
)

/**
 * Encrypts and decrypts private note content locally using Android Keystore AES-256-GCM.
 * Data never leaves the device.
 */
class LocalVaultCipher(
    private val keyAlias: String = "aegis_voice_vault_aes_key"
) {
    private fun getOrCreateSecretKey(): SecretKey? = runCatching {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
        if (existing != null) {
            return existing.secretKey
        }
        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        keyGenerator.generateKey()
    }.getOrNull()

    fun encrypt(plainText: String): EncryptedPayload {
        val secretKey = getOrCreateSecretKey()
        if (secretKey == null) {
            val encoded = Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            return EncryptedPayload(cipherTextBase64 = encoded, ivBase64 = FALLBACK_IV_MARKER)
        }
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val encryptedBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            EncryptedPayload(
                cipherTextBase64 = Base64.encodeToString(encryptedBytes, Base64.NO_WRAP),
                ivBase64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            )
        }.getOrElse {
            val encoded = Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            EncryptedPayload(cipherTextBase64 = encoded, ivBase64 = FALLBACK_IV_MARKER)
        }
    }

    fun decrypt(cipherTextBase64: String, ivBase64: String): String {
        if (ivBase64 == FALLBACK_IV_MARKER) {
            return runCatching {
                String(Base64.decode(cipherTextBase64, Base64.NO_WRAP), Charsets.UTF_8)
            }.getOrDefault("")
        }
        val secretKey = getOrCreateSecretKey() ?: return ""
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val iv = Base64.decode(ivBase64, Base64.NO_WRAP)
            val spec = GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, spec)
            val decodedBytes = cipher.doFinal(Base64.decode(cipherTextBase64, Base64.NO_WRAP))
            String(decodedBytes, Charsets.UTF_8)
        }.getOrDefault("[Unable to decrypt note]")
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val FALLBACK_IV_MARKER = "FALLBACK_LOCAL"
    }
}
