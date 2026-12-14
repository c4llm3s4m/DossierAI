package com.siam.dossierai.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.siam.dossierai.data.llm.GgufModelInfo
import com.siam.dossierai.data.llm.GgufModelStore
import com.siam.dossierai.data.llm.LlamaTelemetryCallback
import com.siam.dossierai.data.llm.LlmRuntimeConfig
import com.siam.dossierai.data.llm.LlmRuntimeConfigStore
import com.siam.dossierai.data.llm.LmStudioConfig
import com.siam.dossierai.data.parser.CsvTelemetryAggregator
import com.siam.dossierai.data.parser.DeterministicReportParser
import com.siam.dossierai.data.parser.EdgeAiCancelledException
import com.siam.dossierai.data.parser.EdgeLlmReportParser
import com.siam.dossierai.data.parser.LmStudioReportParser
import com.siam.dossierai.data.parser.SampleReports
import com.siam.dossierai.data.pdf.ReportHtmlBuilder
import com.siam.dossierai.data.pdf.WebViewPdfExporter
import com.siam.dossierai.domain.model.ReportDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ParserMode(val label: String, val shortLabel: String) {
    AUTO("Auto (Fast-Path + Edge AI Fallback)", "Auto"),
    DETERMINISTIC_ONLY("Deterministic Only", "Deterministic"),
    FORCE_EDGE_AI("Force Edge AI", "Edge AI"),
    LM_STUDIO("LM Studio (LAN Server)", "LM Studio")
}

enum class PipelineStage(val label: String) {
    IDLE("Ready"),
    PARSING_STRUCTURE("Parsing Structure"),
    UNLOADING_MODEL("Unloading Model"),
    RENDERING_PDF("Rendering Vector PDF"),
    COMPLETED("Vector PDF Ready")
}

data class LmStudioConnectionState(
    val isTesting: Boolean = false,
    val reachable: Boolean? = null,
    val statusText: String = "Not tested"
)

data class EdgeAiTelemetryState(
    val activeStage: String = "",
    val stageDetail: String = "",
    val progressFraction: Float? = null,
    val promptTokens: Int = 0,
    val totalPromptTokens: Int = 0,
    val generatedTokens: Int = 0,
    val maxTokens: Int = 0,
    val tokensPerSec: Float = 0f,
    val elapsedMs: Long = 0L,
    val prefillMs: Long = 0L,
    val decodeMs: Long = 0L,
    val stopReason: String? = null,
    val streamingRawOutput: String = "",
    val lastErrorDetail: String? = null
) {
    val hasConsoleContent: Boolean
        get() = activeStage.isNotBlank() ||
            streamingRawOutput.isNotBlank() ||
            lastErrorDetail != null ||
            stopReason != null
}

data class DossierUiState(
    val inputText: String = "",
    val isLargeInput: Boolean = false,
    val inputCharCount: Int = 0,
    val inputWordCount: Int = 0,
    val inputLineCount: Int = 0,
    val isRawCsvInput: Boolean = false,
    val detectedCsvRowCount: Int = 0,
    val largeInputPreview: String = "",
    val estimatedLlmInputChars: Int = 0,
    val parserMode: ParserMode = ParserMode.AUTO,
    val modelInfo: GgufModelInfo? = null,
    val runtimeConfig: LlmRuntimeConfig = LlmRuntimeConfig(),
    val lmStudioConfig: LmStudioConfig = LmStudioConfig(),
    val lmStudioStatus: LmStudioConnectionState = LmStudioConnectionState(),
    val pipelineStage: PipelineStage = PipelineStage.IDLE,
    val isGenerating: Boolean = false,
    val isWebViewPreviewSuspended: Boolean = false,
    val parsedDocument: ReportDocument? = null,
    val previewHtml: String? = null,
    val exportedPdf: WebViewPdfExporter.ExportedPdf? = null,
    val activeEngineLabel: String = "Deterministic Fast-Path",
    val fallbackReason: String? = null,
    val telemetry: EdgeAiTelemetryState = EdgeAiTelemetryState(),
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

class DossierViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        const val LARGE_INPUT_THRESHOLD_CHARS = 100_000
    }

    private val deterministicParser = DeterministicReportParser()
    private val edgeLlmParser = EdgeLlmReportParser(application.applicationContext)
    private val lmStudioParser = LmStudioReportParser()
    private val htmlBuilder = ReportHtmlBuilder()
    private val pdfExporter = WebViewPdfExporter(application.applicationContext)
    private val modelStore = GgufModelStore(application.applicationContext)
    private val runtimeConfigStore = LlmRuntimeConfigStore(application.applicationContext)

    private val _uiState = MutableStateFlow(
        run {
            val savedLmStudio = runtimeConfigStore.loadLmStudioConfig()
            DossierUiState(
                parserMode = runtimeConfigStore.loadParserMode(),
                modelInfo = modelStore.loadPersistedModelInfo(),
                runtimeConfig = runtimeConfigStore.load(),
                lmStudioConfig = savedLmStudio,
                lmStudioStatus = if (savedLmStudio.detectedModelId != null) {
                    LmStudioConnectionState(
                        reachable = null,
                        statusText = "Saved model: ${savedLmStudio.detectedModelId}"
                    )
                } else {
                    LmStudioConnectionState()
                }
            )
        }
    )
    val uiState: StateFlow<DossierUiState> = _uiState.asStateFlow()

    private var previewJob: Job? = null
    private var inspectJob: Job? = null
    private var generateJob: Job? = null
    private var inputVersion: Long = 0L

    fun onInputTextChanged(newText: String) {
        inspectJob?.cancel()
        val version = ++inputVersion
        val isLarge = newText.length > LARGE_INPUT_THRESHOLD_CHARS
        if (newText.length <= 8_000) {
            val metrics = CsvTelemetryAggregator.inspectInput(newText)
            _uiState.update {
                it.copy(
                    inputText = newText,
                    isLargeInput = false,
                    inputCharCount = metrics.charCount,
                    inputWordCount = metrics.wordCount,
                    inputLineCount = metrics.lineCount,
                    isRawCsvInput = metrics.isRawCsv,
                    detectedCsvRowCount = metrics.detectedCsvRowCount,
                    largeInputPreview = metrics.previewSnippet,
                    estimatedLlmInputChars = metrics.estimatedSummaryChars,
                    errorMessage = null,
                    statusMessage = null
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    inputText = newText,
                    isLargeInput = isLarge,
                    inputCharCount = newText.length,
                    largeInputPreview = if (isLarge) it.largeInputPreview else "",
                    errorMessage = null,
                    statusMessage = null
                )
            }
            inspectJob = viewModelScope.launch {
                val metrics = withContext(Dispatchers.Default) {
                    CsvTelemetryAggregator.inspectInput(newText)
                }
                _uiState.update { state ->
                    if (version != inputVersion) return@update state
                    state.copy(
                        isLargeInput = newText.length > LARGE_INPUT_THRESHOLD_CHARS,
                        inputCharCount = metrics.charCount,
                        inputWordCount = metrics.wordCount,
                        inputLineCount = metrics.lineCount,
                        isRawCsvInput = metrics.isRawCsv,
                        detectedCsvRowCount = metrics.detectedCsvRowCount,
                        largeInputPreview = metrics.previewSnippet,
                        estimatedLlmInputChars = metrics.estimatedSummaryChars
                    )
                }
            }
        }
        scheduleLivePreviewRefresh()
    }

    fun clearInputText() {
        previewJob?.cancel()
        inspectJob?.cancel()
        inputVersion++
        _uiState.update {
            it.copy(
                inputText = "",
                isLargeInput = false,
                inputCharCount = 0,
                inputWordCount = 0,
                inputLineCount = 0,
                isRawCsvInput = false,
                detectedCsvRowCount = 0,
                largeInputPreview = "",
                estimatedLlmInputChars = 0,
                errorMessage = null,
                statusMessage = "Cleared source dataset."
            )
        }
    }

    fun onParserModeSelected(mode: ParserMode) {
        runtimeConfigStore.saveParserMode(mode)
        _uiState.update {
            it.copy(
                parserMode = mode,
                errorMessage = null
            )
        }
        scheduleLivePreviewRefresh()
    }

    fun loadSamplePerpRadarReport() {
        inspectJob?.cancel()
        val version = ++inputVersion
        val sample = SampleReports.PERP_RADAR_SAMPLE
        val metrics = CsvTelemetryAggregator.inspectInput(sample)
        _uiState.update {
            it.copy(
                inputText = sample,
                isLargeInput = false,
                inputCharCount = metrics.charCount,
                inputWordCount = metrics.wordCount,
                inputLineCount = metrics.lineCount,
                isRawCsvInput = metrics.isRawCsv,
                detectedCsvRowCount = metrics.detectedCsvRowCount,
                largeInputPreview = metrics.previewSnippet,
                estimatedLlmInputChars = metrics.estimatedSummaryChars,
                errorMessage = null,
                statusMessage = "Loaded Perp Radar diagnostic sample."
            )
        }
        refreshDeterministicPreviewNow(sample, version)
    }

    fun loadTextFromUri(uri: Uri) {
        inspectJob?.cancel()
        val loadVersion = ++inputVersion
        viewModelScope.launch {
            try {
                val content = withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openInputStream(uri)
                        ?.bufferedReader(Charsets.UTF_8)
                        ?.use { it.readText() }
                        ?: throw IllegalStateException("Unable to read selected file.")
                }
                if (loadVersion != inputVersion) return@launch
                val metrics = withContext(Dispatchers.Default) {
                    CsvTelemetryAggregator.inspectInput(content)
                }
                if (loadVersion != inputVersion) return@launch
                val isLarge = content.length > LARGE_INPUT_THRESHOLD_CHARS
                val loadStatus = if (metrics.isRawCsv) {
                    "Loaded CSV telemetry (${metrics.detectedCsvRowCount} rows, ${metrics.charCount / 1024} KB)."
                } else {
                    "Loaded ${metrics.charCount} characters from file."
                }
                _uiState.update {
                    if (loadVersion != inputVersion) return@update it
                    it.copy(
                        inputText = content,
                        isLargeInput = isLarge,
                        inputCharCount = metrics.charCount,
                        inputWordCount = metrics.wordCount,
                        inputLineCount = metrics.lineCount,
                        isRawCsvInput = metrics.isRawCsv,
                        detectedCsvRowCount = metrics.detectedCsvRowCount,
                        largeInputPreview = metrics.previewSnippet,
                        estimatedLlmInputChars = metrics.estimatedSummaryChars,
                        errorMessage = null,
                        statusMessage = loadStatus
                    )
                }
                scheduleLivePreviewRefresh()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(errorMessage = "File load failed: ${t.message}")
                }
            }
        }
    }

    fun onGgufModelSelected(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val info = modelStore.savePersistedModelUri(uri)
            _uiState.update {
                if (info != null) {
                    it.copy(
                        modelInfo = info,
                        errorMessage = null,
                        statusMessage = "Selected GGUF model: ${info.displayName} (${info.formattedSize})"
                    )
                } else {
                    it.copy(
                        errorMessage = "Could not inspect selected GGUF file permissions."
                    )
                }
            }
        }
    }

    fun onContextSizeSelected(contextSize: Int) {
        updateRuntimeConfig { it.copy(contextSize = contextSize) }
    }

    fun onMaxOutputTokensSelected(maxOutputTokens: Int) {
        updateRuntimeConfig { it.copy(maxOutputTokens = maxOutputTokens) }
    }

    fun onThreadsChanged(threads: Int) {
        updateRuntimeConfig { it.copy(threads = threads.coerceIn(1, 8)) }
    }

    fun onBatchSizeSelected(batchSize: Int) {
        updateRuntimeConfig { it.copy(batchSize = batchSize) }
    }

    fun resetRuntimeConfigToRecommended() {
        val recommended = runtimeConfigStore.resetToRecommended()
        _uiState.update {
            it.copy(
                runtimeConfig = recommended,
                statusMessage = "Reset Edge AI runtime parameters to recommended defaults."
            )
        }
    }

    fun onLmStudioServerUrlChanged(url: String) {
        _uiState.update { state ->
            val updated = runtimeConfigStore.saveLmStudioConfig(
                state.lmStudioConfig.copy(serverUrl = url, detectedModelId = null)
            )
            state.copy(
                lmStudioConfig = updated,
                lmStudioStatus = LmStudioConnectionState(
                    isTesting = false,
                    reachable = null,
                    statusText = "Not tested"
                )
            )
        }
    }

    fun onLmStudioMaxOutputSelected(maxOutputTokens: Int) {
        _uiState.update { state ->
            val updated = runtimeConfigStore.saveLmStudioConfig(
                state.lmStudioConfig.copy(maxOutputTokens = maxOutputTokens)
            )
            state.copy(lmStudioConfig = updated)
        }
    }

    fun testAndDetectLmStudioModel() {
        val url = _uiState.value.lmStudioConfig.serverUrl
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    lmStudioStatus = LmStudioConnectionState(
                        isTesting = true,
                        reachable = null,
                        statusText = "Checking $url/v1/models..."
                    )
                )
            }
            val result = lmStudioParser.detectModels(url)
            _uiState.update { state ->
                val updatedConfig = if (result.reachable && !result.loadedModelId.isNullOrBlank()) {
                    runtimeConfigStore.saveLmStudioConfig(
                        state.lmStudioConfig.copy(detectedModelId = result.loadedModelId)
                    )
                } else {
                    state.lmStudioConfig
                }
                val statusText = when {
                    result.reachable && !result.loadedModelId.isNullOrBlank() ->
                        "Connected · ${result.loadedModelId}"
                    result.reachable ->
                        result.errorMessage ?: "Server reachable (no model loaded)"
                    else ->
                        "Offline · ${result.errorMessage ?: "Connection failed"}"
                }
                state.copy(
                    lmStudioConfig = updatedConfig,
                    lmStudioStatus = LmStudioConnectionState(
                        isTesting = false,
                        reachable = result.reachable,
                        statusText = statusText
                    ),
                    errorMessage = if (!result.reachable) "LM Studio check failed: ${result.errorMessage}" else null
                )
            }
        }
    }

    private fun updateRuntimeConfig(transform: (LlmRuntimeConfig) -> LlmRuntimeConfig) {
        _uiState.update { state ->
            val updated = runtimeConfigStore.save(transform(state.runtimeConfig))
            state.copy(runtimeConfig = updated)
        }
    }

    fun cancelEdgeAiGeneration() {
        edgeLlmParser.cancelGeneration()
        lmStudioParser.cancelGeneration()
        _uiState.update { state ->
            if (!state.isGenerating) return@update state
            state.copy(
                telemetry = state.telemetry.copy(
                    activeStage = "CANCELLED",
                    stageDetail = "Cancellation requested — stopping active stream..."
                ),
                statusMessage = "Cancelling generation..."
            )
        }
    }

    fun generateDiagnosticPdf() {
        if (generateJob?.isActive == true) return

        val snapshot = _uiState.value
        val rawInput = snapshot.inputText
        if (rawInput.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Enter or load diagnostic text before generating a PDF.") }
            return
        }

        val targetVersion = inputVersion
        generateJob = viewModelScope.launch {
            var useFastPath = false
            val useLmStudio = snapshot.parserMode == ParserMode.LM_STUDIO
            var tickerJob: Job? = null

            try {
                val (deterministicMatch, isCsvInput) = withContext(Dispatchers.Default) {
                    deterministicParser.canParse(rawInput) to CsvTelemetryAggregator.isRawTelemetryCsv(rawInput)
                }
                useFastPath = when (snapshot.parserMode) {
                    ParserMode.DETERMINISTIC_ONLY -> true
                    ParserMode.FORCE_EDGE_AI, ParserMode.LM_STUDIO -> false
                    ParserMode.AUTO -> deterministicMatch
                }

                if (snapshot.parserMode == ParserMode.DETERMINISTIC_ONLY && !deterministicMatch) {
                    _uiState.update {
                        it.copy(
                            isGenerating = false,
                            pipelineStage = PipelineStage.IDLE,
                            errorMessage = "Input does not match structured Markdown/KPI table, DiagnosticSnapshot JSON, or PerpRadar CSV syntax. Switch to Auto, Edge AI, or LM Studio."
                        )
                    }
                    return@launch
                }

                val fallbackReason = if (!useFastPath && !useLmStudio && snapshot.parserMode == ParserMode.AUTO) {
                    "Auto fallback: unstructured or non-tabular input"
                } else {
                    null
                }
                val initialEngineLabel = when {
                    useFastPath -> deterministicParser.resolveFastPathEngineLabel(rawInput)
                    useLmStudio -> "LM Studio · ${snapshot.lmStudioConfig.detectedModelId ?: "LAN Model"}"
                    else -> "Edge AI · ${snapshot.modelInfo?.displayName ?: "GGUF"}"
                }

                val runStartedMs = System.currentTimeMillis()

                // Suspend preview WebView only when native llama.cpp allocates local RAM
                _uiState.update {
                    it.copy(
                        isGenerating = true,
                        isWebViewPreviewSuspended = !useFastPath && !useLmStudio,
                        pipelineStage = PipelineStage.PARSING_STRUCTURE,
                        activeEngineLabel = initialEngineLabel,
                        fallbackReason = fallbackReason,
                        telemetry = if (useFastPath) {
                            EdgeAiTelemetryState()
                        } else {
                            EdgeAiTelemetryState(
                                activeStage = "LOADING_MODEL",
                                stageDetail = when {
                                    useLmStudio && isCsvInput ->
                                        "Summarizing CSV telemetry for LM Studio (${snapshot.lmStudioConfig.serverUrl})..."
                                    useLmStudio ->
                                        "Connecting to LM Studio (${snapshot.lmStudioConfig.serverUrl})..."
                                    isCsvInput ->
                                        "Summarizing CSV telemetry for Edge AI pipeline..."
                                    else ->
                                        "Preparing Edge AI pipeline..."
                                }
                            )
                        },
                        errorMessage = null,
                        statusMessage = null
                    )
                }

                tickerJob = launch {
                    while (isActive) {
                        delay(250L)
                        val nowElapsed = (System.currentTimeMillis() - runStartedMs).coerceAtLeast(0L)
                        _uiState.update { state ->
                            if (!state.isGenerating) return@update state
                            state.copy(
                                telemetry = state.telemetry.copy(
                                    elapsedMs = maxOf(state.telemetry.elapsedMs, nowElapsed)
                                )
                            )
                        }
                    }
                }

                val telemetryCallback = createTelemetryCallback()
                var resolvedEngineLabel = initialEngineLabel

                val document: ReportDocument = when {
                    useFastPath -> {
                        withContext(Dispatchers.Default) {
                            deterministicParser.parse(rawInput)
                        }
                    }
                    useLmStudio -> {
                        val lmInput = withContext(Dispatchers.Default) {
                            if (isCsvInput) {
                                CsvTelemetryAggregator.toCompactMarkdownSummary(rawInput)
                            } else {
                                rawInput.trim()
                            }
                        }
                        val lmResult = lmStudioParser.parse(
                            rawText = lmInput,
                            baseUrl = snapshot.lmStudioConfig.serverUrl,
                            preferredModelId = snapshot.lmStudioConfig.detectedModelId,
                            maxOutputTokens = snapshot.lmStudioConfig.maxOutputTokens,
                            telemetryCallback = telemetryCallback
                        )
                        resolvedEngineLabel = "LM Studio · ${lmResult.modelId}"
                        val updatedLm = runtimeConfigStore.saveLmStudioConfig(
                            snapshot.lmStudioConfig.copy(detectedModelId = lmResult.modelId)
                        )
                        _uiState.update {
                            it.copy(
                                lmStudioConfig = updatedLm,
                                lmStudioStatus = LmStudioConnectionState(
                                    isTesting = false,
                                    reachable = true,
                                    statusText = "Connected · ${lmResult.modelId}"
                                )
                            )
                        }
                        lmResult.document
                    }
                    else -> {
                        val edgeInput = withContext(Dispatchers.Default) {
                            if (isCsvInput) {
                                CsvTelemetryAggregator.toCompactMarkdownSummary(rawInput)
                            } else {
                                rawInput.trim()
                            }
                        }
                        edgeLlmParser.parse(
                            rawText = edgeInput,
                            modelUri = snapshot.modelInfo?.uri,
                            runtimeConfig = snapshot.runtimeConfig,
                            telemetryCallback = telemetryCallback,
                            onBeforeUnload = {
                                _uiState.update { it.copy(pipelineStage = PipelineStage.UNLOADING_MODEL) }
                            }
                        )
                    }
                }

                tickerJob.cancel()

                // Guarantee native llama.cpp weights are unloaded before any WebView inflation
                if (!useFastPath && !useLmStudio) {
                    _uiState.update {
                        it.copy(pipelineStage = PipelineStage.UNLOADING_MODEL)
                    }
                    withContext(Dispatchers.IO) {
                        edgeLlmParser.unload()
                    }
                }

                _uiState.update {
                    it.copy(
                        pipelineStage = PipelineStage.RENDERING_PDF,
                        parsedDocument = document,
                        activeEngineLabel = resolvedEngineLabel,
                        fallbackReason = fallbackReason
                    )
                }

                val html = withContext(Dispatchers.Default) {
                    htmlBuilder.buildHtml(
                        document = document,
                        engineLabel = resolvedEngineLabel,
                        fallbackReason = fallbackReason
                    )
                }

                val exported = pdfExporter.exportHtmlToPdf(
                    html = html,
                    titleSlug = document.title
                )

                _uiState.update {
                    it.copy(
                        isGenerating = false,
                        isWebViewPreviewSuspended = false,
                        pipelineStage = PipelineStage.COMPLETED,
                        previewHtml = if (targetVersion == inputVersion) html else it.previewHtml,
                        exportedPdf = exported,
                        telemetry = if (useFastPath) {
                            EdgeAiTelemetryState()
                        } else {
                            it.telemetry.copy(
                                activeStage = "COMPLETED",
                                stageDetail = "Vector PDF exported cleanly",
                                progressFraction = null
                            )
                        },
                        statusMessage = "Vector PDF exported (${exported.file.name}, ${exported.sizeBytes / 1024} KB)."
                    )
                }
            } catch (cancelled: EdgeAiCancelledException) {
                _uiState.update {
                    it.copy(
                        isGenerating = false,
                        isWebViewPreviewSuspended = false,
                        pipelineStage = PipelineStage.IDLE,
                        telemetry = it.telemetry.copy(
                            activeStage = "CANCELLED",
                            stageDetail = cancelled.message ?: "Cancelled by user",
                            stopReason = it.telemetry.stopReason ?: "CANCELLED",
                            progressFraction = null
                        ),
                        statusMessage = "Generation cancelled.",
                        errorMessage = null
                    )
                }
            } catch (cancelled: CancellationException) {
                _uiState.update {
                    it.copy(
                        isGenerating = false,
                        isWebViewPreviewSuspended = false,
                        pipelineStage = PipelineStage.IDLE,
                        telemetry = if (useFastPath) EdgeAiTelemetryState() else it.telemetry.copy(progressFraction = null),
                        statusMessage = "Generation cancelled."
                    )
                }
                throw cancelled
            } catch (t: Throwable) {
                val errMsg = t.message?.takeIf { it.isNotBlank() }
                    ?: "${t::class.simpleName ?: "Error"} during diagnostic PDF generation."
                _uiState.update {
                    it.copy(
                        isGenerating = false,
                        isWebViewPreviewSuspended = false,
                        pipelineStage = PipelineStage.IDLE,
                        telemetry = it.telemetry.copy(
                            activeStage = "FAILED",
                            stageDetail = errMsg,
                            progressFraction = null,
                            lastErrorDetail = errMsg
                        ),
                        errorMessage = errMsg
                    )
                }
            } finally {
                tickerJob?.cancel()
                if (!useFastPath && !useLmStudio && _uiState.value.isWebViewPreviewSuspended) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        edgeLlmParser.unload()
                    }
                }
                _uiState.update { state ->
                    if (state.isGenerating ||
                        state.isWebViewPreviewSuspended ||
                        (state.pipelineStage != PipelineStage.IDLE && state.pipelineStage != PipelineStage.COMPLETED)
                    ) {
                        state.copy(
                            isGenerating = false,
                            isWebViewPreviewSuspended = false,
                            pipelineStage = PipelineStage.IDLE
                        )
                    } else {
                        state
                    }
                }
            }
        }
    }

    private fun createTelemetryCallback(): LlamaTelemetryCallback {
        return object : LlamaTelemetryCallback {
            override fun onStageChanged(stage: String, detail: String) {
                _uiState.update { state ->
                    val nextFraction = when (stage) {
                        "LOADING_MODEL", "INIT_GRAMMAR", "UNLOADING", "FAILED", "CANCELLED" -> null
                        else -> state.telemetry.progressFraction
                    }
                    val nextErr = if (stage == "FAILED") detail else state.telemetry.lastErrorDetail
                    state.copy(
                        telemetry = state.telemetry.copy(
                            activeStage = stage,
                            stageDetail = detail,
                            progressFraction = nextFraction,
                            lastErrorDetail = nextErr
                        )
                    )
                }
            }

            override fun onProgress(
                stage: String,
                current: Int,
                total: Int,
                tokensPerSec: Float,
                elapsedMs: Long
            ) {
                val fraction = if (total > 0) {
                    (current.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                } else {
                    null
                }
                _uiState.update { state ->
                    val prev = state.telemetry
                    val updated = when (stage) {
                        "PREFILLING" -> prev.copy(
                            activeStage = stage,
                            progressFraction = fraction,
                            promptTokens = current,
                            totalPromptTokens = total,
                            tokensPerSec = tokensPerSec,
                            elapsedMs = maxOf(prev.elapsedMs, elapsedMs)
                        )
                        "GENERATING" -> prev.copy(
                            activeStage = stage,
                            progressFraction = fraction,
                            generatedTokens = current,
                            maxTokens = total,
                            tokensPerSec = tokensPerSec,
                            elapsedMs = maxOf(prev.elapsedMs, elapsedMs)
                        )
                        else -> prev.copy(
                            activeStage = stage,
                            progressFraction = fraction,
                            tokensPerSec = tokensPerSec,
                            elapsedMs = maxOf(prev.elapsedMs, elapsedMs)
                        )
                    }
                    state.copy(telemetry = updated)
                }
            }

            override fun onTokenChunk(textChunk: String) {
                if (textChunk.isEmpty()) return
                _uiState.update { state ->
                    val nextRaw = state.telemetry.streamingRawOutput + textChunk
                    state.copy(
                        telemetry = state.telemetry.copy(
                            streamingRawOutput = nextRaw
                        )
                    )
                }
            }

            override fun onComplete(
                stopReason: String,
                promptTokens: Int,
                generatedTokens: Int,
                prefillMs: Long,
                decodeMs: Long
            ) {
                _uiState.update { state ->
                    val prev = state.telemetry
                    state.copy(
                        telemetry = prev.copy(
                            stopReason = stopReason,
                            promptTokens = promptTokens,
                            totalPromptTokens = maxOf(prev.totalPromptTokens, promptTokens),
                            generatedTokens = generatedTokens,
                            prefillMs = prefillMs,
                            decodeMs = decodeMs,
                            elapsedMs = maxOf(prev.elapsedMs, prefillMs + decodeMs),
                            progressFraction = null
                        )
                    )
                }
            }
        }
    }

    fun savePdfToDownloads() {
        val pdf = _uiState.value.exportedPdf ?: run {
            _uiState.update { it.copy(errorMessage = "Generate a PDF first before saving to Downloads.") }
            return
        }
        viewModelScope.launch {
            try {
                pdfExporter.saveToDownloads(pdf.file)
                _uiState.update {
                    it.copy(
                        errorMessage = null,
                        statusMessage = "Saved ${pdf.file.name} to Download/DossierAI."
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(errorMessage = "Save to Downloads failed: ${t.message}")
                }
            }
        }
    }

    fun buildSharePdfIntent(): Intent? {
        val pdf = _uiState.value.exportedPdf ?: return null
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, pdf.fileProviderUri)
            putExtra(Intent.EXTRA_SUBJECT, _uiState.value.parsedDocument?.title ?: "DossierAI Diagnostic Report")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(shareIntent, "Share Diagnostic PDF")
    }

    fun buildViewPdfIntent(): Intent? {
        val pdf = _uiState.value.exportedPdf ?: return null
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(pdf.fileProviderUri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun dismissBannerMessages() {
        _uiState.update { it.copy(errorMessage = null, statusMessage = null) }
    }

    private fun scheduleLivePreviewRefresh() {
        val current = _uiState.value
        if (current.isGenerating ||
            current.parserMode == ParserMode.FORCE_EDGE_AI ||
            current.parserMode == ParserMode.LM_STUDIO
        ) return

        val scheduledVersion = inputVersion
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            try {
                delay(250L)
                val text = _uiState.value.inputText
                if (text.isBlank() || scheduledVersion != inputVersion) return@launch
                val canParse = withContext(Dispatchers.Default) {
                    deterministicParser.canParse(text)
                }
                if (canParse && scheduledVersion == inputVersion) {
                    runDeterministicPreview(text, scheduledVersion)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    if (scheduledVersion == inputVersion && !it.isGenerating) {
                        it.copy(
                            errorMessage = "Preview inspection failed: ${t.message ?: t::class.simpleName}"
                        )
                    } else {
                        it
                    }
                }
            }
        }
    }

    private fun refreshDeterministicPreviewNow(text: String, expectedVersion: Long) {
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            try {
                runDeterministicPreview(text, expectedVersion)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    if (expectedVersion == inputVersion && !it.isGenerating) {
                        it.copy(
                            errorMessage = "Live preview failed: ${t.message ?: t::class.simpleName}"
                        )
                    } else {
                        it
                    }
                }
            }
        }
    }

    private suspend fun runDeterministicPreview(text: String, expectedVersion: Long) {
        val (doc, html, liveLabel) = withContext(Dispatchers.Default) {
            val resolvedLabel = deterministicParser.resolveFastPathEngineLabel(text)
            val label = if (resolvedLabel.contains("Snapshot")) {
                resolvedLabel
            } else {
                "Deterministic Live Preview"
            }
            val parsed = deterministicParser.parse(text)
            Triple(
                parsed,
                htmlBuilder.buildHtml(
                    document = parsed,
                    engineLabel = label,
                    fallbackReason = null
                ),
                label
            )
        }
        _uiState.update {
            if (!it.isGenerating && expectedVersion == inputVersion) {
                it.copy(
                    parsedDocument = doc,
                    previewHtml = html,
                    activeEngineLabel = liveLabel,
                    fallbackReason = null
                )
            } else {
                it
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        previewJob?.cancel()
        inspectJob?.cancel()
        generateJob?.cancel()
        lmStudioParser.cancelGeneration()
        edgeLlmParser.unload()
    }
}
