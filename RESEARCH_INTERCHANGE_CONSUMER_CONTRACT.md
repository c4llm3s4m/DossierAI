# DossierAI — `research_interchange_v1` Consumer Contract & Compatibility Guide (Phase 3B-2)

> **Scope Notice:** This document specifies the read-only consumer contract and compatibility checks for future **Phase 3B-3+** integration with `PerpRadarAnalyzer`. No DossierAI Research Workspace UI, experiment submission flow, or LLM parsing integration is implemented in Phase 3B-2.

---

## 1. Authority & Trust Boundary

- **PerpRadarAnalyzer** (`com.siam.perpradarranalyzer` / `com.siam.perpradar.experiment`) is the **sole authority** for scientific evaluation, walk-forward execution, multiple-testing accounting, governance decisions, and durable ledger persistence.
- **DossierAI** (`com.siam.dossierai`) is a **read-only consumer / presentation & proposal-authoring workbench**:
  - **NEVER** compute, recalculate, or overwrite scientific metrics, bootstrap probabilities, multiple-testing p-values, or SHA-256 scientific hashes.
  - **NEVER** import or render raw `ResearchObservation`, training samples, validation samples, or protected holdout rows.
  - **NEVER** authorize experiment execution, override `GovernanceDecision`, or enable automatic deployment (`requiresHumanApproval = true`, `autoDeployPermitted = false`, `isDeploymentApproved = false`).
  - **NEVER** rely on LLM extraction (`EdgeLlmReportParser` / `LmStudioReportParser`) to rewrite, repair, or synthesize authoritative `research_interchange_v1` JSON envelopes.

---

## 2. Wire Contract Versions & Limits

| Parameter | Required Value / Limit |
| :--- | :--- |
| `interchangeVersion` | `"research_interchange_v1"` |
| `envelopeType` (Proposal) | `"EXPERIMENT_PROPOSAL"` |
| `envelopeType` (Evidence) | `"RESEARCH_EVIDENCE"` |
| Max Proposal Payload (UTF-8) | `1,048,576` bytes (`1 MiB`) |
| Max Evidence Payload (UTF-8) | `2,097,152` bytes (`2 MiB`) |
| Canonical Encoding | UTF-8 compact JSON, sorted object keys, `explicitNulls = true`, `-0.0 -> 0.0`, no `NaN`/`Infinity`, no duplicate keys |

---

## 3. Methodology & Registry Compatibility Matrix

Before accepting or displaying an envelope as compatible with `PerpRadarAnalyzer`, check all identifiers:

| Identifier | Expected Phase 3B-2 Baseline Value |
| :--- | :--- |
| `calculatorVersion` | `"2.1.0"` |
| `compilerVersion` | `"2.0.0"` |
| `evaluatorId` | `"rule_predicate_wf_evaluator"` |
| `evaluatorMethodologyVersion` | `"2.0.0-pure-wf"` (legacy `"rule_predicate_wf_v1"` accepted in evidence) |
| `metricMethodologyVersion` | `"metric_eval_v1.1"` |
| `datasetSchemaVersion` | `1` |
| `walkForwardPolicyVersion` | `"wf_policy_v1.1"` |
| `governancePolicyVersion` | `"gov_policy_v1.1"` |
| `ledgerSchemaVersion` | `2` |
| `parameterRegistryId` | `"perpradar_parameter_registry"` |
| `parameterRegistryFingerprintSha256` | Deterministic 64-char hex SHA-256 over canonical `ParameterRegistry.default().allParameters()` |

---

## 4. Envelope Contracts

### A. `ExperimentProposalEnvelope` (DossierAI -> PerpRadarAnalyzer)
- **Fields:** `interchangeVersion`, `envelopeType`, `specification` (`ExperimentSpecification`), `specificationHash`, `methodologyCompatibility`, `parameterRegistryCompatibility`, `displayMetadata?`, `envelopeIntegrityHash`.
- **Consumer Rules:**
  - `displayMetadata.isAuthoritative` MUST always be `false`.
  - Proposals are strictly **non-executable research requests**; DossierAI must clearly label imported/exported proposals as unexecuted and unapproved.
  - `specificationHash` and `envelopeIntegrityHash` are separate SHA-256 digests (`envelopeIntegrityHash` excludes itself from the hashed payload).

### B. `ResearchEvidenceEnvelope` (PerpRadarAnalyzer -> DossierAI)
- **Fields:** `interchangeVersion`, `envelopeType`, `experimentId`, `executionId`, `scientificResultHash`, `scientificDecision`, `governanceDecision`, `datasetFingerprintSha256`, `methodologyVersions`, `aggregateResults`, `foldResults`, `statisticalWarnings`, `scientificLimitations`, `exportIntegrityMetadata`.
- **Consumer Rendering Rules:**
  1. **Four Distinct Hashes:** Preserve and display separately when rendering provenance—never substitute `specificationHash`, `scientificResultHash`, `sourceRecordIntegrityHash`, and `envelopeIntegrityHash`. Note in UI/PDF that SHA-256 detects content modification (`SHA256_CONTENT_INTEGRITY_ONLY`) and does **not** authenticate sender identity.
  2. **Non-Evaluated / Rejected / Inconclusive Experiments:** When `aggregateResults.status == "NON_EVALUATED_ABSENT"`, render `absenceReason` explicitly. Never display zeroed or synthetic placeholder win-rates/returns.
  3. **Governance Distinction:** Render `governanceDecision.governanceStatus` (`EXPLORATORY`, `ELIGIBLE_FOR_CONFIRMATION`, `CONFIRMATION_PENDING`, `CONFIRMED_FOR_HUMAN_REVIEW`, `NOT_CONFIRMED`, `INCONCLUSIVE`, `GOVERNANCE_BLOCKED`) distinctly from `scientificDecision.status`. Never label `EXPLORATORY` or `ELIGIBLE_FOR_CONFIRMATION` as independently confirmed.
  4. **Mandatory Warnings & Limitations:** Always preserve and render `statisticalWarnings`, `scientificLimitations`, and `governanceDecision.evaluatorLimitationNotice`. Never suppress negative findings or `INCONCLUSIVE` states.
  5. **Protected Data Exclusion:** Confirm `exportIntegrityMetadata.protectedHoldoutObservationsExcluded == true` and `rawObservationsStripped == true`. Only fold-level `FoldMetricSummary` projections (`foldResults`) are present.
  6. **Strict Decoding:** Reject malformed JSON, duplicate object keys, unknown critical fields, `NaN`/`Infinity`, oversized payloads, or integrity hash mismatches fail-closed without exposing raw stack traces.
