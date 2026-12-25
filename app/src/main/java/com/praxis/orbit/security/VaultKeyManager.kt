package com.praxis.orbit.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore key wrapper for SQLCipher database encryption.
 * Generates a 256-bit random passphrase and wraps it with an AES-GCM master key in AndroidKeyStore.
 */
object VaultKeyManager {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val MASTER_KEY_ALIAS = "orbit_vault_master_key_v1"
    private const val PREFS_NAME = "orbit_vault_key_prefs"
    private const val KEY_WRAPPED_PASSPHRASE = "wrapped_db_passphrase"
    private const val KEY_IV = "wrapped_db_iv"

    @Synchronized
    fun getOrCreateDatabasePassphrase(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existingWrapped = prefs.getString(KEY_WRAPPED_PASSPHRASE, null)
        val existingIv = prefs.getString(KEY_IV, null)

        if (existingWrapped != null && existingIv != null) {
            return unwrapPassphrase(existingWrapped, existingIv)
        }

        val rawSecret = ByteArray(32)
        SecureRandom().nextBytes(rawSecret)
        // Store as URL-safe/hex ASCII so both SQLCipher ATTACH KEY '...' and SupportOpenHelperFactory match cleanly.
        val passphraseAscii = rawSecret.joinToString("") { "%02x".format(it) }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
        val encrypted = cipher.doFinal(passphraseAscii.toByteArray(Charsets.UTF_8))

        prefs.edit()
            .putString(KEY_WRAPPED_PASSPHRASE, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()

        return passphraseAscii
    }

    @Synchronized
    fun destroyKeyMaterial(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
        try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(MASTER_KEY_ALIAS)) {
                ks.deleteEntry(MASTER_KEY_ALIAS)
            }
        } catch (_: Exception) {
            // Best-effort keystore deletion
        }
    }

    private fun unwrapPassphrase(wrappedB64: String, ivB64: String): String {
        val wrapped = Base64.decode(wrappedB64, Base64.NO_WRAP)
        val iv = Base64.decode(ivB64, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(128, iv))
        val plainBytes = cipher.doFinal(wrapped)
        return String(plainBytes, Charsets.UTF_8)
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(MASTER_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
