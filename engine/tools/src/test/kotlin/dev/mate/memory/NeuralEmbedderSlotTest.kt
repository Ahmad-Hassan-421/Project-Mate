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
            val bindings = listOf(EntityAliasBinding("Mama G", setOf("mom")))
            val provider = OnDeviceNeuralEmbeddingProvider(
                modelDirsProvider = { listOf(tempDir) },
                ramHeadroomChecker = { hasHeadroom },
                fallback = EntityExpandedHybridEmbeddingProvider(bindingsProvider = { bindings }),
                idleUnloadMs = 60_000L,
                clockMs = { clock }
            )

            // 1. Missing model -> clean Hybrid Entity-Expanded Fallback
            assertFalse(provider.isNeuralActive())
            assertTrue(provider.modeLabel().contains("Fallback"))
            val fbVec = provider.embed("mom medicine")
            assertEquals(256, fbVec.size)
            assertTrue(fbVec.any { it != 0f })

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
            assertTrue(provider.isNeuralActive())
            val neuralVec = provider.embed("mama clinic")
            assertTrue(provider.modeLabel().contains("Neural On-Device"))
            assertTrue(neuralVec.any { it != 0f })

            // 3. Idle timeout unloads cached buffer cleanly
            clock += 65_000L
            assertTrue(provider.unloadIfIdle())
            assertFalse(provider.modeLabel().contains("loaded)"))

            // 4. Low RAM condition pauses neural weights and falls back cleanly without crash
            provider.embed("mama")
            hasHeadroom = false
            val lowRamVec = provider.embed("mama")
            assertTrue(lowRamVec.any { it != 0f })
            assertTrue(provider.modeLabel().contains("low RAM"))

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
