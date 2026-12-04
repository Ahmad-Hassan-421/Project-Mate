package dev.mate.assistant

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import dev.mate.tools.LlmCompletionRequest
import dev.mate.tools.LlmInferenceProvider
import java.io.File

/**
 * Lazy app-scoped local SLM provider adapter.
 * Never bundles multi-GB weights inside the APK; scans app-scoped external/internal
 * model directories and verifies RAM headroom before loading.
 */
internal class OnDeviceSlmProvider(
    private val context: Context,
    private val minFreeRamBytes: Long = 450L * 1024L * 1024L
) : LlmInferenceProvider {

    companion object {
        private val supportedExtensions = setOf("gguf", "onnx", "bin", "tflite")
    }

    override val id: String = "on-device-slm"

    @Volatile
    private var loadedModelFile: File? = null

    fun discoverModelFile(): File? {
        val dirs = listOfNotNull(
            context.getExternalFilesDir("models"),
            File(context.filesDir, "models")
        )
        return dirs.asSequence()
            .filter { it.exists() && it.isDirectory }
            .flatMap { it.listFiles()?.asSequence().orEmpty() }
            .firstOrNull { file ->
                file.isFile &&
                    file.length() > 1024L &&
                    file.extension.lowercase() in supportedExtensions
            }
    }

    fun availableRamMb(): Long {
        val am = context.getSystemService(ActivityManager::class.java) ?: return 0L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.availMem / (1024L * 1024L)
    }

    fun hasMemoryHeadroom(): Boolean {
        val am = context.getSystemService(ActivityManager::class.java) ?: return false
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return !info.lowMemory && info.availMem >= minFreeRamBytes
    }

    override val isAvailable: Boolean
        get() = discoverModelFile() != null && hasMemoryHeadroom()

    override val displayName: String
        get() = loadedModelFile?.nameWithoutExtension ?: discoverModelFile()?.nameWithoutExtension ?: "Local SLM"

    fun statusSummary(): String {
        val model = discoverModelFile()
        val ramMb = availableRamMb()
        return when {
            model == null -> "No local SLM binary in models/ · Heuristic mode (${ramMb} MB RAM free)"
            !hasMemoryHeadroom() -> "${model.name} paused (low RAM: ${ramMb} MB free) · Heuristic mode"
            loadedModelFile != null -> "${model.name} loaded (${ramMb} MB RAM free)"
            else -> "${model.name} ready (lazy load · ${ramMb} MB RAM free)"
        }
    }

    override suspend fun generate(request: LlmCompletionRequest): Result<String> {
        val model = discoverModelFile()
            ?: return Result.failure(IllegalStateException("No local SLM model installed."))
        if (!hasMemoryHeadroom()) {
            release()
            return Result.failure(IllegalStateException("Insufficient free RAM for local SLM."))
        }
        loadedModelFile = model
        // Local GGUF/ONNX runtime JNI bridge attaches here when a native SLM runtime is bundled.
        // Without a native runtime library for this model format, fail cleanly so LocalLlmEngine
        // downshifts deterministically to HeuristicFallbackProvider without crashing.
        return Result.failure(UnsupportedOperationException("No native runtime bound for ${model.name}; falling back to heuristic planner."))
    }

    override fun release() {
        loadedModelFile = null
    }

    fun onTrimMemory(level: Int): Boolean {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            release()
            return true
        }
        return false
    }
}
