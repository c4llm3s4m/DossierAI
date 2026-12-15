package com.siam.dossierai.research.interchange

enum class ResearchInterchangeSeverity {
    ERROR,
    WARNING
}

data class ResearchInterchangeIssue(
    val errorCode: String,
    val fieldPath: String,
    val message: String,
    val severity: ResearchInterchangeSeverity = ResearchInterchangeSeverity.ERROR
)

enum class ResearchEnvelopeType {
    EXPERIMENT_PROPOSAL,
    RESEARCH_EVIDENCE
}

enum class ProposalValidationStage {
    /**
     * Stage 1 (Transport + SHA-256 integrity + methodology/registry compatibility) passed.
     * Contextual scientific validation (StructuralValidator / ResearchPolicyValidator / lineage)
     * is NOT performed by DossierAI. Strictly non-executable and unapproved.
     */
    TRANSPORT_AND_COMPATIBILITY_VERIFIED_SCIENTIFIC_NOT_PERFORMED,
    REJECTED
}

enum class EvidenceValidationStage {
    VERIFIED_READ_ONLY,
    VERIFIED_WITH_WARNINGS,
    REJECTED
}

sealed interface ResearchProposalImportResult {
    val stage: ProposalValidationStage

    data class ImportedReadOnly(
        val envelope: ExperimentProposalEnvelope,
        val presentation: ImportedProposalPresentation,
        val warnings: List<ResearchInterchangeIssue> = emptyList(),
        val compatibilityVerified: Boolean = true,
        val scientificValidationStatus: ContextualValidationStatus = ContextualValidationStatus.NOT_PERFORMED,
        val executable: Boolean = false
    ) : ResearchProposalImportResult {
        override val stage: ProposalValidationStage
            get() = ProposalValidationStage.TRANSPORT_AND_COMPATIBILITY_VERIFIED_SCIENTIFIC_NOT_PERFORMED
    }

    data class Rejected(
        val errors: List<ResearchInterchangeIssue>
    ) : ResearchProposalImportResult {
        override val stage: ProposalValidationStage
            get() = ProposalValidationStage.REJECTED

        fun hasError(code: String): Boolean = errors.any { it.errorCode == code }
    }
}

sealed interface ResearchEvidenceImportResult {
    val stage: EvidenceValidationStage

    data class VerifiedReadOnly(
        val envelope: ResearchEvidenceEnvelope,
        val presentation: ImportedEvidencePresentation,
        val warnings: List<ResearchInterchangeIssue> = emptyList(),
        val compatibilityVerified: Boolean = true,
        val scientificValidationStatus: ContextualValidationStatus = ContextualValidationStatus.NOT_PERFORMED
    ) : ResearchEvidenceImportResult {
        override val stage: EvidenceValidationStage
            get() = if (warnings.isEmpty()) {
                EvidenceValidationStage.VERIFIED_READ_ONLY
            } else {
                EvidenceValidationStage.VERIFIED_WITH_WARNINGS
            }
    }

    data class Rejected(
        val errors: List<ResearchInterchangeIssue>
    ) : ResearchEvidenceImportResult {
        override val stage: EvidenceValidationStage
            get() = EvidenceValidationStage.REJECTED

        fun hasError(code: String): Boolean = errors.any { it.errorCode == code }
    }
}

sealed interface ResearchInterchangeImportResult {
    data class ProposalImported(
        val result: ResearchProposalImportResult.ImportedReadOnly
    ) : ResearchInterchangeImportResult

    data class EvidenceImported(
        val result: ResearchEvidenceImportResult.VerifiedReadOnly
    ) : ResearchInterchangeImportResult

    data class Rejected(
        val envelopeType: ResearchEnvelopeType?,
        val errors: List<ResearchInterchangeIssue>
    ) : ResearchInterchangeImportResult {
        fun hasError(code: String): Boolean = errors.any { it.errorCode == code }
    }
}
