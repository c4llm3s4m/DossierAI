package com.siam.dossierai.research.interchange

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * Phase 3B-3C Cross-Application Integration Verification (Consumer Side).
 *
 * Covers Sections 7, 8, 9 (Adversarial Matrix A-T), 10 (UTF-8 & payload boundaries),
 * and 12 (authority & security isolation) against genuine PerpRadarAnalyzer exports.
 */
class CrossApplicationVerificationTest {

    private val decoder = ResearchInterchangeDecoder()
    private val validator = ResearchInterchangeValidator()
    private val fileReader = ResearchInterchangeFileReader()

    private fun readFixture(name: String): String {
        val stream = javaClass.classLoader!!.getResourceAsStream("interchange/$name")
            ?: error("Missing golden fixture resource: interchange/$name")
        return stream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    }

    private fun parseRaw(rawJson: String): JsonObject =
        ResearchInterchangeCanonicalHasher.strictJson.parseToJsonElement(rawJson).jsonObject

    private fun resealProposal(envelope: ExperimentProposalEnvelope): ExperimentProposalEnvelope {
        val specHash = ResearchInterchangeCanonicalHasher.computeSpecificationHash(envelope.specification)
        val withSpec = envelope.copy(
            specification = envelope.specification.copy(specificationHash = specHash),
            specificationHash = specHash
        )
        val envHash = ResearchInterchangeCanonicalHasher.computeProposalIntegrityHash(withSpec)
        return withSpec.copy(envelopeIntegrityHash = envHash)
    }

    private fun resealEvidence(envelope: ResearchEvidenceEnvelope): ResearchEvidenceEnvelope {
        val envHash = ResearchInterchangeCanonicalHasher.computeEvidenceIntegrityHash(envelope)
        return envelope.copy(
            exportIntegrityMetadata = envelope.exportIntegrityMetadata.copy(envelopeIntegrityHash = envHash)
        )
    }

    private fun encodeProposal(envelope: ExperimentProposalEnvelope): String =
        ResearchInterchangeCanonicalHasher.strictJson.encodeToString(
            ExperimentProposalEnvelope.serializer(),
            envelope
        )

    private fun encodeEvidence(envelope: ResearchEvidenceEnvelope): String =
        ResearchInterchangeCanonicalHasher.strictJson.encodeToString(
            ResearchEvidenceEnvelope.serializer(),
            envelope
        )

    private fun assertExactDouble(expected: Double?, actual: Double?) {
        if (expected == null) {
            assertNull("Expected null Double but was $actual", actual)
        } else {
            assertNotNull("Expected non-null Double $expected but was null", actual)
            assertEquals(
                "Double bit-level mismatch: expected=$expected actual=$actual",
                0,
                java.lang.Double.compare(expected, actual!!)
            )
        }
    }

    private fun JsonObject.nullableDouble(key: String): Double? {
        val el = this[key] ?: return null
        if (el is JsonNull) return null
        return el.jsonPrimitive.double
    }

    private fun JsonObject.nullableString(key: String): String? {
        val el = this[key] ?: return null
        if (el is JsonNull) return null
        return el.jsonPrimitive.content
    }

    private fun assertRejectedWithCodeAndPath(
        result: ResearchInterchangeImportResult,
        expectedCode: String,
        expectedFieldPathContains: String? = null
    ): ResearchInterchangeImportResult.Rejected {
        assertTrue("Expected Rejected but got $result", result is ResearchInterchangeImportResult.Rejected)
        val rejected = result as ResearchInterchangeImportResult.Rejected
        assertTrue(
            "Expected errorCode '$expectedCode' in ${rejected.errors}",
            rejected.errors.any {
                it.errorCode == expectedCode &&
                    it.severity == ResearchInterchangeSeverity.ERROR &&
                    (expectedFieldPathContains == null || it.fieldPath.contains(expectedFieldPathContains))
            }
        )
        rejected.errors.forEach { issue ->
            assertFalse("Error message leaked exception class: ${issue.message}", issue.message.contains("Exception"))
            assertFalse("Error message leaked stack trace: ${issue.message}", issue.message.contains("\tat "))
        }
        return rejected
    }

    // -------------------------------------------------------------------------
    // Section 7: Full Cross-Application Field Fidelity
    // -------------------------------------------------------------------------

    @Test
    fun t01_proposalFullFieldFidelityAgainstRawProducerJson() {
        val rawJson = readFixture("proposal_valid.json")
        val raw = parseRaw(rawJson)
        val rawSpec = raw["specification"]!!.jsonObject
        val rawScope = rawSpec["populationScope"]!!.jsonObject
        val rawMethod = raw["methodologyCompatibility"]!!.jsonObject
        val rawReg = raw["parameterRegistryCompatibility"]!!.jsonObject
        val rawMeta = raw["displayMetadata"]!!.jsonObject

        val result = validator.import(rawJson)
        assertTrue(result is ResearchInterchangeImportResult.ProposalImported)
        val imported = (result as ResearchInterchangeImportResult.ProposalImported).result
        val p = imported.presentation

        assertEquals(raw["interchangeVersion"]!!.jsonPrimitive.content, p.interchangeVersion)
        assertEquals(rawSpec["experimentId"]!!.jsonPrimitive.content, p.experimentId)
        assertEquals(rawSpec["experimentFamilyId"]!!.jsonPrimitive.content, p.experimentFamilyId)
        assertEquals(rawSpec.nullableString("parentExperimentId"), p.parentExperimentId)
        assertEquals(ExperimentKind.valueOf(rawSpec["kind"]!!.jsonPrimitive.content), p.kind)
        assertEquals(rawSpec["hypothesis"]!!.jsonPrimitive.content, p.hypothesis)

        assertEquals(rawScope["side"]!!.jsonPrimitive.content, p.populationScope.side)
        assertEquals(
            rawScope["tags"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet(),
            p.populationScope.tags
        )
        assertEquals(
            rawScope["symbols"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet(),
            p.populationScope.symbols
        )
        assertEquals(
            rawScope["timeframes"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet(),
            p.populationScope.timeframes
        )
        assertEquals(rawScope["minObservationsN"]!!.jsonPrimitive.int, p.populationScope.minObservationsN)
        assertEquals(rawScope["minEffectiveN"]!!.jsonPrimitive.int, p.populationScope.minEffectiveN)

        assertEquals(rawSpec["mutations"]!!.jsonArray.size, p.mutationsCount)
        assertEquals(raw["specificationHash"]!!.jsonPrimitive.content, p.specificationHash)
        assertEquals(raw["envelopeIntegrityHash"]!!.jsonPrimitive.content, p.envelopeIntegrityHash)

        // Methodology compatibility (all 11 identifiers)
        assertEquals(rawMethod["calculatorVersion"]!!.jsonPrimitive.content, p.methodologyCompatibility.calculatorVersion)
        assertEquals(rawMethod["compilerVersion"]!!.jsonPrimitive.content, p.methodologyCompatibility.compilerVersion)
        assertEquals(rawMethod["evaluatorId"]!!.jsonPrimitive.content, p.methodologyCompatibility.evaluatorId)
        assertEquals(rawMethod["evaluatorMethodologyVersion"]!!.jsonPrimitive.content, p.methodologyCompatibility.evaluatorMethodologyVersion)
        assertEquals(rawMethod["metricMethodologyVersion"]!!.jsonPrimitive.content, p.methodologyCompatibility.metricMethodologyVersion)
        assertEquals(rawMethod["datasetSchemaVersion"]!!.jsonPrimitive.int, p.methodologyCompatibility.datasetSchemaVersion)
        assertEquals(rawMethod["walkForwardPolicyVersion"]!!.jsonPrimitive.content, p.methodologyCompatibility.walkForwardPolicyVersion)
        assertEquals(rawMethod["governancePolicyVersion"]!!.jsonPrimitive.content, p.methodologyCompatibility.governancePolicyVersion)
        assertEquals(rawMethod["ledgerSchemaVersion"]!!.jsonPrimitive.int, p.methodologyCompatibility.ledgerSchemaVersion)
        assertEquals(rawMethod["parameterRegistryId"]!!.jsonPrimitive.content, p.methodologyCompatibility.parameterRegistryId)
        assertEquals(
            rawMethod["parameterRegistryFingerprintSha256"]!!.jsonPrimitive.content,
            p.methodologyCompatibility.parameterRegistryFingerprintSha256
        )

        // Parameter registry compatibility (all 5 fields)
        assertEquals(rawReg["registryId"]!!.jsonPrimitive.content, p.parameterRegistryCompatibility.registryId)
        assertEquals(rawReg["registryFingerprintSha256"]!!.jsonPrimitive.content, p.parameterRegistryCompatibility.registryFingerprintSha256)
        assertEquals(rawReg["parameterCount"]!!.jsonPrimitive.int, p.parameterRegistryCompatibility.parameterCount)
        assertEquals(rawReg["experimentableParameterCount"]!!.jsonPrimitive.int, p.parameterRegistryCompatibility.experimentableParameterCount)
        assertEquals(rawReg["protectedInvariantCount"]!!.jsonPrimitive.int, p.parameterRegistryCompatibility.protectedInvariantCount)

        // Non-authoritative display metadata + safety flags
        assertEquals(rawMeta.nullableString("title"), p.title)
        assertEquals(rawMeta.nullableString("authorNote"), p.authorNote)
        assertEquals(rawMeta.nullableString("sourceApp"), p.sourceApp)
        assertTrue(p.requiresHumanApproval)
        assertFalse(p.isExecutable)
        assertFalse(imported.executable)
        assertFalse(p.isApproved)
        assertFalse(p.autoDeployPermitted)
        assertTrue(p.compatibilityVerified)
        assertEquals(ContextualValidationStatus.NOT_PERFORMED, p.scientificValidationStatus)

        // Also verify non-null parentExperimentId survival
        val withParent = resealProposal(
            imported.envelope.copy(
                specification = imported.envelope.specification.copy(parentExperimentId = "exp_parent_001")
            )
        )
        val parentRes = validator.import(encodeProposal(withParent)) as ResearchInterchangeImportResult.ProposalImported
        assertEquals("exp_parent_001", parentRes.result.presentation.parentExperimentId)
    }

    @Test
    fun t02_evidenceFullFieldFidelityForAllGoldenFixtures() {
        val fixtures = listOf(
            "evidence_evaluated.json",
            "evidence_negative.json",
            "evidence_inconclusive.json",
            "evidence_non_evaluated_absent.json"
        )

        for (fixtureName in fixtures) {
            val rawJson = readFixture(fixtureName)
            val raw = parseRaw(rawJson)
            val rawSci = raw["scientificDecision"]!!.jsonObject
            val rawGov = raw["governanceDecision"]!!.jsonObject
            val rawAgg = raw["aggregateResults"]!!.jsonObject
            val rawFolds = raw["foldResults"]!!.jsonArray
            val rawMv = raw["methodologyVersions"]!!.jsonObject
            val rawExport = raw["exportIntegrityMetadata"]!!.jsonObject

            val res = validator.import(rawJson)
            assertTrue("Expected EvidenceImported for $fixtureName", res is ResearchInterchangeImportResult.EvidenceImported)
            val p = (res as ResearchInterchangeImportResult.EvidenceImported).result.presentation

            assertEquals(raw["interchangeVersion"]!!.jsonPrimitive.content, p.interchangeVersion)
            assertEquals(raw["experimentId"]!!.jsonPrimitive.content, p.experimentId)
            assertEquals(raw["executionId"]!!.jsonPrimitive.content, p.executionId)
            assertEquals(raw["scientificResultHash"]!!.jsonPrimitive.content, p.scientificResultHash)
            assertEquals(rawExport["sourceRecordIntegrityHash"]!!.jsonPrimitive.content, p.sourceRecordIntegrityHash)
            assertEquals(rawExport["envelopeIntegrityHash"]!!.jsonPrimitive.content, p.envelopeIntegrityHash)
            assertEquals(raw["datasetFingerprintSha256"]!!.jsonPrimitive.content, p.datasetFingerprintSha256)

            assertEquals(AggregateResultsStatus.valueOf(rawAgg["status"]!!.jsonPrimitive.content), p.aggregateResultsStatus)
            assertEquals(rawAgg.nullableString("absenceReason"), p.absenceReason)
            assertEquals(ExperimentDecisionStatus.valueOf(rawSci["status"]!!.jsonPrimitive.content), p.scientificDecisionStatus)
            assertEquals(rawSci["summary"]!!.jsonPrimitive.content, p.scientificSummary)
            assertEquals(GovernanceStatus.valueOf(rawGov["governanceStatus"]!!.jsonPrimitive.content), p.governanceStatus)
            assertEquals(rawGov["summary"]!!.jsonPrimitive.content, p.governanceSummary)
            assertEquals(StudyClassification.valueOf(rawGov["studyClassification"]!!.jsonPrimitive.content), p.studyClassification)
            assertEquals(DatasetRole.valueOf(rawGov["datasetRole"]!!.jsonPrimitive.content), p.datasetRole)

            assertEquals(rawGov["requiresHumanApproval"]!!.jsonPrimitive.boolean, p.requiresHumanApproval)
            assertEquals(rawGov["autoDeployPermitted"]!!.jsonPrimitive.boolean, p.autoDeployPermitted)
            assertEquals(rawGov["isDeploymentApproved"]!!.jsonPrimitive.boolean, p.isDeploymentApproved)
            assertEquals(rawAgg["protectedHoldoutExcludedCount"]!!.jsonPrimitive.int, p.protectedHoldoutExcludedCount)

            assertEquals(
                raw["statisticalWarnings"]!!.jsonArray.map { it.jsonPrimitive.content },
                p.statisticalWarnings
            )
            assertEquals(
                raw["scientificLimitations"]!!.jsonArray.map { it.jsonPrimitive.content },
                p.scientificLimitations
            )
            assertEquals(rawGov["evaluatorLimitationNotice"]!!.jsonPrimitive.content, p.evaluatorLimitationNotice)

            // Methodology versions (all 10 fields)
            assertEquals(rawMv["calculatorVersion"]!!.jsonPrimitive.content, p.methodologyVersions.calculatorVersion)
            assertEquals(rawMv["evaluatorId"]!!.jsonPrimitive.content, p.methodologyVersions.evaluatorId)
            assertEquals(rawMv["evaluatorMethodologyVersion"]!!.jsonPrimitive.content, p.methodologyVersions.evaluatorMethodologyVersion)
            assertEquals(rawMv["metricMethodologyVersion"]!!.jsonPrimitive.content, p.methodologyVersions.metricMethodologyVersion)
            assertEquals(rawMv["datasetSchemaVersion"]!!.jsonPrimitive.int, p.methodologyVersions.datasetSchemaVersion)
            assertEquals(rawMv["featureMethodologyVersion"]!!.jsonPrimitive.content, p.methodologyVersions.featureMethodologyVersion)
            assertEquals(rawMv["walkForwardPolicyVersion"]!!.jsonPrimitive.content, p.methodologyVersions.walkForwardPolicyVersion)
            assertEquals(rawMv["governancePolicyVersion"]!!.jsonPrimitive.content, p.methodologyVersions.governancePolicyVersion)
            assertEquals(rawMv["compilerVersion"]!!.jsonPrimitive.content, p.methodologyVersions.compilerVersion)
            assertEquals(rawMv["ledgerSchemaVersion"]!!.jsonPrimitive.int, p.methodologyVersions.ledgerSchemaVersion)

            if (p.aggregateResultsStatus == AggregateResultsStatus.EVALUATED) {
                verifyArmExact(rawAgg["incumbent"]!!.jsonObject, p.aggregateResults.incumbent!!)
                verifyArmExact(rawAgg["candidate"]!!.jsonObject, p.aggregateResults.candidate!!)
                verifyComparisonExact(rawAgg["comparison"]!!.jsonObject, p.aggregateResults.comparison!!)
                assertEquals(rawAgg.nullableString("evaluationScientificHash"), p.aggregateResults.evaluationScientificHash)
            } else {
                assertNull(p.aggregateResults.incumbent)
                assertNull(p.aggregateResults.candidate)
                assertNull(p.aggregateResults.comparison)
            }

            assertEquals(rawFolds.size, p.foldResults.size)
            rawFolds.forEachIndexed { idx, foldEl ->
                val rawFold = foldEl.jsonObject
                val fold = p.foldResults[idx]
                assertEquals(rawFold["foldIndex"]!!.jsonPrimitive.int, fold.foldIndex)
                assertEquals(rawFold["validationStartMs"]!!.jsonPrimitive.long, fold.validationStartMs)
                assertEquals(rawFold["validationEndMs"]!!.jsonPrimitive.long, fold.validationEndMs)
                assertEquals(rawFold["evaluatedObservationCount"]!!.jsonPrimitive.int, fold.evaluatedObservationCount)
                verifyFoldArmExact(rawFold["incumbentSummary"]!!.jsonObject, fold.incumbentSummary)
                verifyFoldArmExact(rawFold["candidateSummary"]!!.jsonObject, fold.candidateSummary)
            }
        }
    }

    private fun verifyArmExact(raw: JsonObject, arm: AggregateArmMetrics) {
        assertEquals(EvaluationArm.valueOf(raw["arm"]!!.jsonPrimitive.content), arm.arm)
        assertEquals(raw["totalMatchedN"]!!.jsonPrimitive.int, arm.totalMatchedN)
        assertEquals(raw["totalEffectiveN"]!!.jsonPrimitive.int, arm.totalEffectiveN)
        assertEquals(raw["totalWins"]!!.jsonPrimitive.int, arm.totalWins)
        assertExactDouble(raw.nullableDouble("winRatePct"), arm.winRatePct)
        assertExactDouble(raw.nullableDouble("meanReturnPct"), arm.meanReturnPct)
        assertExactDouble(raw.nullableDouble("winsorizedMeanPct"), arm.winsorizedMeanPct)
        assertExactDouble(raw.nullableDouble("expectancyPct"), arm.expectancyPct)
        assertExactDouble(raw.nullableDouble("profitFactor"), arm.profitFactor)
        assertExactDouble(raw.nullableDouble("maxDrawdownPct"), arm.maxDrawdownPct)
        assertExactDouble(raw.nullableDouble("probMeanGtZero"), arm.probMeanGtZero)
    }

    private fun verifyComparisonExact(raw: JsonObject, comp: IncumbentCandidateComparison) {
        assertEquals(ObjectiveMetric.valueOf(raw["primaryMetric"]!!.jsonPrimitive.content), comp.primaryMetric)
        assertEquals(OptimizationDirection.valueOf(raw["direction"]!!.jsonPrimitive.content), comp.direction)
        assertExactDouble(raw.nullableDouble("incumbentPrimaryValue"), comp.incumbentPrimaryValue)
        assertExactDouble(raw.nullableDouble("candidatePrimaryValue"), comp.candidatePrimaryValue)
        assertExactDouble(raw.nullableDouble("signedImprovement"), comp.signedImprovement)
        assertEquals(raw["meetsMinImprovementThreshold"]!!.jsonPrimitive.boolean, comp.meetsMinImprovementThreshold)
        assertExactDouble(raw.nullableDouble("deltaWinRatePct"), comp.deltaWinRatePct)
        assertExactDouble(raw.nullableDouble("deltaMeanReturnPct"), comp.deltaMeanReturnPct)
        assertExactDouble(raw.nullableDouble("deltaExpectancyPct"), comp.deltaExpectancyPct)
        assertExactDouble(raw.nullableDouble("deltaMaxDrawdownPct"), comp.deltaMaxDrawdownPct)
        assertEquals(raw["totalFolds"]!!.jsonPrimitive.int, comp.totalFolds)
        assertEquals(raw["candidatePositiveFolds"]!!.jsonPrimitive.int, comp.candidatePositiveFolds)
        assertEquals(raw["candidateOutperformedFolds"]!!.jsonPrimitive.int, comp.candidateOutperformedFolds)
        assertEquals(raw["hasContradictoryFolds"]!!.jsonPrimitive.boolean, comp.hasContradictoryFolds)
        assertEquals(raw["hasCrossFoldDeterioration"]!!.jsonPrimitive.boolean, comp.hasCrossFoldDeterioration)
        assertEquals(raw["foldConsistencyPassed"]!!.jsonPrimitive.boolean, comp.foldConsistencyPassed)
        assertEquals(raw["isZeroMutationEvidenceValidation"]!!.jsonPrimitive.boolean, comp.isZeroMutationEvidenceValidation)
    }

    private fun verifyFoldArmExact(raw: JsonObject, summary: FoldMetricSummary) {
        assertEquals(raw["foldIndex"]!!.jsonPrimitive.int, summary.foldIndex)
        assertEquals(EvaluationArm.valueOf(raw["arm"]!!.jsonPrimitive.content), summary.arm)
        assertEquals(raw["evaluatedInputCount"]!!.jsonPrimitive.int, summary.evaluatedInputCount)
        assertEquals(raw["matchedN"]!!.jsonPrimitive.int, summary.matchedN)
        assertEquals(raw["effectiveN"]!!.jsonPrimitive.int, summary.effectiveN)
        assertEquals(raw["wins"]!!.jsonPrimitive.int, summary.wins)
        assertExactDouble(raw.nullableDouble("winRatePct"), summary.winRatePct)
        assertExactDouble(raw.nullableDouble("meanReturnPct"), summary.meanReturnPct)
        assertExactDouble(raw.nullableDouble("winsorizedMeanPct"), summary.winsorizedMeanPct)
        assertExactDouble(raw.nullableDouble("expectancyPct"), summary.expectancyPct)
        assertExactDouble(raw.nullableDouble("profitFactor"), summary.profitFactor)
        assertExactDouble(raw.nullableDouble("maxDrawdownPct"), summary.maxDrawdownPct)
        assertExactDouble(raw.nullableDouble("probMeanGtZero"), summary.probMeanGtZero)
        assertEquals(raw["hasSufficientSampleForFold"]!!.jsonPrimitive.boolean, summary.hasSufficientSampleForFold)
    }

    // -------------------------------------------------------------------------
    // Section 8: Fold and Status Invariants
    // -------------------------------------------------------------------------

    @Test
    fun t03_foldOrderNegativeDeterioratingFoldsAndNullableMetricsPreserved() {
        val base = (validator.importEvidence(readFixture("evidence_evaluated.json")) as ResearchEvidenceImportResult.VerifiedReadOnly).envelope
        val fold0 = base.foldResults[0]
        val deterioratingFold1 = base.foldResults[1].copy(
            foldIndex = 1,
            incumbentSummary = base.foldResults[1].incumbentSummary.copy(
                meanReturnPct = 1.25,
                hasSufficientSampleForFold = true
            ),
            candidateSummary = base.foldResults[1].candidateSummary.copy(
                matchedN = 0,
                effectiveN = 0,
                wins = 0,
                winRatePct = null,
                meanReturnPct = -3.75,
                winsorizedMeanPct = null,
                expectancyPct = null,
                profitFactor = null,
                maxDrawdownPct = null,
                probMeanGtZero = null,
                hasSufficientSampleForFold = false
            )
        )
        val mutated = resealEvidence(
            base.copy(
                aggregateResults = base.aggregateResults.copy(
                    candidate = base.aggregateResults.candidate!!.copy(profitFactor = null, probMeanGtZero = null),
                    comparison = base.aggregateResults.comparison!!.copy(
                        hasContradictoryFolds = true,
                        hasCrossFoldDeterioration = true,
                        foldConsistencyPassed = false
                    )
                ),
                foldResults = listOf(fold0, deterioratingFold1)
            )
        )

        val res = validator.import(encodeEvidence(mutated))
        assertTrue(res is ResearchInterchangeImportResult.EvidenceImported)
        val p = (res as ResearchInterchangeImportResult.EvidenceImported).result.presentation

        assertEquals(listOf(0, 1), p.foldResults.map { it.foldIndex })
        assertTrue(p.foldResults[1].candidateSummary.meanReturnPct!! < 0.0)
        assertExactDouble(-3.75, p.foldResults[1].candidateSummary.meanReturnPct)
        assertFalse(p.foldResults[1].candidateSummary.hasSufficientSampleForFold)
        assertTrue(p.foldResults[1].incumbentSummary.hasSufficientSampleForFold)
        assertNull(p.foldResults[1].candidateSummary.winRatePct)
        assertNull(p.foldResults[1].candidateSummary.profitFactor)
        assertNull(p.foldResults[1].candidateSummary.probMeanGtZero)
        assertNull(p.aggregateResults.candidate!!.profitFactor)
        assertNull(p.aggregateResults.candidate!!.probMeanGtZero)
        assertTrue(p.aggregateResults.comparison!!.hasContradictoryFolds)
        assertTrue(p.aggregateResults.comparison!!.hasCrossFoldDeterioration)
        assertFalse(p.aggregateResults.comparison!!.foldConsistencyPassed)
    }

    @Test
    fun t04_allScientificAndGovernanceStatusesPreservedWithoutInference() {
        val baseEval = (validator.importEvidence(readFixture("evidence_evaluated.json")) as ResearchEvidenceImportResult.VerifiedReadOnly).envelope
        val baseNonEval = (validator.importEvidence(readFixture("evidence_non_evaluated_absent.json")) as ResearchEvidenceImportResult.VerifiedReadOnly).envelope

        // EVALUATED: ACCEPTED_FOR_REVIEW paired independently with EXPLORATORY, ELIGIBLE_FOR_CONFIRMATION, CONFIRMATION_PENDING, CONFIRMED_FOR_HUMAN_REVIEW, NOT_CONFIRMED
        val acceptedGovCombinations = listOf(
            StudyClassification.EXPLORATORY to GovernanceStatus.EXPLORATORY,
            StudyClassification.EXPLORATORY to GovernanceStatus.ELIGIBLE_FOR_CONFIRMATION,
            StudyClassification.CONFIRMATORY to GovernanceStatus.CONFIRMATION_PENDING,
            StudyClassification.CONFIRMATORY to GovernanceStatus.CONFIRMED_FOR_HUMAN_REVIEW,
            StudyClassification.CONFIRMATORY to GovernanceStatus.NOT_CONFIRMED
        )
        for ((studyClass, govStatus) in acceptedGovCombinations) {
            val env = resealEvidence(
                baseEval.copy(
                    scientificDecision = baseEval.scientificDecision.copy(status = ExperimentDecisionStatus.ACCEPTED_FOR_REVIEW),
                    governanceDecision = baseEval.governanceDecision.copy(
                        studyClassification = studyClass,
                        datasetRole = if (studyClass == StudyClassification.CONFIRMATORY) DatasetRole.INDEPENDENT_CONFIRMATION else DatasetRole.DEVELOPMENT_WALK_FORWARD,
                        scientificDecisionStatus = ExperimentDecisionStatus.ACCEPTED_FOR_REVIEW,
                        governanceStatus = govStatus
                    )
                )
            )
            val res = validator.import(encodeEvidence(env)) as ResearchInterchangeImportResult.EvidenceImported
            assertEquals(ExperimentDecisionStatus.ACCEPTED_FOR_REVIEW, res.result.presentation.scientificDecisionStatus)
            assertEquals(govStatus, res.result.presentation.governanceStatus)
            assertFalse(res.result.presentation.isDeploymentApproved)
            assertFalse(res.result.presentation.autoDeployPermitted)
        }

        // EVALUATED: REJECTED + NOT_CONFIRMED, FALSIFIED + NOT_CONFIRMED, INCONCLUSIVE + INCONCLUSIVE
        val evalTerminalPairs = listOf(
            ExperimentDecisionStatus.REJECTED to GovernanceStatus.NOT_CONFIRMED,
            ExperimentDecisionStatus.FALSIFIED to GovernanceStatus.NOT_CONFIRMED,
            ExperimentDecisionStatus.INCONCLUSIVE to GovernanceStatus.INCONCLUSIVE
        )
        for ((sciStatus, govStatus) in evalTerminalPairs) {
            val env = resealEvidence(
                baseEval.copy(
                    scientificDecision = baseEval.scientificDecision.copy(status = sciStatus),
                    governanceDecision = baseEval.governanceDecision.copy(
                        scientificDecisionStatus = sciStatus,
                        governanceStatus = govStatus
                    )
                )
            )
            val res = validator.import(encodeEvidence(env)) as ResearchInterchangeImportResult.EvidenceImported
            assertEquals(AggregateResultsStatus.EVALUATED, res.result.presentation.aggregateResultsStatus)
            assertEquals(sciStatus, res.result.presentation.scientificDecisionStatus)
            assertEquals(govStatus, res.result.presentation.governanceStatus)
        }

        // NON_EVALUATED_ABSENT: INVALID + GOVERNANCE_BLOCKED, EXECUTION_FAILED + GOVERNANCE_BLOCKED, INCONCLUSIVE + EXPLORATORY
        val nonEvalPairs = listOf(
            ExperimentDecisionStatus.INVALID to GovernanceStatus.GOVERNANCE_BLOCKED,
            ExperimentDecisionStatus.EXECUTION_FAILED to GovernanceStatus.GOVERNANCE_BLOCKED,
            ExperimentDecisionStatus.INCONCLUSIVE to GovernanceStatus.EXPLORATORY
        )
        for ((sciStatus, govStatus) in nonEvalPairs) {
            val env = resealEvidence(
                baseNonEval.copy(
                    scientificDecision = baseNonEval.scientificDecision.copy(status = sciStatus),
                    governanceDecision = baseNonEval.governanceDecision.copy(
                        scientificDecisionStatus = sciStatus,
                        governanceStatus = govStatus
                    )
                )
            )
            val res = validator.import(encodeEvidence(env)) as ResearchInterchangeImportResult.EvidenceImported
            val p = res.result.presentation
            assertEquals(AggregateResultsStatus.NON_EVALUATED_ABSENT, p.aggregateResultsStatus)
            assertEquals(sciStatus, p.scientificDecisionStatus)
            assertEquals(govStatus, p.governanceStatus)
            assertTrue(!p.absenceReason.isNullOrBlank())
            assertNull(p.aggregateResults.incumbent)
            assertNull(p.aggregateResults.candidate)
            assertNull(p.aggregateResults.comparison)
            assertTrue(p.foldResults.isEmpty())
        }
    }

    // -------------------------------------------------------------------------
    // Section 9: Complete Adversarial Test Matrix (A through T)
    // -------------------------------------------------------------------------

    @Test
    fun t05_adversarialTestMatrixCasesAtoT() {
        val propRaw = readFixture("proposal_valid.json")
        val evRaw = readFixture("evidence_evaluated.json")
        val nonEvalRaw = readFixture("evidence_non_evaluated_absent.json")
        val propBase = (validator.importProposal(propRaw) as ResearchProposalImportResult.ImportedReadOnly).envelope
        val evBase = (validator.importEvidence(evRaw) as ResearchEvidenceImportResult.VerifiedReadOnly).envelope
        val nonEvalBase = (validator.importEvidence(nonEvalRaw) as ResearchEvidenceImportResult.VerifiedReadOnly).envelope

        // A. Tampered specification hash (deliberately retain original envelopeIntegrityHash)
        val flippedSpecHash = propBase.specificationHash.replaceFirst(
            propBase.specificationHash.first(),
            if (propBase.specificationHash.first() == '0') '1' else '0'
        )
        val caseA = propBase.copy(
            specification = propBase.specification.copy(specificationHash = flippedSpecHash),
            specificationHash = flippedSpecHash
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeProposal(caseA)),
            "INVALID_SPECIFICATION_HASH",
            "specificationHash"
        )

        // B. Tampered envelope integrity hash (retaining original body)
        val flippedPropEnvHash = propBase.envelopeIntegrityHash.replaceFirst(
            propBase.envelopeIntegrityHash.first(),
            if (propBase.envelopeIntegrityHash.first() == 'a') 'b' else 'a'
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeProposal(propBase.copy(envelopeIntegrityHash = flippedPropEnvHash))),
            "INVALID_ENVELOPE_INTEGRITY_HASH",
            "envelopeIntegrityHash"
        )
        val flippedEvEnvHash = evBase.exportIntegrityMetadata.envelopeIntegrityHash.replaceFirst(
            evBase.exportIntegrityMetadata.envelopeIntegrityHash.first(),
            if (evBase.exportIntegrityMetadata.envelopeIntegrityHash.first() == 'a') 'b' else 'a'
        )
        assertRejectedWithCodeAndPath(
            validator.import(
                encodeEvidence(
                    evBase.copy(
                        exportIntegrityMetadata = evBase.exportIntegrityMetadata.copy(envelopeIntegrityHash = flippedEvEnvHash)
                    )
                )
            ),
            "INVALID_ENVELOPE_INTEGRITY_HASH",
            "exportIntegrityMetadata.envelopeIntegrityHash"
        )

        // C. Unsupported interchange version
        assertRejectedWithCodeAndPath(
            validator.import(propRaw.replace(""""research_interchange_v1"""", """"research_interchange_v2"""")),
            "UNSUPPORTED_INTERCHANGE_VERSION",
            "interchangeVersion"
        )

        // D. Unsupported calculator version (valid recomputed envelope hash)
        val caseD = resealProposal(
            propBase.copy(methodologyCompatibility = propBase.methodologyCompatibility.copy(calculatorVersion = "9.9.9"))
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeProposal(caseD)),
            "UNSUPPORTED_CALCULATOR_VERSION",
            "calculatorVersion"
        )
        val caseDEv = resealEvidence(
            evBase.copy(methodologyVersions = evBase.methodologyVersions.copy(calculatorVersion = "9.9.9"))
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeEvidence(caseDEv)),
            "UNSUPPORTED_CALCULATOR_VERSION",
            "calculatorVersion"
        )

        // E. Unsupported governance policy (valid recomputed envelope hash)
        val caseE = resealProposal(
            propBase.copy(methodologyCompatibility = propBase.methodologyCompatibility.copy(governancePolicyVersion = "gov_policy_v99"))
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeProposal(caseE)),
            "UNSUPPORTED_GOVERNANCE_POLICY",
            "governancePolicyVersion"
        )
        val caseEEv = resealEvidence(
            evBase.copy(methodologyVersions = evBase.methodologyVersions.copy(governancePolicyVersion = "gov_policy_v99"))
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeEvidence(caseEEv)),
            "UNSUPPORTED_GOVERNANCE_POLICY",
            "governancePolicyVersion"
        )

        // F. Parameter registry mismatch (valid recomputed envelope hash)
        val caseF = resealProposal(
            propBase.copy(
                parameterRegistryCompatibility = propBase.parameterRegistryCompatibility.copy(
                    registryFingerprintSha256 = "0".repeat(64)
                )
            )
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeProposal(caseF)),
            "UNSUPPORTED_PARAMETER_REGISTRY",
            "registryFingerprintSha256"
        )

        // G. Duplicate JSON keys
        assertRejectedWithCodeAndPath(
            validator.import(
                propRaw.replace(""""side":"SHORT"""", """"side":"SHORT","side":"LONG"""")
            ),
            "DUPLICATE_JSON_KEY",
            "$.specification.populationScope.side"
        )

        // H. Unknown critical JSON fields
        assertRejectedWithCodeAndPath(
            validator.import("""{"unexpectedCriticalControl":true,""" + propRaw.removePrefix("{")),
            "UNKNOWN_CRITICAL_FIELD",
            "unexpectedCriticalControl"
        )

        // I. Missing mandatory fields
        assertRejectedWithCodeAndPath(
            validator.import(evRaw.replace(""""executionId":"exec_golden_evaluated",""", "")),
            "MISSING_MANDATORY_FIELD",
            "executionId"
        )

        // J. Oversized proposal payload (> 1,048,576 UTF-8 bytes)
        val padPropLen = ResearchInterchangeConstants.MAX_PROPOSAL_UTF8_BYTES + 256
        val caseJ = resealProposal(
            propBase.copy(specification = propBase.specification.copy(hypothesis = "h".repeat(padPropLen)))
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeProposal(caseJ)),
            "PAYLOAD_TOO_LARGE",
            "$"
        )

        // K. Oversized evidence payload (> 2,097,152 UTF-8 bytes)
        val padEvLen = ResearchInterchangeConstants.MAX_EVIDENCE_UTF8_BYTES + 256
        val caseK = resealEvidence(
            evBase.copy(statisticalWarnings = listOf("w".repeat(padEvLen)))
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeEvidence(caseK)),
            "PAYLOAD_TOO_LARGE",
            "$"
        )

        // L. Invalid UTF-8 bytes (via ResearchInterchangeFileReader)
        val invalidUtf8 = byteArrayOf('{'.code.toByte(), 0xFF.toByte(), 0xFE.toByte(), '}'.code.toByte())
        assertRejectedWithCodeAndPath(
            fileReader.readAndImportStream(ByteArrayInputStream(invalidUtf8), validator),
            "MALFORMED_JSON",
            "$"
        )

        // M. NaN
        assertRejectedWithCodeAndPath(
            validator.import(propRaw.replace(""""minMeanReturnPct":0.2""", """"minMeanReturnPct":NaN""")),
            "INVALID_NUMERIC_VALUE",
            "minMeanReturnPct"
        )

        // N. Infinity
        assertRejectedWithCodeAndPath(
            validator.import(propRaw.replace(""""minMeanReturnPct":0.2""", """"minMeanReturnPct":Infinity""")),
            "INVALID_NUMERIC_VALUE",
            "minMeanReturnPct"
        )

        // O. Forbidden raw observation fields (all 6 forbidden keys + unstripped flag)
        for (forbiddenKey in ResearchInterchangeConstants.FORBIDDEN_RAW_OBSERVATION_FIELDS) {
            val injected = """{"$forbiddenKey":[],""" + evRaw.removePrefix("{")
            assertRejectedWithCodeAndPath(
                validator.import(injected),
                "FORBIDDEN_RAW_OBSERVATIONS_PRESENT",
                forbiddenKey
            )
        }
        val unstrippedEv = resealEvidence(
            evBase.copy(exportIntegrityMetadata = evBase.exportIntegrityMetadata.copy(rawObservationsStripped = false))
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeEvidence(unstrippedEv)),
            "FORBIDDEN_RAW_OBSERVATIONS_PRESENT",
            "exportIntegrityMetadata"
        )

        // P. Contradictory scientific/governance states (valid recomputed envelope hashes)
        val p1 = resealEvidence(
            evBase.copy(
                governanceDecision = evBase.governanceDecision.copy(
                    studyClassification = StudyClassification.EXPLORATORY,
                    governanceStatus = GovernanceStatus.CONFIRMED_FOR_HUMAN_REVIEW
                )
            )
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeEvidence(p1)),
            "INVALID_GOVERNANCE_STATUS",
            "governanceDecision.governanceStatus"
        )
        val p2 = resealEvidence(
            evBase.copy(
                scientificDecision = evBase.scientificDecision.copy(status = ExperimentDecisionStatus.REJECTED),
                governanceDecision = evBase.governanceDecision.copy(
                    studyClassification = StudyClassification.CONFIRMATORY,
                    scientificDecisionStatus = ExperimentDecisionStatus.REJECTED,
                    governanceStatus = GovernanceStatus.CONFIRMED_FOR_HUMAN_REVIEW
                )
            )
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeEvidence(p2)),
            "INVALID_GOVERNANCE_STATUS",
            "governanceDecision.governanceStatus"
        )

        // Q. requiresHumanApproval=false (proposal and evidence)
        val caseQProp = resealProposal(
            propBase.copy(
                specification = propBase.specification.copy(
                    acceptanceCriteria = propBase.specification.acceptanceCriteria.copy(requireExplicitHumanApproval = false)
                )
            )
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeProposal(caseQProp)),
            "GOVERNANCE_AUTO_DEPLOY_FORBIDDEN",
            "acceptanceCriteria"
        )
        val caseQEv = resealEvidence(
            evBase.copy(
                governanceDecision = evBase.governanceDecision.copy(requiresHumanApproval = false)
            )
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeEvidence(caseQEv)),
            "GOVERNANCE_AUTO_DEPLOY_FORBIDDEN",
            "governanceDecision"
        )

        // R. autoDeployPermitted=true
        val caseR = resealEvidence(
            evBase.copy(
                governanceDecision = evBase.governanceDecision.copy(autoDeployPermitted = true)
            )
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeEvidence(caseR)),
            "GOVERNANCE_AUTO_DEPLOY_FORBIDDEN",
            "governanceDecision"
        )

        // S. isDeploymentApproved=true
        val caseS = resealEvidence(
            evBase.copy(
                governanceDecision = evBase.governanceDecision.copy(isDeploymentApproved = true)
            )
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeEvidence(caseS)),
            "GOVERNANCE_AUTO_DEPLOY_FORBIDDEN",
            "governanceDecision"
        )

        // T. Fabricated NON_EVALUATED_ABSENT metrics (zeroed incumbent attached)
        val caseT = resealEvidence(
            nonEvalBase.copy(
                aggregateResults = nonEvalBase.aggregateResults.copy(
                    incumbent = AggregateArmMetrics(
                        arm = EvaluationArm.INCUMBENT,
                        totalMatchedN = 0,
                        totalEffectiveN = 0,
                        totalWins = 0,
                        winRatePct = 0.0,
                        meanReturnPct = 0.0,
                        winsorizedMeanPct = 0.0,
                        expectancyPct = 0.0,
                        profitFactor = 0.0,
                        maxDrawdownPct = 0.0,
                        probMeanGtZero = 0.0
                    )
                )
            )
        )
        assertRejectedWithCodeAndPath(
            validator.import(encodeEvidence(caseT)),
            "NON_EVALUATED_RESULT_FABRICATION",
            "aggregateResults"
        )
    }

    // -------------------------------------------------------------------------
    // Section 10: UTF-8 and Payload Boundaries with ResearchInterchangeFileReader
    // -------------------------------------------------------------------------

    @Test
    fun t06_fileReaderUtf8AndPayloadBoundaries() {
        val propBase = (validator.importProposal(readFixture("proposal_valid.json")) as ResearchProposalImportResult.ImportedReadOnly).envelope
        val evBase = (validator.importEvidence(readFixture("evidence_evaluated.json")) as ResearchEvidenceImportResult.VerifiedReadOnly).envelope

        // Valid multi-byte UTF-8 within limits succeeds
        val utf8Prop = resealProposal(
            propBase.copy(
                displayMetadata = propBase.displayMetadata!!.copy(title = "Crowd Floor — Tightening (€ / μ)")
            )
        )
        val utf8PropBytes = encodeProposal(utf8Prop).toByteArray(StandardCharsets.UTF_8)
        val okProp = fileReader.readAndImportStream(ByteArrayInputStream(utf8PropBytes), validator)
        assertTrue(okProp is ResearchInterchangeImportResult.ProposalImported)
        assertEquals("Crowd Floor — Tightening (€ / μ)", (okProp as ResearchInterchangeImportResult.ProposalImported).result.presentation.title)

        // 1.2 MiB evidence payload passes bounded reader (cap 2 MiB) while 1.2 MiB proposal fails decoder 1 MiB cap
        val onePointTwoMiB = 1_250_000
        val largeEv = resealEvidence(
            evBase.copy(statisticalWarnings = listOf("s".repeat(onePointTwoMiB)))
        )
        val largeEvBytes = encodeEvidence(largeEv).toByteArray(StandardCharsets.UTF_8)
        assertTrue(largeEvBytes.size in 1_048_577..ResearchInterchangeConstants.MAX_EVIDENCE_UTF8_BYTES)
        val largeEvRes = fileReader.readAndImportStream(ByteArrayInputStream(largeEvBytes), validator)
        assertTrue("Expected 1.2 MiB evidence to pass 2 MiB limit", largeEvRes is ResearchInterchangeImportResult.EvidenceImported)

        val largeProp = resealProposal(
            propBase.copy(specification = propBase.specification.copy(hypothesis = "p".repeat(onePointTwoMiB)))
        )
        val largePropBytes = encodeProposal(largeProp).toByteArray(StandardCharsets.UTF_8)
        assertTrue(largePropBytes.size > ResearchInterchangeConstants.MAX_PROPOSAL_UTF8_BYTES)
        assertRejectedWithCodeAndPath(
            fileReader.readAndImportStream(ByteArrayInputStream(largePropBytes), validator),
            "PAYLOAD_TOO_LARGE",
            "$"
        )

        // Malformed UTF-8 sequence rejected
        val malformedUtf8 = byteArrayOf('{'.code.toByte(), 0xC3.toByte(), 0x28.toByte(), '}'.code.toByte())
        assertRejectedWithCodeAndPath(
            fileReader.readAndImportStream(ByteArrayInputStream(malformedUtf8), validator),
            "MALFORMED_JSON",
            "$"
        )

        // Empty stream rejected cleanly
        assertRejectedWithCodeAndPath(
            fileReader.readAndImportStream(ByteArrayInputStream(ByteArray(0)), validator),
            "MALFORMED_JSON",
            "$"
        )

        // Stream throwing IOException produces structured FILE_READ_FAILED without leaking stack trace
        val failingStream = object : InputStream() {
            override fun read(): Int {
                throw IOException("Simulated disk error at com.example.SecretInternalPath")
            }
        }
        val ioRejected = assertRejectedWithCodeAndPath(
            fileReader.readAndImportStream(failingStream, validator),
            "FILE_READ_FAILED",
            "$"
        )
        assertFalse(ioRejected.errors.first().message.contains("SecretInternalPath"))
    }

    // -------------------------------------------------------------------------
    // Section 12: Authority & Security Isolation Verification
    // -------------------------------------------------------------------------

    @Test
    fun t07_authorityIsolationAndSha256NonAuthenticationNotice() {
        val fixtures = listOf(
            "proposal_valid.json",
            "evidence_evaluated.json",
            "evidence_negative.json",
            "evidence_inconclusive.json",
            "evidence_non_evaluated_absent.json"
        )
        for (name in fixtures) {
            val raw = readFixture(name)
            assertFalse("Protected holdout row leaked into $name", raw.contains("SECRET_HOLDOUT_ROW"))
            assertFalse("Dev observation rowId leaked into $name", raw.contains("ic_dev_"))

            when (val res = validator.import(raw)) {
                is ResearchInterchangeImportResult.ProposalImported -> {
                    val p = res.result.presentation
                    assertFalse(p.isExecutable)
                    assertFalse(p.isApproved)
                    assertTrue(p.requiresHumanApproval)
                    assertFalse(p.autoDeployPermitted)
                    assertEquals(ContextualValidationStatus.NOT_PERFORMED, p.scientificValidationStatus)
                    assertEquals(ResearchInterchangeConstants.SHA256_CONTENT_INTEGRITY_NOTICE, p.integrityNotice)
                }
                is ResearchInterchangeImportResult.EvidenceImported -> {
                    val p = res.result.presentation
                    assertFalse(p.isDeploymentApproved)
                    assertFalse(p.autoDeployPermitted)
                    assertTrue(p.requiresHumanApproval)
                    assertEquals(ContextualValidationStatus.NOT_PERFORMED, p.scientificValidationStatus)
                    assertEquals(ResearchInterchangeConstants.SHA256_CONTENT_INTEGRITY_NOTICE, p.integrityNotice)
                    assertNotEquals(p.scientificResultHash, p.envelopeIntegrityHash)
                    assertNotEquals(p.sourceRecordIntegrityHash, p.envelopeIntegrityHash)
                }
                is ResearchInterchangeImportResult.Rejected -> {
                    error("Golden fixture $name unexpectedly rejected: ${res.errors}")
                }
            }
        }
    }
}
