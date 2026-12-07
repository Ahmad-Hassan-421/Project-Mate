package dev.mate.assistant

import org.junit.Assert.*
import org.junit.Test

class ApiKeyVaultTest {
    private class InMemoryCredentials : CredentialStorage {
        val values = mutableMapOf<String, String>()
        val candidates = mutableListOf<String?>()
        var writeEnabled = true
        override fun get(name: String) = values[name]
        override fun put(name: String, value: String?): Boolean {
            candidates += value
            if (!writeEnabled) return false
            if (value == null) values.remove(name) else values[name] = value
            return true
        }
    }

    private class FixtureCipher : CredentialCipher {
        var sealAvailable = true
        var openAvailable = true
        private var plaintext = ""
        override fun seal(plaintext: String): String {
            check(sealAvailable)
            this.plaintext = plaintext
            return "sealed-by-test-cipher"
        }
        override fun open(ciphertext: String): String {
            check(openAvailable)
            assertEquals("sealed-by-test-cipher", ciphertext)
            return plaintext
        }
    }

    @Test
    fun keystoreFailureDisablesConnectorWithoutWritingTheSecret() {
        val storage = InMemoryCredentials()
        val cipher = FixtureCipher().apply { sealAvailable = false }
        val vault = ApiKeyVault(storage, cipher)
        assertFalse(vault.set("lane", "fixture-private-value"))
        assertEquals(ApiKeyVault.Status.UNAVAILABLE, vault.status("lane"))
        assertTrue(runCatching { vault.read("lane") }.exceptionOrNull() is CredentialUnavailable)
        assertFalse(storage.candidates.any { it?.contains("fixture-private-value") == true })
    }

    @Test
    fun migrationDiscardsLegacyPlaintextAndReplacementCanBeRemoved() {
        val storage = InMemoryCredentials()
        val vault = ApiKeyVault(storage, FixtureCipher())
        vault.migrateLegacy("lan", "legacy-fixture")
        assertEquals(ApiKeyVault.Status.UNAVAILABLE, vault.status("lan"))
        assertFalse(storage.candidates.contains("legacy-fixture"))
        assertTrue(vault.set("lan", "replacement-fixture"))
        assertEquals("KS1:sealed-by-test-cipher", storage.get("lan"))
        assertEquals("replacement-fixture", vault.read("lan"))
        assertTrue(vault.set("lan", ""))
        assertEquals(ApiKeyVault.Status.EMPTY, vault.status("lan"))
        assertEquals("", vault.read("lan"))
    }

    @Test
    fun writeAndReadFailuresCannotReuseAPreviousCredential() {
        val storage = InMemoryCredentials()
        val cipher = FixtureCipher()
        val vault = ApiKeyVault(storage, cipher)
        assertTrue(vault.set("lan", "original-fixture"))
        storage.writeEnabled = false
        assertFalse(vault.set("lan", "replacement-fixture"))
        assertEquals(ApiKeyVault.Status.UNAVAILABLE, vault.status("lan"))
        assertTrue(runCatching { vault.read("lan") }.exceptionOrNull() is CredentialUnavailable)
        storage.writeEnabled = true
        assertTrue(vault.set("lan", "replacement-fixture"))
        cipher.openAvailable = false
        assertTrue(runCatching { vault.read("lan") }.exceptionOrNull() is CredentialUnavailable)
        assertEquals(ApiKeyVault.Status.UNAVAILABLE, vault.status("lan"))
    }
}
