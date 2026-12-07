package dev.mate.memory

import java.nio.ByteBuffer
import java.io.ByteArrayOutputStream
import java.io.InputStream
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
    private val legacyMagic = "MATEBK01".toByteArray(Charsets.US_ASCII)
    private val currentMagic = "MATEBK02".toByteArray(Charsets.US_ASCII)
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val LEGACY_ITERATIONS = 120_000
    private const val ITERATIONS = 600_000
    private const val KEY_BITS = 256
    const val MIN_NEW_PASSPHRASE = 10
    const val MAX_PASSPHRASE = 256
    const val MAX_PLAINTEXT_BYTES = 6 * 1024 * 1024
    const val MAX_ENVELOPE_BYTES = MAX_PLAINTEXT_BYTES + 8 + SALT_BYTES + IV_BYTES + TAG_BITS / 8
    private val rng = SecureRandom()

    fun encrypt(plaintext: ByteArray, passphrase: String): ByteArray {
        require(passphrase.length in MIN_NEW_PASSPHRASE..MAX_PASSPHRASE) { "Use a passphrase of 10 to 256 characters." }
        require(plaintext.size in 1..MAX_PLAINTEXT_BYTES) { "Backup data exceeds the supported 6 MiB limit." }
        val salt = ByteArray(SALT_BYTES).also(rng::nextBytes)
        val iv = ByteArray(IV_BYTES).also(rng::nextBytes)
        val key = deriveKey(passphrase, salt, ITERATIONS)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(currentMagic)
            val encrypted = cipher.doFinal(plaintext)
            ByteBuffer.allocate(currentMagic.size + SALT_BYTES + IV_BYTES + encrypted.size)
                .put(currentMagic)
                .put(salt)
                .put(iv)
                .put(encrypted)
                .array()
        } catch (e: GeneralSecurityException) {
            throw SecurityException("Failed to encrypt brain backup.", e)
        }
    }

    fun decrypt(envelope: ByteArray, passphrase: String): ByteArray {
        require(passphrase.length in 1..MAX_PASSPHRASE) { "Enter a passphrase of up to 256 characters." }
        require(envelope.size <= MAX_ENVELOPE_BYTES) { "Backup file exceeds the supported 6 MiB limit." }
        val minSize = currentMagic.size + SALT_BYTES + IV_BYTES + TAG_BITS / 8
        if (envelope.size <= minSize) {
            throw SecurityException("Backup file is corrupted or truncated.")
        }
        val buf = ByteBuffer.wrap(envelope)
        val fileMagic = ByteArray(currentMagic.size).also(buf::get)
        val iterations = when {
            fileMagic.contentEquals(currentMagic) -> ITERATIONS
            fileMagic.contentEquals(legacyMagic) -> LEGACY_ITERATIONS
            else -> throw SecurityException("Unrecognized Mate backup file format.")
        }
        val salt = ByteArray(SALT_BYTES).also(buf::get)
        val iv = ByteArray(IV_BYTES).also(buf::get)
        val ciphertext = ByteArray(buf.remaining()).also(buf::get)

        val key = deriveKey(passphrase, salt, iterations)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(fileMagic)
            cipher.doFinal(ciphertext)
        } catch (e: GeneralSecurityException) {
            throw SecurityException("Wrong passphrase or tampered backup file.", e)
        }
    }

    fun readEnvelope(input: InputStream): ByteArray {
        val buffer = ByteArray(8192)
        val output = ByteArrayOutputStream()
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return output.toByteArray()
            check(read > 0) { "The backup source stopped providing data." }
            require(output.size() <= MAX_ENVELOPE_BYTES - read) { "Backup file exceeds the supported 6 MiB limit." }
            output.write(buffer, 0, read)
        }
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val chars = passphrase.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, KEY_BITS)
        chars.fill('\u0000')
        return try {
            val derived = factory.generateSecret(spec).encoded
            try { SecretKeySpec(derived, "AES") } finally { derived.fill(0) }
        } finally {
            spec.clearPassword()
        }
    }
}
