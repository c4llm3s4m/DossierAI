package com.siam.dossierai.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import com.siam.dossierai.data.llm.GgufModelInfo
import com.siam.dossierai.data.llm.LlmRuntimeConfig
import com.siam.dossierai.data.llm.LmStudioConfig
import com.siam.dossierai.data.llm.RamSafetyTier
import com.siam.dossierai.data.parser.LmStudioReportParser
import java.util.Locale

private enum class PortraitTab(val label: String) {
    SOURCE_AND_ENGINE("Source & Engine"),
    PREVIEW_AND_EXPORT("A4 Preview & Export")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DossierScreen(
    viewModel: DossierViewModel = viewModel(),
    contentWindowInsets: WindowInsets = WindowInsets.safeDrawing
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var selectedPortraitTab by rememberSaveable { mutableStateOf(PortraitTab.SOURCE_AND_ENGINE) }
    var wasGenerating by remember { mutableStateOf(false) }

    val textFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.loadTextFromUri(uri)
        }
    }

    val ggufFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.onGgufModelSelected(uri)
        }
    }

    LaunchedEffect(state.statusMessage, state.errorMessage) {
        val msg = state.errorMessage ?: state.statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.dismissBannerMessages()
        }
    }

    LaunchedEffect(state.isGenerating, state.pipelineStage) {
        if (wasGenerating && !state.isGenerating && state.pipelineStage == PipelineStage.COMPLETED) {
            selectedPortraitTab = PortraitTab.PREVIEW_AND_EXPORT
        }
        wasGenerating = state.isGenerating
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isLandscapeTwoPane = maxWidth > maxHeight && maxWidth >= 840.dp

        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            contentWindowInsets = contentWindowInsets,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PictureAsPdf,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column {
                                Text(
                                    text = "DossierAI",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                if (isLandscapeTwoPane) {
                                    Text(
                                        text = "Offline Quantitative Diagnostic → Vector A4 PDF",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        if (!isLandscapeTwoPane) {
                            PortraitTabSegmentedSwitcher(
                                selectedTab = selectedPortraitTab,
                                onTabSelected = { selectedPortraitTab = it },
                                modifier = Modifier.padding(end = 12.dp)
                            )
                        } else {
                            EngineProvenanceChip(
                                engineLabel = state.activeEngineLabel,
                                modifier = Modifier.padding(end = 12.dp)
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            }
        ) { innerPadding ->
            val onPasteClick: () -> Unit = {
                val pasted = readClipboardText(context)
                if (pasted != null) {
                    viewModel.onInputTextChanged(pasted)
                }
            }
            val onLoadFileClick: () -> Unit = {
                textFileLauncher.launch(
                    arrayOf(
                        "text/csv",
                        "text/comma-separated-values",
                        "text/plain",
                        "text/markdown",
                        "text/*",
                        "*/*"
                    )
                )
            }
            val onSelectGgufClick: () -> Unit = {
                ggufFileLauncher.launch(arrayOf("*/*"))
            }
            val onOpenPdfClick: () -> Unit = {
                val intent = viewModel.buildViewPdfIntent()
                if (intent != null) {
                    try {
                        context.startActivity(intent)
                    } catch (_: ActivityNotFoundException) {
                        val shareIntent = viewModel.buildSharePdfIntent()
                        if (shareIntent != null) {
                            context.startActivity(shareIntent)
                        }
                    }
                }
            }
            val onSharePdfClick: () -> Unit = {
                val shareIntent = viewModel.buildSharePdfIntent()
                if (shareIntent != null) {
                    context.startActivity(shareIntent)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isLandscapeTwoPane) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("diagnostic_landscape_two_pane")
                    ) {
                        InputControlPane(
                            state = state,
                            onTextChange = viewModel::onInputTextChanged,
                            onClearInputClick = viewModel::clearInputText,
                            onPasteClick = onPasteClick,
                            onLoadFileClick = onLoadFileClick,
                            onLoadSampleClick = viewModel::loadSamplePerpRadarReport,
                            onParserModeSelect = viewModel::onParserModeSelected,
                            onSelectGgufClick = onSelectGgufClick,
                            onContextSizeSelect = viewModel::onContextSizeSelected,
                            onMaxOutputSelect = viewModel::onMaxOutputTokensSelected,
                            onThreadsChange = viewModel::onThreadsChanged,
                            onBatchSizeSelect = viewModel::onBatchSizeSelected,
                            onResetRuntimeClick = viewModel::resetRuntimeConfigToRecommended,
                            onLmStudioUrlChange = viewModel::onLmStudioServerUrlChanged,
                            onLmStudioTestClick = viewModel::testAndDetectLmStudioModel,
                            onLmStudioMaxOutputSelect = viewModel::onLmStudioMaxOutputSelected,
                            onGenerateClick = viewModel::generateDiagnosticPdf,
                            onCancelClick = viewModel::cancelEdgeAiGeneration,
                            expandEditorToFillHeight = false,
                            modifier = Modifier
                                .weight(0.44f)
                                .fillMaxHeight()
                        )
                        VerticalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
                        PreviewExportPane(
                            state = state,
                            onSaveDownloadsClick = viewModel::savePdfToDownloads,
                            onSharePdfClick = onSharePdfClick,
                            onOpenPdfClick = onOpenPdfClick,
                            modifier = Modifier
                                .weight(0.56f)
                                .fillMaxHeight()
                                .testTag("diagnostic_preview_pane")
                        )
                    }
                } else {
                    when (selectedPortraitTab) {
                        PortraitTab.SOURCE_AND_ENGINE -> {
                            InputControlPane(
                                state = state,
                                onTextChange = viewModel::onInputTextChanged,
                                onClearInputClick = viewModel::clearInputText,
                                onPasteClick = onPasteClick,
                                onLoadFileClick = onLoadFileClick,
                                onLoadSampleClick = viewModel::loadSamplePerpRadarReport,
                                onParserModeSelect = viewModel::onParserModeSelected,
                                onSelectGgufClick = onSelectGgufClick,
                                onContextSizeSelect = viewModel::onContextSizeSelected,
                                onMaxOutputSelect = viewModel::onMaxOutputTokensSelected,
                                onThreadsChange = viewModel::onThreadsChanged,
                                onBatchSizeSelect = viewModel::onBatchSizeSelected,
                                onResetRuntimeClick = viewModel::resetRuntimeConfigToRecommended,
                                onLmStudioUrlChange = viewModel::onLmStudioServerUrlChanged,
                                onLmStudioTestClick = viewModel::testAndDetectLmStudioModel,
                                onLmStudioMaxOutputSelect = viewModel::onLmStudioMaxOutputSelected,
                                onGenerateClick = viewModel::generateDiagnosticPdf,
                                onCancelClick = viewModel::cancelEdgeAiGeneration,
                                expandEditorToFillHeight = true,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .imePadding()
                            )
                        }

                        PortraitTab.PREVIEW_AND_EXPORT -> {
                            PreviewExportPane(
                                state = state,
                                onSaveDownloadsClick = viewModel::savePdfToDownloads,
                                onSharePdfClick = onSharePdfClick,
                                onOpenPdfClick = onOpenPdfClick,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("diagnostic_preview_pane")
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EngineProvenanceChip(
    engineLabel: String,
    modifier: Modifier = Modifier
) {
    val isEdgeAi = engineLabel.startsWith("Edge AI")
    val isLmStudio = engineLabel.startsWith("LM Studio")
    val bgColor = when {
        isLmStudio -> MaterialTheme.colorScheme.primaryContainer
        isEdgeAi -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val fgColor = when {
        isLmStudio -> MaterialTheme.colorScheme.onPrimaryContainer
        isEdgeAi -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(
        color = bgColor,
        shape = RoundedCornerShape(999.dp),
        modifier = modifier
    ) {
        Text(
            text = engineLabel,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = fgColor,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PortraitTabSegmentedSwitcher(
    selectedTab: PortraitTab,
    onTabSelected: (PortraitTab) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PortraitTab.entries.forEach { tab ->
                val selected = tab == selectedTab
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        Color.Transparent
                    },
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onTabSelected(tab) }
                        .testTag("portrait_tab_${tab.name}")
                ) {
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun InputControlPane(
    state: DossierUiState,
    onTextChange: (String) -> Unit,
    onClearInputClick: () -> Unit,
    onPasteClick: () -> Unit,
    onLoadFileClick: () -> Unit,
    onLoadSampleClick: () -> Unit,
    onParserModeSelect: (ParserMode) -> Unit,
    onSelectGgufClick: () -> Unit,
    onContextSizeSelect: (Int) -> Unit,
    onMaxOutputSelect: (Int) -> Unit,
    onThreadsChange: (Int) -> Unit,
    onBatchSizeSelect: (Int) -> Unit,
    onResetRuntimeClick: () -> Unit,
    onLmStudioUrlChange: (String) -> Unit,
    onLmStudioTestClick: () -> Unit,
    onLmStudioMaxOutputSelect: (Int) -> Unit,
    onGenerateClick: () -> Unit,
    onCancelClick: () -> Unit,
    expandEditorToFillHeight: Boolean,
    modifier: Modifier = Modifier
) {
    val columnModifier = if (expandEditorToFillHeight) {
        modifier.padding(16.dp)
    } else {
        modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    }

    Column(
        modifier = columnModifier,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Quick Input Actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onPasteClick,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Paste", maxLines = 1, softWrap = false)
            }
            OutlinedButton(
                onClick = onLoadFileClick,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Load .csv/.txt", maxLines = 1, softWrap = false)
            }
        }

        OutlinedButton(
            onClick = onLoadSampleClick,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Outlined.Description, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text("Load Sample Perp Radar Report", maxLines = 1, softWrap = false)
        }

        // Diagnostic Text Editor (or Large-Payload Guard for 100 KB+ datasets)
        val editorModifier = if (expandEditorToFillHeight) {
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .heightIn(min = 140.dp)
        } else {
            Modifier.fillMaxWidth()
        }

        if (state.isLargeInput) {
            LargeDatasetGuardCard(
                state = state,
                isGenerating = state.isGenerating,
                expandPreview = expandEditorToFillHeight,
                onClearClick = onClearInputClick,
                modifier = editorModifier
            )
        } else {
            OutlinedTextField(
                value = state.inputText,
                onValueChange = onTextChange,
                readOnly = state.isGenerating,
                label = { Text("Raw Diagnostic Report, CSV, or Unstructured Text") },
                placeholder = {
                    Text("Paste PERP RADAR ANALYZER Markdown, PerpRadarScanner CSV, or unstructured logs...")
                },
                textStyle = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                ),
                minLines = if (expandEditorToFillHeight) 5 else 9,
                maxLines = if (expandEditorToFillHeight) Int.MAX_VALUE else 14,
                modifier = editorModifier.testTag("diagnostic_input_field")
            )
        }

        // Parser Mode Selector
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Stage 1 Parser Mode",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ParserMode.entries.chunked(2).forEach { rowModes ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            rowModes.forEach { mode ->
                                FilterChip(
                                    selected = state.parserMode == mode,
                                    enabled = !state.isGenerating,
                                    onClick = { onParserModeSelect(mode) },
                                    label = {
                                        Box(
                                            modifier = Modifier.fillMaxWidth(),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = mode.shortLabel,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
                Text(
                    text = state.parserMode.label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (state.parserMode == ParserMode.LM_STUDIO) {
            LmStudioServerCard(
                config = state.lmStudioConfig,
                connectionState = state.lmStudioStatus,
                isGenerating = state.isGenerating,
                onUrlChange = onLmStudioUrlChange,
                onTestClick = onLmStudioTestClick,
                onMaxOutputSelect = onLmStudioMaxOutputSelect
            )
        } else {
            // GGUF Model & Runtime Parameters Card
            GgufModelStatusCard(
                modelInfo = state.modelInfo,
                runtimeConfig = state.runtimeConfig,
                estimatedLlmInputChars = state.estimatedLlmInputChars,
                isRawCsvInput = state.isRawCsvInput,
                isGenerating = state.isGenerating,
                onSelectModelClick = onSelectGgufClick,
                onContextSizeSelect = onContextSizeSelect,
                onMaxOutputSelect = onMaxOutputSelect,
                onThreadsChange = onThreadsChange,
                onBatchSizeSelect = onBatchSizeSelect,
                onResetRuntimeClick = onResetRuntimeClick
            )
        }

        // Pipeline Step Progress & Live Telemetry Console
        AnimatedVisibility(
            visible = state.isGenerating ||
                state.pipelineStage == PipelineStage.COMPLETED ||
                state.telemetry.hasConsoleContent
        ) {
            PipelineProgressStrip(
                stage = state.pipelineStage,
                isGenerating = state.isGenerating,
                telemetry = state.telemetry,
                onCancelClick = onCancelClick
            )
        }

        // Primary Action Button
        Button(
            onClick = onGenerateClick,
            enabled = !state.isGenerating && state.inputText.isNotBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            if (state.isGenerating) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(Modifier.width(10.dp))
                Text(state.pipelineStage.label, maxLines = 1, softWrap = false)
            } else {
                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Generate Diagnostic PDF", fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun LargeDatasetGuardCard(
    state: DossierUiState,
    isGenerating: Boolean,
    expandPreview: Boolean,
    onClearClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val verticalScroll = rememberScrollState()
    val horizontalScroll = rememberScrollState()
    val sizeKb = state.inputCharCount / 1024

    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .let { if (expandPreview) it.fillMaxHeight() else it }
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = Color(0xFF15803D)
                        )
                        Text(
                            text = "Large Dataset Loaded",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    val statsText = buildString {
                        append("%,d chars (%d KB)".format(Locale.US, state.inputCharCount, sizeKb))
                        append(" · %,d words".format(Locale.US, state.inputWordCount))
                        append(" · %,d lines".format(Locale.US, state.inputLineCount))
                        if (state.isRawCsvInput) {
                            append(" · %,d CSV rows".format(Locale.US, state.detectedCsvRowCount))
                        }
                    }
                    Text(
                        text = statsText,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }

                OutlinedButton(
                    onClick = onClearClick,
                    enabled = !isGenerating,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Clear", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                }
            }

            if (state.isRawCsvInput) {
                Surface(
                    color = Color(0xFFDCFCE7),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = "PerpRadarScanner CSV detected · Fast-path aggregates all rows off-thread; LLM modes receive compact summary tables.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF166534),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    )
                }
            }

            Text(
                text = "Read-only preview (first 30 lines)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = RoundedCornerShape(6.dp),
                modifier = if (expandPreview) {
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 110.dp, max = 180.dp)
                }
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(verticalScroll)
                        .horizontalScroll(horizontalScroll)
                        .padding(8.dp)
                ) {
                    Text(
                        text = state.largeInputPreview.ifBlank { "Preparing preview..." },
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun GgufModelStatusCard(
    modelInfo: GgufModelInfo?,
    runtimeConfig: LlmRuntimeConfig,
    estimatedLlmInputChars: Int,
    isRawCsvInput: Boolean,
    isGenerating: Boolean,
    onSelectModelClick: () -> Unit,
    onContextSizeSelect: (Int) -> Unit,
    onMaxOutputSelect: (Int) -> Unit,
    onThreadsChange: (Int) -> Unit,
    onBatchSizeSelect: (Int) -> Unit,
    onResetRuntimeClick: () -> Unit
) {
    var runtimeExpanded by rememberSaveable { mutableStateOf(false) }

    val estimatedInputTokens = remember(estimatedLlmInputChars) {
        if (estimatedLlmInputChars <= 0) 0
        else (estimatedLlmInputChars / 3.5f).toInt() + 120
    }
    val effectiveMaxOutput = remember(runtimeConfig, estimatedInputTokens) {
        runtimeConfig.computeEffectiveMaxOutputTokens(estimatedInputTokens)
    }
    val kvCacheMb = remember(runtimeConfig) {
        runtimeConfig.estimatedKvCacheMb()
    }
    val reserveNeeded = if (runtimeConfig.maxOutputTokens > 0) {
        minOf(2048, runtimeConfig.maxOutputTokens)
    } else {
        256
    }
    val exceedsBudget = estimatedInputTokens >= (runtimeConfig.contextSize - reserveNeeded)

    val tier = modelInfo?.safetyTier ?: RamSafetyTier.NO_MODEL
    val (badgeBg, badgeFg) = when (tier) {
        RamSafetyTier.NO_MODEL -> Color(0xFFE2E8F0) to Color(0xFF334155)
        RamSafetyTier.SAFE_IN_RAM -> Color(0xFFDCFCE7) to Color(0xFF166534)
        RamSafetyTier.TIGHT_RAM -> Color(0xFFFEF3C7) to Color(0xFF92400E)
        RamSafetyTier.SWAP_RISK -> Color(0xFFFEE2E2) to Color(0xFF991B1B)
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Memory,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = modelInfo?.displayName ?: "No GGUF Model Selected",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (modelInfo != null) {
                            Text(
                                text = modelInfo.formattedSize,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Surface(
                        color = badgeBg,
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(
                            text = tier.label,
                            color = badgeFg,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }
                }

                OutlinedButton(
                    onClick = onSelectModelClick,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = if (modelInfo == null) "Select Model" else "Change",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Collapsible Runtime Parameters header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { runtimeExpanded = !runtimeExpanded }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Runtime Parameters",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = "${formatContextPreset(runtimeConfig.contextSize)} · " +
                            "${formatMaxOutputPreset(runtimeConfig.maxOutputTokens)} · " +
                            "${runtimeConfig.threads}T",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = if (exceedsBudget) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = if (runtimeExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (runtimeExpanded) "Collapse Runtime Parameters" else "Expand Runtime Parameters",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(visible = runtimeExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Context (n_ctx)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Context (n_ctx)",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(
                            onClick = onResetRuntimeClick,
                            enabled = !isGenerating,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.height(26.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.RestartAlt,
                                contentDescription = null,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Reset to Recommended",
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        LlmRuntimeConfig.CONTEXT_PRESETS.forEach { preset ->
                            FilterChip(
                                selected = runtimeConfig.contextSize == preset,
                                enabled = !isGenerating,
                                onClick = { onContextSizeSelect(preset) },
                                label = {
                                    Box(
                                        modifier = Modifier.fillMaxWidth(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = formatContextPreset(preset),
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    // Max Output
                    Text(
                        text = "Max Output Tokens",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        LlmRuntimeConfig.MAX_OUTPUT_PRESETS.forEach { preset ->
                            FilterChip(
                                selected = runtimeConfig.maxOutputTokens == preset,
                                enabled = !isGenerating,
                                onClick = { onMaxOutputSelect(preset) },
                                label = {
                                    Box(
                                        modifier = Modifier.fillMaxWidth(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = formatMaxOutputPreset(preset),
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    // Threads (- / +) and Batch (256 / 512 / 1024)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Threads",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                OutlinedIconButton(
                                    onClick = { onThreadsChange(runtimeConfig.threads - 1) },
                                    enabled = !isGenerating && runtimeConfig.threads > 1,
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Remove,
                                        contentDescription = "Decrease Threads",
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                                Text(
                                    text = "${runtimeConfig.threads}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.width(20.dp)
                                )
                                OutlinedIconButton(
                                    onClick = { onThreadsChange(runtimeConfig.threads + 1) },
                                    enabled = !isGenerating && runtimeConfig.threads < 8,
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Add,
                                        contentDescription = "Increase Threads",
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Batch (n_batch)",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                LlmRuntimeConfig.BATCH_PRESETS.forEach { batch ->
                                    FilterChip(
                                        selected = runtimeConfig.batchSize == batch,
                                        enabled = !isGenerating,
                                        onClick = { onBatchSizeSelect(batch) },
                                        label = {
                                            Box(
                                                modifier = Modifier.fillMaxWidth(),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = "$batch",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }

                    // Live Budget Line
                    Surface(
                        color = if (exceedsBudget) Color(0xFFFEF2F2) else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f),
                        border = BorderStroke(
                            1.dp,
                            if (exceedsBudget) Color(0xFFFECACA) else MaterialTheme.colorScheme.outlineVariant
                        ),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        val inputLabel = if (isRawCsvInput) "Est. CSV Summary" else "Est. Input"
                        Text(
                            text = "Q8_0 KV Cache: ~${kvCacheMb} MB · $inputLabel: ~$estimatedInputTokens tok · Max Output: $effectiveMaxOutput tok",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = if (exceedsBudget) Color(0xFF991B1B) else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun formatContextPreset(contextSize: Int): String = when (contextSize) {
    2048 -> "2K"
    4096 -> "4K"
    8192 -> "8K"
    16384 -> "16K"
    else -> "${contextSize / 1024}K"
}

private fun formatMaxOutputPreset(maxOutput: Int): String = when (maxOutput) {
    0 -> "Max"
    1024 -> "1K"
    2048 -> "2K"
    4096 -> "4K"
    8192 -> "8K"
    else -> "$maxOutput"
}

@Composable
private fun LmStudioServerCard(
    config: LmStudioConfig,
    connectionState: LmStudioConnectionState,
    isGenerating: Boolean,
    onUrlChange: (String) -> Unit,
    onTestClick: () -> Unit,
    onMaxOutputSelect: (Int) -> Unit
) {
    val (pillBg, pillFg) = when (connectionState.reachable) {
        true -> Color(0xFFDCFCE7) to Color(0xFF166534)
        false -> Color(0xFFFEE2E2) to Color(0xFF991B1B)
        null -> Color(0xFFE2E8F0) to Color(0xFF334155)
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lan,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "LM Studio LAN Server",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }

                Surface(
                    color = pillBg,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(
                        text = connectionState.statusText,
                        color = pillFg,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = config.serverUrl,
                    onValueChange = onUrlChange,
                    enabled = !isGenerating,
                    singleLine = true,
                    label = { Text("Server URL") },
                    placeholder = { Text(LmStudioReportParser.DEFAULT_SERVER_URL) },
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp
                    ),
                    modifier = Modifier.weight(1f)
                )

                OutlinedButton(
                    onClick = onTestClick,
                    enabled = !isGenerating && !connectionState.isTesting,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
                ) {
                    if (connectionState.isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = "Test & Detect Model",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Text(
                text = "Max Output",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LmStudioReportParser.MAX_OUTPUT_PRESETS.forEach { preset ->
                    FilterChip(
                        selected = config.maxOutputTokens == preset,
                        enabled = !isGenerating,
                        onClick = { onMaxOutputSelect(preset) },
                        label = {
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = formatMaxOutputPreset(preset),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun PipelineProgressStrip(
    stage: PipelineStage,
    isGenerating: Boolean,
    telemetry: EdgeAiTelemetryState,
    onCancelClick: () -> Unit
) {
    val context = LocalContext.current
    var consoleExpanded by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(telemetry.lastErrorDetail) {
        if (!telemetry.lastErrorDetail.isNullOrBlank()) {
            consoleExpanded = true
        }
    }

    val stages = listOf(
        PipelineStage.PARSING_STRUCTURE,
        PipelineStage.UNLOADING_MODEL,
        PipelineStage.RENDERING_PDF
    )
    val currentIndex = when (stage) {
        PipelineStage.IDLE -> -1
        PipelineStage.PARSING_STRUCTURE -> 0
        PipelineStage.UNLOADING_MODEL -> 1
        PipelineStage.RENDERING_PDF -> 2
        PipelineStage.COMPLETED -> 3
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                stages.forEachIndexed { idx, step ->
                    val done = currentIndex > idx
                    val active = currentIndex == idx
                    val color = when {
                        done -> Color(0xFF15803D)
                        active -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (done) {
                            Icon(
                                imageVector = Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                tint = color,
                                modifier = Modifier.size(14.dp)
                            )
                        } else if (active) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 2.dp,
                                color = color
                            )
                        }
                        Text(
                            text = step.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (active || done) FontWeight.Bold else FontWeight.Normal,
                            color = color,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            if (telemetry.hasConsoleContent || isGenerating) {
                val stageTitle = formatEdgeStageTitle(telemetry.activeStage, stage)
                val elapsedSec = String.format(Locale.US, "%.1fs", telemetry.elapsedMs / 1000f)
                val tokPerSecText = if (telemetry.tokensPerSec > 0f) {
                    String.format(Locale.US, "%.1f tok/s", telemetry.tokensPerSec)
                } else {
                    null
                }
                val tokenCounterText = when (telemetry.activeStage) {
                    "PREFILLING" if telemetry.totalPromptTokens > 0 ->
                        "${telemetry.promptTokens}/${telemetry.totalPromptTokens} prompt tok"
                    "GENERATING" if telemetry.maxTokens > 0 ->
                        "${telemetry.generatedTokens}/${telemetry.maxTokens} tok"
                    else -> null
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stageTitle,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = when (telemetry.activeStage) {
                                "FAILED" -> MaterialTheme.colorScheme.error
                                "CANCELLED" -> Color(0xFFB45309)
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val metricsLine = listOfNotNull(
                            elapsedSec,
                            tokPerSecText,
                            tokenCounterText
                        ).joinToString(" · ")
                        if (metricsLine.isNotBlank()) {
                            Text(
                                text = metricsLine,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (isGenerating && telemetry.activeStage.isNotBlank()) {
                        TextButton(
                            onClick = onCancelClick,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.error
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Cancel",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                val fraction = telemetry.progressFraction
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(999.dp))
                    )
                } else if (isGenerating && telemetry.activeStage.isNotBlank()) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(999.dp))
                    )
                }

                if (telemetry.hasConsoleContent) {
                    LiveEngineConsoleCard(
                        telemetry = telemetry,
                        expanded = consoleExpanded,
                        onToggleExpand = { consoleExpanded = !consoleExpanded },
                        onCopyLogClick = {
                            copyTelemetryLog(context, telemetry)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveEngineConsoleCard(
    telemetry: EdgeAiTelemetryState,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onCopyLogClick: () -> Unit
) {
    val consoleScrollState = rememberScrollState()
    LaunchedEffect(telemetry.streamingRawOutput.length) {
        if (expanded && consoleScrollState.maxValue > 0) {
            consoleScrollState.scrollTo(consoleScrollState.maxValue)
        }
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(
            1.dp,
            if (telemetry.lastErrorDetail != null) {
                MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Terminal,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = if (telemetry.lastErrorDetail != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                    Text(
                        text = "Live Engine Console",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onCopyLogClick,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = "Copy Log",
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Icon(
                        imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = if (expanded) "Collapse" else "Expand",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Text(
                        text = "Prefill: ${telemetry.prefillMs}ms · Decode: ${telemetry.decodeMs}ms · " +
                            "Prompt: ${telemetry.promptTokens} · Gen: ${telemetry.generatedTokens} · " +
                            "Stop: ${telemetry.stopReason ?: "—"}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (telemetry.stageDetail.isNotBlank()) {
                        Text(
                            text = telemetry.stageDetail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (!telemetry.lastErrorDetail.isNullOrBlank()) {
                        Surface(
                            color = Color(0xFFFEF2F2),
                            border = BorderStroke(1.dp, Color(0xFFFECACA)),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = telemetry.lastErrorDetail,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFF991B1B),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(8.dp)
                            )
                        }
                    }

                    if (telemetry.streamingRawOutput.isNotBlank()) {
                        Surface(
                            color = Color(0xFF0F172A),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 64.dp, max = 148.dp)
                                    .verticalScroll(consoleScrollState)
                                    .padding(8.dp)
                            ) {
                                Text(
                                    text = telemetry.streamingRawOutput,
                                    style = TextStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp,
                                        color = Color(0xFFE2E8F0)
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewExportPane(
    state: DossierUiState,
    onSaveDownloadsClick: () -> Unit,
    onSharePdfClick: () -> Unit,
    onOpenPdfClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxSize()) {
        // Top Action Bar
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "A4 Vector Preview",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        EngineProvenanceChip(engineLabel = state.activeEngineLabel)
                    }
                    val pdfInfo = state.exportedPdf
                    val metaLine = buildString {
                        if (pdfInfo != null) {
                            append("${pdfInfo.file.name} · ${pdfInfo.sizeBytes / 1024} KB")
                        } else {
                            append("A4 Portrait · Vector Typography")
                        }
                        if (!state.fallbackReason.isNullOrBlank()) {
                            append(" · ${state.fallbackReason}")
                        }
                    }
                    Text(
                        text = metaLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onOpenPdfClick,
                        enabled = state.exportedPdf != null && !state.isGenerating,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Open", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = onSaveDownloadsClick,
                        enabled = state.exportedPdf != null && !state.isGenerating,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Download,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Save", maxLines = 1, softWrap = false)
                    }
                    Button(
                        onClick = onSharePdfClick,
                        enabled = state.exportedPdf != null && !state.isGenerating,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Share,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Share", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)

        // Preview Body
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFFF1F5F9))
                .padding(12.dp),
            contentAlignment = Alignment.Center
        ) {
            when {
                state.isWebViewPreviewSuspended -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "Preview paused while Edge AI holds model weights...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Sequential RAM lifecycle active (8 GB Xiaomi Pad 6 guard)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                state.previewHtml != null -> {
                    Surface(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(8.dp)),
                        shadowElevation = 2.dp,
                        color = Color.White
                    ) {
                        HtmlReportPreviewWebView(
                            html = state.previewHtml,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                else -> {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = Color(0xFFF8FAFC)
                        ),
                        border = BorderStroke(1.dp, Color(0xFFCBD5E1)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(28.dp)
                        ) {
                            Icon(
                                imageVector = if (state.errorMessage != null) Icons.Outlined.ErrorOutline else Icons.Outlined.PictureAsPdf,
                                contentDescription = null,
                                modifier = Modifier.size(44.dp),
                                tint = Color(0xFF334155)
                            )
                            Text(
                                text = "No Diagnostic Preview Yet",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF334155),
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = "Tap \"Load Sample Perp Radar Report\" or paste diagnostic logs in Source & Engine to preview and export a vector A4 PDF.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF64748B),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HtmlReportPreviewWebView(
    html: String,
    modifier: Modifier = Modifier
) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                with(settings) {
                    javaScriptEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    builtInZoomControls = true
                    displayZoomControls = false
                    useWideViewPort = true
                    loadWithOverviewMode = true
                    cacheMode = WebSettings.LOAD_NO_CACHE
                }
                tag = ""
            }
        },
        update = { webView ->
            if (webView.tag != html) {
                webView.tag = html
                webView.loadDataWithBaseURL(
                    "https://dossierai.local/",
                    html,
                    "text/html",
                    "UTF-8",
                    null
                )
            }
        },
        onRelease = { webView ->
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.clearHistory()
            webView.removeAllViews()
            webView.destroy()
        }
    )
}

private fun formatEdgeStageTitle(activeStage: String, fallbackStage: PipelineStage): String {
    return when (activeStage) {
        "LOADING_MODEL" -> "Connecting / Loading Model"
        "INIT_GRAMMAR" -> "Preparing Schema / Grammar"
        "PREFILLING" -> "Prefilling Prompt"
        "GENERATING" -> "Streaming Structured JSON"
        "UNLOADING" -> "Unloading Native Weights"
        "COMPLETED" -> "Inference Completed"
        "CANCELLED" -> "Cancelled by User"
        "FAILED" -> "Inference Failed"
        else -> fallbackStage.label
    }
}

private fun copyTelemetryLog(context: Context, telemetry: EdgeAiTelemetryState) {
    val logText = buildString {
        appendLine("Stage: ${telemetry.activeStage}")
        if (telemetry.stageDetail.isNotBlank()) appendLine("Detail: ${telemetry.stageDetail}")
        appendLine("Elapsed: ${telemetry.elapsedMs}ms (Prefill=${telemetry.prefillMs}ms, Decode=${telemetry.decodeMs}ms)")
        appendLine("Tokens: Prompt=${telemetry.promptTokens}/${telemetry.totalPromptTokens}, Gen=${telemetry.generatedTokens}/${telemetry.maxTokens}")
        appendLine("Stop Reason: ${telemetry.stopReason ?: "—"}")
        if (!telemetry.lastErrorDetail.isNullOrBlank()) {
            appendLine("Error: ${telemetry.lastErrorDetail}")
        }
        if (telemetry.streamingRawOutput.isNotBlank()) {
            appendLine("--- Raw Streaming Output ---")
            appendLine(telemetry.streamingRawOutput)
        }
    }
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("DossierAI Edge Engine Log", logText))
}

private fun readClipboardText(context: Context): String? {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = clipboard.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}
