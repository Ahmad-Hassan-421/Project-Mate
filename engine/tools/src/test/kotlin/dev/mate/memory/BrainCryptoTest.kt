package dev.mate.memory

import org.junit.Assert.*
import org.junit.Test

class BrainCryptoTest {

    @Test
    fun encryptDecryptRoundTripAndTamperAndWrongPassphraseRejection() {
        val sampleJson = """{"backupVersion":1,"notes":["Buy groceries","Call Mama"]}""".toByteArray(Charsets.UTF_8)
        val encrypted = BrainCrypto.encrypt(sampleJson, "MateSecret!2026")

        assertFalse(encrypted.decodeToString().contains("Buy groceries"))

        val decrypted = BrainCrypto.decrypt(encrypted, "MateSecret!2026")
        assertArrayEquals(sampleJson, decrypted)

        // Wrong passphrase must fail GCM tag verification
        try {
            BrainCrypto.decrypt(encrypted, "WrongPassphrase")
            fail("Expected SecurityException for wrong passphrase")
        } catch (_: SecurityException) {
            // Expected
        }

        // Tampered ciphertext byte must fail GCM authentication
        val tampered = encrypted.copyOf()
        tampered[tampered.lastIndex - 5] = (tampered[tampered.lastIndex - 5].toInt() xor 0xFF).toByte()
        try {
            BrainCrypto.decrypt(tampered, "MateSecret!2026")
            fail("Expected SecurityException for tampered backup")
        } catch (_: SecurityException) {
            // Expected
        }

        // A short passphrase cannot encrypt a new backup.
        try {
            BrainCrypto.encrypt(sampleJson, "123")
            fail("Expected IllegalArgumentException for weak passphrase")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
    }
}
