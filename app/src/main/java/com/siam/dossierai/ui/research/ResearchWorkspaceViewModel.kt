package com.siam.dossierai.ui.research

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.siam.dossierai.research.interchange.ResearchInterchangeFileReader
import com.siam.dossierai.research.interchange.ResearchInterchangeImportResult
import com.siam.dossierai.research.interchange.ResearchInterchangeIssue
import com.siam.dossierai.research.interchange.ResearchInterchangeValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * Isolated ViewModel for the strictly read-only Research Workspace.
 *
 * Responsibilities:
 * - Coordinates bounded off-main-thread import via [ResearchInterchangeFileReader] and
 *   [ResearchInterchangeValidator].
 * - Invalidates superseded pending imports and discards stale async completions.
 * - Replaces any prior loaded state with [ResearchWorkspaceUiState.ImportRejected] on failure.
 * - Never executes experiments, modifies diagnostics, accesses network/LLM, or writes to SQLite.
 */
class ResearchWorkspaceViewModel(
    private val validator: ResearchInterchangeValidator = ResearchInterchangeValidator(),
    private val fileReader: ResearchInterchangeFileReader = ResearchInterchangeFileReader(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scopeOverride: CoroutineScope? = null
) : ViewModel() {

    constructor() : this(
        validator = ResearchInterchangeValidator(),
        fileReader = ResearchInterchangeFileReader(),
        ioDispatcher = Dispatchers.IO,
        scopeOverride = null
    )

    private val _uiState = MutableStateFlow<ResearchWorkspaceUiState>(ResearchWorkspaceUiState.Empty)
    val uiState: StateFlow<ResearchWorkspaceUiState> = _uiState.asStateFlow()

    private val importSequence = AtomicLong(0L)
    private var activeImportJob: Job? = null

    private val workScope: CoroutineScope
        get() = scopeOverride ?: viewModelScope

    fun importFromUri(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        val requestId = importSequence.incrementAndGet()
        activeImportJob?.cancel()
        _uiState.value = ResearchWorkspaceUiState.Loading(sourceLabel = null)

        activeImportJob = workScope.launch {
            try {
                val (sourceLabel, importResult) = withContext(ioDispatcher) {
                    val resolvedName = resolveDisplayName(appContext, uri)
                    val result = fileReader.readAndImportUri(
                        context = appContext,
                        uri = uri,
                        validator = validator
                    )
                    resolvedName to result
                }
                if (importSequence.get() != requestId) return@launch
                _uiState.value = mapImportResultToUiState(importResult, sourceLabel)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (importSequence.get() != requestId) return@launch
                _uiState.value = ResearchWorkspaceUiState.ImportRejected(
                    envelopeType = null,
                    errors = listOf(
                        ResearchInterchangeIssue(
                            errorCode = "FILE_READ_FAILED",
                            fieldPath = "$",
                            message = "Failed to import research interchange document"
                        )
                    ),
                    sourceLabel = null
                )
            }
        }
    }

    fun importFromStream(
        sourceLabel: String? = null,
        maxBytes: Int? = null,
        openStream: () -> InputStream
    ): Job {
        val requestId = importSequence.incrementAndGet()
        activeImportJob?.cancel()
        _uiState.value = ResearchWorkspaceUiState.Loading(sourceLabel = sourceLabel)

        val job = workScope.launch {
            try {
                val importResult = withContext(ioDispatcher) {
                    openStream().use { stream ->
                        if (maxBytes != null) {
                            fileReader.readAndImportStream(
                                input = stream,
                                validator = validator,
                                maxBytes = maxBytes
                            )
                        } else {
                            fileReader.readAndImportStream(
                                input = stream,
                                validator = validator
                            )
                        }
                    }
                }
                if (importSequence.get() != requestId) return@launch
                _uiState.value = mapImportResultToUiState(importResult, sourceLabel)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (importSequence.get() != requestId) return@launch
                _uiState.value = ResearchWorkspaceUiState.ImportRejected(
                    envelopeType = null,
                    errors = listOf(
                        ResearchInterchangeIssue(
                            errorCode = "FILE_READ_FAILED",
                            fieldPath = "$",
                            message = "Failed to read research interchange stream"
                        )
                    ),
                    sourceLabel = sourceLabel
                )
            }
        }
        activeImportJob = job
        return job
    }

    fun clearWorkspace() {
        importSequence.incrementAndGet()
        activeImportJob?.cancel()
        activeImportJob = null
        _uiState.value = ResearchWorkspaceUiState.Empty
    }

    private fun mapImportResultToUiState(
        importResult: ResearchInterchangeImportResult,
        sourceLabel: String?
    ): ResearchWorkspaceUiState {
        return when (importResult) {
            is ResearchInterchangeImportResult.ProposalImported -> {
                val r = importResult.result
                ResearchWorkspaceUiState.ProposalLoaded(
                    presentation = r.presentation,
                    warnings = r.warnings,
                    compatibilityVerified = r.compatibilityVerified,
                    scientificValidationStatus = r.scientificValidationStatus,
                    executable = r.executable,
                    sourceLabel = sourceLabel
                )
            }

            is ResearchInterchangeImportResult.EvidenceImported -> {
                val r = importResult.result
                ResearchWorkspaceUiState.EvidenceLoaded(
                    presentation = r.presentation,
                    warnings = r.warnings,
                    compatibilityVerified = r.compatibilityVerified,
                    scientificValidationStatus = r.scientificValidationStatus,
                    sourceLabel = sourceLabel
                )
            }

            is ResearchInterchangeImportResult.Rejected -> {
                ResearchWorkspaceUiState.ImportRejected(
                    envelopeType = importResult.envelopeType,
                    errors = importResult.errors,
                    sourceLabel = sourceLabel
                )
            }
        }
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst() && !cursor.isNull(idx)) {
                        cursor.getString(idx)?.takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
                }
        }.getOrNull() ?: uri.lastPathSegment?.takeIf { it.isNotBlank() }
    }
}
