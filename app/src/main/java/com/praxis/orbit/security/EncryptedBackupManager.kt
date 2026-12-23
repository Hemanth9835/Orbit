package com.praxis.orbit.security

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Offline user-passphrase-encrypted backup serializer (.orbitbackup) using
 * PBKDF2WithHmacSHA256 (120,000 iterations) + AES-256-GCM + SHA-256 payload integrity digest.
 * Supports ORBIT_BACKUP_V2 (with integrity digest) and backward-compatible ORBIT_BACKUP_V1 decryption.
 */
object EncryptedBackupManager {

    private const val ITERATIONS = 120_000
    private const val KEY_LENGTH_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val FORMAT_HEADER_V1 = "ORBIT_BACKUP_V1"
    private const val FORMAT_HEADER_V2 = "ORBIT_BACKUP_V2"

    fun encryptBackupPayload(plainJson: String, password: String): String {
        require(password.length >= 6) { "Backup passphrase must be at least 6 characters." }
        val plainBytes = plainJson.toByteArray(Charsets.UTF_8)
        val payloadSha256 = sha256Hex(plainBytes)
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { SecureRandom().nextBytes(it) }

        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val ciphertext = cipher.doFinal(plainBytes)

        val encoder = Base64.getEncoder()
        return "$FORMAT_HEADER_V2:${encoder.encodeToString(salt)}:${encoder.encodeToString(iv)}:$payloadSha256:${encoder.encodeToString(ciphertext)}"
    }

    fun decryptBackupPayload(encryptedBundle: String, password: String): String {
        val parts = encryptedBundle.trim().split(":")
        val decoder = Base64.getDecoder()

        return when {
            parts.size == 5 && parts[0] == FORMAT_HEADER_V2 -> {
                val salt = decoder.decode(parts[1])
                val iv = decoder.decode(parts[2])
                val expectedSha256 = parts[3].trim().lowercase(Locale.ROOT)
                val ciphertext = decoder.decode(parts[4])

                val key = deriveKey(password, salt)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                val plainBytes = cipher.doFinal(ciphertext)
                val actualSha256 = sha256Hex(plainBytes)
                require(actualSha256 == expectedSha256) {
                    "Backup integrity check failed (SHA-256 mismatch)."
                }
                String(plainBytes, Charsets.UTF_8)
            }

            parts.size == 4 && parts[0] == FORMAT_HEADER_V1 -> {
                val salt = decoder.decode(parts[1])
                val iv = decoder.decode(parts[2])
                val ciphertext = decoder.decode(parts[3])

                val key = deriveKey(password, salt)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                val plainBytes = cipher.doFinal(ciphertext)
                String(plainBytes, Charsets.UTF_8)
            }

            else -> throw IllegalArgumentException("Invalid Orbit backup format.")
        }
    }

    suspend fun encryptBackupPayloadAsync(plainJson: String, password: String): String =
        withContext(Dispatchers.Default) {
            encryptBackupPayload(plainJson, password)
        }

    suspend fun decryptBackupPayloadAsync(encryptedBundle: String, password: String): String =
        withContext(Dispatchers.Default) {
            decryptBackupPayload(encryptedBundle, password)
        }

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_LENGTH_BITS)
        val secret = factory.generateSecret(spec).encoded
        return SecretKeySpec(secret, "AES")
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(Locale.ROOT, it) }
    }
}
