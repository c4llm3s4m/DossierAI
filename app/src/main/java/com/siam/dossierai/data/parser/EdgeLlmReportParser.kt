package com.siam.dossierai.data.parser

import android.content.Context
import android.net.Uri
import com.siam.dossierai.data.llm.LlamaNativeBridge
import com.siam.dossierai.data.llm.LlamaTelemetryCallback
import com.siam.dossierai.data.llm.LlmRuntimeConfig
import com.siam.dossierai.domain.model.ReportDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

class EdgeAiCancelledException(
    message: String = "Edge AI generation cancelled by user."
) : IllegalStateException(message)

/**
 * Stage 1 Edge AI parser for unstructured text and non-standard diagnostic logs.
 * Uses GBNF grammar-constrained sampling via llama.cpp emitting flattened [LlmReportDto] JSON
 * and guarantees explicit native memory release via [unload] before WebView PDF rendering.
 */
class EdgeLlmReportParser(
    private val context: Context,
    private val bridge: LlamaNativeBridge = LlamaNativeBridge()
) {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val grammar: String by lazy {
        context.assets.open("report_schema.gbnf").bufferedReader(Charsets.UTF_8).use { it.readText() }
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace("\u0000", "")
            .trim() + "\n"
    }

    suspend fun parse(
        rawText: String,
        modelUri: Uri?,
        runtimeConfig: LlmRuntimeConfig = LlmRuntimeConfig(),
        telemetryCallback: LlamaTelemetryCallback? = null,
        onBeforeUnload: suspend () -> Unit = {}
    ): ReportDocument = withContext(Dispatchers.IO) {
        if (!bridge.isLibraryLoaded) {
            val msg = "Native llama.cpp library (libdossier_llama.so) is not loaded on this ABI."
            telemetryCallback?.onStageChanged("FAILED", msg)
            throw IllegalStateException(msg)
        }
        if (modelUri == null) {
            val msg = "No GGUF model selected. Choose a 2B–3B Q4_K_M .gguf file to parse unstructured input."
            telemetryCallback?.onStageChanged("FAILED", msg)
            throw IllegalStateException(msg)
        }

        telemetryCallback?.onStageChanged("LOADING_MODEL", "Mapping GGUF weights into memory...")
        val loaded = loadUriIntoNativeEngine(modelUri)
        if (!loaded) {
            unload()
            val msg = "Failed to load GGUF model from selected file. Verify permissions and GGUF format."
            telemetryCallback?.onStageChanged("FAILED", msg)
            throw IllegalStateException(msg)
        }

        val rawJson: String
        try {
            val prompt = buildExtractionPrompt(rawText, compactJson = runtimeConfig.compactJson)
            rawJson = bridge.generateJson(
                prompt = prompt,
                grammar = grammar,
                runtimeConfig = runtimeConfig,
                callback = telemetryCallback
            )
        } finally {
            telemetryCallback?.onStageChanged("UNLOADING", "Releasing native model weights...")
            onBeforeUnload()
            unload()
        }

        if (rawJson == "ERROR: cancelled_by_user") {
            throw EdgeAiCancelledException()
        }
        if (rawJson.isBlank()) {
            throw IllegalStateException("Edge LLM returned an empty response (ERROR: zero_tokens_generated).")
        }
        if (rawJson.startsWith("ERROR:")) {
            throw IllegalStateException("Edge LLM inference failed ($rawJson).")
        }

        decodeReportJson(rawJson)
    }

    fun cancelGeneration() {
        bridge.cancel()
    }

    fun unload() {
        bridge.unload()
    }

    private fun loadUriIntoNativeEngine(modelUri: Uri): Boolean {
        if (modelUri.scheme == "file") {
            val path = modelUri.path ?: return false
            return bridge.loadFromFilePath(path)
        }
        val pfd = context.contentResolver.openFileDescriptor(modelUri, "r") ?: return false
        return pfd.use { descriptor ->
            bridge.loadFromFileDescriptor(descriptor.fd)
        }
    }

    internal fun buildExtractionPrompt(rawText: String, compactJson: Boolean = true): String {
        val formatHint = if (compactJson) {
            "Emit compact single-line JSON only."
        } else {
            "Emit valid JSON only."
        }
        return """
Convert the diagnostic text into flattened ReportDocument JSON (schema enforced by GBNF).
Rules:
- Concise title, optional subtitle, 1-6 kpis (label, value, sentiment).
- sections: data_table (heading, columns as plain header strings, rows as plain string arrays with max 8 rows for prose, footnote), callout (title, items), or code_logic (heading, entries).
- Preserve exact numeric strings (e.g. +1.10%, -17.80%) without inventing values.
- $formatHint

Input:
${rawText.trim()}
        """.trimIndent()
    }

    internal fun decodeReportJson(rawJson: String): ReportDocument {
        val start = rawJson.indexOf('{')
        val end = rawJson.lastIndexOf('}')
        val cleaned = if (start >= 0 && end > start) {
            rawJson.substring(start, end + 1)
        } else {
            rawJson
        }
        return json.decodeFromString<LlmReportDto>(cleaned).toReportDocument()
    }
}
