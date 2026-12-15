package com.siam.dossierai.ui.research

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProposalPreview(
    state: ResearchWorkspaceUiState.ProposalLoaded,
    modifier: Modifier = Modifier
) {
    val p = state.presentation

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("proposal_preview_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Mandatory Non-Execution / Non-Approval Banner
        item(key = "proposal_status_banner") {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = Color(0xFFFFFBEB)
                ),
                border = BorderStroke(1.dp, Color(0xFFFCD34D)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Read-Only Experiment Proposal Preview",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF92400E)
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StatusPillBadge(
                            text = "NOT EXECUTED",
                            bgColor = Color(0xFFFEE2E2),
                            fgColor = Color(0xFF991B1B),
                            modifier = Modifier.testTag("proposal_badge_not_executed")
                        )
                        StatusPillBadge(
                            text = "NOT APPROVED",
                            bgColor = Color(0xFFFEE2E2),
                            fgColor = Color(0xFF991B1B),
                            modifier = Modifier.testTag("proposal_badge_not_approved")
                        )
                        StatusPillBadge(
                            text = "SCIENTIFIC VALIDATION NOT PERFORMED",
                            bgColor = Color(0xFFFEF3C7),
                            fgColor = Color(0xFF92400E),
                            modifier = Modifier.testTag("proposal_badge_validation_not_performed")
                        )
                    }
                    Text(
                        text = "Transport and compatibility verification do NOT constitute scientific approval, execution authorization, or deployment permission.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF78350F)
                    )
                    if (!state.sourceLabel.isNullOrBlank()) {
                        Text(
                            text = "Source file: ${state.sourceLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFF78350F)
                        )
                    }
                }
            }
        }

        if (state.warnings.isNotEmpty()) {
            item(key = "proposal_warnings") {
                ResearchWarningsCard(warnings = state.warnings)
            }
        }

        // Proposal Identity & Hypothesis
        item(key = "proposal_identity") {
            ResearchSectionCard(title = "Proposal Identity & Specification") {
                ResearchKeyValueRow("Interchange Version", p.interchangeVersion, monospace = true)
                ResearchKeyValueRow("Experiment ID", p.experimentId, monospace = true)
                ResearchKeyValueRow("Experiment Family ID", p.experimentFamilyId, monospace = true)
                if (!p.parentExperimentId.isNullOrBlank()) {
                    ResearchKeyValueRow("Parent Experiment ID", p.parentExperimentId, monospace = true)
                }
                ResearchKeyValueRow("Experiment Kind", p.kind.name, monospace = true)
                ResearchKeyValueRow(
                    label = "Scientific Validation Status",
                    value = p.scientificValidationStatus.name,
                    monospace = true
                )
                ResearchKeyValueRow(
                    label = "Mutation Count",
                    value = "${p.mutationsCount}",
                    monospace = true,
                    modifier = Modifier.testTag("proposal_mutation_count")
                )
                ResearchKeyValueRow(
                    label = "Requires Human Approval",
                    value = if (p.requiresHumanApproval) "Yes" else "No"
                )
                ResearchKeyValueRow(
                    label = "Auto-Deploy Permitted",
                    value = if (p.autoDeployPermitted) "Yes" else "No"
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = "Hypothesis",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = p.hypothesis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )

                val hasDisplayMeta = !p.title.isNullOrBlank() ||
                    !p.authorNote.isNullOrBlank() ||
                    !p.sourceApp.isNullOrBlank()
                if (hasDisplayMeta) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(
                        text = "Non-Authoritative Display Metadata",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!p.title.isNullOrBlank()) {
                        ResearchKeyValueRow("Title", p.title)
                    }
                    if (!p.authorNote.isNullOrBlank()) {
                        ResearchKeyValueRow("Author Note", p.authorNote)
                    }
                    if (!p.sourceApp.isNullOrBlank()) {
                        ResearchKeyValueRow("Source App", p.sourceApp)
                    }
                }
            }
        }

        // Population Scope
        item(key = "proposal_population_scope") {
            val scope = p.populationScope
            ResearchSectionCard(title = "Population Scope") {
                ResearchKeyValueRow("Side", scope.side, monospace = true)
                ResearchKeyValueRow(
                    label = "Tags",
                    value = if (scope.tags.isEmpty()) "None specified" else scope.tags.joinToString(", "),
                    monospace = scope.tags.isNotEmpty()
                )
                if (scope.symbols.isNotEmpty()) {
                    ResearchKeyValueRow("Symbols", scope.symbols.joinToString(", "), monospace = true)
                }
                if (scope.timeframes.isNotEmpty()) {
                    ResearchKeyValueRow("Timeframes", scope.timeframes.joinToString(", "), monospace = true)
                }
                ResearchKeyValueRow("Min Observations (N)", "${scope.minObservationsN}", monospace = true)
                ResearchKeyValueRow("Min Effective N", "${scope.minEffectiveN}", monospace = true)
            }
        }

        // Methodology & Registry Compatibility
        item(key = "proposal_compatibility") {
            val mv = p.methodologyCompatibility
            val reg = p.parameterRegistryCompatibility
            ResearchSectionCard(title = "Methodology & Registry Compatibility") {
                ResearchKeyValueRow(
                    label = "Transport Compatibility",
                    value = if (state.compatibilityVerified) "Verified" else "Unverified"
                )
                ResearchKeyValueRow("Calculator Version", mv.calculatorVersion, monospace = true)
                ResearchKeyValueRow("Compiler Version", mv.compilerVersion, monospace = true)
                ResearchKeyValueRow("Evaluator ID", mv.evaluatorId, monospace = true)
                ResearchKeyValueRow("Evaluator Methodology", mv.evaluatorMethodologyVersion, monospace = true)
                ResearchKeyValueRow("Metric Methodology", mv.metricMethodologyVersion, monospace = true)
                ResearchKeyValueRow("Dataset Schema Version", "v${mv.datasetSchemaVersion}", monospace = true)
                ResearchKeyValueRow("Walk-Forward Policy", mv.walkForwardPolicyVersion, monospace = true)
                ResearchKeyValueRow("Governance Policy", mv.governancePolicyVersion, monospace = true)
                ResearchKeyValueRow("Ledger Schema Version", "v${mv.ledgerSchemaVersion}", monospace = true)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ResearchKeyValueRow("Parameter Registry ID", reg.registryId, monospace = true)
                ResearchKeyValueRow(
                    label = "Registry Counts",
                    value = "Total ${reg.parameterCount} · Experimentable ${reg.experimentableParameterCount} · Protected Invariants ${reg.protectedInvariantCount}",
                    monospace = true
                )
                ResearchKeyValueRow(
                    label = "Registry Fingerprint SHA-256",
                    value = reg.registryFingerprintSha256,
                    monospace = true
                )
            }
        }

        // Integrity & Hashes
        item(key = "proposal_integrity") {
            ResearchSectionCard(
                title = "Integrity & Provenance Hashes",
                modifier = Modifier.testTag("proposal_integrity_labels")
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusPillBadge(
                        text = "Content integrity: Verified",
                        bgColor = Color(0xFFDCFCE7),
                        fgColor = Color(0xFF166534)
                    )
                    StatusPillBadge(
                        text = "Source authenticity: Not established",
                        bgColor = Color(0xFFE2E8F0),
                        fgColor = Color(0xFF334155)
                    )
                }
                Text(
                    text = p.integrityNotice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ResearchKeyValueRow("Specification Hash", p.specificationHash, monospace = true)
                ResearchKeyValueRow("Envelope Integrity Hash", p.envelopeIntegrityHash, monospace = true)
            }
        }
    }
}

@Composable
internal fun StatusPillBadge(
    text: String,
    bgColor: Color,
    fgColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = bgColor,
        shape = RoundedCornerShape(999.dp),
        modifier = modifier
    ) {
        Text(
            text = text,
            color = fgColor,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

@Composable
internal fun ResearchSectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

@Composable
internal fun ResearchKeyValueRow(
    label: String,
    value: String,
    monospace: Boolean = false,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
