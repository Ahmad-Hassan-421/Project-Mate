package dev.mate.assistant

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class CredentialUnavailable : IllegalStateException(
    "The credential vault is unavailable. Enter the API key again when secure storage is ready."
)

internal interface CredentialCipher {
    fun seal(plaintext: String): String
    fun open(ciphertext: String): String
}

internal interface CredentialStorage {
    fun get(name: String): String?
    fun put(name: String, value: String?): Boolean
}

/** Stores only sealed credentials and fails closed when the secure storage path fails. */
internal class ApiKeyVault(
    private val storage: CredentialStorage,
    private val cipher: CredentialCipher
) {
    enum class Status { EMPTY, STORED, UNAVAILABLE }

    private val prefix = "KS1:"
    private val unavailable = "UNAVAILABLE"
    private val failedWrites = mutableSetOf<String>()

    @Synchronized
    fun status(name: String): Status = when {
        name in failedWrites -> Status.UNAVAILABLE
        else -> when (val stored = storage.get(name)) {
            null -> Status.EMPTY
            else -> if (stored.startsWith(prefix)) Status.STORED else Status.UNAVAILABLE
        }
    }

    @Synchronized
    fun set(name: String, key: String): Boolean {
        if (key.isBlank()) {
            if (!storage.put(name, null)) return fail(name)
            failedWrites.remove(name)
            return true
        }
        val sealed = try {
            prefix + cipher.seal(key.trim())
        } catch (_: Exception) {
            return fail(name)
        }
        if (!storage.put(name, sealed)) return fail(name)
        failedWrites.remove(name)
        return true
    }

    @Synchronized
    fun read(name: String): String {
        if (name in failedWrites) throw CredentialUnavailable()
        val stored = storage.get(name) ?: return ""
        if (!stored.startsWith(prefix)) throw CredentialUnavailable()
        return try {
            cipher.open(stored.removePrefix(prefix))
        } catch (_: Exception) {
            fail(name)
            throw CredentialUnavailable()
        }
    }

    @Synchronized
    fun migrateLegacy(name: String, stored: String) {
        if (storage.get(name) != null || stored.isBlank()) return
        // Old plaintext values came from the fallback. They require re-entry.
        if (!storage.put(name, if (stored.startsWith(prefix)) stored else unavailable)) {
            fail(name)
        }
    }

    private fun fail(name: String): Boolean {
        failedWrites.add(name)
        storage.put(name, unavailable)
        return false
    }
}

internal class AndroidCredentialCipher(private val alias: String) : CredentialCipher {
    private fun loadKey(create: Boolean): SecretKey {
        val keystore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keystore.getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) throw CredentialUnavailable()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    override fun seal(plaintext: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, loadKey(create = true))
        check(cipher.iv.size == 12)
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(cipher.iv + encrypted)
    }

    override fun open(ciphertext: String): String {
        val packed = Base64.getDecoder().decode(ciphertext)
        require(packed.size > 12 + 16)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, loadKey(create = false), GCMParameterSpec(128, packed, 0, 12))
        return cipher.doFinal(packed, 12, packed.size - 12).toString(Charsets.UTF_8)
    }
}
