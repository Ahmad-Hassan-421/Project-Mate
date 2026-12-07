package dev.mate.memory

import dev.mate.tools.JsonCodec
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class BrainBackupFormatTest {
    @Test fun legacyHeaderAndSchemaRemainReadable() {
        val plaintext = JsonCodec.encode(snapshot(version = 1, schema = 5)).toByteArray()
        val envelope = encryptLegacy(plaintext, "fixture")
        val read = BrainBackupFormat.decode(BrainCrypto.decrypt(envelope, "fixture"), 8)
        assertEquals(1, read.version)
        assertEquals(1, read.count("notes"))
        assertEquals("Fixture note", read.rows("notes").single()["content"])

        val current = BrainCrypto.encrypt(JsonCodec.encode(snapshot()).toByteArray(), "synthetic phrase")
        assertEquals("MATEBK02", current.copyOfRange(0, 8).decodeToString())
        assertEquals(2, BrainBackupFormat.decode(BrainCrypto.decrypt(current, "synthetic phrase"), 8).version)
        current[7] = '1'.code.toByte()
        assertTrue(runCatching { BrainCrypto.decrypt(current, "synthetic phrase") }.exceptionOrNull() is SecurityException)
    }

    @Test fun boundedEnvelopeAndJsonRejectInvalidOrUnsupportedInputs() {
        val max = ByteArray(BrainCrypto.MAX_ENVELOPE_BYTES)
        assertEquals(max.size, BrainCrypto.readEnvelope(ByteArrayInputStream(max)).size)
        assertThrows(IllegalArgumentException::class.java) { BrainCrypto.readEnvelope(ByteArrayInputStream(ByteArray(max.size + 1))) }
        assertThrows(IllegalArgumentException::class.java) { BrainCrypto.decrypt(ByteArray(max.size + 1), "synthetic phrase") }
        assertThrows(IllegalArgumentException::class.java) { BrainBackupFormat.decode(byteArrayOf(0xc3.toByte()), 8) }
        val future = snapshot(schema = 9)
        assertThrows(IllegalArgumentException::class.java) { decode(future) }
        assertThrows(IllegalArgumentException::class.java) { decode(snapshot() + ("geminiApiKey" to "synthetic-only")) }
        assertThrows(IllegalArgumentException::class.java) { decode(snapshot() + ("notes" to listOf("malformed"))) }
        assertThrows(IllegalArgumentException::class.java) { decode(snapshot() + ("notes" to List(2_501) { emptyMap<String, String>() })) }
    }

    @Test fun sensitiveSectionsAreSeparateAndStrictlyTyped() {
        val guard = mapOf("kind" to "PHONE", "displayName" to "Fixture", "identifier" to "+15550100", "normalizedKey" to "+15550100",
            "muteMessages" to true, "autoAnswer" to true, "createdAt" to 1L, "enabled" to false)
        val fixture = snapshot() + ("bannedPeople" to listOf(guard))
        assertEquals(1, decode(fixture).count("bannedPeople"))
        assertThrows(IllegalArgumentException::class.java) { decode(fixture + ("bannedPeople" to listOf(guard + ("enabled" to "false")))) }
        assertEquals(listOf("bannedPeople"), BrainBackupGroup.GUARD.sections)
        assertTrue(BrainBackupGroup.GUARD.sensitive)
        assertTrue(BrainBackupGroup.TRUST.sensitive)
        assertFalse(BrainBackupGroup.NOTES.sensitive)
        assertThrows(IllegalArgumentException::class.java) { decode(snapshot() + ("appNicknames" to mapOf("com.fixture" to listOf(12)))) }
    }

    private fun decode(root: Map<String, Any?>) = BrainBackupFormat.decode(JsonCodec.encode(root).toByteArray(), 8)

    private fun snapshot(version: Int = 2, schema: Int = 8): Map<String, Any?> = mapOf(
        "backupVersion" to version, "dbSchemaVersion" to schema, "exportedAtMs" to 1L, "includePrivacyRedacted" to false,
        "notes" to listOf(mapOf("content" to "Fixture note", "createdAt" to 1L)), "appNicknames" to emptyMap<String, List<String>>()
    ) + BrainBackupGroup.entries.flatMap { it.sections }.filterNot { it in listOf("notes", "appNicknames") }.associateWith { emptyList<Any>() }

    private fun encryptLegacy(data: ByteArray, phrase: String): ByteArray {
        val magic = "MATEBK01".toByteArray()
        val salt = ByteArray(16) { it.toByte() }
        val iv = ByteArray(12) { it.toByte() }
        val spec = PBEKeySpec(phrase.toCharArray(), salt, 120_000, 256)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(magic)
        return magic + salt + iv + cipher.doFinal(data)
    }
}
