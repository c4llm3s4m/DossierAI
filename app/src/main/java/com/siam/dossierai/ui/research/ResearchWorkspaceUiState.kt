package com.siam.dossierai.ui.research

import com.siam.dossierai.research.interchange.ContextualValidationStatus
import com.siam.dossierai.research.interchange.ImportedEvidencePresentation
import com.siam.dossierai.research.interchange.ImportedProposalPresentation
import com.siam.dossierai.research.interchange.ResearchEnvelopeType
import com.siam.dossierai.research.interchange.ResearchInterchangeIssue

/**
 * Immutable UI state for the strictly read-only Research Workspace.
 *
 * Isolation & presentation-boundary invariants:
 * - Holds only validated [ImportedProposalPresentation] / [ImportedEvidencePresentation] projections
 *   (never raw envelopes or protected observation payloads).
 * - Completely isolated from `DossierUiState`.
 * - Not persisted to SQLite or shared mutable storage.
 */
sealed interface ResearchWorkspaceUiState {

    data object Empty : ResearchWorkspaceUiState

    data class Loading(
        val sourceLabel: String? = null
    ) : ResearchWorkspaceUiState

    data class ProposalLoaded(
        val presentation: ImportedProposalPresentation,
        val warnings: List<ResearchInterchangeIssue>,
        val compatibilityVerified: Boolean,
        val scientificValidationStatus: ContextualValidationStatus,
        val executable: Boolean,
        val sourceLabel: String? = null
    ) : ResearchWorkspaceUiState

    data class EvidenceLoaded(
        val presentation: ImportedEvidencePresentation,
        val warnings: List<ResearchInterchangeIssue>,
        val compatibilityVerified: Boolean,
        val scientificValidationStatus: ContextualValidationStatus,
        val sourceLabel: String? = null
    ) : ResearchWorkspaceUiState

    data class ImportRejected(
        val envelopeType: ResearchEnvelopeType?,
        val errors: List<ResearchInterchangeIssue>,
        val sourceLabel: String? = null
    ) : ResearchWorkspaceUiState
}
