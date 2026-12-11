package dev.mate.tools

import dev.mate.network.HttpResponseSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroqFailoverTest {

    @Test
    fun geminiQuotaSwitchesToGroqAndRestoresWhenCooldownExpires() = runBlocking {
        var nowMs = 1_000_000L
        var geminiHealthy = false
        var permitted = true

        val gemini = GeminiRestClient(
            send = {
                if (!geminiHealthy) {
                    HttpResponseSpec(429, """{"error":{"message":"Quota exceeded"}}""")
                } else {
                    HttpResponseSpec(
                        200,
                        """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"{\"ok\":true}"}]}}],"modelVersion":"gemini-4-hydrogen-001"}"""
                    )
                }
            },
            keyProvider = { "gem-key" },
            policyPermits = { permitted }
        )

        val groq = GroqFailoverClient(
            send = {
                HttpResponseSpec(
                    200,
                    """{"choices":[{"message":{"content":"{\"ok\":true,\"from\":\"groq\"}"}}],"usage":{"prompt_tokens":10,"completion_tokens":8}}"""
                )
            },
            keyProvider = { "groq-key" },
            policyPermits = { permitted },
            clock = { nowMs }
        )

        val schema = mapOf("type" to "object")

        // 1. Gemini returns 429 -> fails over cleanly to Groq
        val r1 = groq.generateWithFailover(gemini, GeminiModel.HYDROGEN, false, "Sys", "Hello", schema)
        assertTrue(r1 is GeminiRestResult.Generated)
        assertEquals("groq:llama-3.3-70b-versatile", (r1 as GeminiRestResult.Generated).modelVersion)
        assertTrue(groq.isUsingGroqFailover())

        // 2. Advance clock past 90s cooldown while Gemini recovers -> restores Gemini primary!
        geminiHealthy = true
        nowMs += 95_000L
        val r2 = groq.generateWithFailover(gemini, GeminiModel.HYDROGEN, false, "Sys", "Hello again", schema)
        assertTrue(r2 is GeminiRestResult.Generated)
        assertEquals("gemini-4-hydrogen-001", (r2 as GeminiRestResult.Generated).modelVersion)
        assertFalse(groq.isUsingGroqFailover())

        // 3. Policy denial / Offline blocks unconditionally
        permitted = false
        val r3 = groq.generateWithFailover(gemini, GeminiModel.HYDROGEN, false, "Sys", "Blocked", schema)
        assertEquals(GeminiRestResult.Failed(GeminiFailure.DISABLED), r3)
    }
}
