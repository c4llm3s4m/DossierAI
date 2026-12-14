package com.siam.dossierai.data.llm

import androidx.annotation.Keep
import java.util.concurrent.atomic.AtomicBoolean

/**
 * User-configurable runtime parameters for on-device llama.cpp inference.
 */
data class LlmRuntimeConfig(
    val contextSize: Int = DEFAULT_CONTEXT_SIZE,
    val maxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS,
    val threads: Int = DEFAULT_THREADS,
    val batchSize: Int = DEFAULT_BATCH_SIZE,
    val compactJson: Boolean = true
) {
    fun sanitized(): LlmRuntimeConfig = copy(
        contextSize = contextSize.coerceIn(MIN_CONTEXT_SIZE, MAX_CONTEXT_SIZE),
        maxOutputTokens = if (maxOutputTokens <= 0) 0 else maxOutputTokens.coerceAtLeast(256),
        threads = threads.coerceIn(1, 8),
        batchSize = batchSize.coerceIn(128, 1024)
    )

    fun computeEffectiveMaxOutputTokens(estimatedPromptTokens: Int): Int {
        val safe = sanitized()
        val remaining = (safe.contextSize - estimatedPromptTokens - 64).coerceAtLeast(256)
        return if (safe.maxOutputTokens <= 0) {
            remaining
        } else {
            minOf(safe.maxOutputTokens, remaining)
        }
    }

    fun estimatedKvCacheMb(): Int {
        val safe = sanitized()
        return ((safe.contextSize * 45) / 1000).coerceAtLeast(64)
    }

    companion object {
        const val DEFAULT_CONTEXT_SIZE = 8192
        const val DEFAULT_MAX_OUTPUT_TOKENS = 2048
        const val DEFAULT_THREADS = 4
        const val DEFAULT_BATCH_SIZE = 512
        const val MIN_CONTEXT_SIZE = 2048
        const val MAX_CONTEXT_SIZE = 16384

        val CONTEXT_PRESETS = listOf(2048, 4096, 8192, 16384)
        val MAX_OUTPUT_PRESETS = listOf(512, 1024, 2048, 4096, 0)
        val BATCH_PRESETS = listOf(256, 512, 1024)
    }
}

/**
 * Callback interface invoked directly from native C++ JNI (`llama_jni.cpp`)
 * to stream structured telemetry and UTF-8 JSON token chunks to the UI.
 */
@Keep
interface LlamaTelemetryCallback {
    fun onStageChanged(stage: String, detail: String)
    fun onProgress(stage: String, current: Int, total: Int, tokensPerSec: Float, elapsedMs: Long)
    fun onTokenChunk(textChunk: String)
    fun onComplete(stopReason: String, promptTokens: Int, generatedTokens: Int, prefillMs: Long, decodeMs: Long)
}

/**
 * JNI bridge to app/src/main/cpp/llama_jni.cpp (libdossier_llama.so).
 * Method names and package path must remain synchronized with native JNI exports.
 */
class LlamaNativeBridge {

    private val loadedState = AtomicBoolean(false)

    val isLibraryLoaded: Boolean
        get() = nativeAvailable

    val isModelLoaded: Boolean
        get() = loadedState.get()

    external fun loadModel(modelPath: String): Boolean

    external fun loadModelFromFd(fd: Int): Boolean

    external fun generateStructuredJson(
        prompt: String,
        grammar: String,
        contextSize: Int,
        maxOutputTokens: Int,
        threads: Int,
        batchSize: Int,
        callback: LlamaTelemetryCallback?
    ): String

    external fun cancelGeneration()

    external fun unloadModel()

    fun loadFromFilePath(modelPath: String): Boolean {
        if (!nativeAvailable) return false
        val ok = loadModel(modelPath)
        loadedState.set(ok)
        return ok
    }

    fun loadFromFileDescriptor(fd: Int): Boolean {
        if (!nativeAvailable) return false
        val ok = loadModelFromFd(fd)
        loadedState.set(ok)
        return ok
    }

    fun generateJson(
        prompt: String,
        grammar: String,
        runtimeConfig: LlmRuntimeConfig = LlmRuntimeConfig(),
        callback: LlamaTelemetryCallback? = null
    ): String {
        if (!nativeAvailable) return "ERROR: native_library_not_loaded"
        if (!loadedState.get()) return "ERROR: model_not_loaded"
        val cfg = runtimeConfig.sanitized()
        return generateStructuredJson(
            prompt = prompt,
            grammar = grammar,
            contextSize = cfg.contextSize,
            maxOutputTokens = cfg.maxOutputTokens,
            threads = cfg.threads,
            batchSize = cfg.batchSize,
            callback = callback
        )
    }

    fun cancel() {
        if (nativeAvailable) {
            cancelGeneration()
        }
    }

    fun unload() {
        if (nativeAvailable) {
            unloadModel()
        }
        loadedState.set(false)
    }

    companion object {
        private val nativeAvailable: Boolean = try {
            System.loadLibrary("dossier_llama")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }
}
