package dev.mate.assistant

import android.content.Context
import dev.mate.tools.LlmCompletionRequest
import dev.mate.tools.LlmInferenceProvider
import java.io.File

/**
 * Reports candidate model files in app-scoped storage. This build has no SLM runtime.
 */
internal class OnDeviceSlmProvider(
    private val context: Context
) : LlmInferenceProvider {

    companion object {
        private val modelExtensions = setOf("gguf", "onnx", "bin", "tflite")
    }

    override val id: String = "on-device-slm"

    private fun discoverModelFile(): File? {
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
                    file.extension.lowercase() in modelExtensions
            }
    }

    override val isAvailable: Boolean = false
    override val displayName: String = "Local SLM"

    fun statusSummary(): String {
        val model = discoverModelFile()
        val detection = model?.let { "Model file detected (${it.name})" } ?: "No model file detected"
        return "$detection · Inference runtime unavailable"
    }

    override suspend fun generate(request: LlmCompletionRequest): Result<String> =
        Result.failure(UnsupportedOperationException("Local SLM inference runtime unavailable."))
}
