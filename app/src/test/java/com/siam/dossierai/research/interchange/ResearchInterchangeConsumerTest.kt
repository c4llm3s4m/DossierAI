package com.siam.dossierai.research.interchange

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class ResearchInterchangeConsumerTest {

    private val decoder = ResearchInterchangeDecoder()
    private val validator = ResearchInterchangeValidator()
    private val fileReader = ResearchInterchangeFileReader()

    private fun readFixture(name: String): String {
        val stream = javaClass.classLoader!!.getResourceAsStream("interchange/$name")
            ?: error("Missing golden fixture resource: interchange/$name")
        return stream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    }

    private fun sha256FileBytes(name: String): String {
        val stream = javaClass.classLoader!!.getResourceAsStream("interchange/$name")
            ?: error("Missing golden fixture resource: interchange/$name")
        val bytes = stream.use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun resealProposal(envelope: ExperimentProposalEnvelope): ExperimentProposalEnvelope {
        val specHash = ResearchInterchangeCanonicalHasher.computeSpecificationHash(envelope.specification)
        val withSpecHash = envelope.copy(
            specification = envelope.specification.copy(specificationHash = specHash),
            specificationHash = specHash
        )
        val envHash = ResearchInterchangeCanonicalHasher.computeProposalIntegrityHash(withSpecHash)
        return withSpecHash.copy(envelopeIntegrityHash = envHash)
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

    // 1. Valid proposal import + golden fixture checksum
    @Test
    fun t01_validProposalImportFromGoldenFixture() {
        assertEquals(
            "a55907e4471e9954853521ed861101acabc5b28e0272faef38c79225116c9ebe",
            sha256FileBytes("proposal_valid.json")
        )
        val rawJson = readFixture("proposal_valid.json")
        val res = validator.import(rawJson)
        assertTrue(res is ResearchInterchangeImportResult.ProposalImported)

        val imported = (res as ResearchInterchangeImportResult.ProposalImported).result
        assertEquals(
            ProposalValidationStage.TRANSPORT_AND_COMPATIBILITY_VERIFIED_SCIENTIFIC_NOT_PERFORMED,
            imported.stage
        )
        assertEquals(ContextualValidationStatus.NOT_PERFORMED, imported.scientificValidationStatus)
        assertTrue(imported.compatibilityVerified)
        assertFalse(imported.executable)
        assertFalse(imported.presentation.isExecutable)
        assertFalse(imported.presentation.isApproved)
        assertTrue(imported.presentation.requiresHumanApproval)
        assertFalse(imported.presentation.autoDeployPermitted)
        assertEquals("exp_golden_proposal", imported.presentation.experimentId)
        assertEquals("Crowd Floor Tightening", imported.presentation.title)
        assertTrue(imported.warnings.any { it.errorCode == "SCIENTIFIC_VALIDATION_NOT_PERFORMED" })
    }

    // 2. Valid evidence import + golden fixture checksum
    @Test
    fun t02_validEvidenceImportFromGoldenFixture() {
        assertEquals(
            "c13efaf65599b6f521baab600d6a770b216eae9e380a2202c7c8da214244535a",
            sha256FileBytes("evidence_evaluated.json")
        )
        val rawJson = readFixture("evidence_evaluated.json")
        val res = validator.import(rawJson)
        assertTrue(res is ResearchInterchangeImportResult.EvidenceImported)

        val verified = (res as ResearchInterchangeImportResult.EvidenceImported).result
        assertEquals(EvidenceValidationStage.VERIFIED_WITH_WARNINGS, verified.stage)
        assertEquals(ContextualValidationStatus.NOT_PERFORMED, verified.scientificValidationStatus)
        assertEquals(AggregateResultsStatus.EVALUATED, verified.presentation.aggregateResultsStatus)
        assertEquals(ExperimentDecisionStatus.ACCEPTED_FOR_REVIEW, verified.presentation.scientificDecisionStatus)
        assertEquals(GovernanceStatus.ELIGIBLE_FOR_CONFIRMATION, verified.presentation.governanceStatus)
        assertEquals(StudyClassification.EXPLORATORY, verified.presentation.studyClassification)
        assertTrue(verified.presentation.isExploratoryOnly)
        assertFalse(verified.presentation.isConfirmedForHumanReview)
        assertFalse(verified.presentation.isDeploymentApproved)
        assertEquals(2, verified.presentation.foldResults.size)
        assertEquals(15, verified.presentation.protectedHoldoutExcludedCount)

        // Metrics preserved identically from PerpRadarAnalyzer without recalculation
        val candidate = verified.presentation.aggregateResults.candidate!!
        assertEquals(38, candidate.totalMatchedN)
        assertEquals(2.2842105263157886, candidate.meanReturnPct!!, 1e-12)

        // Separate hashes preserved without substitution
        assertNotEquals(verified.presentation.scientificResultHash, verified.presentation.sourceRecordIntegrityHash)
        assertNotEquals(verified.presentation.scientificResultHash, verified.presentation.envelopeIntegrityHash)
        assertNotEquals(verified.presentation.sourceRecordIntegrityHash, verified.presentation.envelopeIntegrityHash)
        assertEquals(
            ResearchInterchangeConstants.SHA256_CONTENT_INTEGRITY_NOTICE,
            verified.presentation.integrityNotice
        )
    }

    // 3. Correct envelope classification before typed decoding
    @Test
    fun t03_correctEnvelopeClassification() {
        val proposalJson = readFixture("proposal_valid.json")
        val evidenceJson = readFixture("evidence_evaluated.json")

        assertEquals(ResearchEnvelopeType.EXPERIMENT_PROPOSAL, decoder.identifyEnvelopeType(proposalJson))
        assertEquals(ResearchEnvelopeType.RESEARCH_EVIDENCE, decoder.identifyEnvelopeType(evidenceJson))

        val crossProp = validator.importProposal(evidenceJson)
        assertTrue(crossProp is ResearchProposalImportResult.Rejected && crossProp.hasError("UNKNOWN_ENVELOPE_TYPE"))

        val crossEv = validator.importEvidence(proposalJson)
        assertTrue(crossEv is ResearchEvidenceImportResult.Rejected && crossEv.hasError("UNKNOWN_ENVELOPE_TYPE"))

        val unknownTypeJson = proposalJson.replace(
            """"envelopeType":"EXPERIMENT_PROPOSAL"""",
            """"envelopeType":"AUTONOMOUS_DEPLOY_COMMAND""""
        )
        val unknownRes = validator.import(unknownTypeJson)
        assertTrue(unknownRes is ResearchInterchangeImportResult.Rejected && unknownRes.hasError("UNKNOWN_ENVELOPE_TYPE"))
    }

    // 4. Unsupported version rejection
    @Test
    fun t04_unsupportedInterchangeVersionRejected() {
        val proposalJson = readFixture("proposal_valid.json")
            .replace(""""interchangeVersion":"research_interchange_v1"""", """"interchangeVersion":"research_interchange_v99"""")
        val propRes = validator.import(proposalJson)
        assertTrue(propRes is ResearchInterchangeImportResult.Rejected && propRes.hasError("UNSUPPORTED_INTERCHANGE_VERSION"))

        val evidenceJson = readFixture("evidence_evaluated.json")
            .replace(""""interchangeVersion":"research_interchange_v1"""", """"interchangeVersion":"research_interchange_v0"""")
        val evRes = validator.import(evidenceJson)
        assertTrue(evRes is ResearchInterchangeImportResult.Rejected && evRes.hasError("UNSUPPORTED_INTERCHANGE_VERSION"))
    }

    // 5. Tampered envelope rejection
    @Test
    fun t05_tamperedEnvelopeRejectedForProposalAndEvidence() {
        val proposalJson = readFixture("proposal_valid.json")
        val tamperedProposal = proposalJson.replace("Raise crowd floor to 70", "Raise crowd floor to 71")
        val propRes = validator.importProposal(tamperedProposal)
        assertTrue(propRes is ResearchProposalImportResult.Rejected)
        val propErrs = (propRes as ResearchProposalImportResult.Rejected).errors.map { it.errorCode }.toSet()
        assertTrue("INVALID_SPECIFICATION_HASH" in propErrs || "INVALID_ENVELOPE_INTEGRITY_HASH" in propErrs)

        val prop = (validator.importProposal(proposalJson) as ResearchProposalImportResult.ImportedReadOnly).envelope
        val substitutedHashProp = prop.copy(envelopeIntegrityHash = prop.specificationHash)
        val subRes = validator.importProposal(encodeProposal(substitutedHashProp))
        assertTrue(subRes is ResearchProposalImportResult.Rejected && subRes.hasError("INVALID_ENVELOPE_INTEGRITY_HASH"))

        val evidenceJson = readFixture("evidence_evaluated.json")
        val tamperedEvidence = evidenceJson.replace("PerpRadarAnalyzer", "TamperedExporter")
        val evRes = validator.importEvidence(tamperedEvidence)
        assertTrue(evRes is ResearchEvidenceImportResult.Rejected && evRes.hasError("INVALID_ENVELOPE_INTEGRITY_HASH"))
    }

    // 6. Missing mandatory fields
    @Test
    fun t06_missingMandatoryFieldsRejected() {
        val proposalJson = readFixture("proposal_valid.json")
        val missingSpecHash = proposalJson.replace(Regex(""","specificationHash":"[0-9a-f]{64}""""), "")
        val resSpecHash = validator.importProposal(missingSpecHash)
        assertTrue(resSpecHash is ResearchProposalImportResult.Rejected && resSpecHash.hasError("MISSING_MANDATORY_FIELD"))

        val missingEnvType = proposalJson.replace(""""envelopeType":"EXPERIMENT_PROPOSAL",""", "")
        val resEnvType = validator.import(missingEnvType)
        assertTrue(resEnvType is ResearchInterchangeImportResult.Rejected && resEnvType.hasError("MISSING_MANDATORY_FIELD"))

        val evidenceJson = readFixture("evidence_evaluated.json")
        val missingExpId = evidenceJson.replace(""""experimentId":"exp_golden_evaluated",""", "")
        val resExpId = validator.importEvidence(missingExpId)
        assertTrue(resExpId is ResearchEvidenceImportResult.Rejected && resExpId.hasError("MISSING_MANDATORY_FIELD"))
    }

    // 7. Duplicate JSON keys
    @Test
    fun t07_duplicateJsonKeysRejectedAtRootAndNestedDepth() {
        val proposalJson = readFixture("proposal_valid.json")
        val rootDup = proposalJson.replace(
            """"envelopeType":"EXPERIMENT_PROPOSAL"""",
            """"envelopeType":"EXPERIMENT_PROPOSAL","envelopeType":"RESEARCH_EVIDENCE""""
        )
        val rootRes = validator.import(rootDup)
        assertTrue(rootRes is ResearchInterchangeImportResult.Rejected && rootRes.hasError("DUPLICATE_JSON_KEY"))

        val nestedDup = proposalJson.replace(
            """"side":"SHORT"""",
            """"side":"SHORT","side":"LONG""""
        )
        val nestedRes = validator.import(nestedDup)
        assertTrue(nestedRes is ResearchInterchangeImportResult.Rejected)
        val nestedRejected = nestedRes as ResearchInterchangeImportResult.Rejected
        assertTrue(nestedRejected.hasError("DUPLICATE_JSON_KEY"))
        assertEquals("$.specification.populationScope.side", nestedRejected.errors.first().fieldPath)
    }

    // 8. Oversized payload rejection (string scanner + bounded streaming reader)
    @Test
    fun t08_oversizedPayloadRejectedByValidatorAndBoundedStreamReader() {
        val proposalHeader = """{"interchangeVersion":"research_interchange_v1","envelopeType":"EXPERIMENT_PROPOSAL","pad":""""
        val oversizedProposal = proposalHeader + "a".repeat(ResearchInterchangeConstants.MAX_PROPOSAL_UTF8_BYTES + 128) + """"}"""
        val propRes = validator.import(oversizedProposal)
        assertTrue(propRes is ResearchInterchangeImportResult.Rejected && propRes.hasError("PAYLOAD_TOO_LARGE"))

        val evidenceHeader = """{"interchangeVersion":"research_interchange_v1","envelopeType":"RESEARCH_EVIDENCE","pad":""""
        val oversizedEvidence = evidenceHeader + "b".repeat(ResearchInterchangeConstants.MAX_EVIDENCE_UTF8_BYTES + 128) + """"}"""
        val evRes = validator.import(oversizedEvidence)
        assertTrue(evRes is ResearchInterchangeImportResult.Rejected && evRes.hasError("PAYLOAD_TOO_LARGE"))

        // Verify bounded stream reader aborts as soon as cap is exceeded without draining an infinite stream
        var totalBytesSupplied = 0L
        val endlessStream = object : InputStream() {
            override fun read(): Int {
                totalBytesSupplied++
                return 'x'.code
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                b.fill('x'.code.toByte(), off, off + len)
                totalBytesSupplied += len
                return len
            }
        }
        val readRes = fileReader.readAndImportStream(
            input = endlessStream,
            validator = validator,
            maxBytes = ResearchInterchangeConstants.MAX_EVIDENCE_UTF8_BYTES
        )
        assertTrue(readRes is ResearchInterchangeImportResult.Rejected && readRes.hasError("PAYLOAD_TOO_LARGE"))
        assertTrue(
            "Bounded reader must abort promptly past cap; read $totalBytesSupplied bytes",
            totalBytesSupplied <= ResearchInterchangeConstants.MAX_EVIDENCE_UTF8_BYTES + 16_384L
        )
    }

    // 9. Unknown critical fields
    @Test
    fun t09_unknownCriticalFieldsRejected() {
        val proposalJson = readFixture("proposal_valid.json")
        val injectedRoot = """{"unknownCriticalField":true,""" + proposalJson.removePrefix("{")
        val rootRes = validator.import(injectedRoot)
        assertTrue(rootRes is ResearchInterchangeImportResult.Rejected && rootRes.hasError("UNKNOWN_CRITICAL_FIELD"))

        val evidenceJson = readFixture("evidence_evaluated.json")
        val injectedNested = evidenceJson.replace(
            """"exporterComponent":"PerpRadarAnalyzer"""",
            """"exporterComponent":"PerpRadarAnalyzer","hiddenOverrideFlag":true"""
        )
        val nestedRes = validator.import(injectedNested)
        assertTrue(nestedRes is ResearchInterchangeImportResult.Rejected && nestedRes.hasError("UNKNOWN_CRITICAL_FIELD"))
    }

    // 10. Non-finite numeric rejection + malformed JSON / bad enum / executable content
    @Test
    fun t10_nonFiniteNumericMalformedJsonAndExecutableContentRejected() {
        val proposalJson = readFixture("proposal_valid.json")

        val withNaN = proposalJson.replace(""""minMeanReturnPct":0.2""", """"minMeanReturnPct":NaN""")
        val nanRes = validator.importProposal(withNaN)
        assertTrue(nanRes is ResearchProposalImportResult.Rejected && nanRes.hasError("INVALID_NUMERIC_VALUE"))

        val withInf = proposalJson.replace(""""minMeanReturnPct":0.2""", """"minMeanReturnPct":Infinity""")
        val infRes = validator.importProposal(withInf)
        assertTrue(infRes is ResearchProposalImportResult.Rejected && infRes.hasError("INVALID_NUMERIC_VALUE"))

        val withNegInf = proposalJson.replace(""""minMeanReturnPct":0.2""", """"minMeanReturnPct":-Infinity""")
        val negInfRes = validator.importProposal(withNegInf)
        assertTrue(negInfRes is ResearchProposalImportResult.Rejected && negInfRes.hasError("INVALID_NUMERIC_VALUE"))

        val badEnum = proposalJson.replace(""""kind":"RULE_TIGHTENING"""", """"kind":"MAGIC_OPTIMIZER"""")
        val enumRes = validator.importProposal(badEnum)
        assertTrue(enumRes is ResearchProposalImportResult.Rejected && enumRes.hasError("INVALID_ENUM_VALUE"))

        val malformed = """{"interchangeVersion":"research_interchange_v1","""
        val malRes = validator.import(malformed)
        assertTrue(malRes is ResearchInterchangeImportResult.Rejected && malRes.hasError("MALFORMED_JSON"))
        val msg = (malRes as ResearchInterchangeImportResult.Rejected).errors.first().message
        assertFalse(msg.contains("Exception"))
        assertFalse(msg.contains("\tat "))

        val prop = (validator.importProposal(proposalJson) as ResearchProposalImportResult.ImportedReadOnly).envelope
        val scriptInjected = resealProposal(
            prop.copy(specification = prop.specification.copy(hypothesis = "Inject <script>alert(1)</script>"))
        )
        val scriptRes = validator.importProposal(encodeProposal(scriptInjected))
        assertTrue(scriptRes is ResearchProposalImportResult.Rejected && scriptRes.hasError("UNSUPPORTED_EXECUTABLE_CONTENT"))
    }

    // 11. Methodology compatibility failures
    @Test
    fun t11_methodologyCompatibilityFailuresRejected() {
        val prop = (validator.importProposal(readFixture("proposal_valid.json")) as ResearchProposalImportResult.ImportedReadOnly).envelope

        val badCalc = resealProposal(
            prop.copy(methodologyCompatibility = prop.methodologyCompatibility.copy(calculatorVersion = "1.0.0"))
        )
        assertTrue((validator.importProposal(encodeProposal(badCalc)) as ResearchProposalImportResult.Rejected).hasError("UNSUPPORTED_CALCULATOR_VERSION"))

        val badCompiler = resealProposal(
            prop.copy(methodologyCompatibility = prop.methodologyCompatibility.copy(compilerVersion = "1.0.0"))
        )
        assertTrue((validator.importProposal(encodeProposal(badCompiler)) as ResearchProposalImportResult.Rejected).hasError("UNSUPPORTED_COMPILER_VERSION"))

        val badEval = resealProposal(
            prop.copy(methodologyCompatibility = prop.methodologyCompatibility.copy(evaluatorMethodologyVersion = "legacy_v0"))
        )
        assertTrue((validator.importProposal(encodeProposal(badEval)) as ResearchProposalImportResult.Rejected).hasError("UNSUPPORTED_EVALUATOR_METHODOLOGY"))

        val badMetric = resealProposal(
            prop.copy(methodologyCompatibility = prop.methodologyCompatibility.copy(metricMethodologyVersion = "metric_eval_v0"))
        )
        assertTrue((validator.importProposal(encodeProposal(badMetric)) as ResearchProposalImportResult.Rejected).hasError("UNSUPPORTED_METRIC_METHODOLOGY"))

        val badSchema = resealProposal(
            prop.copy(methodologyCompatibility = prop.methodologyCompatibility.copy(datasetSchemaVersion = 99))
        )
        assertTrue((validator.importProposal(encodeProposal(badSchema)) as ResearchProposalImportResult.Rejected).hasError("UNSUPPORTED_DATASET_SCHEMA"))

        val badWf = resealProposal(
            prop.copy(methodologyCompatibility = prop.methodologyCompatibility.copy(walkForwardPolicyVersion = "wf_policy_v0"))
        )
        assertTrue((validator.importProposal(encodeProposal(badWf)) as ResearchProposalImportResult.Rejected).hasError("UNSUPPORTED_WALK_FORWARD_POLICY"))

        val badGov = resealProposal(
            prop.copy(methodologyCompatibility = prop.methodologyCompatibility.copy(governancePolicyVersion = "gov_policy_v0"))
        )
        assertTrue((validator.importProposal(encodeProposal(badGov)) as ResearchProposalImportResult.Rejected).hasError("UNSUPPORTED_GOVERNANCE_POLICY"))
    }

    // 12. Parameter registry mismatch
    @Test
    fun t12_parameterRegistryMismatchRejected() {
        val prop = (validator.importProposal(readFixture("proposal_valid.json")) as ResearchProposalImportResult.ImportedReadOnly).envelope

        val badFingerprint = resealProposal(
            prop.copy(
                parameterRegistryCompatibility = prop.parameterRegistryCompatibility.copy(
                    registryFingerprintSha256 = "f".repeat(64)
                )
            )
        )
        val fpRes = validator.importProposal(encodeProposal(badFingerprint))
        assertTrue(fpRes is ResearchProposalImportResult.Rejected && fpRes.hasError("UNSUPPORTED_PARAMETER_REGISTRY"))

        val badCounts = resealProposal(
            prop.copy(
                parameterRegistryCompatibility = prop.parameterRegistryCompatibility.copy(
                    parameterCount = 999
                )
            )
        )
        val countRes = validator.importProposal(encodeProposal(badCounts))
        assertTrue(countRes is ResearchProposalImportResult.Rejected && countRes.hasError("UNSUPPORTED_PARAMETER_REGISTRY"))
    }

    // 13. Non-evaluated result preservation & fabrication rejection
    @Test
    fun t13_nonEvaluatedResultPreservationAndFabricationRejection() {
        assertEquals(
            "6a9d3c993b0c47259b9a1ca69bc27da62ef1d0b93a5346d93740645e81e5cd06",
            sha256FileBytes("evidence_non_evaluated_absent.json")
        )
        val rawJson = readFixture("evidence_non_evaluated_absent.json")
        val res = validator.importEvidence(rawJson)
        assertTrue(res is ResearchEvidenceImportResult.VerifiedReadOnly)

        val verified = res as ResearchEvidenceImportResult.VerifiedReadOnly
        assertEquals(AggregateResultsStatus.NON_EVALUATED_ABSENT, verified.presentation.aggregateResultsStatus)
        assertNull(verified.presentation.aggregateResults.incumbent)
        assertNull(verified.presentation.aggregateResults.candidate)
        assertNull(verified.presentation.aggregateResults.comparison)
        assertTrue(verified.presentation.foldResults.isEmpty())
        assertTrue(verified.presentation.absenceReason!!.contains("explicitly absent"))

        val fabricatedBlankReason = resealEvidence(
            verified.envelope.copy(
                aggregateResults = verified.envelope.aggregateResults.copy(absenceReason = "   ")
            )
        )
        val fabRes = validator.importEvidence(encodeEvidence(fabricatedBlankReason))
        assertTrue(fabRes is ResearchEvidenceImportResult.Rejected && fabRes.hasError("NON_EVALUATED_RESULT_FABRICATION"))
    }

    // 14. Negative finding preservation
    @Test
    fun t14_negativeFindingPreservedWithoutReinterpretation() {
        assertEquals(
            "1ca06628373dbdd20281f86533c261e5168de8b58101d5cd00e8b144f582bde5",
            sha256FileBytes("evidence_negative.json")
        )
        val rawJson = readFixture("evidence_negative.json")
        val res = validator.importEvidence(rawJson)
        assertTrue(res is ResearchEvidenceImportResult.VerifiedReadOnly)

        val verified = res as ResearchEvidenceImportResult.VerifiedReadOnly
        assertTrue(
            verified.presentation.scientificDecisionStatus == ExperimentDecisionStatus.FALSIFIED ||
                verified.presentation.scientificDecisionStatus == ExperimentDecisionStatus.REJECTED
        )
        assertEquals(GovernanceStatus.NOT_CONFIRMED, verified.presentation.governanceStatus)
        assertFalse(verified.presentation.isConfirmedForHumanReview)
        assertFalse(verified.presentation.isDeploymentApproved)
        assertTrue(verified.warnings.any { it.errorCode == "NEGATIVE_OR_UNCONFIRMED_FINDING" })
        assertTrue(verified.presentation.statisticalWarnings.any { it.contains("NEGATIVE_OR_UNCONFIRMED_FINDING") })
        assertTrue(verified.presentation.scientificLimitations.isNotEmpty())
    }

    // 15. Inconclusive result preservation
    @Test
    fun t15_inconclusiveResultPreservedWithoutPromotion() {
        assertEquals(
            "07cdd27a459694e34f0e9d30c5b0647ddf292dd4d1ddbf980098fd027c797149",
            sha256FileBytes("evidence_inconclusive.json")
        )
        val rawJson = readFixture("evidence_inconclusive.json")
        val res = validator.importEvidence(rawJson)
        assertTrue(res is ResearchEvidenceImportResult.VerifiedReadOnly)

        val verified = res as ResearchEvidenceImportResult.VerifiedReadOnly
        assertEquals(ExperimentDecisionStatus.INCONCLUSIVE, verified.presentation.scientificDecisionStatus)
        assertEquals(GovernanceStatus.INCONCLUSIVE, verified.presentation.governanceStatus)
        assertFalse(verified.presentation.isConfirmedForHumanReview)
        assertFalse(verified.presentation.isDeploymentApproved)
        assertTrue(verified.warnings.any { it.errorCode == "INCONCLUSIVE_EVIDENCE_PRESERVED" })
        assertTrue(verified.presentation.statisticalWarnings.any { it.contains("INCONCLUSIVE_EVIDENCE") })
    }

    // 16. Scientific / governance separation
    @Test
    fun t16_scientificAndGovernanceSeparationEnforced() {
        val evaluated = (validator.importEvidence(readFixture("evidence_evaluated.json")) as ResearchEvidenceImportResult.VerifiedReadOnly).envelope

        // EXPLORATORY cannot be labeled CONFIRMED_FOR_HUMAN_REVIEW
        val promotedExploratory = resealEvidence(
            evaluated.copy(
                governanceDecision = evaluated.governanceDecision.copy(
                    studyClassification = StudyClassification.EXPLORATORY,
                    governanceStatus = GovernanceStatus.CONFIRMED_FOR_HUMAN_REVIEW
                )
            )
        )
        val expRes = validator.importEvidence(encodeEvidence(promotedExploratory))
        assertTrue(expRes is ResearchEvidenceImportResult.Rejected && expRes.hasError("INVALID_GOVERNANCE_STATUS"))

        // INCONCLUSIVE cannot be labeled CONFIRMED_FOR_HUMAN_REVIEW
        val inconclusive = (validator.importEvidence(readFixture("evidence_inconclusive.json")) as ResearchEvidenceImportResult.VerifiedReadOnly).envelope
        val promotedInconclusive = resealEvidence(
            inconclusive.copy(
                governanceDecision = inconclusive.governanceDecision.copy(
                    studyClassification = StudyClassification.CONFIRMATORY,
                    governanceStatus = GovernanceStatus.CONFIRMED_FOR_HUMAN_REVIEW
                )
            )
        )
        val incRes = validator.importEvidence(encodeEvidence(promotedInconclusive))
        assertTrue(incRes is ResearchEvidenceImportResult.Rejected && incRes.hasError("INVALID_GOVERNANCE_STATUS"))

        // Valid CONFIRMATORY + CONFIRMED_FOR_HUMAN_REVIEW still is NOT production deployment approval
        val confirmedForReview = resealEvidence(
            evaluated.copy(
                governanceDecision = evaluated.governanceDecision.copy(
                    studyClassification = StudyClassification.CONFIRMATORY,
                    datasetRole = DatasetRole.INDEPENDENT_CONFIRMATION,
                    governanceStatus = GovernanceStatus.CONFIRMED_FOR_HUMAN_REVIEW
                )
            )
        )
        val confRes = validator.importEvidence(encodeEvidence(confirmedForReview))
        assertTrue(confRes is ResearchEvidenceImportResult.VerifiedReadOnly)
        val verifiedConf = confRes as ResearchEvidenceImportResult.VerifiedReadOnly
        assertTrue(verifiedConf.presentation.isConfirmedForHumanReview)
        assertFalse(verifiedConf.presentation.isDeploymentApproved)
        assertTrue(verifiedConf.presentation.requiresHumanApproval)
        assertFalse(verifiedConf.presentation.autoDeployPermitted)
        assertTrue(verifiedConf.warnings.any { it.errorCode == "CONFIRMED_FOR_HUMAN_REVIEW_NOT_DEPLOYMENT_APPROVAL" })
    }

    // 17. Protected-data rejection
    @Test
    fun t17_protectedHoldoutAndRawObservationsRejected() {
        val evidenceJson = readFixture("evidence_evaluated.json")
        assertFalse(evidenceJson.contains("SECRET_HOLDOUT_ROW"))
        assertFalse(evidenceJson.contains("ic_dev_"))

        val injectedHoldout = """{"protectedHoldoutObservations":[],""" + evidenceJson.removePrefix("{")
        val resTop = validator.importEvidence(injectedHoldout)
        assertTrue(resTop is ResearchEvidenceImportResult.Rejected && resTop.hasError("FORBIDDEN_RAW_OBSERVATIONS_PRESENT"))

        val nestedRaw = evidenceJson.replace(
            """"foldIndex":0""",
            """"foldIndex":0,"incumbentOutcomes":[]"""
        )
        val resNested = validator.importEvidence(nestedRaw)
        assertTrue(resNested is ResearchEvidenceImportResult.Rejected && resNested.hasError("FORBIDDEN_RAW_OBSERVATIONS_PRESENT"))

        val base = (validator.importEvidence(evidenceJson) as ResearchEvidenceImportResult.VerifiedReadOnly).envelope
        val unstrippedFlag = resealEvidence(
            base.copy(
                exportIntegrityMetadata = base.exportIntegrityMetadata.copy(
                    protectedHoldoutObservationsExcluded = false
                )
            )
        )
        val flagRes = validator.importEvidence(encodeEvidence(unstrippedFlag))
        assertTrue(flagRes is ResearchEvidenceImportResult.Rejected && flagRes.hasError("FORBIDDEN_RAW_OBSERVATIONS_PRESENT"))
    }

    // 18. Human approval invariants
    @Test
    fun t18_humanApprovalAndNonAuthoritativeInvariantsEnforced() {
        val evidence = (validator.importEvidence(readFixture("evidence_evaluated.json")) as ResearchEvidenceImportResult.VerifiedReadOnly).envelope

        val autoDeploy = resealEvidence(
            evidence.copy(
                governanceDecision = evidence.governanceDecision.copy(autoDeployPermitted = true)
            )
        )
        val autoRes = validator.importEvidence(encodeEvidence(autoDeploy))
        assertTrue(autoRes is ResearchEvidenceImportResult.Rejected && autoRes.hasError("GOVERNANCE_AUTO_DEPLOY_FORBIDDEN"))

        val deployedFlag = resealEvidence(
            evidence.copy(
                governanceDecision = evidence.governanceDecision.copy(isDeploymentApproved = true)
            )
        )
        val depRes = validator.importEvidence(encodeEvidence(deployedFlag))
        assertTrue(depRes is ResearchEvidenceImportResult.Rejected && depRes.hasError("GOVERNANCE_AUTO_DEPLOY_FORBIDDEN"))

        val prop = (validator.importProposal(readFixture("proposal_valid.json")) as ResearchProposalImportResult.ImportedReadOnly).envelope
        val authMeta = resealProposal(
            prop.copy(displayMetadata = prop.displayMetadata!!.copy(isAuthoritative = true))
        )
        val authRes = validator.importProposal(encodeProposal(authMeta))
        assertTrue(authRes is ResearchProposalImportResult.Rejected && authRes.hasError("AUTHORITATIVE_DISPLAY_METADATA_FORBIDDEN"))

        val unfreezeHoldout = resealProposal(
            prop.copy(
                specification = prop.specification.copy(
                    frozenControls = prop.specification.frozenControls.copy(
                        holdoutPolicy = prop.specification.frozenControls.holdoutPolicy.copy(holdoutFrozen = false)
                    )
                )
            )
        )
        val holdoutRes = validator.importProposal(encodeProposal(unfreezeHoldout))
        assertTrue(holdoutRes is ResearchProposalImportResult.Rejected && holdoutRes.hasError("HOLDOUT_PROTECTION_VIOLATION"))
    }

    // 19. Deterministic canonical hash verification across key/collection reordering
    @Test
    fun t19_deterministicCanonicalHashVerificationMatchesPerpRadarAnalyzer() {
        val prop = (validator.importProposal(readFixture("proposal_valid.json")) as ResearchProposalImportResult.ImportedReadOnly).envelope
        assertEquals(
            prop.specificationHash,
            ResearchInterchangeCanonicalHasher.computeSpecificationHash(prop.specification)
        )
        assertEquals(
            prop.envelopeIntegrityHash,
            ResearchInterchangeCanonicalHasher.computeProposalIntegrityHash(prop)
        )

        // Reverse collection order on sets & re-verify canonical hashes stay identical
        val reorderedSpec = prop.specification.copy(
            populationScope = prop.specification.populationScope.copy(
                symbols = linkedSetOf("ETHUSDT", "BTCUSDT")
            )
        )
        assertEquals(
            prop.specificationHash,
            ResearchInterchangeCanonicalHasher.computeSpecificationHash(reorderedSpec)
        )
        assertEquals(
            prop.envelopeIntegrityHash,
            ResearchInterchangeCanonicalHasher.computeProposalIntegrityHash(prop.copy(specification = reorderedSpec))
        )

        // Reverse key ordering in root JSON object; verification must still pass deterministically
        val rootObj = ResearchInterchangeCanonicalHasher.strictJson.parseToJsonElement(readFixture("proposal_valid.json")) as JsonObject
        val reversedRoot = JsonObject(rootObj.entries.reversed().associate { it.key to it.value })
        val reversedJson = ResearchInterchangeCanonicalHasher.strictJson.encodeToString(JsonObject.serializer(), reversedRoot)
        assertTrue(validator.importProposal(reversedJson) is ResearchProposalImportResult.ImportedReadOnly)

        // Verify all 4 golden evidence envelope hashes match producer output
        listOf(
            "evidence_evaluated.json",
            "evidence_non_evaluated_absent.json",
            "evidence_negative.json",
            "evidence_inconclusive.json"
        ).forEach { fixtureName ->
            val ev = (validator.importEvidence(readFixture(fixtureName)) as ResearchEvidenceImportResult.VerifiedReadOnly).envelope
            assertEquals(
                "Envelope hash mismatch for $fixtureName",
                ev.exportIntegrityMetadata.envelopeIntegrityHash,
                ResearchInterchangeCanonicalHasher.computeEvidenceIntegrityHash(ev)
            )
        }
    }

    // 20. No execution, no LLM, and no network side effects via bounded stream import
    @Test
    fun t20_noExecutionOrNetworkSideEffectsOnStreamImport() {
        val proposalBytes = readFixture("proposal_valid.json").toByteArray(StandardCharsets.UTF_8)
        val result = fileReader.readAndImportStream(
            input = ByteArrayInputStream(proposalBytes),
            validator = validator
        )
        assertTrue(result is ResearchInterchangeImportResult.ProposalImported)
        val imported = (result as ResearchInterchangeImportResult.ProposalImported).result
        assertFalse(imported.executable)
        assertFalse(imported.presentation.isExecutable)
        assertFalse(imported.presentation.isApproved)
        assertEquals(ContextualValidationStatus.NOT_PERFORMED, imported.scientificValidationStatus)
        assertEquals(
            ProposalValidationStage.TRANSPORT_AND_COMPATIBILITY_VERIFIED_SCIENTIFIC_NOT_PERFORMED,
            imported.stage
        )
    }
}
