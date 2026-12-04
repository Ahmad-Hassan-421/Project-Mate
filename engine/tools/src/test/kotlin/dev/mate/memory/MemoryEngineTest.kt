package dev.mate.memory

import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class MemoryEngineTest {

    @Test
    fun workingContextResolvesPronounsAndCapsObservations() {
        val working = WorkingContextStore(maxObservations = 5)
        val now = 10_000L
        working.session.recordContact("Mama G", now)
        working.recordObservation("comms.notifications", "Mama G asked for the gate code", now)

        assertEquals("reply to Mama G", working.resolveCoreference("reply to her", now + 1000))
        assertEquals("message Mama G saying 4412", working.resolveCoreference("message her back saying 4412", now + 1000))
        assertEquals("remind me to Mama G asked for the gate code", working.resolveCoreference("remind me about that", now + 1000))

        for (i in 1..7) {
            working.recordObservation("tool.$i", "obs-$i", now + i * 100)
        }
        val recent = working.recentObservations()
        assertEquals(5, recent.size)
        assertEquals("obs-3", recent.first().summary)
        assertEquals("obs-7", recent.last().summary)
    }

    @Test
    fun vectorIndexAppliesHybridScoringRecencyImportanceAndPrivacyFilter() {
        val index = LocalVectorIndex()
        val now = 100_000_000_000L

        val gateNote = MemoryRecord(
            id = 1L,
            uuid = "u1",
            type = "NOTE",
            content = "Main front gate entry code is 4412",
            embedding = index.embedToBytes("Main front gate entry code is 4412"),
            importanceScore = 0.9f,
            createdAt = now - 3_600_000L,
            updatedAt = now - 3_600_000L,
            lastAccessedAt = now - 3_600_000L,
            accessCount = 2,
            originDeviceId = "dev1",
            privacyRedacted = false
        )
        val staleOther = MemoryRecord(
            id = 2L,
            uuid = "u2",
            type = "EPISODE",
            content = "Opened Spotify for music",
            embedding = index.embedToBytes("Opened Spotify for music"),
            importanceScore = 0.2f,
            createdAt = now - 45L * 86_400_000L,
            updatedAt = now - 45L * 86_400_000L,
            lastAccessedAt = now - 45L * 86_400_000L,
            accessCount = 0,
            originDeviceId = "dev1",
            privacyRedacted = false
        )
        val redacted = gateNote.copy(
            id = 3L,
            uuid = "u3",
            content = "Secret gate code 9999",
            privacyRedacted = true
        )

        val ranked = index.rank("what is the gate code", listOf(staleOther, redacted, gateNote), topK = 5, nowMs = now)
        assertEquals(1, ranked.size)
        assertEquals("u1", ranked.first().record.uuid)
        assertTrue(ranked.first().combinedScore > 0.4)
        assertTrue(ranked.none { it.record.privacyRedacted })
    }

    @Test
    fun nearDuplicateDetectionCatchesIdenticalAndCloseMemories() {
        val index = LocalVectorIndex()
        val a = MemoryRecord(1, "a", "FACT", "User prefers dark theme", index.embedToBytes("User prefers dark theme"), 0.7f, 1, 1, 1, 0, "d", false)
        val b = MemoryRecord(2, "b", "FACT", "User prefers dark theme", index.embedToBytes("User prefers dark theme"), 0.8f, 2, 2, 2, 1, "d", false)
        val c = MemoryRecord(3, "c", "NOTE", "Buy coffee beans tomorrow", index.embedToBytes("Buy coffee beans tomorrow"), 0.5f, 3, 3, 3, 0, "d", false)

        assertTrue(index.isNearDuplicate(a, b))
        assertFalse(index.isNearDuplicate(a, c))
    }

    @Test
    fun commitmentExtractorParsesPromiseCounterpartyAndDueTime() {
        val zone = ZoneId.of("UTC")
        val now = ZonedDateTime.of(2026, 12, 4, 14, 0, 0, 0, zone).toInstant().toEpochMilli()

        val draft = CommitmentExtractor.extract("I promised Ali to send the slides by 5:00 pm", now, zone)
        assertNotNull(draft)
        assertEquals("Ali", draft!!.counterpartyName)
        assertTrue(draft.dueAtMs > now)
        assertTrue(draft.title.contains("send the slides", ignoreCase = true))
    }
}
