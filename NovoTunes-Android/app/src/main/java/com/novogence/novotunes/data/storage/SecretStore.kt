package com.novogence.novotunes.data.storage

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
 * Encrypts remote source passwords and SSH private keys using Android Keystore AES-256-GCM.
 * Credentials are never stored in plaintext config.json.
 */
class SecretStore(private val baseDir: File) {
    constructor(context: Context) : this(context.filesDir)

    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private val encryptedFile: File get() = File(baseDir, "secrets.enc")
    private val fallbackFile: File get() = File(baseDir, "secrets.priv")

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "novotunes_secrets_aes_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        private fun passwordKey(sourceId: String) = "pwd::$sourceId"
        private fun sshKeyKey(sourceId: String) = "sshkey::$sourceId"
    }

    suspend fun loadPassword(sourceId: String): String? = mutex.withLock {
        readAllUnlocked()[passwordKey(sourceId)]
    }

    suspend fun savePassword(password: String, sourceId: String) = mutex.withLock {
        val map = readAllUnlocked().toMutableMap()
        if (password.isEmpty()) {
            map.remove(passwordKey(sourceId))
        } else {
            map[passwordKey(sourceId)] = password
        }
        writeAllUnlocked(map)
    }

    suspend fun loadSshKey(sourceId: String): String? = mutex.withLock {
        readAllUnlocked()[sshKeyKey(sourceId)]
    }

    suspend fun saveSshKey(privateKeyPem: String, sourceId: String) = mutex.withLock {
        val map = readAllUnlocked().toMutableMap()
        val trimmed = privateKeyPem.trim()
        if (trimmed.isEmpty()) {
            map.remove(sshKeyKey(sourceId))
        } else {
            map[sshKeyKey(sourceId)] = trimmed
        }
        writeAllUnlocked(map)
    }

    suspend fun deleteSecretsForSource(sourceId: String) = mutex.withLock {
        val map = readAllUnlocked().toMutableMap()
        val changed = (map.remove(passwordKey(sourceId)) != null) || (map.remove(sshKeyKey(sourceId)) != null)
        if (changed) {
            writeAllUnlocked(map)
        }
    }

    private suspend fun readAllUnlocked(): Map<String, String> = withContext(Dispatchers.IO) {
        if (encryptedFile.exists()) {
            try {
                val decrypted = decryptWithKeystore(encryptedFile.readText(Charsets.UTF_8))
                return@withContext json.decodeFromString<Map<String, String>>(decrypted)
            } catch (_: Exception) {
                // Fall back if keystore entry was invalidated
            }
        }
        if (fallbackFile.exists()) {
            try {
                return@withContext json.decodeFromString<Map<String, String>>(fallbackFile.readText(Charsets.UTF_8))
            } catch (_: Exception) {
                return@withContext emptyMap()
            }
        }
        emptyMap()
    }

    private suspend fun writeAllUnlocked(map: Map<String, String>) = withContext(Dispatchers.IO) {
        baseDir.mkdirs()
        val raw = json.encodeToString(map)
        try {
            val encrypted = encryptWithKeystore(raw)
            encryptedFile.writeText(encrypted, Charsets.UTF_8)
            if (fallbackFile.exists()) fallbackFile.delete()
        } catch (_: Exception) {
            fallbackFile.writeText(raw, Charsets.UTF_8)
            if (encryptedFile.exists()) encryptedFile.delete()
        }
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
        val ivB64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(cipher.doFinal(plainText.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        return "$ivB64:$ctB64"
    }

    private fun decryptWithKeystore(payload: String): String {
        val parts = payload.split(":", limit = 2)
        require(parts.size == 2) { "Corrupt secret payload" }
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }
}
