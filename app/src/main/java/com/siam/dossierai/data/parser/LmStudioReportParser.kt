package com.siam.dossierai.data.parser

import com.siam.dossierai.data.llm.LlamaTelemetryCallback
import com.siam.dossierai.domain.model.ReportDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class LmStudioModelDetectResult(
    val reachable: Boolean,
    val loadedModelId: String?,
    val allModelIds: List<String> = emptyList(),
    val errorMessage: String? = null
)

data class LmStudioParseResult(
    val document: ReportDocument,
    val modelId: String
)

/**
 * Stage 1 LAN server parser targeting LM Studio's OpenAI-compatible API (`/v1/models` & `/v1/chat/completions`).
 * Streams SSE token chunks into [LlamaTelemetryCallback] and enforces the flattened [LlmReportDto] schema.
 */
class LmStudioReportParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val cancelRequested = AtomicBoolean(false)
    private val activeConnection = AtomicReference<HttpURLConnection?>(null)

    suspend fun detectModels(baseUrl: String): LmStudioModelDetectResult = withContext(Dispatchers.IO) {
        val cleanBase = normalizeBaseUrl(baseUrl)
        var conn: HttpURLConnection? = null
        try {
            val url = URL("$cleanBase/v1/models")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4_000
                readTimeout = 5_000
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            val body = readStreamText(if (code in 200..299) conn.inputStream else conn.errorStream)
            if (code !in 200..299) {
                return@withContext LmStudioModelDetectResult(
                    reachable = false,
                    loadedModelId = null,
                    errorMessage = "HTTP $code from $cleanBase/v1/models${if (body.isNotBlank()) ": ${body.take(160)}" else ""}"
                )
            }

            val root = json.parseToJsonElement(body).jsonObject
            val data = root["data"]?.jsonArray.orEmpty()
            val ids = data.mapNotNull { item ->
                item.jsonObject["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            }
            LmStudioModelDetectResult(
                reachable = true,
                loadedModelId = ids.firstOrNull(),
                allModelIds = ids,
                errorMessage = if (ids.isEmpty()) "Server reachable, but no model is currently loaded." else null
            )
        } catch (t: Throwable) {
            LmStudioModelDetectResult(
                reachable = false,
                loadedModelId = null,
                errorMessage = t.message ?: t::class.java.simpleName
            )
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun parse(
        rawText: String,
        baseUrl: String,
        preferredModelId: String? = null,
        maxOutputTokens: Int = 2048,
        telemetryCallback: LlamaTelemetryCallback? = null
    ): LmStudioParseResult = withContext(Dispatchers.IO) {
        cancelRequested.set(false)
        val cleanBase = normalizeBaseUrl(baseUrl)
        val safeMaxTokens = maxOutputTokens.coerceIn(512, 8192)

        telemetryCallback?.onStageChanged("LOADING_MODEL", "Connecting to LM Studio at $cleanBase...")
        val resolvedModelId = if (!preferredModelId.isNullOrBlank()) {
            preferredModelId
        } else {
            val detect = detectModels(cleanBase)
            if (!detect.reachable) {
                val err = "Cannot reach LM Studio server at $cleanBase (${detect.errorMessage ?: "connection failed"})."
                telemetryCallback?.onStageChanged("FAILED", err)
                throw IllegalStateException(err)
            }
            detect.loadedModelId ?: "local-model"
        }

        if (cancelRequested.get()) {
            telemetryCallback?.onStageChanged("CANCELLED", "Cancelled by user")
            throw EdgeAiCancelledException()
        }

        telemetryCallback?.onStageChanged("INIT_GRAMMAR", "Applying flattened ReportDocument JSON Schema...")

        val firstAttempt = executeStreamingCompletion(
            cleanBase = cleanBase,
            rawText = rawText,
            modelId = resolvedModelId,
            maxOutputTokens = safeMaxTokens,
            useStrictJsonSchema = true,
            telemetryCallback = telemetryCallback
        )

        val result = if (firstAttempt.retryWithJsonObject) {
            telemetryCallback?.onStageChanged("INIT_GRAMMAR", "Retrying with json_object response_format...")
            executeStreamingCompletion(
                cleanBase = cleanBase,
                rawText = rawText,
                modelId = resolvedModelId,
                maxOutputTokens = safeMaxTokens,
                useStrictJsonSchema = false,
                telemetryCallback = telemetryCallback
            )
        } else {
            firstAttempt
        }

        if (cancelRequested.get()) {
            throw EdgeAiCancelledException()
        }
        val content = result.contentJson
        if (content.isBlank()) {
            val err = result.errorMessage ?: "LM Studio returned an empty response."
            telemetryCallback?.onStageChanged("FAILED", err)
            throw IllegalStateException(err)
        }

        val doc = decodeReportJson(content)
        LmStudioParseResult(
            document = doc,
            modelId = result.responseModelId ?: resolvedModelId
        )
    }

    fun cancelGeneration() {
        cancelRequested.set(true)
        val conn = activeConnection.getAndSet(null)
        if (conn != null) {
            try {
                conn.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private data class StreamingResult(
        val contentJson: String = "",
        val responseModelId: String? = null,
        val retryWithJsonObject: Boolean = false,
        val errorMessage: String? = null
    )

    private suspend fun executeStreamingCompletion(
        cleanBase: String,
        rawText: String,
        modelId: String,
        maxOutputTokens: Int,
        useStrictJsonSchema: Boolean,
        telemetryCallback: LlamaTelemetryCallback?
    ): StreamingResult {
        val requestStartedMs = System.currentTimeMillis()
        var firstTokenMs: Long? = null
        val contentBuffer = StringBuilder(4096)
        var generatedChunks = 0
        var promptTokens = 0
        var completionTokens = 0
        var stopReason = "STOP"
        var responseModelId: String? = null

        var conn: HttpURLConnection? = null
        try {
            val endpoint = URL("$cleanBase/v1/chat/completions")
            conn = (endpoint.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                doInput = true
                connectTimeout = 8_000
                readTimeout = 120_000
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "text/event-stream")
            }
            activeConnection.set(conn)

            val payload = buildChatCompletionPayload(
                rawText = rawText,
                modelId = modelId,
                maxOutputTokens = maxOutputTokens,
                useStrictJsonSchema = useStrictJsonSchema
            ).toString()

            telemetryCallback?.onStageChanged(
                "PREFILLING",
                "Streaming request to $modelId (max $maxOutputTokens tok)..."
            )
            telemetryCallback?.onProgress("PREFILLING", 0, 1, 0f, 0L)

            conn.outputStream.use { out ->
                out.write(payload.toByteArray(Charsets.UTF_8))
                out.flush()
            }

            if (cancelRequested.get() || !currentCoroutineContext().isActive) {
                telemetryCallback?.onStageChanged("CANCELLED", "Cancelled by user")
                telemetryCallback?.onComplete("CANCELLED", 0, 0, System.currentTimeMillis() - requestStartedMs, 0L)
                throw EdgeAiCancelledException()
            }

            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = readStreamText(conn.errorStream)
                if (useStrictJsonSchema && code == 400 &&
                    (errBody.contains("json_schema", ignoreCase = true) ||
                        errBody.contains("response_format", ignoreCase = true))
                ) {
                    return StreamingResult(retryWithJsonObject = true)
                }
                val errMsg = "LM Studio HTTP $code${if (errBody.isNotBlank()) ": ${errBody.take(240)}" else ""}"
                telemetryCallback?.onStageChanged("FAILED", errMsg)
                telemetryCallback?.onComplete("HTTP_$code", 0, 0, System.currentTimeMillis() - requestStartedMs, 0L)
                throw IllegalStateException(errMsg)
            }

            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                while (currentCoroutineContext().isActive) {
                    if (cancelRequested.get()) {
                        stopReason = "CANCELLED"
                        break
                    }
                    val line = reader.readLine() ?: break
                    val trimmed = line.trim()
                    if (trimmed.isEmpty() || !trimmed.startsWith("data:")) continue

                    val dataPayload = trimmed.removePrefix("data:").trim()
                    if (dataPayload == "[DONE]") {
                        break
                    }

                    val eventObj = runCatching { json.parseToJsonElement(dataPayload).jsonObject }.getOrNull()
                        ?: continue

                    eventObj["model"]?.jsonPrimitive?.contentOrNull?.let { responseModelId = it }

                    val usageObj = eventObj["usage"] as? JsonObject
                    if (usageObj != null) {
                        usageObj["prompt_tokens"]?.jsonPrimitive?.intOrNull?.let { promptTokens = it }
                        usageObj["completion_tokens"]?.jsonPrimitive?.intOrNull?.let { completionTokens = it }
                    }

                    val choices = eventObj["choices"] as? JsonArray ?: continue
                    val firstChoice = choices.firstOrNull() as? JsonObject ?: continue
                    firstChoice["finish_reason"]?.jsonPrimitive?.contentOrNull?.let { reason ->
                        if (reason.isNotBlank() && reason != "null") {
                            stopReason = reason.uppercase()
                        }
                    }

                    val delta = firstChoice["delta"] as? JsonObject ?: continue
                    val chunk = delta["content"]?.jsonPrimitive?.contentOrNull
                    if (!chunk.isNullOrEmpty()) {
                        val now = System.currentTimeMillis()
                        if (firstTokenMs == null) {
                            firstTokenMs = now
                            telemetryCallback?.onStageChanged("GENERATING", "Streaming JSON from $modelId")
                        }
                        contentBuffer.append(chunk)
                        generatedChunks++
                        telemetryCallback?.onTokenChunk(chunk)

                        val decodeElapsed = (now - firstTokenMs).coerceAtLeast(1L)
                        val activeTokens = maxOf(generatedChunks, completionTokens)
                        if (generatedChunks == 1 || generatedChunks % 4 == 0) {
                            val tps = activeTokens * 1000f / decodeElapsed.toFloat()
                            telemetryCallback?.onProgress(
                                "GENERATING",
                                activeTokens,
                                maxOutputTokens,
                                tps,
                                now - requestStartedMs
                            )
                        }
                    }
                }
            }

            val finishedMs = System.currentTimeMillis()
            val prefillMs = ((firstTokenMs ?: finishedMs) - requestStartedMs).coerceAtLeast(0L)
            val decodeMs = if (firstTokenMs != null) (finishedMs - firstTokenMs).coerceAtLeast(1L) else 0L
            val finalGenTokens = maxOf(generatedChunks, completionTokens)
            val finalTps = if (decodeMs > 0L) finalGenTokens * 1000f / decodeMs.toFloat() else 0f

            if (cancelRequested.get()) {
                telemetryCallback?.onStageChanged("CANCELLED", "Cancelled by user")
                telemetryCallback?.onComplete("CANCELLED", promptTokens, finalGenTokens, prefillMs, decodeMs)
                throw EdgeAiCancelledException()
            }

            telemetryCallback?.onProgress(
                "GENERATING",
                finalGenTokens,
                maxOutputTokens,
                finalTps,
                finishedMs - requestStartedMs
            )
            telemetryCallback?.onComplete(stopReason, promptTokens, finalGenTokens, prefillMs, decodeMs)

            return StreamingResult(
                contentJson = contentBuffer.toString(),
                responseModelId = responseModelId
            )
        } catch (cancelled: EdgeAiCancelledException) {
            throw cancelled
        } catch (t: Throwable) {
            if (cancelRequested.get()) {
                telemetryCallback?.onStageChanged("CANCELLED", "Cancelled by user")
                throw EdgeAiCancelledException()
            }
            val err = "LM Studio request failed: ${t.message ?: t::class.java.simpleName}"
            telemetryCallback?.onStageChanged("FAILED", err)
            throw IllegalStateException(err, t)
        } finally {
            activeConnection.compareAndSet(conn, null)
            conn?.disconnect()
        }
    }

    internal fun buildChatCompletionPayload(
        rawText: String,
        modelId: String,
        maxOutputTokens: Int,
        useStrictJsonSchema: Boolean
    ): JsonObject {
        val systemPrompt = "You are a precision quantitative diagnostic report parser. Convert input text into valid compact JSON matching the flattened ReportDocument schema (tables use plain string column headers and string-array rows). Output JSON only."
        val userPrompt = """
Convert the diagnostic text below into compact flattened ReportDocument JSON:
- title, optional subtitle, 1-6 kpis (label, value, sentiment: POSITIVE|NEGATIVE|NEUTRAL)
- sections: data_table (heading, columns: string[], rows: string[][], footnote), callout (title, items), or code_logic (heading, entries)
- Preserve exact numeric strings without inventing values.

Input:
${rawText.trim()}
        """.trimIndent()

        return buildJsonObject {
            put("model", modelId)
            putJsonArray("messages") {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", userPrompt)
                })
            }
            put("temperature", 0.15)
            put("max_tokens", maxOutputTokens)
            put("stream", true)
            putJsonObject("stream_options") {
                put("include_usage", true)
            }
            if (useStrictJsonSchema) {
                putJsonObject("response_format") {
                    put("type", "json_schema")
                    putJsonObject("json_schema") {
                        put("name", "ReportDocument")
                        put("strict", true)
                        put("schema", buildFlattenedReportJsonSchema())
                    }
                }
            } else {
                putJsonObject("response_format") {
                    put("type", "json_object")
                }
            }
        }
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

    private fun readStreamText(stream: java.io.InputStream?): String {
        if (stream == null) return ""
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    companion object {
        const val DEFAULT_SERVER_URL = "http://192.168.1.100:1234"
        val MAX_OUTPUT_PRESETS = listOf(1024, 2048, 4096, 8192)

        fun normalizeBaseUrl(rawUrl: String): String {
            var cleaned = rawUrl.trim()
            if (cleaned.isEmpty()) return DEFAULT_SERVER_URL
            if (!cleaned.startsWith("http://", ignoreCase = true) &&
                !cleaned.startsWith("https://", ignoreCase = true)
            ) {
                cleaned = "http://$cleaned"
            }
            cleaned = cleaned.trimEnd('/')
            val v1Idx = cleaned.indexOf("/v1", ignoreCase = true)
            if (v1Idx > 0) {
                cleaned = cleaned.substring(0, v1Idx)
            }
            return cleaned.trimEnd('/')
        }

        fun buildFlattenedReportJsonSchema(): JsonObject {
            val nullableString = buildJsonObject {
                putJsonArray("anyOf") {
                    add(buildJsonObject { put("type", "string") })
                    add(buildJsonObject { put("type", "null") })
                }
            }
            val sentimentEnum = buildJsonObject {
                put("type", "string")
                putJsonArray("enum") {
                    add(JsonPrimitive("POSITIVE"))
                    add(JsonPrimitive("NEGATIVE"))
                    add(JsonPrimitive("NEUTRAL"))
                }
            }
            val kpiSchema = buildJsonObject {
                put("type", "object")
                put("additionalProperties", false)
                putJsonObject("properties") {
                    putJsonObject("label") { put("type", "string") }
                    putJsonObject("value") { put("type", "string") }
                    put("sentiment", sentimentEnum)
                }
                putJsonArray("required") {
                    add(JsonPrimitive("label"))
                    add(JsonPrimitive("value"))
                    add(JsonPrimitive("sentiment"))
                }
            }
            val dataTableSchema = buildJsonObject {
                put("type", "object")
                put("additionalProperties", false)
                putJsonObject("properties") {
                    putJsonObject("type") {
                        put("type", "string")
                        putJsonArray("enum") { add(JsonPrimitive("data_table")) }
                    }
                    putJsonObject("heading") { put("type", "string") }
                    putJsonObject("columns") {
                        put("type", "array")
                        putJsonObject("items") { put("type", "string") }
                    }
                    putJsonObject("rows") {
                        put("type", "array")
                        putJsonObject("items") {
                            put("type", "array")
                            putJsonObject("items") { put("type", "string") }
                        }
                    }
                    put("footnote", nullableString)
                }
                putJsonArray("required") {
                    add(JsonPrimitive("type"))
                    add(JsonPrimitive("heading"))
                    add(JsonPrimitive("columns"))
                    add(JsonPrimitive("rows"))
                    add(JsonPrimitive("footnote"))
                }
            }
            val calloutSchema = buildJsonObject {
                put("type", "object")
                put("additionalProperties", false)
                putJsonObject("properties") {
                    putJsonObject("type") {
                        put("type", "string")
                        putJsonArray("enum") { add(JsonPrimitive("callout")) }
                    }
                    put("title", nullableString)
                    putJsonObject("items") {
                        put("type", "array")
                        putJsonObject("items") {
                            put("type", "object")
                            put("additionalProperties", false)
                            putJsonObject("properties") {
                                putJsonObject("label") { put("type", "string") }
                                putJsonObject("value") { put("type", "string") }
                                put("detail", nullableString)
                                put("sentiment", sentimentEnum)
                            }
                            putJsonArray("required") {
                                add(JsonPrimitive("label"))
                                add(JsonPrimitive("value"))
                                add(JsonPrimitive("detail"))
                                add(JsonPrimitive("sentiment"))
                            }
                        }
                    }
                }
                putJsonArray("required") {
                    add(JsonPrimitive("type"))
                    add(JsonPrimitive("title"))
                    add(JsonPrimitive("items"))
                }
            }
            val codeLogicSchema = buildJsonObject {
                put("type", "object")
                put("additionalProperties", false)
                putJsonObject("properties") {
                    putJsonObject("type") {
                        put("type", "string")
                        putJsonArray("enum") { add(JsonPrimitive("code_logic")) }
                    }
                    putJsonObject("heading") { put("type", "string") }
                    putJsonObject("entries") {
                        put("type", "array")
                        putJsonObject("items") {
                            put("type", "object")
                            put("additionalProperties", false)
                            putJsonObject("properties") {
                                putJsonObject("name") { put("type", "string") }
                                putJsonObject("expression") { put("type", "string") }
                                put("metricsSummary", nullableString)
                            }
                            putJsonArray("required") {
                                add(JsonPrimitive("name"))
                                add(JsonPrimitive("expression"))
                                add(JsonPrimitive("metricsSummary"))
                            }
                        }
                    }
                }
                putJsonArray("required") {
                    add(JsonPrimitive("type"))
                    add(JsonPrimitive("heading"))
                    add(JsonPrimitive("entries"))
                }
            }

            return buildJsonObject {
                put("type", "object")
                put("additionalProperties", false)
                putJsonObject("properties") {
                    putJsonObject("title") { put("type", "string") }
                    put("subtitle", nullableString)
                    putJsonObject("kpis") {
                        put("type", "array")
                        put("items", kpiSchema)
                    }
                    putJsonObject("sections") {
                        put("type", "array")
                        putJsonObject("items") {
                            putJsonArray("anyOf") {
                                add(dataTableSchema)
                                add(calloutSchema)
                                add(codeLogicSchema)
                            }
                        }
                    }
                }
                putJsonArray("required") {
                    add(JsonPrimitive("title"))
                    add(JsonPrimitive("subtitle"))
                    add(JsonPrimitive("kpis"))
                    add(JsonPrimitive("sections"))
                }
            }
        }
    }
}
