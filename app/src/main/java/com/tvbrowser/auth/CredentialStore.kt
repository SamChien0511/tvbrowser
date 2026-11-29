package com.tvbrowser.auth

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class SavedCredential(
    val host: String,
    val username: String,
    val password: String,
    val updatedAt: Long
)

interface CredentialCipher {
    fun encrypt(plainText: String): String
    fun decrypt(cipherText: String): String?
}

interface CredentialStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
    fun getAllKeys(): Set<String>
}

class SharedPrefsCredentialStorage(
    private val prefs: SharedPreferences
) : CredentialStorage {
    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String?) {
        val editor = prefs.edit()
        if (value == null) editor.remove(key) else editor.putString(key, value)
        editor.apply()
    }

    override fun getAllKeys(): Set<String> = prefs.all.keys.toSet()
}

/**
 * AES-256-GCM cipher backed by AndroidKeyStore so saved passwords are encrypted at rest.
 */
class AndroidKeyStoreCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS
) : CredentialCipher {

    override fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    override fun decrypt(cipherText: String): String? {
        return try {
            val combined = Base64.decode(cipherText, Base64.NO_WRAP)
            if (combined.size <= GCM_IV_LENGTH) return null
            val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
            val encrypted = combined.copyOfRange(GCM_IV_LENGTH, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(encrypted), StandardCharsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEFAULT_KEY_ALIAS = "tvbrowser_cred_aes_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_BITS = 128
    }
}

/**
 * Per-host encrypted credential store for login auto-fill.
 */
class CredentialStore(
    private val storage: CredentialStorage,
    private val cipher: CredentialCipher
) {

    constructor(context: Context) : this(
        storage = SharedPrefsCredentialStorage(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        ),
        cipher = AndroidKeyStoreCipher()
    )

    fun saveCredential(
        host: String,
        username: String,
        password: String,
        updatedAt: Long = System.currentTimeMillis()
    ): Boolean {
        val normHost = normalizeHost(host)
        if (normHost.isEmpty() || password.isEmpty()) return false
        val encoded = encodePayload(username, password, updatedAt)
        val encrypted = runCatching { cipher.encrypt(encoded) }.getOrNull() ?: return false
        storage.putString(KEY_PREFIX + normHost, encrypted)
        return true
    }

    fun getCredential(host: String): SavedCredential? {
        val normHost = normalizeHost(host)
        if (normHost.isEmpty()) return null
        val encrypted = storage.getString(KEY_PREFIX + normHost) ?: return null
        val plain = runCatching { cipher.decrypt(encrypted) }.getOrNull() ?: return null
        return decodePayload(normHost, plain)
    }

    fun hasDifferentCredential(host: String, username: String, password: String): Boolean {
        if (normalizeHost(host).isEmpty() || password.isEmpty()) return false
        val existing = getCredential(host) ?: return true
        return existing.username != username || existing.password != password
    }

    fun removeCredential(host: String) {
        val normHost = normalizeHost(host)
        if (normHost.isNotEmpty()) {
            storage.putString(KEY_PREFIX + normHost, null)
        }
    }

    fun clearAll() {
        storage.getAllKeys()
            .filter { it.startsWith(KEY_PREFIX) }
            .forEach { storage.putString(it, null) }
    }

    internal fun normalizeHost(host: String): String {
        return host.trim().lowercase(Locale.US).substringBefore(':').trimEnd('.')
    }

    private fun encodePayload(username: String, password: String, updatedAt: Long): String {
        return "${username.length}:$username|${password.length}:$password|$updatedAt"
    }

    private fun decodePayload(host: String, payload: String): SavedCredential? {
        return try {
            val uColon = payload.indexOf(':')
            if (uColon <= 0) return null
            val uLen = payload.substring(0, uColon).toInt()
            val uStart = uColon + 1
            val uEnd = uStart + uLen
            if (uEnd >= payload.length || payload[uEnd] != '|') return null
            val username = payload.substring(uStart, uEnd)

            val pRestStart = uEnd + 1
            val pColon = payload.indexOf(':', pRestStart)
            if (pColon <= pRestStart) return null
            val pLen = payload.substring(pRestStart, pColon).toInt()
            val pStart = pColon + 1
            val pEnd = pStart + pLen
            if (pEnd >= payload.length || payload[pEnd] != '|') return null
            val password = payload.substring(pStart, pEnd)

            val updatedAt = payload.substring(pEnd + 1).toLong()
            SavedCredential(host = host, username = username, password = password, updatedAt = updatedAt)
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val PREFS_NAME = "tvbrowser_credentials"
        private const val KEY_PREFIX = "cred_"
    }
}
