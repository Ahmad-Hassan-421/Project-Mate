package dev.mate.memory

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticated local encryption for single-file `.matebackup` snapshots using
 * PBKDF2WithHmacSHA256 + AES-256-GCM with random salt, random IV, and header AAD.
 */
object BrainCrypto {
    private val magic = "MATEBK01".toByteArray(Charsets.US_ASCII)
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private val rng = SecureRandom()

    fun encrypt(plaintext: ByteArray, passphrase: String): ByteArray {
        require(passphrase.length >= 6) { "Passphrase must be at least 6 characters." }
        val salt = ByteArray(SALT_BYTES).also(rng::nextBytes)
        val iv = ByteArray(IV_BYTES).also(rng::nextBytes)
        val key = deriveKey(passphrase, salt)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(magic)
            val encrypted = cipher.doFinal(plaintext)
            ByteBuffer.allocate(magic.size + SALT_BYTES + IV_BYTES + encrypted.size)
                .put(magic)
                .put(salt)
                .put(iv)
                .put(encrypted)
                .array()
        } catch (e: GeneralSecurityException) {
            throw SecurityException("Failed to encrypt brain backup.", e)
        }
    }

    fun decrypt(envelope: ByteArray, passphrase: String): ByteArray {
        require(passphrase.isNotEmpty()) { "Passphrase cannot be empty." }
        val minSize = magic.size + SALT_BYTES + IV_BYTES + 16
        if (envelope.size < minSize) {
            throw SecurityException("Backup file is corrupted or truncated.")
        }
        val buf = ByteBuffer.wrap(envelope)
        val fileMagic = ByteArray(magic.size).also(buf::get)
        if (!fileMagic.contentEquals(magic)) {
            throw SecurityException("Unrecognized Mate backup file format.")
        }
        val salt = ByteArray(SALT_BYTES).also(buf::get)
        val iv = ByteArray(IV_BYTES).also(buf::get)
        val ciphertext = ByteArray(buf.remaining()).also(buf::get)

        val key = deriveKey(passphrase, salt)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(magic)
            cipher.doFinal(ciphertext)
        } catch (e: GeneralSecurityException) {
            throw SecurityException("Wrong passphrase or tampered backup file.", e)
        }
    }

    private fun deriveKey(passphrase: String, salt: ByteArray): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, ITERATIONS, KEY_BITS)
        return try {
            val derived = factory.generateSecret(spec).encoded
            SecretKeySpec(derived, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
