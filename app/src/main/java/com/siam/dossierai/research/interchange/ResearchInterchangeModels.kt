package com.siam.dossierai.research.interchange

import androidx.annotation.Keep
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object ResearchInterchangeConstants {
    const val VERSION: String = "research_interchange_v1"
    const val ENVELOPE_TYPE_PROPOSAL: String = "EXPERIMENT_PROPOSAL"
    const val ENVELOPE_TYPE_EVIDENCE: String = "RESEARCH_EVIDENCE"

    /**
     * Strict 1 MiB UTF-8 payload cap for proposal envelopes.
     */
    const val MAX_PROPOSAL_UTF8_BYTES: Int = 1_048_576

    /**
     * Strict 2 MiB UTF-8 payload cap for evidence envelopes.
     */
    const val MAX_EVIDENCE_UTF8_BYTES: Int = 2_097_152

    const val LOCKED_CALCULATOR_VERSION: String = "2.1.0"
    const val LOCKED_COMPILER_VERSION: String = "2.0.0"
    const val LOCKED_EVALUATOR_ID: String = "rule_predicate_wf_evaluator"
    const val LOCKED_EVALUATOR_METHODOLOGY_VERSION: String = "2.0.0-pure-wf"
    const val LOCKED_METRIC_METHODOLOGY_VERSION: String = "metric_eval_v1.1"
    const val LOCKED_DATASET_SCHEMA_VERSION: Int = 1
    const val LOCKED_WALK_FORWARD_POLICY_VERSION: String = "wf_policy_v1.1"
    const val LOCKED_GOVERNANCE_POLICY_VERSION: String = "gov_policy_v1.1"
    const val LOCKED_LEDGER_SCHEMA_VERSION: Int = 2

    const val PARAMETER_REGISTRY_ID: String = "perpradar_parameter_registry"
    const val BASELINE_PARAMETER_REGISTRY_FINGERPRINT_SHA256: String =
        "9953133347cd5dd0a979c1b102f7a360bf7d49040aa69f1954f799b13c3516eb"
    const val BASELINE_PARAMETER_COUNT: Int = 23
    const val BASELINE_EXPERIMENTABLE_PARAMETER_COUNT: Int = 18
    const val BASELINE_PROTECTED_INVARIANT_COUNT: Int = 5

    const val SHA256_HEX_LENGTH: Int = 64

    val SUPPORTED_EVALUATOR_METHODOLOGIES: Set<String> = setOf(
        LOCKED_EVALUATOR_METHODOLOGY_VERSION,
        "rule_predicate_wf_v1"
    )

    val FORBIDDEN_RAW_OBSERVATION_FIELDS: Set<String> = setOf(
        "trainingObservations",
        "validationObservations",
        "developmentObservations",
        "protectedHoldoutObservations",
        "incumbentOutcomes",
        "candidateOutcomes"
    )

    const val SHA256_CONTENT_INTEGRITY_NOTICE: String =
        "SHA256_CONTENT_INTEGRITY_ONLY: Detects payload modification but does not authenticate sender identity."
}

@Keep
@Serializable
enum class ExperimentKind {
    EVIDENCE_VALIDATION,
    PARAMETER_CALIBRATION,
    RULE_TIGHTENING,
    ABLATION
}

@Keep
@Serializable
enum class BoundOperator {
    GTE,
    LTE,
    GT,
    LT,
    EQ
}

@Keep
@Serializable
enum class ParameterValueType {
    INT,
    DOUBLE,
    BOOLEAN,
    STRING_ENUM,
    STRING_SET
}

@Keep
@Serializable
sealed interface ParameterValue {
    val valueType: ParameterValueType

    @Keep
    @Serializable
    @SerialName("int")
    data class IntValue(val value: Int) : ParameterValue {
        override val valueType: ParameterValueType get() = ParameterValueType.INT
    }

    @Keep
    @Serializable
    @SerialName("double")
    data class DoubleValue(val value: Double) : ParameterValue {
        override val valueType: ParameterValueType get() = ParameterValueType.DOUBLE
    }

    @Keep
    @Serializable
    @SerialName("boolean")
    data class BooleanValue(val value: Boolean) : ParameterValue {
        override val valueType: ParameterValueType get() = ParameterValueType.BOOLEAN
    }

    @Keep
    @Serializable
    @SerialName("enum")
    data class EnumValue(val value: String) : ParameterValue {
        override val valueType: ParameterValueType get() = ParameterValueType.STRING_ENUM
    }

    @Keep
    @Serializable
    @SerialName("string_set")
    data class StringSetValue(val values: Set<String>) : ParameterValue {
        override val valueType: ParameterValueType get() = ParameterValueType.STRING_SET
    }
}

@Keep
@Serializable
sealed interface TypedMutation {
    val parameterId: String
    val rationale: String

    @Keep
    @Serializable
    @SerialName("set_parameter_value")
    data class SetParameterValue(
        override val parameterId: String,
        val targetValue: ParameterValue,
        override val rationale: String
    ) : TypedMutation

    @Keep
    @Serializable
    @SerialName("adjust_numeric_bound")
    data class AdjustNumericBound(
        override val parameterId: String,
        val boundOperator: BoundOperator,
        val baselineValue: Double,
        val candidateValue: Double,
        override val rationale: String
    ) : TypedMutation

    @Keep
    @Serializable
    @SerialName("step_int_parameter")
    data class StepIntParameter(
        override val parameterId: String,
        val baselineValue: Int,
        val delta: Int,
        val candidateValue: Int,
        override val rationale: String
    ) : TypedMutation

    @Keep
    @Serializable
    @SerialName("toggle_boolean_parameter")
    data class ToggleBooleanParameter(
        override val parameterId: String,
        val baselineValue: Boolean,
        val candidateValue: Boolean,
        override val rationale: String
    ) : TypedMutation

    @Keep
    @Serializable
    @SerialName("exclude_enum_value")
    data class ExcludeEnumValue(
        override val parameterId: String,
        val excludedValue: String,
        override val rationale: String
    ) : TypedMutation

    @Keep
    @Serializable
    @SerialName("include_enum_value")
    data class IncludeEnumValue(
        override val parameterId: String,
        val includedValue: String,
        override val rationale: String
    ) : TypedMutation
}

@Keep
@Serializable
data class DiagnosticOosContext(
    val oosTrades: Int,
    val oosMeanPct: Double,
    val oosWinRatePct: Double,
    val oosStatus: String,
    val observedN: Int? = null,
    val observedEffectiveN: Int? = null,
    val isDiagnosticOnly: Boolean = true,
    val usedForCandidateSelection: Boolean = false
)

@Keep
@Serializable
data class SnapshotReference(
    val snapshotId: String,
    val snapshotGeneratedAtMs: Long,
    val calculatorVersion: String,
    val sourceLabel: String,
    val findingId: String,
    val findingType: String,
    val availableResolvedObservations: Int? = null,
    val diagnosticOosContext: DiagnosticOosContext? = null
)

@Keep
@Serializable
data class IncumbentReference(
    val incumbentId: String,
    val incumbentVersion: String,
    val incumbentConfigHash: String
)

@Keep
@Serializable
data class HoldoutProtectionPolicy(
    val holdoutPartitionLabel: String = "CHRONOLOGICAL_FINAL_HOLDOUT",
    val holdoutFrozen: Boolean = true,
    val allowHoldoutTuning: Boolean = false,
    val allowPostHocGateRewrite: Boolean = false,
    val treatExistingOosAsDiagnosticOnly: Boolean = true
)

@Keep
@Serializable
data class FrozenControls(
    val frozenParameterIds: Set<String> = emptySet(),
    val frozenDatasetHash: String,
    val holdoutPolicy: HoldoutProtectionPolicy = HoldoutProtectionPolicy()
)

@Keep
@Serializable
data class PopulationScope(
    val side: String,
    val tags: Set<String>,
    val symbols: Set<String> = emptySet(),
    val timeframes: Set<String> = emptySet(),
    val minObservationsN: Int,
    val minEffectiveN: Int
)

@Keep
@Serializable
enum class ObjectiveMetric {
    EXPECTANCY_PCT,
    MEAN_RETURN_PCT,
    WINSORIZED_MEAN_PCT,
    PROFIT_FACTOR,
    MAX_DRAWDOWN_PCT,
    WIN_RATE_PCT
}

@Keep
@Serializable
enum class OptimizationDirection {
    MAXIMIZE,
    MINIMIZE
}

@Keep
@Serializable
data class MetricGuardrail(
    val metric: ObjectiveMetric,
    val operator: BoundOperator,
    val threshold: Double
)

@Keep
@Serializable
data class MetricObjective(
    val primaryMetric: ObjectiveMetric,
    val direction: OptimizationDirection,
    val minImprovementThreshold: Double,
    val secondaryGuardrails: List<MetricGuardrail> = emptyList()
)

@Keep
@Serializable
data class FalsificationCondition(
    val summary: String,
    val rejectIfPrimaryMetricWorseThanOrEqual: Double? = null,
    val rejectIfWinRateBelowPct: Double? = null,
    val rejectIfMaxDrawdownExceedsPct: Double? = null,
    val rejectIfEffectiveNBelow: Int? = null,
    val requireDirectionalConsistencyAcrossFolds: Boolean = true
)

@Keep
@Serializable
data class AcceptanceCriteria(
    val minEffectiveN: Int,
    val minWinRatePct: Double,
    val minMeanReturnPct: Double,
    val minProbMeanGtZero: Double,
    val maxDrawdownPct: Double,
    val requireWalkForwardSurvival: Boolean = true,
    val requireExplicitHumanApproval: Boolean = true,
    val autoDeployAllowed: Boolean = false
)

@Keep
@Serializable
data class ExperimentSpecification(
    val schemaVersion: Int = 1,
    val experimentId: String,
    val parentExperimentId: String? = null,
    val experimentFamilyId: String,
    val kind: ExperimentKind,
    val createdAtMs: Long,
    val snapshotReference: SnapshotReference,
    val incumbentReference: IncumbentReference,
    val frozenControls: FrozenControls,
    val populationScope: PopulationScope,
    val objective: MetricObjective,
    val hypothesis: String,
    val falsificationCondition: FalsificationCondition,
    val acceptanceCriteria: AcceptanceCriteria,
    val mutations: List<TypedMutation> = emptyList(),
    val maxMutationBudget: Int = if (kind == ExperimentKind.EVIDENCE_VALIDATION) 0 else 2,
    val specificationHash: String = ""
)

@Keep
@Serializable
data class ParameterRegistryCompatibility(
    val registryId: String = ResearchInterchangeConstants.PARAMETER_REGISTRY_ID,
    val registryFingerprintSha256: String = ResearchInterchangeConstants.BASELINE_PARAMETER_REGISTRY_FINGERPRINT_SHA256,
    val parameterCount: Int = ResearchInterchangeConstants.BASELINE_PARAMETER_COUNT,
    val experimentableParameterCount: Int = ResearchInterchangeConstants.BASELINE_EXPERIMENTABLE_PARAMETER_COUNT,
    val protectedInvariantCount: Int = ResearchInterchangeConstants.BASELINE_PROTECTED_INVARIANT_COUNT
) {
    companion object {
        fun current(): ParameterRegistryCompatibility = ParameterRegistryCompatibility()
    }
}

@Keep
@Serializable
data class MethodologyCompatibility(
    val calculatorVersion: String = ResearchInterchangeConstants.LOCKED_CALCULATOR_VERSION,
    val compilerVersion: String = ResearchInterchangeConstants.LOCKED_COMPILER_VERSION,
    val evaluatorId: String = ResearchInterchangeConstants.LOCKED_EVALUATOR_ID,
    val evaluatorMethodologyVersion: String = ResearchInterchangeConstants.LOCKED_EVALUATOR_METHODOLOGY_VERSION,
    val metricMethodologyVersion: String = ResearchInterchangeConstants.LOCKED_METRIC_METHODOLOGY_VERSION,
    val datasetSchemaVersion: Int = ResearchInterchangeConstants.LOCKED_DATASET_SCHEMA_VERSION,
    val walkForwardPolicyVersion: String = ResearchInterchangeConstants.LOCKED_WALK_FORWARD_POLICY_VERSION,
    val governancePolicyVersion: String = ResearchInterchangeConstants.LOCKED_GOVERNANCE_POLICY_VERSION,
    val ledgerSchemaVersion: Int = ResearchInterchangeConstants.LOCKED_LEDGER_SCHEMA_VERSION,
    val parameterRegistryId: String = ResearchInterchangeConstants.PARAMETER_REGISTRY_ID,
    val parameterRegistryFingerprintSha256: String = ResearchInterchangeConstants.BASELINE_PARAMETER_REGISTRY_FINGERPRINT_SHA256
) {
    companion object {
        fun current(): MethodologyCompatibility = MethodologyCompatibility()
    }
}

@Keep
@Serializable
data class ProposalDisplayMetadata(
    val isAuthoritative: Boolean = false,
    val nonAuthoritativeNotice: String = DEFAULT_NOTICE,
    val title: String? = null,
    val authorNote: String? = null,
    val sourceApp: String? = null,
    val createdTag: String? = null
) {
    companion object {
        const val DEFAULT_NOTICE: String =
            "NON_AUTHORITATIVE_DISPLAY_METADATA: Presentation fields are informational only and do not authorize execution, governance approval, or deployment."
    }
}

@Keep
@Serializable
data class ExperimentProposalEnvelope(
    val interchangeVersion: String = ResearchInterchangeConstants.VERSION,
    val envelopeType: String = ResearchInterchangeConstants.ENVELOPE_TYPE_PROPOSAL,
    val specification: ExperimentSpecification,
    val specificationHash: String,
    val methodologyCompatibility: MethodologyCompatibility,
    val parameterRegistryCompatibility: ParameterRegistryCompatibility,
    val displayMetadata: ProposalDisplayMetadata? = null,
    val envelopeIntegrityHash: String = ""
)

@Keep
@Serializable
enum class ExperimentDecisionStatus {
    INVALID,
    EXECUTION_FAILED,
    FALSIFIED,
    INCONCLUSIVE,
    REJECTED,
    ACCEPTED_FOR_REVIEW
}

@Keep
@Serializable
data class ExperimentRejectionReason(
    val code: String,
    val category: String,
    val message: String
)

@Keep
@Serializable
data class DecisionEvidence(
    val primaryMetric: ObjectiveMetric,
    val incumbentPrimaryValue: Double?,
    val candidatePrimaryValue: Double?,
    val signedImprovement: Double?,
    val totalMatchedN: Int,
    val totalEffectiveN: Int,
    val candidateWinRatePct: Double?,
    val candidateMeanReturnPct: Double?,
    val candidateMaxDrawdownPct: Double?,
    val candidateProbMeanGtZero: Double?,
    val totalFolds: Int,
    val candidatePositiveFolds: Int,
    val candidateOutperformedFolds: Int,
    val hasContradictoryFolds: Boolean,
    val hasCrossFoldDeterioration: Boolean,
    val protectedHoldoutExcludedCount: Int,
    val isZeroMutationEvidenceValidation: Boolean,
    val falsificationTriggers: List<String> = emptyList(),
    val guardrailFailures: List<String> = emptyList(),
    val diagnosticWarnings: List<String> = emptyList()
)

@Keep
@Serializable
data class ScientificDecisionProjection(
    val experimentId: String,
    val status: ExperimentDecisionStatus,
    val summary: String,
    val reasons: List<ExperimentRejectionReason>,
    val evidence: DecisionEvidence? = null,
    val requiresHumanApproval: Boolean = true,
    val autoDeployPermitted: Boolean = false
)

@Keep
@Serializable
enum class StudyClassification {
    EXPLORATORY,
    CONFIRMATORY
}

@Keep
@Serializable
enum class DatasetRole {
    DEVELOPMENT_WALK_FORWARD,
    REUSABLE_VALIDATION,
    INDEPENDENT_CONFIRMATION,
    PROTECTED_HOLDOUT
}

@Keep
@Serializable
enum class GovernanceStatus {
    EXPLORATORY,
    ELIGIBLE_FOR_CONFIRMATION,
    CONFIRMATION_PENDING,
    CONFIRMED_FOR_HUMAN_REVIEW,
    NOT_CONFIRMED,
    INCONCLUSIVE,
    GOVERNANCE_BLOCKED
}

@Keep
@Serializable
data class GovernanceReason(
    val code: String,
    val category: String,
    val message: String
)

@Keep
@Serializable
data class ResearchMethodologyVersions(
    val calculatorVersion: String = ResearchInterchangeConstants.LOCKED_CALCULATOR_VERSION,
    val evaluatorId: String = ResearchInterchangeConstants.LOCKED_EVALUATOR_ID,
    val evaluatorMethodologyVersion: String = "rule_predicate_wf_v1",
    val metricMethodologyVersion: String = ResearchInterchangeConstants.LOCKED_METRIC_METHODOLOGY_VERSION,
    val datasetSchemaVersion: Int = ResearchInterchangeConstants.LOCKED_DATASET_SCHEMA_VERSION,
    val featureMethodologyVersion: String = "UNSPECIFIED",
    val walkForwardPolicyVersion: String = ResearchInterchangeConstants.LOCKED_WALK_FORWARD_POLICY_VERSION,
    val governancePolicyVersion: String = ResearchInterchangeConstants.LOCKED_GOVERNANCE_POLICY_VERSION,
    val compilerVersion: String = ResearchInterchangeConstants.LOCKED_COMPILER_VERSION,
    val ledgerSchemaVersion: Int = ResearchInterchangeConstants.LOCKED_LEDGER_SCHEMA_VERSION
)

@Keep
@Serializable
data class TrialAccountingEntry(
    val entryId: String,
    val executionId: String,
    val experimentId: String,
    val experimentFamilyId: String,
    val parentExperimentId: String?,
    val datasetFingerprintSha256: String,
    val datasetRole: DatasetRole,
    val studyClassification: StudyClassification,
    val familyTrialNumber: Int,
    val datasetReuseCount: Int,
    val distinctFamiliesOnDataset: Int,
    val validationReuseCount: Int,
    val independentConfirmationUsed: Boolean,
    val scientificDecisionStatus: ExperimentDecisionStatus,
    val rawProbMeanGtZero: Double?,
    val nominalOneSidedPValue: Double?,
    val bonferroniAdjustedPValue: Double?,
    val holmAdjustedPValue: Double?,
    val multipleTestingAdjustedAlphaTarget: Double?,
    val effectiveTrialCountForAdjustment: Int,
    val passesMultipleTestingAlpha: Boolean,
    val metricSemanticsValid: Boolean,
    val metricSemanticsIssues: List<String>,
    val budgetViolations: List<String>,
    val recordedAtMs: Long
)

@Keep
@Serializable
enum class DatasetQualityEligibility {
    ELIGIBLE_CONFIRMATORY,
    ELIGIBLE_EXPLORATORY_ONLY,
    REJECTED
}

@Keep
@Serializable
data class DatasetQualitySummary(
    val datasetFingerprintSha256: String,
    val eligibility: DatasetQualityEligibility,
    val totalRawObservationCount: Int,
    val uniqueObservationCount: Int,
    val duplicateCount: Int,
    val deduplicatedCount: Int,
    val resolvedCount: Int,
    val unresolvedCount: Int,
    val resolutionRate: Double,
    val featureProvenanceCompleteCount: Int,
    val missingProvenanceCount: Int,
    val futureDerivedFeatureCount: Int,
    val featureMethodologyVersions: Set<String>
)

@Keep
@Serializable
data class GovernanceDecisionProjection(
    val decisionId: String,
    val executionId: String,
    val experimentId: String,
    val experimentFamilyId: String,
    val studyClassification: StudyClassification,
    val datasetRole: DatasetRole,
    val scientificDecisionStatus: ExperimentDecisionStatus,
    val governanceStatus: GovernanceStatus,
    val summary: String,
    val reasons: List<GovernanceReason>,
    val warnings: List<String> = emptyList(),
    val trialAccountingSummary: TrialAccountingEntry? = null,
    val datasetQualitySummary: DatasetQualitySummary? = null,
    val methodologyVersions: ResearchMethodologyVersions,
    val evaluatorLimitationNotice: String,
    val requiresHumanApproval: Boolean = true,
    val autoDeployPermitted: Boolean = false,
    val isDeploymentApproved: Boolean = false,
    val decidedAtMs: Long
)

@Keep
@Serializable
enum class AggregateResultsStatus {
    EVALUATED,
    NON_EVALUATED_ABSENT
}

@Keep
@Serializable
enum class EvaluationArm {
    INCUMBENT,
    CANDIDATE
}

@Keep
@Serializable
data class AggregateArmMetrics(
    val arm: EvaluationArm,
    val totalMatchedN: Int,
    val totalEffectiveN: Int,
    val totalWins: Int,
    val winRatePct: Double?,
    val meanReturnPct: Double?,
    val winsorizedMeanPct: Double?,
    val expectancyPct: Double?,
    val profitFactor: Double?,
    val maxDrawdownPct: Double?,
    val probMeanGtZero: Double?
)

@Keep
@Serializable
data class IncumbentCandidateComparison(
    val primaryMetric: ObjectiveMetric,
    val direction: OptimizationDirection,
    val incumbentPrimaryValue: Double?,
    val candidatePrimaryValue: Double?,
    val signedImprovement: Double?,
    val meetsMinImprovementThreshold: Boolean,
    val deltaWinRatePct: Double?,
    val deltaMeanReturnPct: Double?,
    val deltaExpectancyPct: Double?,
    val deltaMaxDrawdownPct: Double?,
    val totalFolds: Int,
    val candidatePositiveFolds: Int,
    val candidateOutperformedFolds: Int,
    val hasContradictoryFolds: Boolean,
    val hasCrossFoldDeterioration: Boolean,
    val foldConsistencyPassed: Boolean,
    val isZeroMutationEvidenceValidation: Boolean
)

@Keep
@Serializable
data class SafeAggregateResultsProjection(
    val status: AggregateResultsStatus,
    val absenceReason: String? = null,
    val incumbent: AggregateArmMetrics? = null,
    val candidate: AggregateArmMetrics? = null,
    val comparison: IncumbentCandidateComparison? = null,
    val passesScopeSampleContractGate: Boolean? = null,
    val passesAcceptanceSampleContractGate: Boolean? = null,
    val guardrailFailures: List<String> = emptyList(),
    val falsificationTriggers: List<String> = emptyList(),
    val evaluationScientificHash: String? = null,
    val protectedHoldoutExcludedCount: Int = 0
)

@Keep
@Serializable
data class FoldMetricSummary(
    val foldIndex: Int,
    val arm: EvaluationArm,
    val evaluatedInputCount: Int,
    val matchedN: Int,
    val effectiveN: Int,
    val wins: Int,
    val winRatePct: Double?,
    val meanReturnPct: Double?,
    val winsorizedMeanPct: Double?,
    val expectancyPct: Double?,
    val profitFactor: Double?,
    val maxDrawdownPct: Double?,
    val probMeanGtZero: Double?,
    val hasSufficientSampleForFold: Boolean
)

@Keep
@Serializable
data class SafeFoldSummaryProjection(
    val foldIndex: Int,
    val validationStartMs: Long,
    val validationEndMs: Long,
    val evaluatedObservationCount: Int,
    val incumbentSummary: FoldMetricSummary,
    val candidateSummary: FoldMetricSummary
)

@Keep
@Serializable
data class ExportIntegrityMetadata(
    val exportedAtMs: Long,
    val exporterComponent: String = "PerpRadarAnalyzer",
    val sourceRecordIntegrityHash: String,
    val envelopeIntegrityHash: String = "",
    val authenticationGuarantee: String = ResearchInterchangeConstants.SHA256_CONTENT_INTEGRITY_NOTICE,
    val protectedHoldoutObservationsExcluded: Boolean = true,
    val rawObservationsStripped: Boolean = true
)

@Keep
@Serializable
data class ResearchEvidenceEnvelope(
    val interchangeVersion: String = ResearchInterchangeConstants.VERSION,
    val envelopeType: String = ResearchInterchangeConstants.ENVELOPE_TYPE_EVIDENCE,
    val experimentId: String,
    val executionId: String,
    val scientificResultHash: String,
    val scientificDecision: ScientificDecisionProjection,
    val governanceDecision: GovernanceDecisionProjection,
    val datasetFingerprintSha256: String,
    val methodologyVersions: ResearchMethodologyVersions,
    val aggregateResults: SafeAggregateResultsProjection,
    val foldResults: List<SafeFoldSummaryProjection>,
    val statisticalWarnings: List<String>,
    val scientificLimitations: List<String>,
    val exportIntegrityMetadata: ExportIntegrityMetadata
)

enum class ContextualValidationStatus {
    NOT_PERFORMED
}

/**
 * Immutable read-only presentation model for an imported proposal envelope.
 * Never represents scientific approval, execution authorization, or deployment permission.
 */
data class ImportedProposalPresentation(
    val interchangeVersion: String,
    val experimentId: String,
    val parentExperimentId: String?,
    val experimentFamilyId: String,
    val kind: ExperimentKind,
    val title: String?,
    val authorNote: String?,
    val sourceApp: String?,
    val hypothesis: String,
    val populationScope: PopulationScope,
    val mutationsCount: Int,
    val specificationHash: String,
    val envelopeIntegrityHash: String,
    val methodologyCompatibility: MethodologyCompatibility,
    val parameterRegistryCompatibility: ParameterRegistryCompatibility,
    val isExecutable: Boolean = false,
    val isApproved: Boolean = false,
    val requiresHumanApproval: Boolean = true,
    val autoDeployPermitted: Boolean = false,
    val compatibilityVerified: Boolean = true,
    val scientificValidationStatus: ContextualValidationStatus = ContextualValidationStatus.NOT_PERFORMED,
    val integrityNotice: String = ResearchInterchangeConstants.SHA256_CONTENT_INTEGRITY_NOTICE
)

/**
 * Immutable read-only presentation model for an imported research evidence envelope.
 * Preserves scientific vs. governance statuses, negative/inconclusive/non-evaluated states,
 * mandatory warnings/limitations, and four distinct provenance hashes without recalculation.
 */
data class ImportedEvidencePresentation(
    val interchangeVersion: String,
    val experimentId: String,
    val executionId: String,
    val scientificDecisionStatus: ExperimentDecisionStatus,
    val scientificSummary: String,
    val governanceStatus: GovernanceStatus,
    val governanceSummary: String,
    val studyClassification: StudyClassification,
    val datasetRole: DatasetRole,
    val isExploratoryOnly: Boolean,
    val isConfirmedForHumanReview: Boolean,
    val isDeploymentApproved: Boolean,
    val requiresHumanApproval: Boolean,
    val autoDeployPermitted: Boolean,
    val aggregateResultsStatus: AggregateResultsStatus,
    val absenceReason: String?,
    val aggregateResults: SafeAggregateResultsProjection,
    val foldResults: List<SafeFoldSummaryProjection>,
    val statisticalWarnings: List<String>,
    val scientificLimitations: List<String>,
    val evaluatorLimitationNotice: String,
    val methodologyVersions: ResearchMethodologyVersions,
    val scientificResultHash: String,
    val sourceRecordIntegrityHash: String,
    val envelopeIntegrityHash: String,
    val datasetFingerprintSha256: String,
    val protectedHoldoutExcludedCount: Int,
    val compatibilityVerified: Boolean = true,
    val scientificValidationStatus: ContextualValidationStatus = ContextualValidationStatus.NOT_PERFORMED,
    val integrityNotice: String
)
