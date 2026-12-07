package dev.mate.assistant

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ApiKeyVaultInstrumentedTest {
    @Test
    fun androidKeystoreAuthenticatesAndRandomizesSealedCredentials() {
        val alias = "mate-test-${UUID.randomUUID()}"
        val secret = "isolated-fixture"
        try {
            val cipher = AndroidCredentialCipher(alias)
            val first = cipher.seal(secret)
            val second = cipher.seal(secret)
            assertFalse(first.contains(secret))
            assertFalse(first == second)
            assertEquals(secret, AndroidCredentialCipher(alias).open(first))
            val packed = java.util.Base64.getDecoder().decode(first)
            packed[packed.lastIndex] = (packed.last().toInt() xor 1).toByte()
            val modified = java.util.Base64.getEncoder().encodeToString(packed)
            assertFalse(runCatching { cipher.open(modified) }.isSuccess)
        } finally {
            KeyStore.getInstance("AndroidKeyStore").apply {
                load(null)
                deleteEntry(alias)
            }
        }
    }
}
