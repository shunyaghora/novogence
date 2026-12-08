package com.novogence.novochat.data.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores API keys securely using Android Keystore AES-256-GCM encryption by default,
 * with an opt-out fallback to an app-private local JSON file (matching macOS NovoChat).
 */
class SecretStore(private val baseDir: File) {
    constructor(context: Context) : this(context.filesDir)

    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile
    private var useKeystore: Boolean = true

    private val encryptedFile: File get() = File(baseDir, "secrets.enc")
    private val plainFile: File get() = File(baseDir, "secrets.json")

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "novochat_secrets_aes_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }

    suspend fun setUseKeystore(enabled: Boolean) = mutex.withLock {
        val currentMap = readAllUnlocked()
        useKeystore = enabled
        writeAllUnlocked(currentMap)
    }

    suspend fun loadAPIKey(providerID: String): String? = mutex.withLock {
        readAllUnlocked()[providerID]
    }

    suspend fun saveAPIKey(apiKey: String, providerID: String) = mutex.withLock {
        val map = readAllUnlocked().toMutableMap()
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            map.remove(providerID)
        } else {
            map[providerID] = trimmed
        }
        writeAllUnlocked(map)
    }

    private suspend fun readAllUnlocked(): Map<String, String> = withContext(Dispatchers.IO) {
        if (useKeystore && encryptedFile.exists()) {
            try {
                val payload = encryptedFile.readText(Charsets.UTF_8)
                val decrypted = decryptWithKeystore(payload)
                return@withContext json.decodeFromString<Map<String, String>>(decrypted)
            } catch (_: Exception) {
                // Fall back to plain file if keystore entry was invalidated
            }
        }
        if (plainFile.exists()) {
            try {
                return@withContext json.decodeFromString<Map<String, String>>(plainFile.readText(Charsets.UTF_8))
            } catch (_: Exception) {
                return@withContext emptyMap()
            }
        }
        if (encryptedFile.exists()) {
            try {
                val payload = encryptedFile.readText(Charsets.UTF_8)
                val decrypted = decryptWithKeystore(payload)
                return@withContext json.decodeFromString<Map<String, String>>(decrypted)
            } catch (_: Exception) {
                return@withContext emptyMap()
            }
        }
        emptyMap()
    }

    private suspend fun writeAllUnlocked(map: Map<String, String>) = withContext(Dispatchers.IO) {
        baseDir.mkdirs()
        val raw = json.encodeToString(map)
        if (useKeystore) {
            try {
                val encrypted = encryptWithKeystore(raw)
                encryptedFile.writeText(encrypted, Charsets.UTF_8)
                if (plainFile.exists()) plainFile.delete()
                return@withContext
            } catch (_: Exception) {
                // Fallback to app-private file if Android Keystore is unavailable
            }
        }
        plainFile.writeText(raw, Charsets.UTF_8)
        if (encryptedFile.exists()) encryptedFile.delete()
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encryptWithKeystore(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        return "$ivB64:$ctB64"
    }

    private fun decryptWithKeystore(payload: String): String {
        val parts = payload.split(":", limit = 2)
        require(parts.size == 2) { "Corrupt secret payload" }
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        val plain = cipher.doFinal(ciphertext)
        return String(plain, Charsets.UTF_8)
    }
}
