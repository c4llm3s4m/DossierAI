package com.siam.dossierai.research

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.siam.dossierai.research.interchange.AggregateResultsStatus
import com.siam.dossierai.research.interchange.ExperimentDecisionStatus
import com.siam.dossierai.research.interchange.GovernanceStatus
import com.siam.dossierai.research.interchange.ResearchInterchangeConstants
import com.siam.dossierai.research.interchange.ResearchInterchangeImportResult
import com.siam.dossierai.research.interchange.ResearchInterchangeIssue
import com.siam.dossierai.research.interchange.ResearchInterchangeSeverity
import com.siam.dossierai.research.interchange.ResearchInterchangeValidator
import com.siam.dossierai.research.interchange.SafeAggregateResultsProjection
import com.siam.dossierai.ui.DossierAppRoot
import com.siam.dossierai.ui.DossierViewModel
import com.siam.dossierai.ui.PipelineStage
import com.siam.dossierai.ui.research.EvidenceViewer
import com.siam.dossierai.ui.research.ProposalPreview
import com.siam.dossierai.ui.research.ResearchRejectedView
import com.siam.dossierai.ui.research.ResearchWorkspaceScreen
import com.siam.dossierai.ui.research.ResearchWorkspaceUiState
import com.siam.dossierai.ui.research.ResearchWorkspaceViewModel
import com.siam.dossierai.ui.theme.DossierAITheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onRoot

@RunWith(AndroidJUnit4::class)
class ResearchWorkspaceComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun readFixture(name: String): String {
        val stream = javaClass.classLoader!!.getResourceAsStream("interchange/$name")
            ?: error("Missing golden fixture resource: interchange/$name")
        return stream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    }

    private fun awaitImport(vm: ResearchWorkspaceViewModel, name: String, raw: String) {
        val job = vm.importFromStream(sourceLabel = name) {
            ByteArrayInputStream(raw.toByteArray(StandardCharsets.UTF_8))
        }
        runBlocking { job.join() }
    }

    @Test
    fun proposalPreview_displaysMandatoryNonExecutionLabelsAndMutationCountOnly() {
        val vm = ResearchWorkspaceViewModel()
        val raw = readFixture("proposal_valid.json")

        composeRule.setContent {
            DossierAITheme {
                ResearchWorkspaceScreen(viewModel = vm)
            }
        }

        awaitImport(vm, "proposal_valid.json", raw)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("proposal_badge_not_executed").assertIsDisplayed()
        composeRule.onNodeWithTag("proposal_badge_not_approved").assertIsDisplayed()
        composeRule.onNodeWithTag("proposal_badge_validation_not_performed").assertIsDisplayed()
        composeRule.onNodeWithText("NOT EXECUTED").assertIsDisplayed()
        composeRule.onNodeWithText("NOT APPROVED").assertIsDisplayed()
        composeRule.onNodeWithText("SCIENTIFIC VALIDATION NOT PERFORMED").assertIsDisplayed()

        composeRule.onNodeWithTag("proposal_mutation_count").assertIsDisplayed()
        composeRule.onNode(
            hasText("1") and hasAnyAncestor(hasTestTag("proposal_mutation_count")),
            useUnmergedTree = true
        ).assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("rule.condition.crowd.min", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("70.0", substring = true).fetchSemanticsNodes().size)

        composeRule.onNodeWithTag("proposal_preview_list")
            .performScrollToKey("proposal_integrity")
        composeRule.onNodeWithText("Content integrity: Verified").assertIsDisplayed()
        composeRule.onNodeWithText("Source authenticity: Not established").assertIsDisplayed()

        // Strictly zero execution / submission / deployment actions
        assertEquals(0, composeRule.onAllNodesWithText("Execute", ignoreCase = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Submit", ignoreCase = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Deploy", ignoreCase = true).fetchSemanticsNodes().size)
    }

    @Test
    fun evidenceViewer_displaysIndependentDimensionsSafeguardsFoldsWarningsLimitationsAndHashes() {
        val vm = ResearchWorkspaceViewModel()
        val raw = readFixture("evidence_evaluated.json")

        composeRule.setContent {
            DossierAITheme {
                ResearchWorkspaceScreen(viewModel = vm)
            }
        }

        awaitImport(vm, "evidence_evaluated.json", raw)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("evidence_safeguards_card").assertIsDisplayed()
        composeRule.onNodeWithText("Scientific acceptance != Governance confirmation.").assertIsDisplayed()
        composeRule.onNodeWithText("Governance confirmation != Production approval.").assertIsDisplayed()
        composeRule.onNodeWithText("Integrity verified != Source authenticated.").assertIsDisplayed()

        composeRule.onNodeWithTag("evidence_evaluation_status").assert(hasText("EVALUATED", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_scientific_status").assert(hasText("ACCEPTED_FOR_REVIEW", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_governance_status").assert(hasText("ELIGIBLE_FOR_CONFIRMATION", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithText("NOT DEPLOYMENT APPROVED").assertIsDisplayed()

        val list = composeRule.onNodeWithTag("evidence_viewer_list")
        list.performScrollToNode(hasTestTag("evidence_fold_0"))
        composeRule.onNodeWithTag("evidence_fold_0").assertIsDisplayed()
        list.performScrollToNode(hasTestTag("evidence_fold_1"))
        composeRule.onNodeWithTag("evidence_fold_1").assertIsDisplayed()

        list.performScrollToNode(hasTestTag("evidence_statistical_warnings"))
        composeRule.onNodeWithTag("evidence_statistical_warnings").assertIsDisplayed()

        list.performScrollToNode(hasTestTag("evidence_scientific_limitations"))
        composeRule.onNodeWithTag("evidence_scientific_limitations").assertIsDisplayed()

        list.performScrollToNode(hasTestTag("evidence_reproducibility_integrity"))
        composeRule.onNodeWithTag("evidence_reproducibility_integrity").assertIsDisplayed()
        composeRule.onNodeWithText("Content integrity: Verified").assertIsDisplayed()
        composeRule.onNodeWithText("Source authenticity: Not established").assertIsDisplayed()

        val loaded = vm.uiState.value as ResearchWorkspaceUiState.EvidenceLoaded
        composeRule.onNodeWithText(loaded.presentation.scientificResultHash).assertIsDisplayed()
        composeRule.onNodeWithText(loaded.presentation.sourceRecordIntegrityHash).assertIsDisplayed()
        composeRule.onNodeWithText(loaded.presentation.envelopeIntegrityHash).assertIsDisplayed()
        composeRule.onNodeWithText(loaded.presentation.datasetFingerprintSha256).assertIsDisplayed()
    }

    @Test
    fun evidenceViewer_preservesNegativeInconclusiveAndNonEvaluatedFindings() {
        val vm = ResearchWorkspaceViewModel()
        composeRule.setContent {
            DossierAITheme {
                ResearchWorkspaceScreen(viewModel = vm)
            }
        }

        // Negative finding
        awaitImport(vm, "evidence_negative.json", readFixture("evidence_negative.json"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("evidence_scientific_status").assert(hasText("FALSIFIED", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_governance_status").assert(hasText("NOT_CONFIRMED", substring = true)).assertIsDisplayed()

        // Inconclusive finding
        awaitImport(vm, "evidence_inconclusive.json", readFixture("evidence_inconclusive.json"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("evidence_scientific_status").assert(hasText("INCONCLUSIVE", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_governance_status").assert(hasText("INCONCLUSIVE", substring = true)).assertIsDisplayed()

        // Non-evaluated absent finding
        awaitImport(vm, "evidence_non_evaluated_absent.json", readFixture("evidence_non_evaluated_absent.json"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("evidence_evaluation_status").assert(hasText("Not evaluated", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_scientific_status").assert(hasText("INVALID", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_governance_status").assert(hasText("GOVERNANCE_BLOCKED", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_viewer_list").performScrollToKey("section_b_evaluation")
        composeRule.onNodeWithTag("evidence_absence_reason").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("Candidate Arm").fetchSemanticsNodes().size)
    }

    @Test
    fun evidenceViewer_rendersNotAvailableForMissingNullableMetrics() {
        val validator = ResearchInterchangeValidator()
        val imported = validator.import(readFixture("evidence_evaluated.json"))
            as ResearchInterchangeImportResult.EvidenceImported
        val original = imported.result.presentation
        val candidateNullMetrics = original.aggregateResults.candidate!!.copy(
            winRatePct = null,
            profitFactor = null,
            probMeanGtZero = null
        )
        val withNulls = original.copy(
            aggregateResults = original.aggregateResults.copy(candidate = candidateNullMetrics)
        )

        composeRule.setContent {
            DossierAITheme {
                EvidenceViewer(
                    state = ResearchWorkspaceUiState.EvidenceLoaded(
                        presentation = withNulls,
                        warnings = emptyList(),
                        compatibilityVerified = true,
                        scientificValidationStatus = imported.result.scientificValidationStatus,
                        sourceLabel = "null_metrics_check.json"
                    )
                )
            }
        }

        composeRule.onNodeWithTag("evidence_viewer_list").performScrollToKey("section_e_comparison")
        assertTrue(
            composeRule.onAllNodesWithText("Not available").fetchSemanticsNodes().size >= 3
        )
    }

    @Test
    fun rejectedView_rendersStructuredErrorsAndClearsStaleEvidence() {
        val vm = ResearchWorkspaceViewModel()
        composeRule.setContent {
            DossierAITheme {
                ResearchWorkspaceScreen(viewModel = vm)
            }
        }

        // First load valid evidence
        awaitImport(vm, "evidence_evaluated.json", readFixture("evidence_evaluated.json"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("evidence_viewer_list").assertIsDisplayed()

        // Invalid JSON clears prior evidence and displays structured failure
        awaitImport(vm, "broken.json", "{bad json")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("research_import_rejected_card").assertIsDisplayed()
        composeRule.onNodeWithText("MALFORMED_JSON").assertIsDisplayed()
        composeRule.onNodeWithText("Field: $").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("evidence_viewer_list").fetchSemanticsNodes().size)

        // Unsupported version
        val badVer = readFixture("proposal_valid.json")
            .replace("\"research_interchange_v1\"", "\"research_interchange_v2\"")
        awaitImport(vm, "bad_version.json", badVer)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("UNSUPPORTED_INTERCHANGE_VERSION").assertIsDisplayed()
        composeRule.onNodeWithText("Field: interchangeVersion").assertIsDisplayed()

        // Oversized payload
        val oversized = ByteArray(ResearchInterchangeConstants.MAX_PROPOSAL_UTF8_BYTES + 1024) { ' '.code.toByte() }
        val bigJob = vm.importFromStream(
            sourceLabel = "oversized.json",
            maxBytes = ResearchInterchangeConstants.MAX_PROPOSAL_UTF8_BYTES
        ) {
            ByteArrayInputStream(oversized)
        }
        runBlocking { bigJob.join() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("PAYLOAD_TOO_LARGE").assertIsDisplayed()
    }

    @Test
    fun portraitNavigation_preservesDiagnosticsStateTabPreviewAndResearchState() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val dossierVm = DossierViewModel(app)
        val researchVm = ResearchWorkspaceViewModel()

        composeRule.setContent {
            DossierAITheme {
                Box(modifier = Modifier.size(411.dp, 891.dp)) {
                    DossierAppRoot(
                        dossierViewModel = dossierVm,
                        researchViewModel = researchVm
                    )
                }
            }
        }

        // Load sample diagnostic report & switch to A4 Preview & Export portrait tab
        composeRule.runOnIdle {
            dossierVm.loadSamplePerpRadarReport()
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            dossierVm.uiState.value.previewHtml != null
        }
        composeRule.waitForIdle()

        val originalInput = dossierVm.uiState.value.inputText
        val originalPreviewHtml = dossierVm.uiState.value.previewHtml
        assertTrue(originalInput.isNotBlank())
        assertNotNull(originalPreviewHtml)

        composeRule.onNodeWithTag("portrait_tab_PREVIEW_AND_EXPORT").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostic_preview_pane").assertIsDisplayed()

        // Navigate to Research & import proposal
        composeRule.onNodeWithTag("nav_research").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("research_workspace_screen").assertIsDisplayed()

        awaitImport(researchVm, "proposal_valid.json", readFixture("proposal_valid.json"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("proposal_preview_list").assertIsDisplayed()

        // Verify diagnostic state untouched by research import
        assertEquals(originalInput, dossierVm.uiState.value.inputText)
        assertEquals(originalPreviewHtml, dossierVm.uiState.value.previewHtml)

        // Return to Diagnostics -> previous portrait tab (A4 Preview & Export) & state must be restored
        composeRule.onNodeWithTag("nav_diagnostics").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostic_preview_pane").assertIsDisplayed()
        assertEquals(originalInput, dossierVm.uiState.value.inputText)
        assertEquals(originalPreviewHtml, dossierVm.uiState.value.previewHtml)

        // Modify diagnostics input; research state must remain untouched
        val researchStateBefore = researchVm.uiState.value
        composeRule.onNodeWithTag("portrait_tab_SOURCE_AND_ENGINE").performClick()
        composeRule.runOnIdle {
            dossierVm.onInputTextChanged("Updated diagnostic text check")
        }
        composeRule.waitForIdle()
        assertEquals(researchStateBefore, researchVm.uiState.value)

        // Return to Research; proposal preview still preserved
        composeRule.onNodeWithTag("nav_research").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("proposal_preview_list").assertIsDisplayed()
    }

    @Test
    fun landscapeNavigationAndInflightImport_preserveTwoPaneAndNoCorruption() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val dossierVm = DossierViewModel(app)
        val researchVm = ResearchWorkspaceViewModel()

        composeRule.setContent {
            DossierAITheme {
                DeviceConfigurationOverride(
                    DeviceConfigurationOverride.ForcedSize(DpSize(960.dp, 600.dp))
                ) {
                    DossierAppRoot(
                        dossierViewModel = dossierVm,
                        researchViewModel = researchVm
                    )
                }
            }
        }

        composeRule.runOnIdle {
            dossierVm.loadSamplePerpRadarReport()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostic_landscape_two_pane").assertIsDisplayed()
        val expectedInput = dossierVm.uiState.value.inputText

        // Navigate to Research and start slow import
        composeRule.onNodeWithTag("nav_research").performClick()
        composeRule.waitForIdle()

        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val evidenceRaw = readFixture("evidence_evaluated.json").toByteArray(StandardCharsets.UTF_8)
        val job = researchVm.importFromStream("inflight.json") {
            started.countDown()
            release.await(3, TimeUnit.SECONDS)
            ByteArrayInputStream(evidenceRaw)
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))

        // Switch back to Diagnostics while import is in flight
        composeRule.onNodeWithTag("nav_diagnostics").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostic_landscape_two_pane").assertIsDisplayed()
        assertEquals(expectedInput, dossierVm.uiState.value.inputText)

        // Release in-flight import and wait for completion
        release.countDown()
        runBlocking { job.join() }

        // Diagnostics state remains untouched; Research shows completed EvidenceLoaded
        assertEquals(expectedInput, dossierVm.uiState.value.inputText)
        composeRule.onNodeWithTag("nav_research").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("evidence_viewer_list").assertIsDisplayed()
    }

    private fun assertWithinNarrowWidth(tag: String, maxWidthDp: Float) {
        val maxPx = with(composeRule.density) { maxWidthDp.dp.toPx() } + 2f
        val bounds = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        assertTrue("Expected $tag width > 0 but was ${bounds.width}", bounds.width > 0f)
        assertTrue("Expected $tag left >= 0 but was ${bounds.left}", bounds.left >= -1f)
        assertTrue(
            "Expected $tag right <= $maxPx px (${maxWidthDp}dp) but was ${bounds.right}",
            bounds.right <= maxPx
        )
    }

    private fun assertTextWithinNarrowWidth(text: String, maxWidthDp: Float) {
        val maxPx = with(composeRule.density) { maxWidthDp.dp.toPx() } + 2f
        val node = composeRule.onNodeWithText(text, substring = false)
        node.assertIsDisplayed()
        val bounds = node.fetchSemanticsNode().boundsInRoot
        assertTrue("Expected '$text' width > 0", bounds.width > 0f)
        assertTrue(
            "Expected '$text' right <= $maxPx px (${maxWidthDp}dp) but was ${bounds.right}",
            bounds.right <= maxPx
        )
    }

    @Test
    fun narrowPhoneWidths_renderWorkspaceAndLongErrorCodesWithoutOverflowOrClipping() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val dossierVm = DossierViewModel(app)
        val researchVm = ResearchWorkspaceViewModel()

        composeRule.setContent {
            DossierAITheme {
                DeviceConfigurationOverride(
                    DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp))
                ) {
                    DossierAppRoot(
                        dossierViewModel = dossierVm,
                        researchViewModel = researchVm
                    )
                }
            }
        }

        // Top-level bottom navigation and Diagnostics portrait tabs fit at 320.dp
        composeRule.onNodeWithTag("app_destination_bar").assertIsDisplayed()
        assertWithinNarrowWidth("nav_diagnostics", 320f)
        assertWithinNarrowWidth("nav_research", 320f)
        assertWithinNarrowWidth("portrait_tab_SOURCE_AND_ENGINE", 320f)
        assertWithinNarrowWidth("portrait_tab_PREVIEW_AND_EXPORT", 320f)

        // Switch to Research at 320.dp
        composeRule.onNodeWithTag("nav_research").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("research_workspace_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("research_empty_state").assertIsDisplayed()
        assertWithinNarrowWidth("research_import_button", 320f)
        assertWithinNarrowWidth("research_empty_state", 320f)

        // Load proposal at 320.dp and verify header actions + badges + hashes fit cleanly
        awaitImport(researchVm, "proposal_valid.json", readFixture("proposal_valid.json"))
        composeRule.waitForIdle()
        assertWithinNarrowWidth("research_clear_button", 320f)
        assertWithinNarrowWidth("research_import_button", 320f)
        assertWithinNarrowWidth("proposal_badge_not_executed", 320f)
        assertWithinNarrowWidth("proposal_badge_not_approved", 320f)
        assertWithinNarrowWidth("proposal_badge_validation_not_performed", 320f)

        composeRule.onNodeWithTag("proposal_preview_list").performScrollToKey("proposal_integrity")
        composeRule.onNodeWithText("Content integrity: Verified").assertIsDisplayed()
        assertWithinNarrowWidth("proposal_integrity_labels", 320f)

        // Import malformed JSON at 320.dp and verify rejected card wraps within 320.dp
        awaitImport(researchVm, "broken.json", "{bad json")
        composeRule.waitForIdle()
        assertWithinNarrowWidth("research_import_rejected_card", 320f)
        assertWithinNarrowWidth("research_issue_0", 320f)
        assertTextWithinNarrowWidth("ERROR", 320f)
    }

    @Test
    fun narrowPhone_longErrorCode_wrapsWithoutClippingSeverityBadge() {
        composeRule.setContent {
            DossierAITheme {
                DeviceConfigurationOverride(
                    DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp))
                ) {
                    ResearchRejectedView(
                        state = ResearchWorkspaceUiState.ImportRejected(
                            envelopeType = null,
                            errors = listOf(
                                ResearchInterchangeIssue(
                                    errorCode = "FORBIDDEN_RAW_OBSERVATION_FIELD_PRESENT_ON_NARROW_PHONE",
                                    fieldPath = "evidence.trainingObservations.nested.deeply[0].payload",
                                    message = "Long rejection message confirming error code and severity badge wrap cleanly without clipping at 320dp.",
                                    severity = ResearchInterchangeSeverity.ERROR
                                )
                            ),
                            sourceLabel = "very_long_filename_for_narrow_phone_rejection_test.json"
                        )
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertWithinNarrowWidth("research_import_rejected_card", 320f)
        assertWithinNarrowWidth("research_issue_0", 320f)
        assertTextWithinNarrowWidth("ERROR", 320f)
    }

    @Test
    fun narrowPhone_evidenceViewer_prominentNegativeAndInconclusiveOutcomes() {
        val researchVm = ResearchWorkspaceViewModel()

        composeRule.setContent {
            DossierAITheme {
                DeviceConfigurationOverride(
                    DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp))
                ) {
                    ResearchWorkspaceScreen(viewModel = researchVm)
                }
            }
        }

        // Negative outcome: prominent callout + all 3 status dimensions visible above the fold at 320dp
        awaitImport(researchVm, "evidence_negative.json", readFixture("evidence_negative.json"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("evidence_outcome_callout").assertIsDisplayed()
        composeRule.onNodeWithText("NEGATIVE / UNCONFIRMED OUTCOME").assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_evaluation_status").assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_scientific_status").assert(hasText("FALSIFIED", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_governance_status").assert(hasText("NOT_CONFIRMED", substring = true)).assertIsDisplayed()
        assertWithinNarrowWidth("evidence_outcome_callout", 320f)
        assertWithinNarrowWidth("evidence_status_dimensions", 320f)

        // Inconclusive outcome: prominent callout + both INCONCLUSIVE dimensions visible above the fold at 320dp
        awaitImport(researchVm, "evidence_inconclusive.json", readFixture("evidence_inconclusive.json"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("evidence_outcome_callout").assertIsDisplayed()
        composeRule.onNodeWithText("INCONCLUSIVE OUTCOME — NOT CONFIRMED").assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_scientific_status").assert(hasText("INCONCLUSIVE", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_governance_status").assert(hasText("INCONCLUSIVE", substring = true)).assertIsDisplayed()
        assertWithinNarrowWidth("evidence_outcome_callout", 320f)

        // Non-evaluated absent outcome: prominent unavailable callout + Not evaluated visible above the fold at 320dp
        awaitImport(researchVm, "evidence_non_evaluated_absent.json", readFixture("evidence_non_evaluated_absent.json"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("evidence_outcome_callout").assertIsDisplayed()
        composeRule.onNodeWithText("NOT EVALUATED — SCIENTIFIC RESULT UNAVAILABLE").assertIsDisplayed()
        assertEquals(
            0,
            composeRule.onAllNodesWithText("NEGATIVE", substring = true, ignoreCase = true)
                .fetchSemanticsNodes().size
        )
        composeRule.onNodeWithTag("evidence_evaluation_status").assert(hasText("Not evaluated", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_scientific_status").assert(hasText("INVALID", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_governance_status").assert(hasText("GOVERNANCE_BLOCKED", substring = true)).assertIsDisplayed()
    }

    @Test
    fun nonEvaluatedAbsent_doesNotProduceNegativeOutcomeLabel() {
        val validator = ResearchInterchangeValidator()
        val imported = validator.import(readFixture("evidence_non_evaluated_absent.json"))
            as ResearchInterchangeImportResult.EvidenceImported
        val absenceReason = "Walk-forward evaluator was skipped pending dataset completeness check."
        val presentation = imported.result.presentation.copy(
            scientificDecisionStatus = ExperimentDecisionStatus.INCONCLUSIVE,
            scientificSummary = "Evaluation did not run; no scientific conclusion drawn.",
            governanceStatus = GovernanceStatus.EXPLORATORY,
            governanceSummary = "Exploratory status preserved while awaiting evaluation.",
            aggregateResultsStatus = AggregateResultsStatus.NON_EVALUATED_ABSENT,
            absenceReason = absenceReason,
            aggregateResults = SafeAggregateResultsProjection(
                status = AggregateResultsStatus.NON_EVALUATED_ABSENT,
                absenceReason = absenceReason
            ),
            foldResults = emptyList()
        )

        composeRule.setContent {
            DossierAITheme {
                EvidenceViewer(
                    state = ResearchWorkspaceUiState.EvidenceLoaded(
                        presentation = presentation,
                        warnings = emptyList(),
                        compatibilityVerified = true,
                        scientificValidationStatus = imported.result.scientificValidationStatus,
                        sourceLabel = "non_eval_absent_regression.json"
                    )
                )
            }
        }

        composeRule.onNodeWithTag("evidence_outcome_callout").assertIsDisplayed()
        composeRule.onNodeWithText("NOT EVALUATED — SCIENTIFIC RESULT UNAVAILABLE").assertIsDisplayed()
        composeRule.onNode(
            hasText(absenceReason) and hasAnyAncestor(hasTestTag("evidence_outcome_callout"))
        ).assertIsDisplayed()
        assertEquals(
            0,
            composeRule.onAllNodesWithText("NEGATIVE", substring = true, ignoreCase = true)
                .fetchSemanticsNodes().size
        )
        composeRule.onNodeWithTag("evidence_evaluation_status").assert(hasText("Not evaluated", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_scientific_status").assert(hasText("INCONCLUSIVE", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_governance_status").assert(hasText("EXPLORATORY", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithTag("evidence_viewer_list").performScrollToKey("section_b_evaluation")
        composeRule.onNode(
            hasText(absenceReason) and hasAnyAncestor(hasTestTag("evidence_absence_reason"))
        ).assertIsDisplayed()
    }

    @Test
    fun narrowPhone_evidenceViewer_longWarningsAndIdentifiersWrapWithoutClipping() {
        val validator = ResearchInterchangeValidator()
        val imported = validator.import(readFixture("evidence_evaluated.json"))
            as ResearchInterchangeImportResult.EvidenceImported
        val longExperimentId = "exp_perpradar_narrow_width_stress_identifier_2026_calibration_alpha_beta_gamma_001"
        val longExecutionId = "exec_run_9f8e7d6c5b4a3210_unbroken_identifier_for_narrow_phone_wrapping_check_999"
        val longStatWarning = "Long multi-sentence statistical warning: Sample size across walk-forward folds exhibits regime concentration and overlapping signal clustering that requires conservative non-promotional interpretation at narrow phone widths."
        val longEvaluatorNotice = "Evaluates deterministic rule predicates over historical conditional observations only; excludes exchange queue priority, funding rate shocks, liquidation cascades, and live orderbook slippage."
        val longLimitation = "Long scientific limitation: Historical conditional evaluation does not validate multi-venue execution resilience or sudden tail-risk correlation spikes."

        val stressed = imported.result.presentation.copy(
            experimentId = longExperimentId,
            executionId = longExecutionId,
            statisticalWarnings = listOf(longStatWarning),
            evaluatorLimitationNotice = longEvaluatorNotice,
            scientificLimitations = listOf(longLimitation)
        )

        composeRule.setContent {
            DossierAITheme {
                DeviceConfigurationOverride(
                    DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp))
                ) {
                    EvidenceViewer(
                        state = ResearchWorkspaceUiState.EvidenceLoaded(
                            presentation = stressed,
                            warnings = imported.result.warnings,
                            compatibilityVerified = true,
                            scientificValidationStatus = imported.result.scientificValidationStatus,
                            sourceLabel = "long_identifiers_and_warnings_narrow_check.json"
                        )
                    )
                }
            }
        }

        val list = composeRule.onNodeWithTag("evidence_viewer_list")
        list.performScrollToKey("section_a_identity")
        assertTextWithinNarrowWidth(longExperimentId, 320f)
        assertTextWithinNarrowWidth(longExecutionId, 320f)

        list.performScrollToKey("section_g_warnings")
        assertTextWithinNarrowWidth("• $longStatWarning", 320f)

        list.performScrollToKey("section_h_limitations")
        assertTextWithinNarrowWidth(longEvaluatorNotice, 320f)
        assertTextWithinNarrowWidth("• $longLimitation", 320f)

        list.performScrollToKey("section_i_integrity")
        assertTextWithinNarrowWidth(stressed.scientificResultHash, 320f)
        assertTextWithinNarrowWidth(stressed.sourceRecordIntegrityHash, 320f)
        assertTextWithinNarrowWidth(stressed.envelopeIntegrityHash, 320f)
        assertTextWithinNarrowWidth(stressed.datasetFingerprintSha256, 320f)
    }

    @Test
    fun existingPdfWorkflow_generatesValidPdfAndPreservesAcrossDestinationSwitches() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val dossierVm = DossierViewModel(app)
        val researchVm = ResearchWorkspaceViewModel()

        composeRule.setContent {
            DossierAITheme {
                DeviceConfigurationOverride(
                    DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 740.dp))
                ) {
                    DossierAppRoot(
                        dossierViewModel = dossierVm,
                        researchViewModel = researchVm
                    )
                }
            }
        }

        composeRule.runOnIdle {
            dossierVm.loadSamplePerpRadarReport()
            dossierVm.generateDiagnosticPdf()
        }

        composeRule.waitUntil(timeoutMillis = 25_000) {
            val state = dossierVm.uiState.value
            !state.isGenerating && state.pipelineStage == PipelineStage.COMPLETED
        }
        composeRule.waitForIdle()

        val afterExportState = dossierVm.uiState.value
        val exportedPdf = afterExportState.exportedPdf
        assertNotNull("Expected generated PDF artifact", exportedPdf)
        assertTrue("Expected PDF file to exist on disk", exportedPdf!!.file.exists())
        assertTrue("Expected non-trivial PDF size (>1KB), got ${exportedPdf.sizeBytes}", exportedPdf.sizeBytes > 1024L)
        val header = exportedPdf.file.inputStream().use { stream ->
            val buf = ByteArray(4)
            val read = stream.read(buf)
            if (read == 4) String(buf, StandardCharsets.US_ASCII) else ""
        }
        assertEquals("%PDF", header)
        assertNotNull("Expected non-null View PDF intent", dossierVm.buildViewPdfIntent())
        assertNotNull("Expected non-null Share PDF intent", dossierVm.buildSharePdfIntent())

        // Diagnostics auto-switched to A4 Preview & Export with Open/Save/Share enabled
        composeRule.onNodeWithTag("diagnostic_preview_pane").assertIsDisplayed()
        composeRule.onNodeWithText("Open").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithText("Save").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithText("Share").assertIsDisplayed().assertIsEnabled()

        // Switch to Research and load evidence
        composeRule.onNodeWithTag("nav_research").performClick()
        composeRule.waitForIdle()
        awaitImport(researchVm, "evidence_negative.json", readFixture("evidence_negative.json"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("evidence_outcome_callout").assertIsDisplayed()

        // Return to Diagnostics -> PDF preview and exported artifact remain intact
        composeRule.onNodeWithTag("nav_diagnostics").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostic_preview_pane").assertIsDisplayed()
        composeRule.onNodeWithText("Open").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithText("Save").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithText("Share").assertIsDisplayed().assertIsEnabled()
        assertEquals(exportedPdf.file.absolutePath, dossierVm.uiState.value.exportedPdf?.file?.absolutePath)

        // Return to Research -> loaded negative evidence remains preserved
        composeRule.onNodeWithTag("nav_research").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("evidence_outcome_callout").assertIsDisplayed()
        composeRule.onRoot().assertIsDisplayed()
    }

    @Test
    fun evidenceViewer_rendersAggregateMetricsAndPreservesFoldOrderingWithNegativeFold() {
        val validator = ResearchInterchangeValidator()
        val imported = validator.import(readFixture("evidence_evaluated.json"))
            as ResearchInterchangeImportResult.EvidenceImported
        val base = imported.result.presentation
        val fold0 = base.foldResults[0]
        val negativeFold1 = base.foldResults[1].copy(
            foldIndex = 1,
            candidateSummary = base.foldResults[1].candidateSummary.copy(
                meanReturnPct = -3.75,
                winRatePct = 35.00,
                hasSufficientSampleForFold = false
            )
        )
        val withNegativeFold = base.copy(foldResults = listOf(fold0, negativeFold1))

        composeRule.setContent {
            DossierAITheme {
                EvidenceViewer(
                    state = ResearchWorkspaceUiState.EvidenceLoaded(
                        presentation = withNegativeFold,
                        warnings = imported.result.warnings,
                        compatibilityVerified = true,
                        scientificValidationStatus = imported.result.scientificValidationStatus,
                        sourceLabel = "aggregate_and_fold_order_check.json"
                    )
                )
            }
        }

        val list = composeRule.onNodeWithTag("evidence_viewer_list")
        list.performScrollToKey("section_e_comparison")
        // Verify exact formatted aggregate candidate metrics from evidence_evaluated.json (89.47%, +2.28%, 38)
        composeRule.onNodeWithText("89.47%").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("+2.28%").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("38").fetchSemanticsNodes().isNotEmpty())

        // Verify fold 0 and fold 1 both render in canonical order and negative fold (-3.75%) is not hidden
        list.performScrollToKey("fold_0")
        composeRule.onNodeWithTag("evidence_fold_0").assertIsDisplayed()
        composeRule.onNodeWithText("Fold 0").assertIsDisplayed()

        list.performScrollToKey("fold_1")
        composeRule.onNodeWithTag("evidence_fold_1").assertIsDisplayed()
        composeRule.onNodeWithText("Fold 1").assertIsDisplayed()
        composeRule.onNodeWithText("-3.75%").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Insufficient").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun rapidImports_discardStaleCompletionInComposeUi() {
        val vm = ResearchWorkspaceViewModel()
        val evidenceRaw = readFixture("evidence_evaluated.json").toByteArray(StandardCharsets.UTF_8)
        val proposalRaw = readFixture("proposal_valid.json").toByteArray(StandardCharsets.UTF_8)

        composeRule.setContent {
            DossierAITheme {
                ResearchWorkspaceScreen(viewModel = vm)
            }
        }

        val slowStarted = CountDownLatch(1)
        val allowSlowFinish = CountDownLatch(1)
        val jobA = vm.importFromStream("slow_evidence.json") {
            slowStarted.countDown()
            allowSlowFinish.await(3, TimeUnit.SECONDS)
            ByteArrayInputStream(evidenceRaw)
        }
        assertTrue(slowStarted.await(2, TimeUnit.SECONDS))

        // Rapidly supersede with newer import B
        val jobB = vm.importFromStream("fast_proposal.json") {
            ByteArrayInputStream(proposalRaw)
        }
        runBlocking { jobB.join() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("proposal_badge_not_executed").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("evidence_viewer_list").fetchSemanticsNodes().size)

        // Release stale slow import A; UI must keep newer proposal import B
        allowSlowFinish.countDown()
        runBlocking { jobA.join() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("proposal_badge_not_executed").assertIsDisplayed()
        composeRule.onNodeWithText("Source file: fast_proposal.json").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("evidence_viewer_list").fetchSemanticsNodes().size)
    }

    @Test
    fun narrowPhone_proposalPreview_longIdentifiersWrapWithoutClipping() {
        val validator = ResearchInterchangeValidator()
        val imported = validator.import(readFixture("proposal_valid.json"))
            as ResearchInterchangeImportResult.ProposalImported
        val longExpId = "exp_perpradar_proposal_narrow_width_stress_identifier_2026_alpha_beta_gamma_001"
        val longFamId = "fam_perpradar_proposal_narrow_width_stress_family_identifier_2026_delta_epsilon_999"
        val stressed = imported.result.presentation.copy(
            experimentId = longExpId,
            experimentFamilyId = longFamId
        )

        composeRule.setContent {
            DossierAITheme {
                DeviceConfigurationOverride(
                    DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp))
                ) {
                    ProposalPreview(
                        state = ResearchWorkspaceUiState.ProposalLoaded(
                            presentation = stressed,
                            warnings = imported.result.warnings,
                            compatibilityVerified = true,
                            scientificValidationStatus = imported.result.scientificValidationStatus,
                            executable = false,
                            sourceLabel = "long_proposal_identifiers_320dp.json"
                        )
                    )
                }
            }
        }

        val list = composeRule.onNodeWithTag("proposal_preview_list")
        list.performScrollToKey("proposal_identity")
        assertTextWithinNarrowWidth(longExpId, 320f)
        assertTextWithinNarrowWidth(longFamId, 320f)
    }
}
