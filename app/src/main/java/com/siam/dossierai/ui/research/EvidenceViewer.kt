package com.siam.dossierai.ui.research

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.siam.dossierai.research.interchange.AggregateArmMetrics
import com.siam.dossierai.research.interchange.AggregateResultsStatus
import com.siam.dossierai.research.interchange.ExperimentDecisionStatus
import com.siam.dossierai.research.interchange.FoldMetricSummary
import com.siam.dossierai.research.interchange.GovernanceStatus
import com.siam.dossierai.research.interchange.IncumbentCandidateComparison
import com.siam.dossierai.research.interchange.SafeFoldSummaryProjection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private const val NOT_AVAILABLE = "Not available"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EvidenceViewer(
    state: ResearchWorkspaceUiState.EvidenceLoaded,
    modifier: Modifier = Modifier
) {
    val e = state.presentation
    val agg = e.aggregateResults
    val isNonEvaluated = e.aggregateResultsStatus == AggregateResultsStatus.NON_EVALUATED_ABSENT
    val isNegativeOutcome = e.scientificDecisionStatus == ExperimentDecisionStatus.FALSIFIED ||
        e.scientificDecisionStatus == ExperimentDecisionStatus.REJECTED ||
        e.scientificDecisionStatus == ExperimentDecisionStatus.EXECUTION_FAILED ||
        e.scientificDecisionStatus == ExperimentDecisionStatus.INVALID ||
        e.governanceStatus == GovernanceStatus.NOT_CONFIRMED ||
        e.governanceStatus == GovernanceStatus.GOVERNANCE_BLOCKED
    val isInconclusiveOutcome = !isNegativeOutcome && (
        e.scientificDecisionStatus == ExperimentDecisionStatus.INCONCLUSIVE ||
            e.governanceStatus == GovernanceStatus.INCONCLUSIVE
        )

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("evidence_viewer_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Prominent Negative / Inconclusive / Non-Evaluated Callout at top of viewport
        if (isNonEvaluated || isNegativeOutcome || isInconclusiveOutcome) {
            item(key = "outcome_prominence_callout") {
                OutcomeProminenceBanner(
                    isNegative = isNegativeOutcome,
                    scientificStatus = e.scientificDecisionStatus,
                    governanceStatus = e.governanceStatus,
                    aggregateStatus = e.aggregateResultsStatus,
                    scientificSummary = e.scientificSummary,
                    absenceReason = e.absenceReason
                )
            }
        }

        // Three Independent Status Dimensions
        item(key = "status_dimensions") {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("evidence_status_dimensions")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Independent Status Dimensions",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DimensionStatusTile(
                            dimensionLabel = "1. Evaluation Status",
                            statusValue = if (e.aggregateResultsStatus == AggregateResultsStatus.NON_EVALUATED_ABSENT) {
                                "${e.aggregateResultsStatus.name} (Not evaluated)"
                            } else {
                                e.aggregateResultsStatus.name
                            },
                            bgColor = evaluationColors(e.aggregateResultsStatus).first,
                            fgColor = evaluationColors(e.aggregateResultsStatus).second,
                            modifier = Modifier.testTag("evidence_evaluation_status")
                        )
                        DimensionStatusTile(
                            dimensionLabel = "2. Scientific Decision",
                            statusValue = e.scientificDecisionStatus.name,
                            bgColor = scientificColors(e.scientificDecisionStatus).first,
                            fgColor = scientificColors(e.scientificDecisionStatus).second,
                            modifier = Modifier.testTag("evidence_scientific_status")
                        )
                        DimensionStatusTile(
                            dimensionLabel = "3. Governance Decision",
                            statusValue = e.governanceStatus.name,
                            bgColor = governanceColors(e.governanceStatus).first,
                            fgColor = governanceColors(e.governanceStatus).second,
                            modifier = Modifier.testTag("evidence_governance_status")
                        )
                    }
                    StatusPillBadge(
                        text = "NOT DEPLOYMENT APPROVED",
                        bgColor = Color(0xFFFEE2E2),
                        fgColor = Color(0xFF991B1B)
                    )
                }
            }
        }

        // Scientific Presentation Safeguards Banner
        item(key = "safeguards") {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = Color(0xFFFFFBEB)
                ),
                border = BorderStroke(1.dp, Color(0xFFFCD34D)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("evidence_safeguards_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Read-Only Scientific & Governance Boundaries",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF92400E)
                    )
                    Text(
                        text = "Scientific acceptance != Governance confirmation.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF78350F)
                    )
                    Text(
                        text = "Governance confirmation != Production approval.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF78350F)
                    )
                    Text(
                        text = "Integrity verified != Source authenticated.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF78350F)
                    )
                    Text(
                        text = "Conditional forward returns != Executable profit.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF78350F)
                    )
                    Text(
                        text = "Exploratory evidence != Independent confirmation.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF78350F)
                    )
                    if (!state.sourceLabel.isNullOrBlank()) {
                        Text(
                            text = "Source file: ${state.sourceLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFF78350F),
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }
        }

        if (state.warnings.isNotEmpty()) {
            item(key = "consumer_warnings") {
                ResearchWarningsCard(warnings = state.warnings)
            }
        }

        // A. Research Identity
        item(key = "section_a_identity") {
            ResearchSectionCard(title = "A. Research Identity") {
                ResearchKeyValueRow("Interchange Version", e.interchangeVersion, monospace = true)
                ResearchKeyValueRow("Experiment ID", e.experimentId, monospace = true)
                ResearchKeyValueRow("Execution ID", e.executionId, monospace = true)
                ResearchKeyValueRow("Study Classification", e.studyClassification.name, monospace = true)
                ResearchKeyValueRow("Dataset Role", e.datasetRole.name, monospace = true)
                ResearchKeyValueRow(
                    label = "Consumer Contextual Scientific Validation",
                    value = e.scientificValidationStatus.name,
                    monospace = true
                )
                ResearchKeyValueRow(
                    label = "Protected Holdout Observations Excluded",
                    value = "${e.protectedHoldoutExcludedCount}",
                    monospace = true
                )
            }
        }

        // B. Evaluation Status
        item(key = "section_b_evaluation") {
            ResearchSectionCard(title = "B. Evaluation Status") {
                ResearchKeyValueRow("Aggregate Results Status", e.aggregateResultsStatus.name, monospace = true)
                if (e.aggregateResultsStatus == AggregateResultsStatus.NON_EVALUATED_ABSENT) {
                    Surface(
                        color = Color(0xFFFEE2E2),
                        border = BorderStroke(1.dp, Color(0xFFFCA5A5)),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("evidence_absence_reason")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Not evaluated",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF991B1B)
                            )
                            Text(
                                text = e.absenceReason ?: NOT_AVAILABLE,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF7F1D1D)
                            )
                            Text(
                                text = "Aggregate and fold metrics are absent; zero performance is not implied.",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF7F1D1D)
                            )
                        }
                    }
                } else {
                    agg.passesScopeSampleContractGate?.let { passed ->
                        ResearchKeyValueRow(
                            label = "Scope Sample Contract Gate",
                            value = if (passed) "Passed" else "Failed"
                        )
                    }
                    agg.passesAcceptanceSampleContractGate?.let { passed ->
                        ResearchKeyValueRow(
                            label = "Acceptance Sample Contract Gate",
                            value = if (passed) "Passed" else "Failed"
                        )
                    }
                    if (agg.guardrailFailures.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text(
                            text = "Guardrail Failures",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF991B1B)
                        )
                        agg.guardrailFailures.forEach { failure ->
                            Text(
                                text = "• $failure",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF7F1D1D)
                            )
                        }
                    }
                    if (agg.falsificationTriggers.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text(
                            text = "Falsification Triggers",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF991B1B)
                        )
                        agg.falsificationTriggers.forEach { trigger ->
                            Text(
                                text = "• $trigger",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF7F1D1D)
                            )
                        }
                    }
                }
            }
        }

        // C. Scientific Decision
        item(key = "section_c_scientific") {
            ResearchSectionCard(title = "C. Scientific Decision") {
                ResearchKeyValueRow("Scientific Status", e.scientificDecisionStatus.name, monospace = true)
                ResearchKeyValueRow("Scientific Summary", e.scientificSummary)
                ResearchKeyValueRow(
                    label = "Requires Human Approval",
                    value = if (e.requiresHumanApproval) "Yes" else "No"
                )
                ResearchKeyValueRow(
                    label = "Auto-Deploy Permitted",
                    value = if (e.autoDeployPermitted) "Yes" else "No"
                )
            }
        }

        // D. Governance Decision
        item(key = "section_d_governance") {
            ResearchSectionCard(title = "D. Governance Decision") {
                ResearchKeyValueRow("Governance Status", e.governanceStatus.name, monospace = true)
                ResearchKeyValueRow("Governance Summary", e.governanceSummary)
                ResearchKeyValueRow("Study Classification", e.studyClassification.name, monospace = true)
                ResearchKeyValueRow("Dataset Role", e.datasetRole.name, monospace = true)
                ResearchKeyValueRow(
                    label = "Exploratory Only",
                    value = if (e.isExploratoryOnly) "Yes (Not independently confirmed)" else "No"
                )
                ResearchKeyValueRow(
                    label = "Confirmed for Human Review",
                    value = if (e.isConfirmedForHumanReview) "Yes (Requires human review; not deployment approved)" else "No"
                )
                ResearchKeyValueRow(
                    label = "Deployment Approved",
                    value = if (e.isDeploymentApproved) "Yes" else "No"
                )
                ResearchKeyValueRow(
                    label = "Auto-Deploy Permitted",
                    value = if (e.autoDeployPermitted) "Yes" else "No"
                )
            }
        }

        // E. Candidate vs Incumbent (only for EVALUATED)
        if (e.aggregateResultsStatus == AggregateResultsStatus.EVALUATED) {
            item(key = "section_e_comparison") {
                ResearchSectionCard(title = "E. Candidate vs Incumbent") {
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val sideBySide = maxWidth >= 600.dp
                        if (sideBySide) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                AggregateArmCard(
                                    title = "Incumbent Arm",
                                    arm = agg.incumbent,
                                    modifier = Modifier.weight(1f)
                                )
                                AggregateArmCard(
                                    title = "Candidate Arm",
                                    arm = agg.candidate,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        } else {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                AggregateArmCard(
                                    title = "Incumbent Arm",
                                    arm = agg.incumbent,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                AggregateArmCard(
                                    title = "Candidate Arm",
                                    arm = agg.candidate,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    agg.comparison?.let { comp ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SuppliedComparisonBlock(comparison = comp)
                    }
                }
            }
        }

        // F. Fold-Level Evidence
        item(key = "section_f_header") {
            ResearchSectionCard(title = "F. Fold-Level Evidence") {
                Text(
                    text = if (e.foldResults.isEmpty()) {
                        "No fold-level evaluations supplied."
                    } else {
                        "Displaying all ${e.foldResults.size} walk-forward fold(s) in original order (negative and deteriorating folds are preserved)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        items(
            items = e.foldResults,
            key = { fold -> "fold_${fold.foldIndex}" }
        ) { fold ->
            FoldEvidenceCard(fold = fold)
        }

        // G. Statistical Warnings
        item(key = "section_g_warnings") {
            ResearchSectionCard(
                title = "G. Statistical Warnings",
                modifier = Modifier.testTag("evidence_statistical_warnings")
            ) {
                if (e.statisticalWarnings.isEmpty()) {
                    Text(
                        text = "No statistical warnings recorded.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    e.statisticalWarnings.forEach { warning ->
                        Text(
                            text = "• $warning",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }

        // H. Scientific Limitations
        item(key = "section_h_limitations") {
            ResearchSectionCard(
                title = "H. Scientific Limitations",
                modifier = Modifier.testTag("evidence_scientific_limitations")
            ) {
                ResearchKeyValueRow("Evaluator Limitation Notice", e.evaluatorLimitationNotice)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                e.scientificLimitations.forEach { limitation ->
                    Text(
                        text = "• $limitation",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        // I. Reproducibility and Integrity
        item(key = "section_i_integrity") {
            val mv = e.methodologyVersions
            ResearchSectionCard(
                title = "I. Reproducibility and Integrity",
                modifier = Modifier.testTag("evidence_reproducibility_integrity")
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
                    text = e.integrityNotice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ResearchKeyValueRow("Scientific Result Hash", e.scientificResultHash, monospace = true)
                ResearchKeyValueRow("Source Record Integrity Hash", e.sourceRecordIntegrityHash, monospace = true)
                ResearchKeyValueRow("Envelope Integrity Hash", e.envelopeIntegrityHash, monospace = true)
                ResearchKeyValueRow("Dataset Fingerprint SHA-256", e.datasetFingerprintSha256, monospace = true)
                if (!agg.evaluationScientificHash.isNullOrBlank()) {
                    ResearchKeyValueRow(
                        label = "Evaluation Scientific Hash",
                        value = agg.evaluationScientificHash,
                        monospace = true
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = "Methodology Versions",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ResearchKeyValueRow("Calculator Version", mv.calculatorVersion, monospace = true)
                ResearchKeyValueRow("Compiler Version", mv.compilerVersion, monospace = true)
                ResearchKeyValueRow("Evaluator ID", mv.evaluatorId, monospace = true)
                ResearchKeyValueRow("Evaluator Methodology", mv.evaluatorMethodologyVersion, monospace = true)
                ResearchKeyValueRow("Metric Methodology", mv.metricMethodologyVersion, monospace = true)
                ResearchKeyValueRow("Feature Methodology", mv.featureMethodologyVersion, monospace = true)
                ResearchKeyValueRow("Dataset Schema Version", "v${mv.datasetSchemaVersion}", monospace = true)
                ResearchKeyValueRow("Walk-Forward Policy", mv.walkForwardPolicyVersion, monospace = true)
                ResearchKeyValueRow("Governance Policy", mv.governancePolicyVersion, monospace = true)
                ResearchKeyValueRow("Ledger Schema Version", "v${mv.ledgerSchemaVersion}", monospace = true)
            }
        }
    }
}

@Composable
private fun OutcomeProminenceBanner(
    isNegative: Boolean,
    scientificStatus: ExperimentDecisionStatus,
    governanceStatus: GovernanceStatus,
    aggregateStatus: AggregateResultsStatus,
    scientificSummary: String,
    absenceReason: String?
) {
    val isUnavailable = aggregateStatus == AggregateResultsStatus.NON_EVALUATED_ABSENT
    val bgColor = when {
        isUnavailable -> Color(0xFFF1F5F9)
        isNegative -> Color(0xFFFEF2F2)
        else -> Color(0xFFFFF7ED)
    }
    val borderColor = when {
        isUnavailable -> Color(0xFF64748B)
        isNegative -> Color(0xFFEF4444)
        else -> Color(0xFFF59E0B)
    }
    val titleColor = when {
        isUnavailable -> Color(0xFF1E293B)
        isNegative -> Color(0xFF991B1B)
        else -> Color(0xFF92400E)
    }
    val bodyColor = when {
        isUnavailable -> Color(0xFF334155)
        isNegative -> Color(0xFF7F1D1D)
        else -> Color(0xFF78350F)
    }
    val headline = when {
        isUnavailable ->
            "NOT EVALUATED — SCIENTIFIC RESULT UNAVAILABLE"
        isNegative ->
            "NEGATIVE / UNCONFIRMED OUTCOME"
        else ->
            "INCONCLUSIVE OUTCOME — NOT CONFIRMED"
    }
    val detail = if (isUnavailable && !absenceReason.isNullOrBlank()) {
        absenceReason
    } else {
        scientificSummary
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = bgColor),
        border = BorderStroke(1.5.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("evidence_outcome_callout")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (!isUnavailable && isNegative) Icons.Outlined.ErrorOutline else Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = titleColor,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = headline,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = titleColor
                )
            }
            Text(
                text = "Scientific: ${scientificStatus.name} · Governance: ${governanceStatus.name}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = bodyColor
            )
            if (detail.isNotBlank()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = bodyColor
                )
            }
        }
    }
}

@Composable
private fun DimensionStatusTile(
    dimensionLabel: String,
    statusValue: String,
    bgColor: Color,
    fgColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = bgColor,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.semantics(mergeDescendants = true) {}
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = dimensionLabel,
                style = MaterialTheme.typography.labelSmall,
                color = fgColor
            )
            Text(
                text = statusValue,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = fgColor
            )
        }
    }
}

@Composable
private fun AggregateArmCard(
    title: String,
    arm: AggregateArmMetrics?,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(8.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (arm == null) {
                Text(
                    text = NOT_AVAILABLE,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                ResearchKeyValueRow("Matched N", "${arm.totalMatchedN}", monospace = true)
                ResearchKeyValueRow("Effective N", "${arm.totalEffectiveN}", monospace = true)
                ResearchKeyValueRow("Win Rate", formatPercentOrNa(arm.winRatePct), monospace = true)
                ResearchKeyValueRow("Mean Return", formatSignedPercentOrNa(arm.meanReturnPct), monospace = true)
                ResearchKeyValueRow("Winsorized Mean", formatSignedPercentOrNa(arm.winsorizedMeanPct), monospace = true)
                ResearchKeyValueRow("Expectancy", formatSignedPercentOrNa(arm.expectancyPct), monospace = true)
                ResearchKeyValueRow("Profit Factor", formatDecimalOrNa(arm.profitFactor), monospace = true)
                ResearchKeyValueRow("Maximum Drawdown", formatPercentOrNa(arm.maxDrawdownPct), monospace = true)
                ResearchKeyValueRow("Probability Mean > 0", formatProbabilityOrNa(arm.probMeanGtZero), monospace = true)
            }
        }
    }
}

@Composable
private fun SuppliedComparisonBlock(comparison: IncumbentCandidateComparison) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "Supplied Comparison",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        ResearchKeyValueRow(
            label = "Primary Objective",
            value = "${comparison.primaryMetric.name} (${comparison.direction.name})",
            monospace = true
        )
        ResearchKeyValueRow(
            label = "Incumbent Primary",
            value = formatDecimalOrNa(comparison.incumbentPrimaryValue),
            monospace = true
        )
        ResearchKeyValueRow(
            label = "Candidate Primary",
            value = formatDecimalOrNa(comparison.candidatePrimaryValue),
            monospace = true
        )
        ResearchKeyValueRow(
            label = "Signed Improvement",
            value = formatSignedDecimalOrNa(comparison.signedImprovement),
            monospace = true
        )
        ResearchKeyValueRow(
            label = "Meets Min Improvement Threshold",
            value = if (comparison.meetsMinImprovementThreshold) "Yes" else "No"
        )
        ResearchKeyValueRow(
            label = "Delta Win Rate",
            value = formatSignedPercentOrNa(comparison.deltaWinRatePct),
            monospace = true
        )
        ResearchKeyValueRow(
            label = "Delta Mean Return",
            value = formatSignedPercentOrNa(comparison.deltaMeanReturnPct),
            monospace = true
        )
        ResearchKeyValueRow(
            label = "Delta Expectancy",
            value = formatSignedPercentOrNa(comparison.deltaExpectancyPct),
            monospace = true
        )
        ResearchKeyValueRow(
            label = "Delta Max Drawdown",
            value = formatSignedPercentOrNa(comparison.deltaMaxDrawdownPct),
            monospace = true
        )
        ResearchKeyValueRow(
            label = "Fold Consistency Summary",
            value = "${comparison.candidatePositiveFolds}/${comparison.totalFolds} positive · " +
                "${comparison.candidateOutperformedFolds}/${comparison.totalFolds} outperformed incumbent",
            monospace = true
        )
        ResearchKeyValueRow(
            label = "Contradictory Folds",
            value = if (comparison.hasContradictoryFolds) "Yes" else "No"
        )
        ResearchKeyValueRow(
            label = "Cross-Fold Deterioration",
            value = if (comparison.hasCrossFoldDeterioration) "Yes" else "No"
        )
        ResearchKeyValueRow(
            label = "Fold Consistency Passed",
            value = if (comparison.foldConsistencyPassed) "Yes" else "No"
        )
    }
}

@Composable
private fun FoldEvidenceCard(fold: SafeFoldSummaryProjection) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("evidence_fold_${fold.foldIndex}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Fold ${fold.foldIndex}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            ResearchKeyValueRow(
                label = "Validation Time Range",
                value = "${formatUtcTimestamp(fold.validationStartMs)} -> ${formatUtcTimestamp(fold.validationEndMs)}",
                monospace = true
            )
            ResearchKeyValueRow(
                label = "Evaluated Observation Count",
                value = "${fold.evaluatedObservationCount}",
                monospace = true
            )

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val sideBySide = maxWidth >= 600.dp
                if (sideBySide) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FoldArmBlock(
                            title = "Incumbent Summary",
                            summary = fold.incumbentSummary,
                            modifier = Modifier.weight(1f)
                        )
                        FoldArmBlock(
                            title = "Candidate Summary",
                            summary = fold.candidateSummary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FoldArmBlock(
                            title = "Incumbent Summary",
                            summary = fold.incumbentSummary,
                            modifier = Modifier.fillMaxWidth()
                        )
                        FoldArmBlock(
                            title = "Candidate Summary",
                            summary = fold.candidateSummary,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FoldArmBlock(
    title: String,
    summary: FoldMetricSummary,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(8.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
            ResearchKeyValueRow("Matched N", "${summary.matchedN}", monospace = true)
            ResearchKeyValueRow("Effective N", "${summary.effectiveN}", monospace = true)
            ResearchKeyValueRow(
                label = "Sample Sufficiency",
                value = if (summary.hasSufficientSampleForFold) "Sufficient" else "Insufficient"
            )
            ResearchKeyValueRow("Win Rate", formatPercentOrNa(summary.winRatePct), monospace = true)
            ResearchKeyValueRow("Mean Return", formatSignedPercentOrNa(summary.meanReturnPct), monospace = true)
            ResearchKeyValueRow("Winsorized Mean", formatSignedPercentOrNa(summary.winsorizedMeanPct), monospace = true)
            ResearchKeyValueRow("Expectancy", formatSignedPercentOrNa(summary.expectancyPct), monospace = true)
            ResearchKeyValueRow("Profit Factor", formatDecimalOrNa(summary.profitFactor), monospace = true)
            ResearchKeyValueRow("Max Drawdown", formatPercentOrNa(summary.maxDrawdownPct), monospace = true)
            ResearchKeyValueRow("Prob(Mean > 0)", formatProbabilityOrNa(summary.probMeanGtZero), monospace = true)
        }
    }
}

private fun evaluationColors(status: AggregateResultsStatus): Pair<Color, Color> = when (status) {
    AggregateResultsStatus.EVALUATED -> Color(0xFFDBEAFE) to Color(0xFF1E40AF)
    AggregateResultsStatus.NON_EVALUATED_ABSENT -> Color(0xFFE2E8F0) to Color(0xFF334155)
}

private fun scientificColors(status: ExperimentDecisionStatus): Pair<Color, Color> = when (status) {
    ExperimentDecisionStatus.ACCEPTED_FOR_REVIEW -> Color(0xFFDCFCE7) to Color(0xFF166534)
    ExperimentDecisionStatus.INCONCLUSIVE -> Color(0xFFFEF3C7) to Color(0xFF92400E)
    ExperimentDecisionStatus.FALSIFIED,
    ExperimentDecisionStatus.REJECTED,
    ExperimentDecisionStatus.EXECUTION_FAILED,
    ExperimentDecisionStatus.INVALID -> Color(0xFFFEE2E2) to Color(0xFF991B1B)
}

private fun governanceColors(status: GovernanceStatus): Pair<Color, Color> = when (status) {
    GovernanceStatus.CONFIRMED_FOR_HUMAN_REVIEW -> Color(0xFFDCFCE7) to Color(0xFF166534)
    GovernanceStatus.ELIGIBLE_FOR_CONFIRMATION,
    GovernanceStatus.CONFIRMATION_PENDING,
    GovernanceStatus.EXPLORATORY,
    GovernanceStatus.INCONCLUSIVE -> Color(0xFFFEF3C7) to Color(0xFF92400E)
    GovernanceStatus.NOT_CONFIRMED,
    GovernanceStatus.GOVERNANCE_BLOCKED -> Color(0xFFFEE2E2) to Color(0xFF991B1B)
}

private fun formatPercentOrNa(value: Double?): String {
    if (value == null || !value.isFinite()) return NOT_AVAILABLE
    return String.format(Locale.US, "%.2f%%", value)
}

private fun formatSignedPercentOrNa(value: Double?): String {
    if (value == null || !value.isFinite()) return NOT_AVAILABLE
    return String.format(Locale.US, "%+.2f%%", value)
}

private fun formatDecimalOrNa(value: Double?): String {
    if (value == null || !value.isFinite()) return NOT_AVAILABLE
    return String.format(Locale.US, "%.4f", value)
}

private fun formatSignedDecimalOrNa(value: Double?): String {
    if (value == null || !value.isFinite()) return NOT_AVAILABLE
    return String.format(Locale.US, "%+.4f", value)
}

private fun formatProbabilityOrNa(value: Double?): String {
    if (value == null || !value.isFinite()) return NOT_AVAILABLE
    return String.format(Locale.US, "%.4f", value)
}

private fun formatUtcTimestamp(epochMs: Long): String {
    val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm 'UTC'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    return formatter.format(Date(epochMs))
}
