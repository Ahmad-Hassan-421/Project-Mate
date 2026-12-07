package dev.mate.memory

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class NeuralEmbedderSlotTest {

    @Test
    fun neuralEmbedderLoadsQuantizedTableEvictsOnTrimOrIdleAndFallsBackOnLowRam() {
        val tempDir = createTempDirectory("mate_emb_test").toFile()
        try {
            var clock = 100_000L
            var hasHeadroom = true
            var ramChecks = 0
            val bindings = listOf(EntityAliasBinding("Mama G", setOf("mom")))
            val provider = OnDeviceNeuralEmbeddingProvider(
                modelDirsProvider = { listOf(tempDir) },
                ramHeadroomChecker = { ramChecks++; hasHeadroom },
                fallback = EntityExpandedHybridEmbeddingProvider(bindingsProvider = { bindings }),
                idleUnloadMs = 60_000L,
                clockMs = { clock }
            )

            // 1. Missing model -> clean Hybrid Entity-Expanded Fallback
            assertFalse(provider.isTableInitialized())
            assertTrue(provider.statusSummary().contains("Hybrid fallback"))
            File(tempDir, "embedder.onnx").writeBytes(ByteArray(64))
            assertTrue(provider.statusSummary().contains("Inference runtime unavailable"))
            val fbVec = provider.embed("mom medicine")
            assertEquals(256, fbVec.size)
            assertTrue(fbVec.any { it != 0f })
            assertEquals(0, ramChecks)

            // 2. Drop a quantized MQEV1 model file -> activates lazily and loads table
            val qvecFile = File(tempDir, "embedder.qvec")
            val mamaVec = FloatArray(256).also { it[0] = 1f; it[1] = 0.5f }
            val clinicVec = FloatArray(256).also { it[2] = 1f }
            qvecFile.writeBytes(
                OnDeviceNeuralEmbeddingProvider.encodeQuantizedTable(
                    dimensions = 256,
                    tokenVectors = mapOf("mama" to mamaVec, "clinic" to clinicVec)
                )
            )
            assertFalse(provider.isTableInitialized())
            assertTrue(provider.statusSummary().contains("Embedding table detected"))
            val neuralVec = provider.embed("mama clinic")
            assertTrue(provider.isTableInitialized())
            assertTrue(provider.statusSummary().contains("Last embedding: table + hybrid"))
            assertTrue(neuralVec.any { it != 0f })
            provider.embed("unmatchedtoken")
            assertTrue(provider.statusSummary().contains("Last embedding: hybrid fallback"))

            // 3. Idle timeout unloads cached buffer cleanly
            clock += 65_000L
            assertTrue(provider.unloadIfIdle())
            assertFalse(provider.isTableInitialized())

            // 4. Low RAM condition pauses neural weights and falls back cleanly without crash
            provider.embed("mama")
            hasHeadroom = false
            val lowRamVec = provider.embed("mama")
            assertTrue(lowRamVec.any { it != 0f })
            assertTrue(provider.statusSummary().contains("low RAM"))

            // 5. Explicit evict() returns true when loaded
            hasHeadroom = true
            provider.embed("clinic")
            assertTrue(provider.evict())
            assertFalse(provider.evict())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
