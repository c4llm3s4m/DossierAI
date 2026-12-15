package com.siam.dossierai.ui.research

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResearchWorkspaceScreen(
    modifier: Modifier = Modifier,
    viewModel: ResearchWorkspaceViewModel = viewModel(),
    contentWindowInsets: WindowInsets = WindowInsets.safeDrawing
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    val researchFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importFromUri(context = context, uri = uri)
        }
    }

    val onImportClick = {
        researchFileLauncher.launch(
            arrayOf(
                "application/json",
                "text/plain",
                "*/*"
            )
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("research_workspace_screen")
    ) {
        val isCompactWidth = maxWidth < 380.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = contentWindowInsets,
            topBar = {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (isCompactWidth) 8.dp else 10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Science,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column {
                                Text(
                                    text = "Research Workspace",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Read-Only research_interchange_v1",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    actions = {
                        if (state !is ResearchWorkspaceUiState.Empty && state !is ResearchWorkspaceUiState.Loading) {
                            IconButton(
                                onClick = viewModel::clearWorkspace,
                                modifier = Modifier
                                    .let { if (isCompactWidth) it.size(38.dp) else it }
                                    .testTag("research_clear_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Clear,
                                    contentDescription = "Clear Research Preview"
                                )
                            }
                        }
                        Button(
                            onClick = onImportClick,
                            contentPadding = PaddingValues(
                                horizontal = if (isCompactWidth) 10.dp else 12.dp,
                                vertical = 8.dp
                            ),
                            modifier = Modifier
                                .padding(end = if (isCompactWidth) 8.dp else 12.dp)
                                .testTag("research_import_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(if (isCompactWidth) 4.dp else 6.dp))
                            Text(
                                text = if (isCompactWidth) "Import" else "Import JSON",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (val current = state) {
                    is ResearchWorkspaceUiState.Empty -> {
                        ResearchEmptyStateView(
                            onImportClick = onImportClick,
                            isCompactWidth = isCompactWidth
                        )
                    }

                    is ResearchWorkspaceUiState.Loading -> {
                        ResearchLoadingView(sourceLabel = current.sourceLabel)
                    }

                    is ResearchWorkspaceUiState.ProposalLoaded -> {
                        ProposalPreview(state = current)
                    }

                    is ResearchWorkspaceUiState.EvidenceLoaded -> {
                        EvidenceViewer(state = current)
                    }

                    is ResearchWorkspaceUiState.ImportRejected -> {
                        ResearchRejectedView(state = current)
                    }
                }
            }
        }
    }
}

@Composable
private fun ResearchEmptyStateView(
    onImportClick: () -> Unit,
    isCompactWidth: Boolean = false
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(if (isCompactWidth) 16.dp else 24.dp)
            .testTag("research_empty_state"),
        contentAlignment = Alignment.Center
    ) {
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(
                modifier = Modifier.padding(if (isCompactWidth) 18.dp else 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Science,
                    contentDescription = null,
                    modifier = Modifier.size(44.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Read-Only Research Inspector",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "Import a PerpRadarAnalyzer research_interchange_v1 JSON envelope (EXPERIMENT_PROPOSAL up to 1 MiB or RESEARCH_EVIDENCE up to 2 MiB) for offline inspection.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "Strictly read-only: no experiment execution, no scientific recalculation, no deployment approval, and no diagnostic LLM involvement.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Button(
                    onClick = onImportClick,
                    modifier = Modifier.padding(top = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Import research_interchange_v1 JSON")
                }
            }
        }
    }
}

@Composable
private fun ResearchLoadingView(
    sourceLabel: String?
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .testTag("research_loading_state"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CircularProgressIndicator()
            Text(
                text = "Validating research_interchange_v1 envelope...",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            if (!sourceLabel.isNullOrBlank()) {
                Text(
                    text = sourceLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
