package com.siam.dossierai.ui.research

import com.siam.dossierai.research.interchange.AggregateResultsStatus
import com.siam.dossierai.research.interchange.ContextualValidationStatus
import com.siam.dossierai.research.interchange.ExperimentDecisionStatus
import com.siam.dossierai.research.interchange.GovernanceStatus
import com.siam.dossierai.research.interchange.ResearchInterchangeConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ResearchWorkspaceViewModelTest {

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        testScope.cancel()
    }

    private fun newViewModel(): ResearchWorkspaceViewModel =
        ResearchWorkspaceViewModel(
            ioDispatcher = Dispatchers.IO,
            scopeOverride = testScope
        )

    private fun readFixture(name: String): String {
        val stream = javaClass.classLoader!!.getResourceAsStream("interchange/$name")
            ?: error("Missing golden fixture: interchange/$name")
        return stream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    }

    private fun awaitJob(vm: ResearchWorkspaceViewModel, name: String? = null, openStream: () -> InputStream) {
        val job = vm.importFromStream(sourceLabel = name, openStream = openStream)
        runBlocking { job.join() }
    }

    @Test
    fun t01_validProposalImportTransitionsToProposalLoaded() {
        val vm = newViewModel()
        val raw = readFixture("proposal_valid.json")
        awaitJob(vm, "proposal_valid.json") {
            ByteArrayInputStream(raw.toByteArray(StandardCharsets.UTF_8))
        }

        val state = vm.uiState.value
        assertTrue(state is ResearchWorkspaceUiState.ProposalLoaded)
        val loaded = state as ResearchWorkspaceUiState.ProposalLoaded
        assertFalse(loaded.executable)
        assertTrue(loaded.compatibilityVerified)
        assertEquals(ContextualValidationStatus.NOT_PERFORMED, loaded.scientificValidationStatus)
        assertFalse(loaded.presentation.isExecutable)
        assertFalse(loaded.presentation.isApproved)
        assertTrue(loaded.presentation.requiresHumanApproval)
        assertFalse(loaded.presentation.autoDeployPermitted)
        assertTrue(loaded.presentation.mutationsCount > 0)
        assertTrue(loaded.warnings.any { it.errorCode == "SCIENTIFIC_VALIDATION_NOT_PERFORMED" })
    }

    @Test
    fun t02_validEvidenceImportTransitionsToEvidenceLoaded() {
        val vm = newViewModel()
        val raw = readFixture("evidence_evaluated.json")
        awaitJob(vm, "evidence_evaluated.json") {
            ByteArrayInputStream(raw.toByteArray(StandardCharsets.UTF_8))
        }

        val state = vm.uiState.value
        assertTrue(state is ResearchWorkspaceUiState.EvidenceLoaded)
        val loaded = state as ResearchWorkspaceUiState.EvidenceLoaded
        assertEquals(AggregateResultsStatus.EVALUATED, loaded.presentation.aggregateResultsStatus)
        assertEquals(ExperimentDecisionStatus.ACCEPTED_FOR_REVIEW, loaded.presentation.scientificDecisionStatus)
        assertEquals(GovernanceStatus.ELIGIBLE_FOR_CONFIRMATION, loaded.presentation.governanceStatus)
        assertFalse(loaded.presentation.isDeploymentApproved)
        assertFalse(loaded.presentation.autoDeployPermitted)
        assertTrue(loaded.presentation.requiresHumanApproval)
        assertTrue(loaded.presentation.foldResults.isNotEmpty())
        assertTrue(loaded.presentation.scientificLimitations.isNotEmpty())
        assertEquals(64, loaded.presentation.scientificResultHash.length)
        assertEquals(64, loaded.presentation.sourceRecordIntegrityHash.length)
        assertEquals(64, loaded.presentation.envelopeIntegrityHash.length)
        assertEquals(64, loaded.presentation.datasetFingerprintSha256.length)
    }

    @Test
    fun t03_invalidJsonProducesStructuredRejectionWithoutStackTrace() {
        val vm = newViewModel()
        awaitJob(vm, "broken.json") {
            ByteArrayInputStream("{broken json".toByteArray(StandardCharsets.UTF_8))
        }

        val state = vm.uiState.value
        assertTrue(state is ResearchWorkspaceUiState.ImportRejected)
        val rejected = state as ResearchWorkspaceUiState.ImportRejected
        assertTrue(rejected.errors.any { it.errorCode == "MALFORMED_JSON" })
        assertTrue(rejected.errors.none { it.message.contains("Exception") || it.message.contains("at com.") })
    }

    @Test
    fun t04_unsupportedInterchangeVersionProducesImportRejected() {
        val vm = newViewModel()
        val raw = readFixture("proposal_valid.json")
            .replace("\"research_interchange_v1\"", "\"research_interchange_v99\"")
        awaitJob(vm, "bad_version.json") {
            ByteArrayInputStream(raw.toByteArray(StandardCharsets.UTF_8))
        }

        val state = vm.uiState.value
        assertTrue(state is ResearchWorkspaceUiState.ImportRejected)
        val rejected = state as ResearchWorkspaceUiState.ImportRejected
        assertTrue(rejected.errors.any { it.errorCode == "UNSUPPORTED_INTERCHANGE_VERSION" && it.fieldPath == "interchangeVersion" })
    }

    @Test
    fun t05_oversizedPayloadProducesPayloadTooLargeRejection() {
        val vm = newViewModel()
        val bigPayload = ByteArray(ResearchInterchangeConstants.MAX_PROPOSAL_UTF8_BYTES + 2048) { ' '.code.toByte() }
        val job = vm.importFromStream(
            sourceLabel = "oversized.json",
            maxBytes = ResearchInterchangeConstants.MAX_PROPOSAL_UTF8_BYTES
        ) {
            ByteArrayInputStream(bigPayload)
        }
        runBlocking { job.join() }

        val state = vm.uiState.value
        assertTrue(state is ResearchWorkspaceUiState.ImportRejected)
        val rejected = state as ResearchWorkspaceUiState.ImportRejected
        assertTrue(rejected.errors.any { it.errorCode == "PAYLOAD_TOO_LARGE" })
    }

    @Test
    fun t06_negativeAndInconclusiveAndNonEvaluatedFindingsPreserved() {
        val vm = newViewModel()

        // Negative finding
        val negRaw = readFixture("evidence_negative.json")
        awaitJob(vm, "evidence_negative.json") {
            ByteArrayInputStream(negRaw.toByteArray(StandardCharsets.UTF_8))
        }
        val negState = vm.uiState.value as ResearchWorkspaceUiState.EvidenceLoaded
        assertEquals(AggregateResultsStatus.EVALUATED, negState.presentation.aggregateResultsStatus)
        assertEquals(ExperimentDecisionStatus.FALSIFIED, negState.presentation.scientificDecisionStatus)
        assertEquals(GovernanceStatus.NOT_CONFIRMED, negState.presentation.governanceStatus)

        // Inconclusive finding
        val incRaw = readFixture("evidence_inconclusive.json")
        awaitJob(vm, "evidence_inconclusive.json") {
            ByteArrayInputStream(incRaw.toByteArray(StandardCharsets.UTF_8))
        }
        val incState = vm.uiState.value as ResearchWorkspaceUiState.EvidenceLoaded
        assertEquals(AggregateResultsStatus.EVALUATED, incState.presentation.aggregateResultsStatus)
        assertEquals(ExperimentDecisionStatus.INCONCLUSIVE, incState.presentation.scientificDecisionStatus)
        assertEquals(GovernanceStatus.INCONCLUSIVE, incState.presentation.governanceStatus)

        // Non-evaluated absent finding
        val absRaw = readFixture("evidence_non_evaluated_absent.json")
        awaitJob(vm, "evidence_non_evaluated_absent.json") {
            ByteArrayInputStream(absRaw.toByteArray(StandardCharsets.UTF_8))
        }
        val absState = vm.uiState.value as ResearchWorkspaceUiState.EvidenceLoaded
        assertEquals(AggregateResultsStatus.NON_EVALUATED_ABSENT, absState.presentation.aggregateResultsStatus)
        assertEquals(ExperimentDecisionStatus.INVALID, absState.presentation.scientificDecisionStatus)
        assertEquals(GovernanceStatus.GOVERNANCE_BLOCKED, absState.presentation.governanceStatus)
        assertTrue(!absState.presentation.absenceReason.isNullOrBlank())
        assertNull(absState.presentation.aggregateResults.incumbent)
        assertNull(absState.presentation.aggregateResults.candidate)
        assertTrue(absState.presentation.foldResults.isEmpty())
    }

    @Test
    fun t07_staleImportCompletionCannotOverwriteNewerImport() {
        val vm = newViewModel()
        val evidenceRaw = readFixture("evidence_evaluated.json").toByteArray(StandardCharsets.UTF_8)
        val proposalRaw = readFixture("proposal_valid.json").toByteArray(StandardCharsets.UTF_8)

        val slowStarted = CountDownLatch(1)
        val allowSlowFinish = CountDownLatch(1)

        // Slow import A (blocks inside stream read without responding to interrupt until released)
        val jobA = vm.importFromStream("slow_evidence.json") {
            slowStarted.countDown()
            allowSlowFinish.await(3, TimeUnit.SECONDS)
            ByteArrayInputStream(evidenceRaw)
        }
        assertTrue(slowStarted.await(2, TimeUnit.SECONDS))

        // Newer import B finishes immediately
        val jobB = vm.importFromStream("fast_proposal.json") {
            ByteArrayInputStream(proposalRaw)
        }
        runBlocking { jobB.join() }

        assertTrue(vm.uiState.value is ResearchWorkspaceUiState.ProposalLoaded)

        // Release stale slow import A and wait for it to unwind
        allowSlowFinish.countDown()
        runBlocking { jobA.join() }

        // State must still reflect newer import B
        assertTrue(vm.uiState.value is ResearchWorkspaceUiState.ProposalLoaded)
        val loaded = vm.uiState.value as ResearchWorkspaceUiState.ProposalLoaded
        assertEquals("fast_proposal.json", loaded.sourceLabel)
    }

    @Test
    fun t08_failedImportClearsPreviouslyVerifiedEvidence() {
        val vm = newViewModel()
        val evidenceRaw = readFixture("evidence_evaluated.json").toByteArray(StandardCharsets.UTF_8)

        awaitJob(vm, "evidence_evaluated.json") { ByteArrayInputStream(evidenceRaw) }
        assertTrue(vm.uiState.value is ResearchWorkspaceUiState.EvidenceLoaded)

        awaitJob(vm, "corrupt.json") { ByteArrayInputStream("{\"bad\":".toByteArray(StandardCharsets.UTF_8)) }
        assertTrue(vm.uiState.value is ResearchWorkspaceUiState.ImportRejected)
    }

    @Test
    fun t09_clearWorkspaceResetsToEmptyAndInvalidatesPendingImport() {
        val vm = newViewModel()
        val proposalRaw = readFixture("proposal_valid.json").toByteArray(StandardCharsets.UTF_8)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)

        val slowJob = vm.importFromStream("pending.json") {
            started.countDown()
            release.await(3, TimeUnit.SECONDS)
            ByteArrayInputStream(proposalRaw)
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))

        vm.clearWorkspace()
        assertEquals(ResearchWorkspaceUiState.Empty, vm.uiState.value)

        release.countDown()
        runBlocking { slowJob.join() }

        assertEquals(ResearchWorkspaceUiState.Empty, vm.uiState.value)
    }
}
