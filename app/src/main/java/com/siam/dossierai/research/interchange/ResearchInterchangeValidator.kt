package com.siam.dossierai.research.interchange

/**
 * Strictly read-only transport, integrity, and compatibility validator for
 * `research_interchange_v1` envelopes (`EXPERIMENT_PROPOSAL` and `RESEARCH_EVIDENCE`).
 *
 * Consumer boundary invariants:
 * - NEVER executes experiments or triggers network/LLM calls.
 * - NEVER duplicates `StructuralValidator`, `ResearchPolicyValidator`, `ExperimentCompiler`,
 *   `WalkForwardRunner`, or `GovernanceDecisionEngine`.
 * - Contextual scientific validation is explicitly reported as [ContextualValidationStatus.NOT_PERFORMED].
 * - Preserves separate specification, scientific-result, source-record-integrity, and
 *   envelope-integrity SHA-256 hashes without substitution.
 */
class ResearchInterchangeValidator(
    private val expectedMethodology: MethodologyCompatibility = MethodologyCompatibility.current(),
    private val expectedRegistry: ParameterRegistryCompatibility = ParameterRegistryCompatibility.current(),
    private val decoder: ResearchInterchangeDecoder = ResearchInterchangeDecoder()
) {

    private val sha256Regex = Regex("^[0-9a-f]{64}$")

    fun import(rawJson: String): ResearchInterchangeImportResult {
        return when (val decoded = decoder.decode(rawJson)) {
            is DecodedInterchangeEnvelope.Failed -> {
                ResearchInterchangeImportResult.Rejected(
                    envelopeType = decoded.envelopeType,
                    errors = decoded.errors
                )
            }
            is DecodedInterchangeEnvelope.Proposal -> {
                when (val propResult = validateProposal(decoded.envelope)) {
                    is ResearchProposalImportResult.ImportedReadOnly ->
                        ResearchInterchangeImportResult.ProposalImported(propResult)
                    is ResearchProposalImportResult.Rejected ->
                        ResearchInterchangeImportResult.Rejected(
                            envelopeType = ResearchEnvelopeType.EXPERIMENT_PROPOSAL,
                            errors = propResult.errors
                        )
                }
            }
            is DecodedInterchangeEnvelope.Evidence -> {
                when (val evResult = validateEvidence(decoded.envelope)) {
                    is ResearchEvidenceImportResult.VerifiedReadOnly ->
                        ResearchInterchangeImportResult.EvidenceImported(evResult)
                    is ResearchEvidenceImportResult.Rejected ->
                        ResearchInterchangeImportResult.Rejected(
                            envelopeType = ResearchEnvelopeType.RESEARCH_EVIDENCE,
                            errors = evResult.errors
                        )
                }
            }
        }
    }

    fun importProposal(rawJson: String): ResearchProposalImportResult {
        return when (val decoded = decoder.decode(rawJson)) {
            is DecodedInterchangeEnvelope.Failed -> ResearchProposalImportResult.Rejected(decoded.errors)
            is DecodedInterchangeEnvelope.Evidence -> ResearchProposalImportResult.Rejected(
                listOf(
                    ResearchInterchangeIssue(
                        errorCode = "UNKNOWN_ENVELOPE_TYPE",
                        fieldPath = "envelopeType",
                        message = "Expected '${ResearchInterchangeConstants.ENVELOPE_TYPE_PROPOSAL}' but received '${ResearchInterchangeConstants.ENVELOPE_TYPE_EVIDENCE}'"
                    )
                )
            )
            is DecodedInterchangeEnvelope.Proposal -> validateProposal(decoded.envelope)
        }
    }

    fun importEvidence(rawJson: String): ResearchEvidenceImportResult {
        return when (val decoded = decoder.decode(rawJson)) {
            is DecodedInterchangeEnvelope.Failed -> ResearchEvidenceImportResult.Rejected(decoded.errors)
            is DecodedInterchangeEnvelope.Proposal -> ResearchEvidenceImportResult.Rejected(
                listOf(
                    ResearchInterchangeIssue(
                        errorCode = "UNKNOWN_ENVELOPE_TYPE",
                        fieldPath = "envelopeType",
                        message = "Expected '${ResearchInterchangeConstants.ENVELOPE_TYPE_EVIDENCE}' but received '${ResearchInterchangeConstants.ENVELOPE_TYPE_PROPOSAL}'"
                    )
                )
            )
            is DecodedInterchangeEnvelope.Evidence -> validateEvidence(decoded.envelope)
        }
    }

    private fun validateProposal(envelope: ExperimentProposalEnvelope): ResearchProposalImportResult {
        val errors = mutableListOf<ResearchInterchangeIssue>()

        if (envelope.interchangeVersion != ResearchInterchangeConstants.VERSION) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNSUPPORTED_INTERCHANGE_VERSION",
                fieldPath = "interchangeVersion",
                message = "Unsupported interchangeVersion '${envelope.interchangeVersion}'; expected '${ResearchInterchangeConstants.VERSION}'"
            )
        }
        if (envelope.envelopeType != ResearchInterchangeConstants.ENVELOPE_TYPE_PROPOSAL) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNKNOWN_ENVELOPE_TYPE",
                fieldPath = "envelopeType",
                message = "Unexpected envelopeType '${envelope.envelopeType}'; expected '${ResearchInterchangeConstants.ENVELOPE_TYPE_PROPOSAL}'"
            )
        }

        // Display metadata must remain strictly non-authoritative
        envelope.displayMetadata?.let { meta ->
            if (meta.isAuthoritative) {
                errors += ResearchInterchangeIssue(
                    errorCode = "AUTHORITATIVE_DISPLAY_METADATA_FORBIDDEN",
                    fieldPath = "displayMetadata.isAuthoritative",
                    message = "Proposal displayMetadata cannot be marked authoritative"
                )
            }
        }

        // Mandatory identifier & invariant checks on specification
        val spec = envelope.specification
        if (spec.experimentId.isBlank()) {
            errors += ResearchInterchangeIssue(
                errorCode = "MISSING_MANDATORY_FIELD",
                fieldPath = "specification.experimentId",
                message = "specification.experimentId must be non-blank"
            )
        }
        if (spec.experimentFamilyId.isBlank()) {
            errors += ResearchInterchangeIssue(
                errorCode = "MISSING_MANDATORY_FIELD",
                fieldPath = "specification.experimentFamilyId",
                message = "specification.experimentFamilyId must be non-blank"
            )
        }
        if (spec.hypothesis.isBlank()) {
            errors += ResearchInterchangeIssue(
                errorCode = "MISSING_MANDATORY_FIELD",
                fieldPath = "specification.hypothesis",
                message = "specification.hypothesis must be non-blank"
            )
        }
        if (!spec.acceptanceCriteria.requireExplicitHumanApproval ||
            spec.acceptanceCriteria.autoDeployAllowed
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "GOVERNANCE_AUTO_DEPLOY_FORBIDDEN",
                fieldPath = "specification.acceptanceCriteria",
                message = "Proposal must require explicit human approval and forbid automatic deployment"
            )
        }
        val holdoutPolicy = spec.frozenControls.holdoutPolicy
        if (!holdoutPolicy.holdoutFrozen ||
            holdoutPolicy.allowHoldoutTuning ||
            holdoutPolicy.allowPostHocGateRewrite
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "HOLDOUT_PROTECTION_VIOLATION",
                fieldPath = "specification.frozenControls.holdoutPolicy",
                message = "Proposal violates protected holdout or gate-freeze invariants"
            )
        }

        // Verify specificationHash preservation and authoritative canonical hash
        if (!sha256Regex.matches(envelope.specificationHash)) {
            errors += ResearchInterchangeIssue(
                errorCode = "INVALID_SPECIFICATION_HASH",
                fieldPath = "specificationHash",
                message = "specificationHash must be a valid 64-character lowercase SHA-256 hex digest"
            )
        } else {
            if (envelope.specificationHash != spec.specificationHash) {
                errors += ResearchInterchangeIssue(
                    errorCode = "INVALID_SPECIFICATION_HASH",
                    fieldPath = "specificationHash",
                    message = "Envelope specificationHash does not match specification.specificationHash"
                )
            }
            val recomputedSpecHash = ResearchInterchangeCanonicalHasher.computeSpecificationHash(spec)
            if (envelope.specificationHash != recomputedSpecHash) {
                errors += ResearchInterchangeIssue(
                    errorCode = "INVALID_SPECIFICATION_HASH",
                    fieldPath = "specificationHash",
                    message = "specificationHash failed canonical ExperimentSpecification verification"
                )
            }
        }

        // Compatibility checks (not scientific approval)
        validateMethodologyCompatibility(envelope.methodologyCompatibility, errors)
        validateParameterRegistryCompatibility(envelope.parameterRegistryCompatibility, errors)

        // Verify top-level proposal envelopeIntegrityHash (excluding envelopeIntegrityHash itself)
        val integrity = envelope.envelopeIntegrityHash
        if (!sha256Regex.matches(integrity)) {
            errors += ResearchInterchangeIssue(
                errorCode = "INVALID_ENVELOPE_INTEGRITY_HASH",
                fieldPath = "envelopeIntegrityHash",
                message = "envelopeIntegrityHash must be a valid 64-character lowercase SHA-256 hex digest"
            )
        } else {
            val expectedIntegrity = ResearchInterchangeCanonicalHasher.computeProposalIntegrityHash(envelope)
            if (integrity != expectedIntegrity) {
                errors += ResearchInterchangeIssue(
                    errorCode = "INVALID_ENVELOPE_INTEGRITY_HASH",
                    fieldPath = "envelopeIntegrityHash",
                    message = "Proposal envelopeIntegrityHash does not match canonical payload SHA-256"
                )
            }
        }

        if (errors.isNotEmpty()) {
            return ResearchProposalImportResult.Rejected(errors)
        }

        val warnings = listOf(
            ResearchInterchangeIssue(
                errorCode = "SCIENTIFIC_VALIDATION_NOT_PERFORMED",
                fieldPath = "specification",
                message = "Transport and compatibility verified; contextual scientific validation (StructuralValidator/ResearchPolicyValidator/lineage) was NOT PERFORMED by DossierAI. Proposal remains unexecuted and unapproved.",
                severity = ResearchInterchangeSeverity.WARNING
            )
        )

        val presentation = ImportedProposalPresentation(
            interchangeVersion = envelope.interchangeVersion,
            experimentId = spec.experimentId,
            parentExperimentId = spec.parentExperimentId,
            experimentFamilyId = spec.experimentFamilyId,
            kind = spec.kind,
            title = envelope.displayMetadata?.title,
            authorNote = envelope.displayMetadata?.authorNote,
            sourceApp = envelope.displayMetadata?.sourceApp,
            hypothesis = spec.hypothesis,
            populationScope = spec.populationScope,
            mutationsCount = spec.mutations.size,
            specificationHash = envelope.specificationHash,
            envelopeIntegrityHash = envelope.envelopeIntegrityHash,
            methodologyCompatibility = envelope.methodologyCompatibility,
            parameterRegistryCompatibility = envelope.parameterRegistryCompatibility,
            isExecutable = false,
            isApproved = false,
            requiresHumanApproval = true,
            autoDeployPermitted = false,
            compatibilityVerified = true,
            scientificValidationStatus = ContextualValidationStatus.NOT_PERFORMED
        )

        return ResearchProposalImportResult.ImportedReadOnly(
            envelope = envelope,
            presentation = presentation,
            warnings = warnings,
            compatibilityVerified = true,
            scientificValidationStatus = ContextualValidationStatus.NOT_PERFORMED,
            executable = false
        )
    }

    private fun validateEvidence(envelope: ResearchEvidenceEnvelope): ResearchEvidenceImportResult {
        val errors = mutableListOf<ResearchInterchangeIssue>()

        if (envelope.interchangeVersion != ResearchInterchangeConstants.VERSION) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNSUPPORTED_INTERCHANGE_VERSION",
                fieldPath = "interchangeVersion",
                message = "Unsupported interchangeVersion '${envelope.interchangeVersion}'; expected '${ResearchInterchangeConstants.VERSION}'"
            )
        }
        if (envelope.envelopeType != ResearchInterchangeConstants.ENVELOPE_TYPE_EVIDENCE) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNKNOWN_ENVELOPE_TYPE",
                fieldPath = "envelopeType",
                message = "Unexpected envelopeType '${envelope.envelopeType}'; expected '${ResearchInterchangeConstants.ENVELOPE_TYPE_EVIDENCE}'"
            )
        }
        if (envelope.experimentId.isBlank()) {
            errors += ResearchInterchangeIssue(
                errorCode = "MISSING_MANDATORY_FIELD",
                fieldPath = "experimentId",
                message = "experimentId must be non-blank"
            )
        }
        if (envelope.executionId.isBlank()) {
            errors += ResearchInterchangeIssue(
                errorCode = "MISSING_MANDATORY_FIELD",
                fieldPath = "executionId",
                message = "executionId must be non-blank"
            )
        }
        if (!sha256Regex.matches(envelope.scientificResultHash)) {
            errors += ResearchInterchangeIssue(
                errorCode = "INVALID_SCIENTIFIC_RESULT_HASH",
                fieldPath = "scientificResultHash",
                message = "scientificResultHash must be a valid 64-character lowercase SHA-256 hex digest"
            )
        }
        if (!sha256Regex.matches(envelope.exportIntegrityMetadata.sourceRecordIntegrityHash)) {
            errors += ResearchInterchangeIssue(
                errorCode = "INVALID_RECORD_INTEGRITY_HASH",
                fieldPath = "exportIntegrityMetadata.sourceRecordIntegrityHash",
                message = "sourceRecordIntegrityHash must be a valid 64-character lowercase SHA-256 hex digest"
            )
        }
        if (!sha256Regex.matches(envelope.datasetFingerprintSha256)) {
            errors += ResearchInterchangeIssue(
                errorCode = "MISSING_MANDATORY_FIELD",
                fieldPath = "datasetFingerprintSha256",
                message = "datasetFingerprintSha256 must be a valid 64-character lowercase SHA-256 hex digest"
            )
        }
        if (envelope.exportIntegrityMetadata.exportedAtMs <= 0L) {
            errors += ResearchInterchangeIssue(
                errorCode = "MISSING_MANDATORY_FIELD",
                fieldPath = "exportIntegrityMetadata.exportedAtMs",
                message = "exportedAtMs must be > 0"
            )
        }
        if (envelope.exportIntegrityMetadata.exporterComponent.isBlank()) {
            errors += ResearchInterchangeIssue(
                errorCode = "MISSING_MANDATORY_FIELD",
                fieldPath = "exportIntegrityMetadata.exporterComponent",
                message = "exporterComponent must be non-blank"
            )
        }

        // Cross-field identifier & decision consistency
        if (envelope.scientificDecision.experimentId != envelope.experimentId ||
            envelope.governanceDecision.experimentId != envelope.experimentId ||
            envelope.governanceDecision.executionId != envelope.executionId ||
            envelope.governanceDecision.scientificDecisionStatus != envelope.scientificDecision.status
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "INCONSISTENT_EVIDENCE_IDENTIFIERS",
                fieldPath = "governanceDecision",
                message = "Decision identifiers or scientificDecisionStatus do not match envelope identifiers"
            )
        }

        // Protected-data flags
        if (!envelope.exportIntegrityMetadata.protectedHoldoutObservationsExcluded ||
            !envelope.exportIntegrityMetadata.rawObservationsStripped
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "FORBIDDEN_RAW_OBSERVATIONS_PRESENT",
                fieldPath = "exportIntegrityMetadata",
                message = "Evidence envelope must attest protectedHoldoutObservationsExcluded=true and rawObservationsStripped=true"
            )
        }

        // Human-approval & no-auto-deploy invariants
        if (!envelope.scientificDecision.requiresHumanApproval ||
            envelope.scientificDecision.autoDeployPermitted
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "GOVERNANCE_AUTO_DEPLOY_FORBIDDEN",
                fieldPath = "scientificDecision",
                message = "scientificDecision must require human approval and forbid auto-deploy"
            )
        }
        if (!envelope.governanceDecision.requiresHumanApproval ||
            envelope.governanceDecision.autoDeployPermitted ||
            envelope.governanceDecision.isDeploymentApproved
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "GOVERNANCE_AUTO_DEPLOY_FORBIDDEN",
                fieldPath = "governanceDecision",
                message = "governanceDecision must enforce requiresHumanApproval=true, autoDeployPermitted=false, isDeploymentApproved=false"
            )
        }

        // Absent vs evaluated result integrity (no synthetic zero-valued metrics allowed)
        when (envelope.aggregateResults.status) {
            AggregateResultsStatus.NON_EVALUATED_ABSENT -> {
                if (envelope.aggregateResults.absenceReason.isNullOrBlank() ||
                    envelope.aggregateResults.incumbent != null ||
                    envelope.aggregateResults.candidate != null ||
                    envelope.aggregateResults.comparison != null ||
                    envelope.foldResults.isNotEmpty()
                ) {
                    errors += ResearchInterchangeIssue(
                        errorCode = "NON_EVALUATED_RESULT_FABRICATION",
                        fieldPath = "aggregateResults",
                        message = "NON_EVALUATED_ABSENT evidence must declare absenceReason and null/empty evaluation metrics"
                    )
                }
            }
            AggregateResultsStatus.EVALUATED -> {
                if (envelope.aggregateResults.incumbent == null ||
                    envelope.aggregateResults.candidate == null ||
                    envelope.aggregateResults.comparison == null ||
                    envelope.aggregateResults.evaluationScientificHash.isNullOrBlank()
                ) {
                    errors += ResearchInterchangeIssue(
                        errorCode = "MISSING_MANDATORY_FIELD",
                        fieldPath = "aggregateResults",
                        message = "EVALUATED evidence must provide incumbent, candidate, comparison, and evaluationScientificHash"
                    )
                }
            }
        }

        // Governance / inconclusive / negative finding separation & consistency
        if (envelope.governanceDecision.studyClassification == StudyClassification.EXPLORATORY &&
            envelope.governanceDecision.governanceStatus == GovernanceStatus.CONFIRMED_FOR_HUMAN_REVIEW
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "INVALID_GOVERNANCE_STATUS",
                fieldPath = "governanceDecision.governanceStatus",
                message = "EXPLORATORY study cannot carry CONFIRMED_FOR_HUMAN_REVIEW status"
            )
        }
        if (envelope.scientificDecision.status == ExperimentDecisionStatus.INCONCLUSIVE &&
            envelope.governanceDecision.governanceStatus == GovernanceStatus.CONFIRMED_FOR_HUMAN_REVIEW
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "INVALID_GOVERNANCE_STATUS",
                fieldPath = "governanceDecision.governanceStatus",
                message = "INCONCLUSIVE scientific result cannot be promoted to CONFIRMED_FOR_HUMAN_REVIEW"
            )
        }
        if ((envelope.scientificDecision.status == ExperimentDecisionStatus.FALSIFIED ||
                envelope.scientificDecision.status == ExperimentDecisionStatus.REJECTED) &&
            envelope.governanceDecision.governanceStatus == GovernanceStatus.CONFIRMED_FOR_HUMAN_REVIEW
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "INVALID_GOVERNANCE_STATUS",
                fieldPath = "governanceDecision.governanceStatus",
                message = "FALSIFIED or REJECTED scientific result cannot carry CONFIRMED_FOR_HUMAN_REVIEW status"
            )
        }
        if (envelope.scientificLimitations.isEmpty() ||
            envelope.governanceDecision.evaluatorLimitationNotice.isBlank()
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "MISSING_SCIENTIFIC_LIMITATIONS",
                fieldPath = "scientificLimitations",
                message = "Evidence exports must explicitly preserve scientificLimitations and evaluatorLimitationNotice"
            )
        }

        // Methodology version checks
        validateEvidenceMethodology(envelope.methodologyVersions, errors)

        // Verify nested exportIntegrityMetadata.envelopeIntegrityHash (excluding itself)
        val integrity = envelope.exportIntegrityMetadata.envelopeIntegrityHash
        if (!sha256Regex.matches(integrity)) {
            errors += ResearchInterchangeIssue(
                errorCode = "INVALID_ENVELOPE_INTEGRITY_HASH",
                fieldPath = "exportIntegrityMetadata.envelopeIntegrityHash",
                message = "envelopeIntegrityHash must be a valid 64-character lowercase SHA-256 hex digest"
            )
        } else {
            val expectedIntegrity = ResearchInterchangeCanonicalHasher.computeEvidenceIntegrityHash(envelope)
            if (integrity != expectedIntegrity) {
                errors += ResearchInterchangeIssue(
                    errorCode = "INVALID_ENVELOPE_INTEGRITY_HASH",
                    fieldPath = "exportIntegrityMetadata.envelopeIntegrityHash",
                    message = "Evidence envelopeIntegrityHash does not match canonical payload SHA-256"
                )
            }
        }

        if (errors.isNotEmpty()) {
            return ResearchEvidenceImportResult.Rejected(errors)
        }

        val warnings = mutableListOf<ResearchInterchangeIssue>()
        if (envelope.governanceDecision.studyClassification == StudyClassification.EXPLORATORY) {
            warnings += ResearchInterchangeIssue(
                errorCode = "EXPLORATORY_EVIDENCE_NON_CONFIRMATORY",
                fieldPath = "governanceDecision.studyClassification",
                message = "Evidence is EXPLORATORY only and must not be interpreted as independently confirmed.",
                severity = ResearchInterchangeSeverity.WARNING
            )
        }
        if (envelope.governanceDecision.governanceStatus == GovernanceStatus.CONFIRMED_FOR_HUMAN_REVIEW) {
            warnings += ResearchInterchangeIssue(
                errorCode = "CONFIRMED_FOR_HUMAN_REVIEW_NOT_DEPLOYMENT_APPROVAL",
                fieldPath = "governanceDecision.governanceStatus",
                message = "CONFIRMED_FOR_HUMAN_REVIEW requires explicit human review and does NOT authorize production deployment.",
                severity = ResearchInterchangeSeverity.WARNING
            )
        }
        if (envelope.scientificDecision.status == ExperimentDecisionStatus.INCONCLUSIVE ||
            envelope.governanceDecision.governanceStatus == GovernanceStatus.INCONCLUSIVE
        ) {
            warnings += ResearchInterchangeIssue(
                errorCode = "INCONCLUSIVE_EVIDENCE_PRESERVED",
                fieldPath = "scientificDecision.status",
                message = "Evidence is INCONCLUSIVE; insufficient sample or statistical power.",
                severity = ResearchInterchangeSeverity.WARNING
            )
        }
        if (envelope.scientificDecision.status == ExperimentDecisionStatus.FALSIFIED ||
            envelope.scientificDecision.status == ExperimentDecisionStatus.REJECTED ||
            envelope.governanceDecision.governanceStatus == GovernanceStatus.NOT_CONFIRMED
        ) {
            warnings += ResearchInterchangeIssue(
                errorCode = "NEGATIVE_OR_UNCONFIRMED_FINDING",
                fieldPath = "scientificDecision.status",
                message = "Negative or unconfirmed experimental finding preserved faithfully.",
                severity = ResearchInterchangeSeverity.WARNING
            )
        }

        val presentation = ImportedEvidencePresentation(
            interchangeVersion = envelope.interchangeVersion,
            experimentId = envelope.experimentId,
            executionId = envelope.executionId,
            scientificDecisionStatus = envelope.scientificDecision.status,
            scientificSummary = envelope.scientificDecision.summary,
            governanceStatus = envelope.governanceDecision.governanceStatus,
            governanceSummary = envelope.governanceDecision.summary,
            studyClassification = envelope.governanceDecision.studyClassification,
            datasetRole = envelope.governanceDecision.datasetRole,
            isExploratoryOnly = envelope.governanceDecision.studyClassification == StudyClassification.EXPLORATORY,
            isConfirmedForHumanReview = envelope.governanceDecision.governanceStatus == GovernanceStatus.CONFIRMED_FOR_HUMAN_REVIEW,
            isDeploymentApproved = false,
            requiresHumanApproval = envelope.governanceDecision.requiresHumanApproval,
            autoDeployPermitted = envelope.governanceDecision.autoDeployPermitted,
            aggregateResultsStatus = envelope.aggregateResults.status,
            absenceReason = envelope.aggregateResults.absenceReason,
            aggregateResults = envelope.aggregateResults,
            foldResults = envelope.foldResults.sortedBy { it.foldIndex },
            statisticalWarnings = envelope.statisticalWarnings,
            scientificLimitations = envelope.scientificLimitations,
            evaluatorLimitationNotice = envelope.governanceDecision.evaluatorLimitationNotice,
            methodologyVersions = envelope.methodologyVersions,
            scientificResultHash = envelope.scientificResultHash,
            sourceRecordIntegrityHash = envelope.exportIntegrityMetadata.sourceRecordIntegrityHash,
            envelopeIntegrityHash = envelope.exportIntegrityMetadata.envelopeIntegrityHash,
            datasetFingerprintSha256 = envelope.datasetFingerprintSha256,
            protectedHoldoutExcludedCount = envelope.aggregateResults.protectedHoldoutExcludedCount,
            compatibilityVerified = true,
            scientificValidationStatus = ContextualValidationStatus.NOT_PERFORMED,
            integrityNotice = envelope.exportIntegrityMetadata.authenticationGuarantee
        )

        return ResearchEvidenceImportResult.VerifiedReadOnly(
            envelope = envelope,
            presentation = presentation,
            warnings = warnings,
            compatibilityVerified = true,
            scientificValidationStatus = ContextualValidationStatus.NOT_PERFORMED
        )
    }

    private fun validateMethodologyCompatibility(
        actual: MethodologyCompatibility,
        errors: MutableList<ResearchInterchangeIssue>
    ) {
        fun requireMatch(
            fieldPath: String,
            actualValue: String,
            expectedValue: String,
            errorCode: String,
            label: String
        ) {
            if (actualValue.isBlank()) {
                errors += ResearchInterchangeIssue(
                    errorCode = "INVALID_METHODOLOGY_IDENTIFIER",
                    fieldPath = fieldPath,
                    message = "$label must be non-blank"
                )
            } else if (actualValue != expectedValue) {
                errors += ResearchInterchangeIssue(
                    errorCode = errorCode,
                    fieldPath = fieldPath,
                    message = "Incompatible $label '$actualValue'; expected '$expectedValue'"
                )
            }
        }

        requireMatch(
            "methodologyCompatibility.calculatorVersion",
            actual.calculatorVersion,
            expectedMethodology.calculatorVersion,
            "UNSUPPORTED_CALCULATOR_VERSION",
            "calculatorVersion"
        )
        requireMatch(
            "methodologyCompatibility.compilerVersion",
            actual.compilerVersion,
            expectedMethodology.compilerVersion,
            "UNSUPPORTED_COMPILER_VERSION",
            "compilerVersion"
        )
        requireMatch(
            "methodologyCompatibility.evaluatorId",
            actual.evaluatorId,
            expectedMethodology.evaluatorId,
            "UNSUPPORTED_EVALUATOR_METHODOLOGY",
            "evaluatorId"
        )
        requireMatch(
            "methodologyCompatibility.evaluatorMethodologyVersion",
            actual.evaluatorMethodologyVersion,
            expectedMethodology.evaluatorMethodologyVersion,
            "UNSUPPORTED_EVALUATOR_METHODOLOGY",
            "evaluatorMethodologyVersion"
        )
        requireMatch(
            "methodologyCompatibility.metricMethodologyVersion",
            actual.metricMethodologyVersion,
            expectedMethodology.metricMethodologyVersion,
            "UNSUPPORTED_METRIC_METHODOLOGY",
            "metricMethodologyVersion"
        )
        if (actual.datasetSchemaVersion != expectedMethodology.datasetSchemaVersion) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNSUPPORTED_DATASET_SCHEMA",
                fieldPath = "methodologyCompatibility.datasetSchemaVersion",
                message = "Incompatible datasetSchemaVersion '${actual.datasetSchemaVersion}'; expected '${expectedMethodology.datasetSchemaVersion}'"
            )
        }
        requireMatch(
            "methodologyCompatibility.walkForwardPolicyVersion",
            actual.walkForwardPolicyVersion,
            expectedMethodology.walkForwardPolicyVersion,
            "UNSUPPORTED_WALK_FORWARD_POLICY",
            "walkForwardPolicyVersion"
        )
        requireMatch(
            "methodologyCompatibility.governancePolicyVersion",
            actual.governancePolicyVersion,
            expectedMethodology.governancePolicyVersion,
            "UNSUPPORTED_GOVERNANCE_POLICY",
            "governancePolicyVersion"
        )
        if (actual.ledgerSchemaVersion != expectedMethodology.ledgerSchemaVersion) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNSUPPORTED_GOVERNANCE_POLICY",
                fieldPath = "methodologyCompatibility.ledgerSchemaVersion",
                message = "Incompatible ledgerSchemaVersion '${actual.ledgerSchemaVersion}'; expected '${expectedMethodology.ledgerSchemaVersion}'"
            )
        }
        requireMatch(
            "methodologyCompatibility.parameterRegistryId",
            actual.parameterRegistryId,
            expectedMethodology.parameterRegistryId,
            "UNSUPPORTED_PARAMETER_REGISTRY",
            "parameterRegistryId"
        )
        if (!sha256Regex.matches(actual.parameterRegistryFingerprintSha256) ||
            actual.parameterRegistryFingerprintSha256 != expectedMethodology.parameterRegistryFingerprintSha256
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNSUPPORTED_PARAMETER_REGISTRY",
                fieldPath = "methodologyCompatibility.parameterRegistryFingerprintSha256",
                message = "Incompatible parameterRegistryFingerprintSha256 '${actual.parameterRegistryFingerprintSha256}'"
            )
        }
    }

    private fun validateParameterRegistryCompatibility(
        actual: ParameterRegistryCompatibility,
        errors: MutableList<ResearchInterchangeIssue>
    ) {
        if (actual.registryId.isBlank() || actual.registryId != expectedRegistry.registryId) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNSUPPORTED_PARAMETER_REGISTRY",
                fieldPath = "parameterRegistryCompatibility.registryId",
                message = "Unsupported parameter registry '${actual.registryId}'; expected '${expectedRegistry.registryId}'"
            )
        }
        if (!sha256Regex.matches(actual.registryFingerprintSha256) ||
            actual.registryFingerprintSha256 != expectedRegistry.registryFingerprintSha256
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNSUPPORTED_PARAMETER_REGISTRY",
                fieldPath = "parameterRegistryCompatibility.registryFingerprintSha256",
                message = "Parameter registry fingerprint '${actual.registryFingerprintSha256}' does not match baseline registry"
            )
        }
        if (actual.parameterCount != expectedRegistry.parameterCount ||
            actual.experimentableParameterCount != expectedRegistry.experimentableParameterCount ||
            actual.protectedInvariantCount != expectedRegistry.protectedInvariantCount
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNSUPPORTED_PARAMETER_REGISTRY",
                fieldPath = "parameterRegistryCompatibility",
                message = "Parameter registry counts do not match baseline registry"
            )
        }
    }

    private fun validateEvidenceMethodology(
        mv: ResearchMethodologyVersions,
        errors: MutableList<ResearchInterchangeIssue>
    ) {
        if (mv.calculatorVersion.isBlank() ||
            mv.evaluatorId.isBlank() ||
            mv.evaluatorMethodologyVersion.isBlank() ||
            mv.metricMethodologyVersion.isBlank() ||
            mv.walkForwardPolicyVersion.isBlank() ||
            mv.governancePolicyVersion.isBlank() ||
            mv.compilerVersion.isBlank()
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "INVALID_METHODOLOGY_IDENTIFIER",
                fieldPath = "methodologyVersions",
                message = "Evidence methodologyVersions identifiers must be non-blank"
            )
        }
        if (mv.calculatorVersion != expectedMethodology.calculatorVersion) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNSUPPORTED_CALCULATOR_VERSION",
                fieldPath = "methodologyVersions.calculatorVersion",
                message = "Incompatible calculatorVersion '${mv.calculatorVersion}'; expected '${expectedMethodology.calculatorVersion}'"
            )
        }
        if (mv.datasetSchemaVersion != expectedMethodology.datasetSchemaVersion) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNSUPPORTED_DATASET_SCHEMA",
                fieldPath = "methodologyVersions.datasetSchemaVersion",
                message = "Incompatible datasetSchemaVersion '${mv.datasetSchemaVersion}'; expected '${expectedMethodology.datasetSchemaVersion}'"
            )
        }
        if (mv.governancePolicyVersion != expectedMethodology.governancePolicyVersion ||
            mv.ledgerSchemaVersion != expectedMethodology.ledgerSchemaVersion
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNSUPPORTED_GOVERNANCE_POLICY",
                fieldPath = "methodologyVersions.governancePolicyVersion",
                message = "Incompatible governancePolicyVersion '${mv.governancePolicyVersion}' / schema v${mv.ledgerSchemaVersion}"
            )
        }
        if (mv.metricMethodologyVersion != expectedMethodology.metricMethodologyVersion) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNSUPPORTED_METRIC_METHODOLOGY",
                fieldPath = "methodologyVersions.metricMethodologyVersion",
                message = "Incompatible metricMethodologyVersion '${mv.metricMethodologyVersion}'"
            )
        }
        if (mv.walkForwardPolicyVersion != expectedMethodology.walkForwardPolicyVersion) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNSUPPORTED_WALK_FORWARD_POLICY",
                fieldPath = "methodologyVersions.walkForwardPolicyVersion",
                message = "Incompatible walkForwardPolicyVersion '${mv.walkForwardPolicyVersion}'"
            )
        }
        if (mv.compilerVersion != expectedMethodology.compilerVersion) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNSUPPORTED_COMPILER_VERSION",
                fieldPath = "methodologyVersions.compilerVersion",
                message = "Incompatible compilerVersion '${mv.compilerVersion}'"
            )
        }
        if (mv.evaluatorId != expectedMethodology.evaluatorId ||
            mv.evaluatorMethodologyVersion !in ResearchInterchangeConstants.SUPPORTED_EVALUATOR_METHODOLOGIES
        ) {
            errors += ResearchInterchangeIssue(
                errorCode = "UNSUPPORTED_EVALUATOR_METHODOLOGY",
                fieldPath = "methodologyVersions.evaluatorMethodologyVersion",
                message = "Incompatible evaluator '${mv.evaluatorId}' / '${mv.evaluatorMethodologyVersion}'"
            )
        }
    }
}
