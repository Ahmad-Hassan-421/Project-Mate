package dev.mate.memory

import org.junit.Assert.*
import org.junit.Test

class SemanticQueryExpanderTest {

    @Test
    fun entityAndSynonymExpansionImprovesRecallWithoutHurtingPrecision() {
        val index = LocalVectorIndex(EntityExpandedHybridEmbeddingProvider())
        val now = 1_700_000_000_000L

        fun rec(id: Long, content: String) = MemoryRecord(
            id = id,
            uuid = "u-$id",
            type = "NOTE",
            content = content,
            embedding = index.embedToBytes(content),
            importanceScore = 0.8f,
            createdAt = now - 10_000L,
            updatedAt = now - 10_000L,
            lastAccessedAt = now - 10_000L,
            accessCount = 0,
            originDeviceId = "test",
            privacyRedacted = false
        )

        val memories = listOf(
            rec(1, "Pick up blood pressure tablets for Mama G"),
            rec(2, "Dentist clinic appointment at 4:00 pm"),
            rec(3, "Wi-Fi router password is sunset-44")
        )
        val bindings = listOf(
            EntityAliasBinding(primaryName = "Mama G", aliases = setOf("mom", "mother"), kind = "CONTACT")
        )

        // 1. Query "mom" retrieves "Mama G" via EntityAliasBinding
        val momHits = index.rank("mom medicine", memories, topK = 3, nowMs = now, entityBindings = bindings)
        assertTrue(momHits.isNotEmpty())
        assertEquals(1L, momHits.first().record.id)

        // 2. Query "hospital" retrieves "clinic appointment" via domain synonym expansion
        val hospitalHits = index.rank("hospital schedule", memories, topK = 3, nowMs = now, entityBindings = bindings)
        assertTrue(hospitalHits.isNotEmpty())
        assertEquals(2L, hospitalHits.first().record.id)

        // 3. Unrelated query does not rank Mama G or clinic ahead of Wi-Fi password
        val wifiHits = index.rank("router password", memories, topK = 3, nowMs = now, entityBindings = bindings)
        assertEquals(3L, wifiHits.first().record.id)
    }
}
