package com.siam.dossierai.data.parser

import androidx.annotation.Keep
import com.siam.dossierai.domain.model.CalloutItem
import com.siam.dossierai.domain.model.CalloutSection
import com.siam.dossierai.domain.model.ColumnSemantic
import com.siam.dossierai.domain.model.DataTableSection
import com.siam.dossierai.domain.model.KpiMetric
import com.siam.dossierai.domain.model.ReportDocument
import com.siam.dossierai.domain.model.ReportSection
import com.siam.dossierai.domain.model.Sentiment
import com.siam.dossierai.domain.model.TableCell
import com.siam.dossierai.domain.model.TableColumn
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.abs

/**
 * Deterministic parser for PerpRadarAnalyzer `DiagnosticSnapshot` JSON payloads.
 * Mirrors PerpRadarAnalyzer's exact nested `DiagnosticSnapshot` schema while retaining
 * backward-compatible fallbacks for legacy flat v1 snapshot keys.
 */
object DiagnosticSnapshotParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun isDiagnosticSnapshotJson(rawText: String): Boolean {
        val trimmed = rawText.trimStart()
        if (!trimmed.startsWith("{")) return false
        return trimmed.contains("\"systemHealth\"") &&
            (trimmed.contains("\"ruleDiagnostics\"") || trimmed.contains("\"calculatorVersion\""))
    }

    fun tryParseToReportDocument(rawText: String): ReportDocument? {
        if (!isDiagnosticSnapshotJson(rawText)) return null
        return try {
            val snapshot = json.decodeFromString<DiagnosticSnapshotDto>(rawText.trim())
            mapToReportDocument(snapshot)
        } catch (_: Throwable) {
            null
        }
    }

    fun extractSchemaVersion(rawText: String): Int {
        if (!isDiagnosticSnapshotJson(rawText)) return 1
        return try {
            json.decodeFromString<DiagnosticSnapshotDto>(rawText.trim()).schemaVersion
        } catch (_: Throwable) {
            1
        }
    }

    internal fun mapToReportDocument(snapshot: DiagnosticSnapshotDto): ReportDocument {
        val health = snapshot.systemHealth ?: SystemHealthDto()
        val regimeSummary = snapshot.regimeDiagnostics
        val portfolioVal = snapshot.portfolioValidation
        val exec = snapshot.executionDiagnostics

        val shortBaseSlice = regimeSummary?.shortBaseline
        val longBaseSlice = regimeSummary?.longBaseline
        val legacyShortBase = snapshot.shortBaseline ?: snapshot.baselines?.shortBaseline ?: health.shortBaseline
        val legacyLongBase = snapshot.longBaseline ?: snapshot.baselines?.longBaseline ?: health.longBaseline

        val shortBaseKpi = resolveBaselineKpi(
            slice = shortBaseSlice,
            healthWin = health.shortBaselineWinPct,
            healthMean = health.shortBaselineMeanPct,
            legacy = legacyShortBase
        )
        val longBaseKpi = resolveBaselineKpi(
            slice = longBaseSlice,
            healthWin = health.longBaselineWinPct,
            healthMean = health.longBaselineMeanPct,
            legacy = legacyLongBase
        )

        val portfolioRows = buildPortfolioRows(snapshot)
        val scoreTiers = buildScoreTiers(snapshot)
        val candidateRows = buildCandidateRows(snapshot)

        val p4Entry = portfolioRows.firstOrNull {
            it.id.equals("P4", ignoreCase = true) ||
                it.name.contains("P4", ignoreCase = true) ||
                it.name.contains("60", ignoreCase = true)
        } ?: portfolioRows.lastOrNull()

        val subtitleParts = buildList {
            add("Source: ${snapshot.sourceLabel}")
            add("Calculator ${snapshot.calculatorVersion}")
            snapshot.deltaFromPrevious?.summaryLine?.takeIf { it.isNotBlank() }?.let { add(it) }
        }

        val healthBadge = normalizeBracketBadge(health.status.ifBlank { "WATCH" })
        val healthSentiment = when {
            healthBadge.contains("HEALTHY") -> Sentiment.POSITIVE
            healthBadge.contains("DEGRAD") || healthBadge.contains("CRIT") || healthBadge.contains("BLEED") ->
                Sentiment.NEGATIVE
            else -> Sentiment.NEUTRAL
        }

        val p4Pf = p4Entry?.takeIf { it.trades > 0 }?.profitFactor
            ?: health.activePortfolioPf?.takeIf { (p4Entry?.trades ?: 1) > 0 }
        val p4Oos = p4Entry?.takeIf { it.trades > 0 }?.oosMeanPct
            ?: health.activePortfolioOosMeanPct?.takeIf { (p4Entry?.trades ?: 1) > 0 }

        val botClosed = exec?.totalClosed?.takeIf { it > 0 }
            ?: exec?.closedTrades?.takeIf { it > 0 }
            ?: exec?.botClosedTrades
            ?: health.botClosedTrades
            ?: 0
        val botNetOrGross = exec?.netExpectancyPct
            ?: exec?.netRoePct
            ?: exec?.netReturnPct
            ?: health.botNetExpectancyPct
            ?: exec?.grossExpectancyPct
            ?: exec?.grossRoePct
            ?: exec?.grossReturnPct
            ?: health.botGrossExpectancyPct

        val kpis = buildList {
            add(
                KpiMetric(
                    label = "System Health",
                    value = healthBadge,
                    sentiment = healthSentiment
                )
            )
            add(
                KpiMetric(
                    label = "Resolved Signals",
                    value = "${health.resolvedSignals} / ${health.totalSignals}",
                    sentiment = if (health.resolvedSignals > 0) Sentiment.NEUTRAL else Sentiment.NEGATIVE
                )
            )
            add(
                KpiMetric(
                    label = "Short Baseline",
                    value = shortBaseKpi.text,
                    sentiment = shortBaseKpi.sentiment
                )
            )
            add(
                KpiMetric(
                    label = "All Longs",
                    value = longBaseKpi.text,
                    sentiment = longBaseKpi.sentiment
                )
            )
            val p4PfText = p4Pf?.let { formatRatio(it) } ?: "--"
            val p4OosText = p4Oos?.let { formatSignedPercent(it, 2) } ?: "--"
            add(
                KpiMetric(
                    label = "Active Portfolio P4",
                    value = "PF $p4PfText • OOS $p4OosText",
                    sentiment = sentimentForNumber(p4Oos)
                )
            )
            val botValue = if (botNetOrGross != null && botClosed > 0) {
                "${formatSignedPercent(botNetOrGross, 2)} (n=$botClosed)"
            } else {
                "-- (n=$botClosed)"
            }
            add(
                KpiMetric(
                    label = "Paper Bot Net / Gross",
                    value = botValue,
                    sentiment = if (botClosed > 0) sentimentForNumber(botNetOrGross) else Sentiment.NEUTRAL
                )
            )
        }

        val sections = mutableListOf<ReportSection>()

        // Section 1 — System Health & Delta Summary
        val sec1Items = buildList {
            val awaitingCount = snapshot.researchDecisions?.awaitingObservations?.size ?: 0
            val awaitingSuffix = if (awaitingCount > 0) " | Awaiting Data: $awaitingCount" else ""
            add(
                CalloutItem(
                    label = "Rule Fleet Health",
                    value = "Active: ${health.activeRuleCount} | Healthy: ${health.healthyRuleCount} | Bleeding: ${health.bleedingRuleCount} | Disabled: ${health.disabledRuleCount}$awaitingSuffix",
                    sentiment = if (health.bleedingRuleCount > 0) Sentiment.NEGATIVE else Sentiment.POSITIVE
                )
            )
            if (health.unresolvedSignals > 0 || health.directionalResolvedCount > 0 || health.observationalAlertCount > 0) {
                add(
                    CalloutItem(
                        label = "Signal Coverage",
                        value = "Directional: ${health.directionalResolvedCount} | Observational: ${health.observationalAlertCount} | Unresolved: ${health.unresolvedSignals}",
                        sentiment = Sentiment.NEUTRAL
                    )
                )
            }
            health.statusReasons.forEachIndexed { idx, reason ->
                if (reason.isNotBlank()) {
                    add(
                        CalloutItem(
                            label = if (health.statusReasons.size == 1) "Status Reason" else "Status Reason ${idx + 1}",
                            value = reason.trim(),
                            sentiment = healthSentiment
                        )
                    )
                }
            }
            snapshot.deltaFromPrevious?.let { delta ->
                if (delta.summaryLine.isNotBlank()) {
                    add(
                        CalloutItem(
                            label = "Delta From Previous",
                            value = delta.summaryLine,
                            sentiment = Sentiment.NEUTRAL
                        )
                    )
                }
                if (delta.newlyBleedingRules.isNotEmpty()) {
                    add(
                        CalloutItem(
                            label = "Newly Bleeding Rules",
                            value = delta.newlyBleedingRules.joinToString(", "),
                            sentiment = Sentiment.NEGATIVE
                        )
                    )
                }
                if (delta.newlyHealthyRules.isNotEmpty()) {
                    add(
                        CalloutItem(
                            label = "Newly Healthy Rules",
                            value = delta.newlyHealthyRules.joinToString(", "),
                            sentiment = Sentiment.POSITIVE
                        )
                    )
                }
            }
            snapshot.schemaIntegrity?.let { integrity ->
                if (integrity.outcomesRowCount > 0 || integrity.botTradesRowCount > 0) {
                    add(
                        CalloutItem(
                            label = "Schema Integrity",
                            value = "Outcomes: ${integrity.resolvedOutcomeCount}/${integrity.outcomesRowCount} resolved (dropped ${integrity.droppedNonFiniteOutcomeCount}) | Bot Trades: ${integrity.botTradesRowCount} | Temporal Order: ${if (integrity.hasTemporalOrder) "YES" else "NO"}",
                            sentiment = if (integrity.warnings.isNotEmpty()) Sentiment.NEGATIVE else Sentiment.NEUTRAL
                        )
                    )
                }
                if (integrity.warnings.isNotEmpty()) {
                    add(
                        CalloutItem(
                            label = "Schema Integrity Warnings",
                            value = integrity.warnings.joinToString(" | "),
                            sentiment = Sentiment.NEGATIVE
                        )
                    )
                }
            }
        }
        if (sec1Items.isNotEmpty()) {
            sections += CalloutSection(
                title = "1. System Health & Delta Summary",
                items = sec1Items
            )
        }

        // Section 2 — Active Rules Performance & Signal-vs-Bot Attribution
        if (snapshot.ruleDiagnostics.isNotEmpty()) {
            sections += DataTableSection(
                heading = "2. Active Rules Performance & Signal-vs-Bot Attribution",
                columns = listOf(
                    TableColumn("Status", ColumnSemantic.STATUS_BADGE, alignRight = false),
                    TableColumn("Rule", ColumnSemantic.TEXT, alignRight = false),
                    TableColumn("Side", ColumnSemantic.TEXT, alignRight = false),
                    TableColumn("N", ColumnSemantic.SAMPLE_COUNT, alignRight = true),
                    TableColumn("Win% (95% CI)", ColumnSemantic.TEXT, alignRight = true),
                    TableColumn("RawMean%", ColumnSemantic.PNL_PERCENT, alignRight = true),
                    TableColumn("Winsor%", ColumnSemantic.PNL_PERCENT, alignRight = true),
                    TableColumn("P(>0)", ColumnSemantic.TEXT, alignRight = true),
                    TableColumn("IS->OOS", ColumnSemantic.TEXT, alignRight = true),
                    TableColumn("Stability", ColumnSemantic.STATUS_BADGE, alignRight = false),
                    TableColumn("Bot N / Gross->Net", ColumnSemantic.TEXT, alignRight = true)
                ),
                rows = snapshot.ruleDiagnostics.map { rule ->
                    val conf = rule.confidence
                    val n = conf?.n ?: rule.n
                    val effN = conf?.resolvedEffectiveN() ?: n
                    val isZeroSample = n <= 0
                    val statusBadge = mapRuleStatusBadge(rule, n)

                    val nDisplay = if (conf != null) "$n ($effN)" else n.toString()

                    val ruleTitleBase = rule.ruleName.ifBlank { rule.ruleId }
                    val ruleTitle = if (conf?.isOutlierSensitive == true) {
                        "$ruleTitleBase [OUTLIER_SENSITIVE]"
                    } else {
                        ruleTitleBase
                    }

                    val winRate = conf?.winRatePct ?: rule.winRatePct
                    val ciLow = conf?.wilsonCiLowPct ?: rule.winCiLowPct
                    val ciHigh = conf?.wilsonCiHighPct ?: rule.winCiHighPct
                    val ciText = when {
                        isZeroSample -> "--"
                        ciLow != null && ciHigh != null ->
                            "${formatPercent(winRate, 1)} (${formatPercent(ciLow, 0)}..${formatPercent(ciHigh, 0)})"
                        else -> formatPercent(winRate, 1)
                    }

                    val rawMean = conf?.rawMeanPct ?: rule.rawMeanPct
                    val winsorMean = conf?.winsorizedMeanPct ?: rule.winsorMeanPct ?: rawMean
                    val prob = conf?.probMeanGtZero ?: rule.probMeanGtZero

                    val isMean = rule.isOos?.isMeanPct ?: rule.isMeanPct
                    val oosMean = rule.isOos?.oosMeanPct ?: rule.oosMeanPct
                    val oosStatus = rule.isOos?.oosStatus?.takeIf { it.isNotBlank() }
                    val isOosText = when {
                        isZeroSample -> "--"
                        isMean != null && oosMean != null -> {
                            val core = "${formatSignedPercent(isMean, 2)}->${formatSignedPercent(oosMean, 2)}"
                            if (oosStatus != null) "$core [$oosStatus]" else core
                        }
                        else -> "--"
                    }

                    val stabilityBadge = resolveRuleStabilityBadge(rule, n)

                    val botTrades = if (rule.botTradesCount > 0) rule.botTradesCount else rule.botTrades
                    val botGross = rule.botGrossMeanPct ?: rule.botGrossPct
                    val botNet = rule.botNetMeanPct ?: rule.botNetPct
                    val botText = if (botTrades > 0) {
                        val gross = botGross?.let { formatSignedPercent(it, 2) } ?: "--"
                        val net = botNet?.let { formatSignedPercent(it, 2) } ?: "--"
                        "$botTrades / $gross->$net"
                    } else {
                        "0 / --"
                    }

                    listOf(
                        TableCell(statusBadge),
                        TableCell(ruleTitle),
                        TableCell(rule.side.ifBlank { "--" }),
                        TableCell(nDisplay, numericValue = n.toDouble()),
                        TableCell(ciText, numericValue = if (isZeroSample) null else winRate),
                        TableCell(
                            rawText = if (isZeroSample) "--" else formatSignedPercent(rawMean, 2),
                            numericValue = if (isZeroSample) null else rawMean
                        ),
                        TableCell(
                            rawText = if (isZeroSample) "--" else formatSignedPercent(winsorMean, 2),
                            numericValue = if (isZeroSample) null else winsorMean
                        ),
                        TableCell(
                            rawText = if (isZeroSample) "--" else prob?.let { formatProbability(it) } ?: "--",
                            numericValue = if (isZeroSample) null else prob
                        ),
                        TableCell(isOosText),
                        TableCell(stabilityBadge),
                        TableCell(botText)
                    )
                }
            )
        }

        val parity = portfolioVal?.bullExhaustionParity ?: snapshot.bullExhaustionParity
        val parityAndOverlapItems = buildList {
            parity?.let { p ->
                val detail = if (p.summary.isNotBlank()) {
                    p.summary
                } else {
                    val liveStr = if (p.liveRuleSummaries.isEmpty()) "none" else p.liveRuleSummaries.joinToString("; ")
                    "Recorder (n=${p.recorderBullExhaustionN}, ${formatPercent(p.recorderBullExhaustionWinPct, 1)}, ${formatSignedPercent(p.recorderBullExhaustionMeanPct, 2)}) | " +
                        "Predicate (n=${p.predicateMatchedN}, ${formatPercent(p.predicateMatchedWinPct, 1)}, ${formatSignedPercent(p.predicateMatchedMeanPct, 2)}) | " +
                        "Overlap=${p.overlappingTimestampCount} | Live: $liveStr"
                }
                val broken = p.isParityBroken || (p.recorderBullExhaustionN > 0 && p.overlappingTimestampCount == 0 && p.predicateMatchedN == 0)
                add(
                    CalloutItem(
                        label = "Bull Exhaustion Parity",
                        value = detail,
                        sentiment = if (broken) Sentiment.NEGATIVE else Sentiment.POSITIVE
                    )
                )
            }
            snapshot.ruleOverlapMatrix.forEach { overlap ->
                val ruleA = overlap.ruleNameA.ifBlank { overlap.ruleA }
                val ruleB = overlap.ruleNameB.ifBlank { overlap.ruleB }
                val jaccardPct = overlap.jaccardPct ?: if (overlap.jaccard <= 1.0) overlap.jaccard * 100.0 else overlap.jaccard
                val isHighOverlap = jaccardPct >= 25.0
                val detailText = overlap.note.ifBlank {
                    if (overlap.unionCount > 0) "Overlap ${overlap.overlapCount}/${overlap.unionCount} signals within +/-60s" else ""
                }
                if (isHighOverlap || detailText.isNotBlank()) {
                    val alertTag = if (isHighOverlap) "Jaccard >= 25% Alert: " else ""
                    add(
                        CalloutItem(
                            label = "Overlap: $ruleA vs $ruleB",
                            value = "$alertTag${String.format(Locale.US, "%.1f%%", jaccardPct)}",
                            detail = detailText.takeIf { it.isNotBlank() },
                            sentiment = if (isHighOverlap) Sentiment.NEGATIVE else Sentiment.NEUTRAL
                        )
                    )
                }
            }
        }
        if (parityAndOverlapItems.isNotEmpty()) {
            sections += CalloutSection(
                title = "Rule Parity & Overlap Diagnostics",
                items = parityAndOverlapItems
            )
        }

        // Section 3 — Portfolio Backtest (P1–P4) & Incumbent vs. Challenger
        if (portfolioRows.isNotEmpty()) {
            val includeOosAndStability = portfolioVal != null || portfolioRows.any {
                !it.oosStatus.isNullOrBlank() || !it.stability.isNullOrBlank()
            }
            val columns = buildList {
                add(TableColumn("Portfolio", ColumnSemantic.TEXT, alignRight = false))
                add(TableColumn("Trades", ColumnSemantic.SAMPLE_COUNT, alignRight = true))
                add(TableColumn("Win%", ColumnSemantic.TEXT, alignRight = true))
                add(TableColumn("Avg%", ColumnSemantic.PNL_PERCENT, alignRight = true))
                add(TableColumn("PF", ColumnSemantic.TEXT, alignRight = true))
                add(TableColumn("MaxDD%", ColumnSemantic.DRAWDOWN_PERCENT, alignRight = true))
                add(TableColumn("OOS (40%)", ColumnSemantic.TEXT, alignRight = false))
                if (includeOosAndStability) {
                    add(TableColumn("OOS Status", ColumnSemantic.STATUS_BADGE, alignRight = false))
                    add(TableColumn("Stability", ColumnSemantic.STATUS_BADGE, alignRight = false))
                }
            }
            sections += DataTableSection(
                heading = "3. Portfolio Backtest (P1–P4)",
                columns = columns,
                rows = portfolioRows.map { p ->
                    val isZero = p.trades <= 0
                    val nDisplay = if (p.effectiveN != null) "${p.trades} (${p.effectiveN})" else p.trades.toString()
                    val oosText = when {
                        isZero -> "--"
                        p.oosSummary.isNotBlank() -> p.oosSummary
                        else -> {
                            val parts = buildList {
                                p.oosTrades?.let { add("n=$it") }
                                p.oosWinRatePct?.let { add("win=${formatPercent(it, 1)}") }
                                p.oosMeanPct?.let { add("avg=${formatSignedPercent(it, 2)}") }
                                p.oosDeltaPct?.let { add("delta=${formatSignedPercent(it, 2)}") }
                            }
                            parts.joinToString(", ").ifEmpty { "--" }
                        }
                    }
                    val negDd = -abs(p.maxDrawdownPct)
                    buildList {
                        add(TableCell(p.name.ifBlank { p.id }))
                        add(TableCell(nDisplay, numericValue = p.trades.toDouble()))
                        add(TableCell(if (isZero) "--" else formatPercent(p.winRatePct, 1), numericValue = if (isZero) null else p.winRatePct))
                        add(TableCell(if (isZero) "--" else formatSignedPercent(p.avgReturnPct, 2), numericValue = if (isZero) null else p.avgReturnPct))
                        add(TableCell(if (isZero) "--" else p.profitFactor?.let { formatRatio(it) } ?: "--", numericValue = if (isZero) null else p.profitFactor))
                        add(TableCell(if (isZero) "--" else formatSignedPercent(negDd, 1), numericValue = if (isZero) null else negDd))
                        add(TableCell(oosText))
                        if (includeOosAndStability) {
                            val oosBadge = if (isZero) {
                                "[INSUFFICIENT_OOS_DATA]"
                            } else {
                                normalizeBracketBadge(p.oosStatus?.ifBlank { "INSUFFICIENT_OOS_DATA" } ?: "INSUFFICIENT_OOS_DATA")
                            }
                            val stabBadge = if (isZero) {
                                "[NOT_EVALUABLE]"
                            } else {
                                normalizeBracketBadge(p.stability?.ifBlank { if (p.trades < 10) "LOW_SAMPLE" else "WATCH" } ?: "WATCH")
                            }
                            add(TableCell(oosBadge))
                            add(TableCell(stabBadge))
                        }
                    }
                }
            )
        }

        if (scoreTiers.isNotEmpty()) {
            sections += CalloutSection(
                title = "Weighted Score Tiers",
                items = scoreTiers.map { tier ->
                    val isZero = tier.trades <= 0
                    val valText = when {
                        tier.summary.isNotBlank() -> tier.summary
                        isZero -> "n=0, --"
                        else -> "n=${tier.trades} (${formatPercent(tier.winRatePct, 1)}, ${formatSignedPercent(tier.avgReturnPct, 2)})"
                    }
                    CalloutItem(
                        label = tier.label,
                        value = valText,
                        sentiment = if (isZero) Sentiment.NEUTRAL else sentimentForNumber(tier.avgReturnPct)
                    )
                }
            )
        }

        if (candidateRows.isNotEmpty()) {
            sections += DataTableSection(
                heading = "3B. Incumbent vs. Challenger Candidates",
                columns = listOf(
                    TableColumn("Decision", ColumnSemantic.STATUS_BADGE, alignRight = false),
                    TableColumn("Candidate", ColumnSemantic.TEXT, alignRight = false),
                    TableColumn("Side", ColumnSemantic.TEXT, alignRight = false),
                    TableColumn("N", ColumnSemantic.SAMPLE_COUNT, alignRight = true),
                    TableColumn("Win%", ColumnSemantic.TEXT, alignRight = true),
                    TableColumn("Mean%", ColumnSemantic.PNL_PERCENT, alignRight = true),
                    TableColumn("P(>0)", ColumnSemantic.TEXT, alignRight = true),
                    TableColumn("OOS Status", ColumnSemantic.STATUS_BADGE, alignRight = false),
                    TableColumn("Incumbent", ColumnSemantic.TEXT, alignRight = false),
                    TableColumn("Reason", ColumnSemantic.TEXT, alignRight = false)
                ),
                rows = candidateRows.map { c ->
                    val isZero = c.n <= 0
                    val nDisplay = if (c.effectiveN != null) "${c.n} (${c.effectiveN})" else c.n.toString()
                    val decisionBadge = normalizeBracketBadge(c.decision.ifBlank { "RETEST" })
                    val oosBadge = if (isZero) {
                        "[INSUFFICIENT_OOS_DATA]"
                    } else {
                        normalizeBracketBadge(c.oosStatus?.ifBlank { "INSUFFICIENT_OOS_DATA" } ?: "INSUFFICIENT_OOS_DATA")
                    }
                    val incumbentText = if (c.incumbentName.isNotBlank() && c.incumbentMeanPct != null) {
                        "${c.incumbentName} (${formatSignedPercent(c.incumbentMeanPct, 2)})"
                    } else {
                        c.incumbentName.ifBlank { "--" }
                    }
                    listOf(
                        TableCell(decisionBadge),
                        TableCell(c.candidateName),
                        TableCell(c.side.ifBlank { "--" }),
                        TableCell(nDisplay, numericValue = c.n.toDouble()),
                        TableCell(if (isZero) "--" else formatPercent(c.winRatePct, 1), numericValue = if (isZero) null else c.winRatePct),
                        TableCell(if (isZero) "--" else formatSignedPercent(c.meanPct, 2), numericValue = if (isZero) null else c.meanPct),
                        TableCell(if (isZero) "--" else c.probMeanGtZero?.let { formatProbability(it) } ?: "--", numericValue = if (isZero) null else c.probMeanGtZero),
                        TableCell(oosBadge),
                        TableCell(incumbentText),
                        TableCell(c.reason.ifBlank { "--" })
                    )
                }
            )
        }

        // Section 4 — Market Regime Breakdowns & 2-Way Interaction Matrix (N >= 15)
        val shortRegimeRows = buildRegimeRows(
            nestedPairs = regimeSummary?.let {
                listOf(
                    "Stage" to it.shortStageSlices,
                    "Flow" to it.shortFlowRegimeSlices,
                    "OI" to it.shortOiRegimeSlices,
                    "Filter" to (it.shortVolatilitySlices + it.shortTradeabilitySlices + it.shortOi20bSlices)
                )
            },
            legacySlices = snapshot.shortRegimeBreakdown
        )
        if (shortRegimeRows.isNotEmpty()) {
            sections += buildRegimeBreakdownTable(
                heading = "4A. Short Regime Breakdown",
                slices = shortRegimeRows
            )
        }

        val longRegimeRows = buildRegimeRows(
            nestedPairs = regimeSummary?.let {
                listOf(
                    "Stage" to it.longStageSlices,
                    "Flow" to it.longFlowRegimeSlices,
                    "OI" to it.longOiRegimeSlices,
                    "Filter" to it.longTradeabilitySlices
                )
            },
            legacySlices = snapshot.longRegimeBreakdown
        )
        if (longRegimeRows.isNotEmpty()) {
            sections += buildRegimeBreakdownTable(
                heading = "4B. Long Regime Breakdown",
                slices = longRegimeRows
            )
        }

        val interactionRows = buildInteractionRows(snapshot).filter { it.n >= 15 }
        if (interactionRows.isNotEmpty()) {
            sections += DataTableSection(
                heading = "4C. 2-Way Cross-Dimension Interactions (N >= 15)",
                columns = listOf(
                    TableColumn("Matrix", ColumnSemantic.TEXT, alignRight = false),
                    TableColumn("Dim A", ColumnSemantic.TEXT, alignRight = false),
                    TableColumn("Dim B", ColumnSemantic.TEXT, alignRight = false),
                    TableColumn("N", ColumnSemantic.SAMPLE_COUNT, alignRight = true),
                    TableColumn("Win%", ColumnSemantic.TEXT, alignRight = true),
                    TableColumn("Mean%", ColumnSemantic.PNL_PERCENT, alignRight = true),
                    TableColumn("Uplift", ColumnSemantic.PNL_PERCENT, alignRight = true),
                    TableColumn("P(>0)", ColumnSemantic.TEXT, alignRight = true),
                    TableColumn("Stability", ColumnSemantic.STATUS_BADGE, alignRight = false)
                ),
                rows = interactionRows.map { item ->
                    val nDisplay = if (item.effectiveN != null) "${item.n} (${item.effectiveN})" else item.n.toString()
                    listOf(
                        TableCell(item.matrix),
                        TableCell(item.dimA),
                        TableCell(item.dimB),
                        TableCell(nDisplay, numericValue = item.n.toDouble()),
                        TableCell(formatPercent(item.winRatePct, 1), numericValue = item.winRatePct),
                        TableCell(formatSignedPercent(item.meanPct, 2), numericValue = item.meanPct),
                        TableCell(formatSignedPercent(item.upliftPct, 2), numericValue = item.upliftPct),
                        TableCell(item.probMeanGtZero?.let { formatProbability(it) } ?: "--", numericValue = item.probMeanGtZero),
                        TableCell(normalizeBracketBadge(item.stability.ifBlank { "WATCH" }))
                    )
                }
            )
        }

        // Section 5 — Symbol Diagnostics & Contribution Concentration
        snapshot.symbolDiagnostics?.let { sym ->
            val concItems = buildList {
                val warn = sym.concentrationWarning
                val warningSentiment = if (warn) Sentiment.NEGATIVE else Sentiment.NEUTRAL
                val posLine = listOfNotNull(
                    sym.top1PositiveSharePct?.let { "Top-1: ${formatPercent(it, 1)}" },
                    sym.top3PositiveSharePct?.let { "Top-3: ${formatPercent(it, 1)}" },
                    sym.top5PositiveSharePct?.let { "Top-5: ${formatPercent(it, 1)}" }
                ).joinToString(" | ")
                if (posLine.isNotBlank()) {
                    add(
                        CalloutItem(
                            label = if (warn) "[CONCENTRATION_WARNING] Positive Contribution Share" else "Positive Contribution Share",
                            value = posLine,
                            detail = if (sym.totalDistinctSymbols > 0) "Distinct symbols: ${sym.totalDistinctSymbols}" else null,
                            sentiment = warningSentiment
                        )
                    )
                }
                val negLine = listOfNotNull(
                    sym.top1NegativeSharePct?.let { "Top-1: ${formatPercent(it, 1)}" },
                    sym.top3NegativeSharePct?.let { "Top-3: ${formatPercent(it, 1)}" }
                ).joinToString(" | ")
                if (negLine.isNotBlank()) {
                    add(
                        CalloutItem(
                            label = "Negative Drag Share",
                            value = negLine,
                            sentiment = warningSentiment
                        )
                    )
                }
                if (sym.concentrationNote.isNotBlank()) {
                    add(
                        CalloutItem(
                            label = "Concentration Assessment",
                            value = sym.concentrationNote,
                            sentiment = warningSentiment
                        )
                    )
                }
            }
            if (concItems.isNotEmpty()) {
                sections += CalloutSection(
                    title = "5. Symbol Contribution Concentration",
                    items = concItems
                )
            }
            if (sym.topContributors.isNotEmpty()) {
                sections += buildSymbolDiagnosticTable(
                    heading = "5A. Top Symbol Contributors",
                    rows = sym.topContributors
                )
            }
            if (sym.worstDetractors.isNotEmpty()) {
                sections += buildSymbolDiagnosticTable(
                    heading = "5B. Worst Symbol Detractors",
                    rows = sym.worstDetractors
                )
            }
        }

        // Section 6 — Paper Bot Execution Quality & Cost Realism
        exec?.let { execution ->
            val exitRows = execution.exitReasonStats.ifEmpty { execution.exitReasons }
            if (exitRows.isNotEmpty()) {
                sections += DataTableSection(
                    heading = "6. Paper Bot Execution Quality & Cost Realism",
                    columns = listOf(
                        TableColumn("Exit Reason", ColumnSemantic.TEXT, alignRight = false),
                        TableColumn("N", ColumnSemantic.SAMPLE_COUNT, alignRight = true),
                        TableColumn("Win%", ColumnSemantic.TEXT, alignRight = true),
                        TableColumn("Gross%", ColumnSemantic.PNL_PERCENT, alignRight = true),
                        TableColumn("Net%", ColumnSemantic.PNL_PERCENT, alignRight = true),
                        TableColumn("PF", ColumnSemantic.TEXT, alignRight = true),
                        TableColumn("Avg MAE%", ColumnSemantic.DRAWDOWN_PERCENT, alignRight = true),
                        TableColumn("MFE Capture", ColumnSemantic.TEXT, alignRight = true),
                        TableColumn("Avg Dur", ColumnSemantic.TEXT, alignRight = true)
                    ),
                    rows = exitRows.map { exit ->
                        val isZero = exit.n <= 0
                        val grossVal = exit.avgGrossPnlPct ?: exit.grossPct ?: 0.0
                        val netVal = exit.avgNetPnlPct ?: exit.netPct
                        val maeRaw = exit.avgMaePct
                        val maeVal = maeRaw?.let { -abs(it) }
                        val mfeCap = when {
                            isZero -> "--"
                            exit.mfeCapturePct != null -> formatPercent(exit.mfeCapturePct, 1)
                            exit.mfeCaptureRatio != null -> formatRatio(exit.mfeCaptureRatio)
                            else -> "--"
                        }
                        val durText = when {
                            isZero -> "--"
                            exit.avgDuration.isNotBlank() -> exit.avgDuration
                            exit.avgDurationMinutes != null -> String.format(Locale.US, "%.1fm", exit.avgDurationMinutes)
                            else -> "--"
                        }
                        listOf(
                            TableCell(exit.exitReason),
                            TableCell(exit.n.toString(), numericValue = exit.n.toDouble()),
                            TableCell(if (isZero) "--" else formatPercent(exit.winRatePct, 1), numericValue = if (isZero) null else exit.winRatePct),
                            TableCell(if (isZero) "--" else formatSignedPercent(grossVal, 2), numericValue = if (isZero) null else grossVal),
                            TableCell(if (isZero || netVal == null) "--" else formatSignedPercent(netVal, 2), numericValue = if (isZero) null else netVal),
                            TableCell(if (isZero) "--" else exit.profitFactor?.let { formatRatio(it) } ?: "--", numericValue = if (isZero) null else exit.profitFactor),
                            TableCell(if (isZero || maeVal == null) "--" else formatSignedPercent(maeVal, 2), numericValue = if (isZero) null else maeVal),
                            TableCell(mfeCap, numericValue = if (isZero) null else (exit.mfeCapturePct ?: exit.mfeCaptureRatio)),
                            TableCell(durText)
                        )
                    }
                )
            }

            val allSubSlices = buildList {
                addAll(execution.contradictionScoreSlices.map { "Score · ${it.label}" to it })
                addAll(execution.contradictionStreakSlices.map { "Streak · ${it.label}" to it })
                addAll(execution.dcaTrancheSlices.map { "DCA · ${it.label}" to it })
                if (isEmpty()) {
                    addAll(execution.subSlices.map { it.label to it })
                }
            }
            val subSliceItems = buildList {
                allSubSlices.forEach { (displayLabel, slice) ->
                    val isZero = slice.n <= 0
                    val grossVal = slice.avgGrossPnlPct ?: slice.grossRoePct ?: 0.0
                    val netVal = slice.avgNetPnlPct ?: slice.netRoePct
                    val valText = when {
                        slice.summary.isNotBlank() -> slice.summary
                        isZero -> "n=0, -- win, gross --, net --, avgMAE --"
                        else -> {
                            val netStr = netVal?.let { formatSignedPercent(it, 2) } ?: "--"
                            val maeStr = slice.avgMaePct?.let { formatSignedPercent(-abs(it), 2) } ?: "--"
                            "n=${slice.n}, win=${formatPercent(slice.winRatePct, 1)}, Gross ${formatSignedPercent(grossVal, 2)} -> Net $netStr, avgMAE $maeStr"
                        }
                    }
                    add(
                        CalloutItem(
                            label = displayLabel,
                            value = valText,
                            sentiment = if (isZero) Sentiment.NEUTRAL else sentimentForNumber(netVal ?: grossVal)
                        )
                    )
                }
                val costSummary = execution.costDragSummary.ifBlank {
                    buildExecutionCostSummary(execution)
                }
                if (costSummary.isNotBlank()) {
                    add(
                        CalloutItem(
                            label = "Cost Realism & Fee Drag",
                            value = costSummary,
                            sentiment = Sentiment.NEUTRAL
                        )
                    )
                }
            }
            if (subSliceItems.isNotEmpty()) {
                sections += CalloutSection(
                    title = "6B. Execution & Contradiction Sub-Slices",
                    items = subSliceItems
                )
            }
        }

        // Section 7 — Machine-Identified Findings & Final Research Decisions
        val findingsItems = buildFindingCallouts(snapshot)
        if (findingsItems.isNotEmpty()) {
            sections += CalloutSection(
                title = "7A. Machine-Identified Findings",
                items = findingsItems
            )
        }

        snapshot.researchDecisions?.let { dec ->
            if (dec.rows.isNotEmpty()) {
                sections += DataTableSection(
                    heading = "7B. Research Decision Matrix",
                    columns = listOf(
                        TableColumn("Entity", ColumnSemantic.TEXT, alignRight = false),
                        TableColumn("Finding", ColumnSemantic.TEXT, alignRight = false),
                        TableColumn("N (Eff N)", ColumnSemantic.SAMPLE_COUNT, alignRight = true),
                        TableColumn("Evidence", ColumnSemantic.TEXT, alignRight = false),
                        TableColumn("Risk", ColumnSemantic.TEXT, alignRight = false),
                        TableColumn("State", ColumnSemantic.STATUS_BADGE, alignRight = false),
                        TableColumn("Next Action", ColumnSemantic.TEXT, alignRight = false)
                    ),
                    rows = dec.rows.map { row ->
                        val parsedN = extractLeadingInt(row.sampleText)?.toDouble()
                        listOf(
                            TableCell(row.entity),
                            TableCell(row.finding),
                            TableCell(row.sampleText, numericValue = parsedN),
                            TableCell(row.evidence),
                            TableCell(row.risk),
                            TableCell(normalizeBracketBadge(row.state)),
                            TableCell(row.recommendedAction)
                        )
                    }
                )
            }

            val decisionItems = buildFinalResearchDecisionSummaryItems(
                snapshot = snapshot,
                health = health,
                healthBadge = healthBadge,
                healthSentiment = healthSentiment,
                dec = dec
            )
            if (decisionItems.isNotEmpty()) {
                sections += CalloutSection(
                    title = "7C. Final Research Decision Summary",
                    items = decisionItems
                )
            }
        }

        // Section 8 — Methodology & Metric Definitions
        sections += CalloutSection(
            title = "8. Methodology & Metric Definitions",
            items = METHODOLOGY_ITEMS
        )

        return ReportDocument(
            title = "PERP RADAR ANALYZER — DIAGNOSTIC DOSSIER (v${snapshot.schemaVersion})",
            subtitle = subtitleParts.joinToString(" • "),
            kpis = kpis,
            sections = sections
        )
    }

    private data class KpiRenderValue(
        val text: String,
        val sentiment: Sentiment
    )

    private fun resolveBaselineKpi(
        slice: RegimeSliceDiagnosticDto?,
        healthWin: Double?,
        healthMean: Double?,
        legacy: BaselineMetricDto?
    ): KpiRenderValue {
        if (slice != null) {
            val conf = slice.confidence
            if (conf == null || conf.n <= 0) {
                return KpiRenderValue("--", Sentiment.NEUTRAL)
            }
            return KpiRenderValue(
                text = "${formatPercent(conf.winRatePct, 1)} (${formatSignedPercent(conf.rawMeanPct, 2)})",
                sentiment = sentimentForNumber(conf.rawMeanPct)
            )
        }
        if (healthWin != null && healthMean != null) {
            return KpiRenderValue(
                text = "${formatPercent(healthWin, 1)} (${formatSignedPercent(healthMean, 2)})",
                sentiment = sentimentForNumber(healthMean)
            )
        }
        return if (legacy != null && legacy.n > 0) {
            KpiRenderValue(
                text = "${formatPercent(legacy.winRatePct, 1)} (${formatSignedPercent(legacy.meanPct, 2)})",
                sentiment = sentimentForNumber(legacy.meanPct)
            )
        } else if (legacy != null) {
            KpiRenderValue(
                text = "${formatPercent(legacy.winRatePct, 1)} (${formatSignedPercent(legacy.meanPct, 2)})",
                sentiment = sentimentForNumber(legacy.meanPct)
            )
        } else {
            KpiRenderValue("--", Sentiment.NEUTRAL)
        }
    }

    private fun mapRuleStatusBadge(rule: RuleDiagnosticDto, n: Int): String {
        val opRaw = rule.operationalState.trim()
        if (opRaw.isNotEmpty()) {
            val upper = opRaw.uppercase(Locale.US)
            if (n <= 0 && (upper == "ACTIVE_HEALTHY" || upper == "HEALTHY")) {
                return "[NO_DATA]"
            }
            if (upper == "ACTIVE_HEALTHY" && n < 10) {
                return "[LOW_SAMPLE]"
            }
            return "[$upper]"
        }
        val raw = normalizeBracketBadge(rule.status.ifBlank { "WATCH" })
        if (raw == "[DISABLED]") return "[DISABLED]"
        if (raw == "[NO_DATA]") return "[NO_DATA]"
        if (raw == "[BLEEDING]" || raw == "[ACTIVE_BLEEDING]") return raw
        if (n <= 0) return "[NO_DATA]"
        if (n < 10) return "[LOW_SAMPLE]"
        if (raw == "[HEALTHY]" || raw == "[ACTIVE_HEALTHY]") {
            val prob = rule.confidence?.probMeanGtZero ?: rule.probMeanGtZero
            val lowSampleUnder20 = n < 20
            val lowProb = prob != null && prob < 0.80
            return if (lowSampleUnder20 || lowProb) "[WATCH]" else raw
        }
        return raw
    }

    private fun resolveRuleStabilityBadge(rule: RuleDiagnosticDto, n: Int): String {
        if (n <= 0) {
            val explicit = rule.researchState.ifBlank { rule.stability }.uppercase(Locale.US)
            return if (explicit == "INSUFFICIENT_SAMPLE" || explicit == "NOT_EVALUABLE") {
                "[$explicit]"
            } else {
                "[NOT_EVALUABLE]"
            }
        }
        val raw = rule.researchState.ifBlank { rule.stability }.ifBlank {
            if (n < 10) "LOW_SAMPLE" else "WATCH"
        }
        return normalizeBracketBadge(raw)
    }

    private data class ResolvedPortfolioRow(
        val id: String,
        val name: String,
        val trades: Int,
        val effectiveN: Int?,
        val winRatePct: Double,
        val avgReturnPct: Double,
        val profitFactor: Double?,
        val maxDrawdownPct: Double,
        val oosSummary: String,
        val oosTrades: Int?,
        val oosWinRatePct: Double?,
        val oosMeanPct: Double?,
        val oosDeltaPct: Double?,
        val oosStatus: String?,
        val stability: String?
    )

    private fun buildPortfolioRows(snapshot: DiagnosticSnapshotDto): List<ResolvedPortfolioRow> {
        val valSummary = snapshot.portfolioValidation
        if (valSummary != null) {
            val entries = listOfNotNull(
                valSummary.rawFade,
                valSummary.hardFiltered,
                valSummary.weightedScore50,
                valSummary.weightedScore60
            )
            if (entries.isNotEmpty()) {
                return entries.map { e ->
                    ResolvedPortfolioRow(
                        id = e.name,
                        name = e.name,
                        trades = e.totalTrades,
                        effectiveN = e.confidence?.resolvedEffectiveN(),
                        winRatePct = e.winRatePct,
                        avgReturnPct = e.avgReturnPct,
                        profitFactor = e.profitFactor,
                        maxDrawdownPct = e.maxDrawdownPct,
                        oosSummary = "",
                        oosTrades = e.isOos?.oosTrades,
                        oosWinRatePct = e.isOos?.oosWinRatePct,
                        oosMeanPct = e.isOos?.oosMeanPct,
                        oosDeltaPct = e.isOos?.resolvedDeltaPct(),
                        oosStatus = e.isOos?.oosStatus,
                        stability = e.stability
                    )
                }
            }
        }
        val legacy = snapshot.portfolioBacktest?.portfolios?.takeIf { it.isNotEmpty() }
            ?: snapshot.portfolios
        return legacy.map { p ->
            ResolvedPortfolioRow(
                id = p.id,
                name = p.name,
                trades = p.trades,
                effectiveN = null,
                winRatePct = p.winRatePct,
                avgReturnPct = p.avgReturnPct,
                profitFactor = p.profitFactor,
                maxDrawdownPct = p.maxDrawdownPct,
                oosSummary = p.oosSummary,
                oosTrades = p.oosTrades,
                oosWinRatePct = p.oosWinRatePct,
                oosMeanPct = p.oosMeanPct,
                oosDeltaPct = null,
                oosStatus = null,
                stability = null
            )
        }
    }

    private fun buildScoreTiers(snapshot: DiagnosticSnapshotDto): List<ScoreTierDto> {
        val nested = snapshot.portfolioValidation?.weightedScoreTiers.orEmpty()
        if (nested.isNotEmpty()) {
            return nested.map { t ->
                ScoreTierDto(
                    label = t.name,
                    trades = t.totalTrades,
                    winRatePct = t.winRatePct,
                    avgReturnPct = t.avgReturnPct,
                    summary = ""
                )
            }
        }
        return snapshot.portfolioBacktest?.scoreTiers?.takeIf { it.isNotEmpty() }
            ?: snapshot.scoreTiers
    }

    private data class ResolvedCandidateRow(
        val decision: String,
        val candidateName: String,
        val side: String,
        val n: Int,
        val effectiveN: Int?,
        val winRatePct: Double,
        val meanPct: Double,
        val probMeanGtZero: Double?,
        val oosStatus: String?,
        val incumbentName: String,
        val incumbentMeanPct: Double?,
        val reason: String
    )

    private fun buildCandidateRows(snapshot: DiagnosticSnapshotDto): List<ResolvedCandidateRow> {
        if (snapshot.experimentCandidates.isNotEmpty()) {
            return snapshot.experimentCandidates.map { c ->
                val conf = c.confidence
                val n = conf?.n ?: 0
                ResolvedCandidateRow(
                    decision = c.status,
                    candidateName = c.candidateName,
                    side = c.side,
                    n = n,
                    effectiveN = conf?.resolvedEffectiveN(),
                    winRatePct = conf?.winRatePct ?: 0.0,
                    meanPct = conf?.rawMeanPct ?: 0.0,
                    probMeanGtZero = conf?.probMeanGtZero,
                    oosStatus = c.isOos?.oosStatus,
                    incumbentName = c.incumbentName,
                    incumbentMeanPct = c.incumbentMeanPct,
                    reason = c.statusReason
                )
            }
        }
        val legacy = snapshot.portfolioBacktest?.candidates?.takeIf { it.isNotEmpty() }
            ?: snapshot.candidates
        return legacy.map { c ->
            ResolvedCandidateRow(
                decision = c.decision,
                candidateName = c.candidateName,
                side = c.side,
                n = c.n,
                effectiveN = null,
                winRatePct = c.winRatePct,
                meanPct = c.meanPct,
                probMeanGtZero = c.probMeanGtZero,
                oosStatus = null,
                incumbentName = c.incumbentName,
                incumbentMeanPct = null,
                reason = c.reason
            )
        }
    }

    private data class ResolvedRegimeRow(
        val dimension: String,
        val slice: String,
        val n: Int,
        val effectiveN: Int?,
        val winRatePct: Double,
        val rawMeanPct: Double,
        val winsorMeanPct: Double,
        val probMeanGtZero: Double?,
        val stability: String,
        val flags: String
    )

    private fun buildRegimeRows(
        nestedPairs: List<Pair<String, List<RegimeSliceDiagnosticDto>>>?,
        legacySlices: List<RegimeSliceDto>
    ): List<ResolvedRegimeRow> {
        if (nestedPairs != null) {
            val mapped = nestedPairs.flatMap { (dim, slices) ->
                val nonEmpty = slices.filter { (it.confidence?.n ?: 0) > 0 }
                val large = nonEmpty.filter { (it.confidence?.n ?: 0) >= 5 }
                val selected = if (large.isNotEmpty()) large else nonEmpty
                selected.map { s ->
                    val conf = s.confidence!!
                    ResolvedRegimeRow(
                        dimension = dim,
                        slice = s.label,
                        n = conf.n,
                        effectiveN = conf.resolvedEffectiveN(),
                        winRatePct = conf.winRatePct,
                        rawMeanPct = conf.rawMeanPct,
                        winsorMeanPct = conf.winsorizedMeanPct,
                        probMeanGtZero = conf.probMeanGtZero,
                        stability = s.stability.ifBlank { if (conf.n < 10) "LOW_SAMPLE" else "WATCH" },
                        flags = formatConfidenceFlags(conf)
                    )
                }
            }
            if (mapped.isNotEmpty()) return mapped
        }
        return legacySlices.map { s ->
            ResolvedRegimeRow(
                dimension = s.dimension,
                slice = s.slice,
                n = s.n,
                effectiveN = null,
                winRatePct = s.winRatePct,
                rawMeanPct = s.rawMeanPct,
                winsorMeanPct = s.winsorMeanPct ?: s.rawMeanPct,
                probMeanGtZero = s.probMeanGtZero,
                stability = s.stability.ifBlank { if (s.n < 10) "LOW_SAMPLE" else "WATCH" },
                flags = "--"
            )
        }
    }

    private data class ResolvedInteractionRow(
        val matrix: String,
        val dimA: String,
        val dimB: String,
        val n: Int,
        val effectiveN: Int?,
        val winRatePct: Double,
        val meanPct: Double,
        val upliftPct: Double,
        val probMeanGtZero: Double?,
        val stability: String
    )

    private fun buildInteractionRows(snapshot: DiagnosticSnapshotDto): List<ResolvedInteractionRow> {
        if (snapshot.interactionDiagnostics.isNotEmpty()) {
            return snapshot.interactionDiagnostics.map { item ->
                val conf = item.confidence
                ResolvedInteractionRow(
                    matrix = item.matrixType,
                    dimA = item.dimA,
                    dimB = item.dimB,
                    n = conf?.n ?: 0,
                    effectiveN = conf?.resolvedEffectiveN(),
                    winRatePct = conf?.winRatePct ?: 0.0,
                    meanPct = conf?.rawMeanPct ?: 0.0,
                    upliftPct = item.upliftVsParentPct,
                    probMeanGtZero = conf?.probMeanGtZero,
                    stability = item.stability
                )
            }
        }
        val legacy = snapshot.regimeInteractions.takeIf { it.isNotEmpty() }
            ?: snapshot.twoWayInteractions.takeIf { it.isNotEmpty() }
            ?: snapshot.interactionMatrix
        return legacy.map { item ->
            ResolvedInteractionRow(
                matrix = item.matrix,
                dimA = item.dimA,
                dimB = item.dimB,
                n = item.n,
                effectiveN = null,
                winRatePct = item.winRatePct,
                meanPct = item.meanPct,
                upliftPct = item.upliftPct,
                probMeanGtZero = item.probMeanGtZero,
                stability = item.stability
            )
        }
    }

    private fun buildExecutionCostSummary(exec: ExecutionDiagnosticsDto): String {
        val parts = buildList {
            exec.grossExpectancyPct?.let { add("Gross Exp ${formatSignedPercent(it, 2)}") }
            exec.netExpectancyPct?.let { add("Net Exp ${formatSignedPercent(it, 2)}") }
            exec.totalFeesPaidUsd?.let { add(String.format(Locale.US, "Fees \$%.2f", it)) }
            exec.totalFundingPaidUsd?.let { add(String.format(Locale.US, "Funding \$%.2f", it)) }
            exec.overallMfeCaptureRatio?.let { add("MFE Capture ${formatRatio(it)}") }
            exec.overallAvgDurationMinutes?.let { add(String.format(Locale.US, "Avg Dur %.1fm", it)) }
        }
        return parts.joinToString(" | ")
    }

    private fun buildFindingCallouts(snapshot: DiagnosticSnapshotDto): List<CalloutItem> {
        if (snapshot.researchFindings.isNotEmpty()) {
            return snapshot.researchFindings
                .sortedBy { it.priorityRank }
                .map { f ->
                    val tag = normalizeBracketBadge(f.findingType.ifBlank { "WATCH" })
                    val effN = f.confidence?.resolvedEffectiveN() ?: f.sampleN
                    val oosPart = f.oosMeanPct?.let { ", OOS=${formatSignedPercent(it, 2)}" } ?: ""
                    val findingSentiment = when {
                        tag.contains("INTERACTION_EDGE") -> Sentiment.POSITIVE
                        tag.contains("OOS_DEGRADATION") || tag.contains("TOXIC_CONCENTRATION") ||
                            tag.contains("EXECUTION_DRAG") || tag.contains("COST_EROSION") ||
                            tag.contains("OUTLIER_SENSITIVE") -> Sentiment.NEGATIVE
                        else -> Sentiment.NEUTRAL
                    }
                    CalloutItem(
                        label = "$tag ${sanitizeSnapshotText(f.dimension)}: ${sanitizeSnapshotText(f.slice)}".trim(),
                        value = "n=${f.sampleN} (effN=$effN), base=${formatSignedPercent(f.baselineMeanPct, 2)}, cand=${formatSignedPercent(f.candidateMeanPct, 2)}$oosPart, P(>0)=${formatProbability(f.probMeanGtZero)}",
                        detail = f.warnings.joinToString("; ") { sanitizeSnapshotText(it) }.takeIf { it.isNotBlank() },
                        sentiment = findingSentiment
                    )
                }
        }
        val legacyFindings = snapshot.machineFindings.takeIf { it.isNotEmpty() } ?: snapshot.findings
        return legacyFindings.map { f ->
            val tag = normalizeBracketBadge(f.code.ifBlank { f.severity.ifBlank { "WATCH" } })
            val findingSentiment = when {
                tag.contains("OOS_DEGRADATION") || tag.contains("CRITICAL") || tag.contains("BLEEDING") ||
                    f.severity.equals("HIGH", ignoreCase = true) -> Sentiment.NEGATIVE
                tag.contains("INTERACTION_EDGE") || tag.contains("HEALTHY") -> Sentiment.POSITIVE
                else -> Sentiment.NEUTRAL
            }
            CalloutItem(
                label = "$tag ${sanitizeSnapshotText(f.title)}".trim(),
                value = sanitizeSnapshotText(f.summary),
                detail = f.recommendation.takeIf { it.isNotBlank() }?.let { sanitizeSnapshotText(it) },
                sentiment = findingSentiment
            )
        }
    }

    private data class RuleLookupInfo(
        val displayName: String,
        val side: String,
        val n: Int,
        val isDisabled: Boolean
    )

    private fun buildFinalResearchDecisionSummaryItems(
        snapshot: DiagnosticSnapshotDto,
        health: SystemHealthDto,
        healthBadge: String,
        healthSentiment: Sentiment,
        dec: ResearchDecisionsDto
    ): List<CalloutItem> {
        val ruleByKey = linkedMapOf<String, RuleLookupInfo>()
        for (rule in snapshot.ruleDiagnostics) {
            val displayName = sanitizeSnapshotText(rule.ruleName.ifBlank { rule.ruleId })
            if (displayName.isBlank()) continue
            val n = rule.confidence?.n ?: rule.n
            val isDisabled = !rule.enabled ||
                rule.operationalState.equals("DISABLED", ignoreCase = true) ||
                rule.status.equals("DISABLED", ignoreCase = true)
            val info = RuleLookupInfo(
                displayName = displayName,
                side = rule.side.trim().uppercase(Locale.US),
                n = n,
                isDisabled = isDisabled
            )
            ruleByKey[normalizeEntityKey(displayName)] = info
            if (rule.ruleId.isNotBlank()) {
                ruleByKey[normalizeEntityKey(rule.ruleId)] = info
            }
        }

        // Consolidate Configured / Awaiting Data (N=0) into a single authoritative list
        val rowZeroSampleKeys = linkedSetOf<String>()
        for (row in dec.rows) {
            val rowN = extractLeadingInt(row.sampleText)
            val rowState = row.state.trim().uppercase(Locale.US)
            if (rowN == 0 || rowState == "NO_DATA" || rowState == "AWAITING_OBSERVATIONS" || rowState == "NOT_EVALUABLE") {
                val cleanedEntity = sanitizeSnapshotText(row.entity)
                val rowKey = normalizeEntityKey(cleanedEntity)
                if (rowKey.isNotBlank()) {
                    rowZeroSampleKeys += rowKey
                }
            }
        }

        val awaitingByKey = linkedMapOf<String, String>()
        fun registerAwaitingEntry(rawEntry: String, allowDisabled: Boolean = false) {
            val cleaned = sanitizeSnapshotText(rawEntry)
            if (cleaned.isBlank()) return
            if (cleaned.lowercase(Locale.US).startsWith("all awaiting-data rules")) return
            val key = normalizeEntityKey(cleaned)
            if (key.isBlank()) return
            val lookup = ruleByKey[key]
            if (!allowDisabled && lookup?.isDisabled == true && !hasExplicitAwaitingTag(cleaned)) return
            if (awaitingByKey.containsKey(key)) return
            val baseName = lookup?.displayName ?: stripTrailingStatParens(
                cleaned
                    .substringBefore(" — ")
                    .substringBefore(" - ")
                    .substringBefore(":")
                    .trim()
            )
            if (baseName.isBlank()) return
            val side = lookup?.side?.takeIf { it.isNotBlank() } ?: extractSideFromEntry(cleaned)
            awaitingByKey[key] = if (!side.isNullOrBlank()) {
                "$baseName ($side, N=0)"
            } else {
                "$baseName (N=0)"
            }
        }

        for (rawEntry in dec.awaitingObservations) {
            registerAwaitingEntry(rawEntry, allowDisabled = true)
        }
        for (rule in snapshot.ruleDiagnostics) {
            val n = rule.confidence?.n ?: rule.n
            val isDisabled = !rule.enabled ||
                rule.operationalState.equals("DISABLED", ignoreCase = true) ||
                rule.status.equals("DISABLED", ignoreCase = true)
            if (n <= 0 && !isDisabled) {
                val baseName = sanitizeSnapshotText(rule.ruleName.ifBlank { rule.ruleId })
                if (baseName.isBlank()) continue
                val key = normalizeEntityKey(baseName)
                if (!awaitingByKey.containsKey(key)) {
                    val side = rule.side.trim().uppercase(Locale.US)
                    awaitingByKey[key] = if (side.isNotBlank()) {
                        "$baseName ($side, N=0)"
                    } else {
                        "$baseName (N=0)"
                    }
                }
            }
        }
        for (row in dec.rows) {
            val rowN = extractLeadingInt(row.sampleText)
            val rowState = row.state.trim().uppercase(Locale.US)
            if (rowN == 0 || rowState == "NO_DATA" || rowState == "AWAITING_OBSERVATIONS" || rowState == "NOT_EVALUABLE") {
                registerAwaitingEntry(row.entity)
            }
        }
        val otherDecisionEntries = dec.confirmedStrengths +
            dec.confirmedWeaknesses +
            dec.uncertainLowSample +
            dec.candidateExperiments +
            dec.activeExperimentsWithData +
            dec.activeExperiments +
            dec.doNotModify
        for (raw in otherDecisionEntries) {
            val cleaned = sanitizeSnapshotText(raw)
            if (cleaned.isBlank()) continue
            val key = normalizeEntityKey(cleaned)
            val lookup = ruleByKey[key]
            val isZeroFromLookup = lookup != null && lookup.n <= 0 && !lookup.isDisabled
            if (hasAwaitingOrZeroSampleMarker(cleaned) || isZeroFromLookup || key in rowZeroSampleKeys) {
                registerAwaitingEntry(cleaned)
            }
        }
        val awaitingKeys = awaitingByKey.keys

        fun isAwaitingOrZeroSampleItem(cleaned: String, key: String): Boolean {
            if (key in awaitingKeys || key in rowZeroSampleKeys) return true
            val lookup = ruleByKey[key]
            if (lookup != null && lookup.n <= 0) return true
            return hasAwaitingOrZeroSampleMarker(cleaned)
        }

        // System Status (concise executive summary)
        val reasonsSummary = health.statusReasons
            .map { sanitizeSnapshotText(it) }
            .filter { it.isNotBlank() }
            .take(3)
            .joinToString("; ")
        val fleetPart = "${health.activeRuleCount} active (${health.healthyRuleCount} healthy, ${health.bleedingRuleCount} bleeding, ${health.disabledRuleCount} disabled)"
        val systemStatusValue = if (reasonsSummary.isNotEmpty()) {
            "$healthBadge • $fleetPart — $reasonsSummary"
        } else {
            "$healthBadge • $fleetPart"
        }

        val strengths = deduplicateNonAwaitingItems(dec.confirmedStrengths, ::isAwaitingOrZeroSampleItem)
        val weaknesses = deduplicateNonAwaitingItems(dec.confirmedWeaknesses, ::isAwaitingOrZeroSampleItem)
        val candidates = deduplicateNonAwaitingItems(dec.candidateExperiments, ::isAwaitingOrZeroSampleItem)

        // Active Experiments (N > 0 only; never duplicate N=0 awaiting rules)
        val activeItems = deduplicateNonAwaitingItems(
            dec.activeExperimentsWithData + dec.activeExperiments,
            ::isAwaitingOrZeroSampleItem
        )

        // Do Not Modify (exclude awaiting-data / N=0 duplicates unless they carry an independent protection reason)
        val doNotModifySeenKeys = linkedSetOf<String>()
        val doNotModifyItems = buildList {
            for (raw in dec.doNotModify) {
                val cleaned = sanitizeSnapshotText(raw)
                if (cleaned.isBlank()) continue
                val lower = cleaned.lowercase(Locale.US)
                if (lower.startsWith("all awaiting-data rules")) continue
                val key = normalizeEntityKey(cleaned)
                if (key.isBlank()) continue
                val isAwaitingOrZero = isAwaitingOrZeroSampleItem(cleaned, key)
                if (isAwaitingOrZero && !hasIndependentProtectionReason(cleaned)) {
                    continue
                }
                val dedupKey = cleaned.lowercase(Locale.US).replace(MULTI_SPACE_REGEX, " ")
                if (!doNotModifySeenKeys.add(dedupKey)) continue
                add(cleaned)
            }
        }

        return buildList {
            add(
                CalloutItem(
                    label = "System Status",
                    value = systemStatusValue,
                    sentiment = healthSentiment
                )
            )
            add(
                CalloutItem(
                    label = "Confirmed Strengths",
                    value = if (strengths.isNotEmpty()) strengths.joinToString(" • ") else "None confirmed yet.",
                    sentiment = if (strengths.isNotEmpty()) Sentiment.POSITIVE else Sentiment.NEUTRAL
                )
            )
            add(
                CalloutItem(
                    label = "Confirmed Weaknesses",
                    value = if (weaknesses.isNotEmpty()) weaknesses.joinToString(" • ") else "None flagged.",
                    sentiment = if (weaknesses.isNotEmpty()) Sentiment.NEGATIVE else Sentiment.NEUTRAL
                )
            )
            add(
                CalloutItem(
                    label = "Candidate Experiments",
                    value = if (candidates.isNotEmpty()) candidates.joinToString(" • ") else "None ready for advancement.",
                    sentiment = if (candidates.isNotEmpty()) Sentiment.POSITIVE else Sentiment.NEUTRAL
                )
            )
            add(
                CalloutItem(
                    label = "Active Experiments",
                    value = if (activeItems.isNotEmpty()) activeItems.joinToString(" • ") else "None active with resolved signals.",
                    sentiment = Sentiment.NEUTRAL
                )
            )
            add(
                CalloutItem(
                    label = "Configured / Awaiting Data",
                    value = if (awaitingByKey.isNotEmpty()) {
                        awaitingByKey.values.joinToString(" • ")
                    } else {
                        "None — all active rules have resolved observations."
                    },
                    detail = if (awaitingByKey.isNotEmpty()) {
                        "All awaiting-data rules are protected from retuning until minimum evidence requirements are met."
                    } else {
                        null
                    },
                    sentiment = Sentiment.NEUTRAL
                )
            )
            add(
                CalloutItem(
                    label = "Do Not Modify",
                    value = if (doNotModifyItems.isNotEmpty()) {
                        doNotModifyItems.joinToString(" • ")
                    } else {
                        "None beyond protected awaiting-data rules above."
                    },
                    sentiment = Sentiment.NEUTRAL
                )
            )
        }
    }

    private fun deduplicateNonAwaitingItems(
        items: List<String>,
        isAwaitingOrZeroSample: (cleaned: String, key: String) -> Boolean
    ): List<String> {
        val seen = linkedSetOf<String>()
        val result = mutableListOf<String>()
        for (item in items) {
            val cleaned = sanitizeSnapshotText(item)
            if (cleaned.isBlank()) continue
            val key = normalizeEntityKey(cleaned)
            if (key.isBlank() || isAwaitingOrZeroSample(cleaned, key)) continue
            if (seen.add(key)) {
                result += cleaned
            }
        }
        return result
    }

    private fun normalizeEntityKey(raw: String): String {
        val base = stripTrailingStatParens(
            raw
                .substringBefore(" — ")
                .substringBefore(" - ")
                .substringBefore(":")
                .trim()
        )
        return base.lowercase(Locale.US).replace(MULTI_SPACE_REGEX, " ")
    }

    private fun stripTrailingStatParens(raw: String): String {
        var current = raw.trim()
        while (true) {
            if (current.endsWith(")")) {
                val openIdx = current.lastIndexOf('(')
                if (openIdx <= 0) break
                val inner = current.substring(openIdx + 1, current.length - 1).trim().lowercase(Locale.US)
                if (isAwaitingOrStatMetaInner(inner)) {
                    current = current.substring(0, openIdx).trim()
                    continue
                }
            } else if (current.endsWith("]")) {
                val openIdx = current.lastIndexOf('[')
                if (openIdx <= 0) break
                val inner = current.substring(openIdx + 1, current.length - 1).trim().lowercase(Locale.US)
                if (isAwaitingOrStatMetaInner(inner)) {
                    current = current.substring(0, openIdx).trim()
                    continue
                }
            }
            break
        }
        return current
    }

    private fun isAwaitingOrStatMetaInner(innerLower: String): Boolean {
        return innerLower.startsWith("n=") ||
            innerLower.startsWith("n =") ||
            innerLower.startsWith("effn") ||
            innerLower == "short" ||
            innerLower == "long" ||
            innerLower == "no_data" ||
            innerLower == "not_evaluable" ||
            innerLower.contains("awaiting") ||
            innerLower.contains("no data") ||
            innerLower.contains("no_data") ||
            innerLower.contains("not evaluable") ||
            innerLower.contains("not_evaluable") ||
            innerLower.contains("insufficient") ||
            innerLower.contains("n=0") ||
            innerLower.contains("n = 0") ||
            innerLower == "0 (0)" ||
            innerLower.startsWith("short,") ||
            innerLower.startsWith("long,")
    }

    private fun hasExplicitAwaitingTag(raw: String): Boolean {
        return AWAITING_EXPLICIT_MARKER_REGEX.containsMatchIn(raw)
    }

    private fun hasAwaitingOrZeroSampleMarker(raw: String): Boolean {
        return AWAITING_OR_ZERO_SAMPLE_REGEX.containsMatchIn(raw)
    }

    private fun extractSideFromEntry(raw: String): String? {
        val upper = raw.uppercase(Locale.US)
        return when {
            Regex("""\bSHORT\b""").containsMatchIn(upper) -> "SHORT"
            Regex("""\bLONG\b""").containsMatchIn(upper) -> "LONG"
            else -> null
        }
    }

    private fun hasIndependentProtectionReason(entry: String): Boolean {
        val afterBase = stripTrailingStatParens(entry.trim())
        val reasonPart = when {
            afterBase.contains(":") -> afterBase.substringAfter(":").trim()
            afterBase.contains(" — ") -> afterBase.substringAfter(" — ").trim()
            afterBase.contains(" - ") -> afterBase.substringAfter(" - ").trim()
            afterBase.contains("(") && afterBase.endsWith(")") ->
                afterBase.substringAfterLast("(").removeSuffix(")").trim()
            else -> ""
        }
        if (reasonPart.isBlank()) return false
        val normalizedReason = reasonPart
            .lowercase(Locale.US)
            .replace(AWAITING_REASON_BOILERPLATE_REGEX, "")
            .trim(' ', ',', ';', '-', '_', '(', ')', '[', ']')
        return normalizedReason.isNotBlank()
    }

    private fun sanitizeSnapshotText(raw: String): String {
        return raw
            .replace(SNAPSHOT_BACKTICK_TAG_REGEX, "[$1]")
            .replace(SNAPSHOT_INLINE_CODE_REGEX, "$1")
            .replace(SNAPSHOT_BOLD_REGEX, "$1")
            .replace("**", "")
            .trim()
    }

    private fun buildRegimeBreakdownTable(
        heading: String,
        slices: List<ResolvedRegimeRow>
    ): DataTableSection {
        val includeFlags = slices.any { it.flags != "--" }
        val columns = buildList {
            add(TableColumn("Dimension", ColumnSemantic.TEXT, alignRight = false))
            add(TableColumn("Slice", ColumnSemantic.TEXT, alignRight = false))
            add(TableColumn("N", ColumnSemantic.SAMPLE_COUNT, alignRight = true))
            add(TableColumn("Win%", ColumnSemantic.TEXT, alignRight = true))
            add(TableColumn("RawMean%", ColumnSemantic.PNL_PERCENT, alignRight = true))
            add(TableColumn("Winsor%", ColumnSemantic.PNL_PERCENT, alignRight = true))
            add(TableColumn("P(>0)", ColumnSemantic.TEXT, alignRight = true))
            add(TableColumn("Stability", ColumnSemantic.STATUS_BADGE, alignRight = false))
            if (includeFlags) {
                add(TableColumn("Flags", ColumnSemantic.TEXT, alignRight = false))
            }
        }
        return DataTableSection(
            heading = heading,
            columns = columns,
            rows = slices.map { s ->
                val isZero = s.n <= 0
                val nDisplay = if (s.effectiveN != null) "${s.n} (${s.effectiveN})" else s.n.toString()
                buildList {
                    add(TableCell(s.dimension))
                    add(TableCell(s.slice))
                    add(TableCell(nDisplay, numericValue = s.n.toDouble()))
                    add(TableCell(if (isZero) "--" else formatPercent(s.winRatePct, 1), numericValue = if (isZero) null else s.winRatePct))
                    add(TableCell(if (isZero) "--" else formatSignedPercent(s.rawMeanPct, 2), numericValue = if (isZero) null else s.rawMeanPct))
                    add(TableCell(if (isZero) "--" else formatSignedPercent(s.winsorMeanPct, 2), numericValue = if (isZero) null else s.winsorMeanPct))
                    add(TableCell(if (isZero) "--" else s.probMeanGtZero?.let { formatProbability(it) } ?: "--", numericValue = if (isZero) null else s.probMeanGtZero))
                    add(TableCell(if (isZero) "[NOT_EVALUABLE]" else normalizeBracketBadge(s.stability)))
                    if (includeFlags) {
                        add(TableCell(s.flags))
                    }
                }
            }
        )
    }

    private fun buildSymbolDiagnosticTable(
        heading: String,
        rows: List<SymbolSliceDto>
    ): DataTableSection {
        return DataTableSection(
            heading = heading,
            columns = listOf(
                TableColumn("Symbol", ColumnSemantic.TEXT, alignRight = false),
                TableColumn("N", ColumnSemantic.SAMPLE_COUNT, alignRight = true),
                TableColumn("Win%", ColumnSemantic.TEXT, alignRight = true),
                TableColumn("Sum%", ColumnSemantic.PNL_PERCENT, alignRight = true),
                TableColumn("RawMean%", ColumnSemantic.PNL_PERCENT, alignRight = true),
                TableColumn("Winsor%", ColumnSemantic.PNL_PERCENT, alignRight = true),
                TableColumn("MaxDD%", ColumnSemantic.DRAWDOWN_PERCENT, alignRight = true),
                TableColumn("Bot N / Net%", ColumnSemantic.TEXT, alignRight = true)
            ),
            rows = rows.map { sym ->
                val conf = sym.confidence
                val n = conf?.n ?: sym.n
                val isZero = n <= 0
                val nDisplay = if (conf != null) "$n (${conf.resolvedEffectiveN()})" else n.toString()
                val winRate = conf?.winRatePct ?: sym.winRatePct
                val sumPct = sym.rawSumPct ?: sym.sumPct
                val rawMean = conf?.rawMeanPct ?: sym.rawMeanPct
                val winsor = conf?.winsorizedMeanPct ?: sym.winsorMeanPct ?: rawMean
                val negDd = -abs(sym.maxDrawdownPct)
                val botTrades = if (sym.botTradesCount > 0) sym.botTradesCount else sym.botTrades
                val botNet = sym.botNetMeanPct ?: sym.botGrossMeanPct ?: sym.botNetPct
                val botText = if (botTrades > 0) {
                    "$botTrades / ${botNet?.let { formatSignedPercent(it, 2) } ?: "--"}"
                } else {
                    "0 / --"
                }
                listOf(
                    TableCell(sym.symbol),
                    TableCell(nDisplay, numericValue = n.toDouble()),
                    TableCell(if (isZero) "--" else formatPercent(winRate, 1), numericValue = if (isZero) null else winRate),
                    TableCell(if (isZero) "--" else formatSignedPercent(sumPct, 2), numericValue = if (isZero) null else sumPct),
                    TableCell(if (isZero) "--" else formatSignedPercent(rawMean, 2), numericValue = if (isZero) null else rawMean),
                    TableCell(if (isZero) "--" else formatSignedPercent(winsor, 2), numericValue = if (isZero) null else winsor),
                    TableCell(if (isZero) "--" else formatSignedPercent(negDd, 2), numericValue = if (isZero) null else negDd),
                    TableCell(botText)
                )
            }
        )
    }

    private fun formatConfidenceFlags(confidence: StatisticalConfidenceDto): String {
        val flags = buildList {
            if (confidence.isOutlierSensitive) add("OUTLIER_SENSITIVE")
            if (confidence.clusteredSharePct > 40.0) add("CLUSTERED")
        }
        return if (flags.isEmpty()) "--" else flags.joinToString(", ")
    }

    private fun extractLeadingInt(text: String): Int? {
        val match = LEADING_INT_REGEX.find(text.trim()) ?: return null
        return match.value.toIntOrNull()
    }

    private fun sentimentForNumber(value: Double?): Sentiment {
        if (value == null) return Sentiment.NEUTRAL
        return when {
            value > 0.0 -> Sentiment.POSITIVE
            value < 0.0 -> Sentiment.NEGATIVE
            else -> Sentiment.NEUTRAL
        }
    }

    private fun normalizeBracketBadge(raw: String): String {
        val clean = raw.trim().trim('[', ']').uppercase(Locale.US)
        return if (clean.isEmpty()) "[NEUTRAL]" else "[$clean]"
    }

    private fun formatPercent(value: Double, decimals: Int): String {
        return String.format(Locale.US, "%.${decimals}f%%", value)
    }

    private fun formatSignedPercent(value: Double, decimals: Int): String {
        val threshold = when (decimals) {
            1 -> 0.05
            2 -> 0.005
            else -> 0.0005
        }
        val normalized = if (abs(value) < threshold) 0.0 else value
        val sign = if (normalized >= 0.0) "+" else "-"
        return String.format(Locale.US, "%s%.${decimals}f%%", sign, abs(normalized))
    }

    private fun formatProbability(prob: Double): String {
        val pct = if (prob <= 1.0) prob * 100.0 else prob
        return String.format(Locale.US, "%.0f%%", pct)
    }

    private fun formatRatio(value: Double): String {
        return if (value.isInfinite()) "INF" else String.format(Locale.US, "%.2f", value)
    }

    private val LEADING_INT_REGEX = Regex("""^\d+""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val AWAITING_EXPLICIT_MARKER_REGEX = Regex(
        """\b(?:awaiting[\s_-]+observations?|awaiting[\s_-]+data|no[\s_-]+data|not[\s_-]+evaluable)\b""",
        RegexOption.IGNORE_CASE
    )
    private val AWAITING_OR_ZERO_SAMPLE_REGEX = Regex(
        """\b(?:awaiting[\s_-]+observations?|awaiting[\s_-]+data|no[\s_-]+data|not[\s_-]+evaluable|n\s*=\s*0(?![\d.])|effn\s*=\s*0(?![\d.]))|\b0\s*\(\s*0\s*\)""",
        RegexOption.IGNORE_CASE
    )
    private val AWAITING_REASON_BOILERPLATE_REGEX = Regex(
        """\b(?:n\s*=\s*0(?![\d.])|effn\s*=\s*0(?![\d.])|0\s*\(\s*0\s*\)|awaiting[\s_-]+data|awaiting[\s_-]+observations?|no[\s_-]+data|insufficient[\s_-]+(?:sample|observations?|data|evidence)|low[\s_-]+sample|not[\s_-]+evaluable|protected(?:\s+(?:from|against)\s+retuning)?(?:\s+until\s+minimum\s+evidence(?:\s+requirements?\s+(?:are|is)\s+met)?)?|minimum\s+evidence|short|long|enabled|active|rule)\b"""
    )
    private val SNAPSHOT_BACKTICK_TAG_REGEX = Regex("""`\[([A-Z0-9_]+)]`""")
    private val SNAPSHOT_INLINE_CODE_REGEX = Regex("""`([^`]+)`""")
    private val SNAPSHOT_BOLD_REGEX = Regex("""\*\*([^*]+?)\*\*""")

    private val METHODOLOGY_ITEMS = listOf(
        CalloutItem(
            label = "RAW MEAN",
            value = "Arithmetic mean of directional forward returns (-forwardReturnPct for SHORT, +forwardReturnPct for LONG)."
        ),
        CalloutItem(
            label = "WINSORIZED MEAN",
            value = "Arithmetic mean after clamping individual directional returns to [-5%, +5%] to limit single-outlier tail distortion. Flags OUTLIER_SENSITIVE when N >= 10 and signs flip or |rawMean - winsorizedMean| >= 0.50%."
        ),
        CalloutItem(
            label = "PF (Profit Factor)",
            value = "Sum of positive directional returns divided by magnitude of negative directional returns (INF when losses = 0 and gains > 0)."
        ),
        CalloutItem(
            label = "MAXDD",
            value = "Peak-to-trough cumulative directional return drawdown across the chronological trade sequence."
        ),
        CalloutItem(
            label = "P(>0)",
            value = "Probability that true mean > 0 estimated via 1,000-resample deterministic bootstrap (seed=42) assuming i.i.d. draws; interpret alongside Eff N (30-min timestamp clusters)."
        ),
        CalloutItem(
            label = "Wilson 95% CI",
            value = "Asymmetric 95% binomial score confidence interval (z = 1.96) on win rate, calibrated for small and moderate sample sizes."
        ),
        CalloutItem(
            label = "60/40 IS/OOS",
            value = "Chronological 60% In-Sample / 40% Out-of-Sample split ordered by triggeredAtMs. OOS Delta = OOS Mean - IS Mean; SURVIVED_OOS requires OOS Mean > 0 and >= 60% IS retention (OOS N >= 5)."
        ),
        CalloutItem(
            label = "Operational vs. Research States",
            value = "Operational state (ACTIVE_HEALTHY, ACTIVE_BLEEDING, DISABLED, NO_DATA) tracks live behavior (N = 0 enabled rules are NO_DATA + NOT_EVALUABLE, never HEALTHY). Research state requires Eff N >= 15 for STABLE_EDGE / IMPROVING_EDGE."
        ),
        CalloutItem(
            label = "Concentration",
            value = "CONCENTRATION_WARNING triggers when Top-3 winning symbols generate >= 60% of positive return or Top-1 losing symbol causes >= 35% of negative drag (TOXIC_CONCENTRATION >= 25%)."
        )
    )
}

@Keep
@Serializable
data class StatisticalConfidenceDto(
    val n: Int = 0,
    val wins: Int = 0,
    val winRatePct: Double = 0.0,
    val wilsonCiLowPct: Double = 0.0,
    val wilsonCiHighPct: Double = 0.0,
    val rawMeanPct: Double = 0.0,
    val medianPct: Double = 0.0,
    val winsorizedMeanPct: Double = 0.0,
    val bootstrapMeanCiLowPct: Double = 0.0,
    val bootstrapMeanCiHighPct: Double = 0.0,
    val probMeanGtZero: Double = 0.0,
    val clusteredSharePct: Double = 0.0,
    val sampleQuality: String = "INSUFFICIENT",
    val effectiveN: Int? = null,
    val isOutlierSensitive: Boolean = false
) {
    fun resolvedEffectiveN(): Int = effectiveN ?: n
}

@Keep
@Serializable
data class IsOosSplitMetricsDto(
    val hasTemporalOrder: Boolean = false,
    val isTrades: Int = 0,
    val isWinRatePct: Double = 0.0,
    val isMeanPct: Double = 0.0,
    val isProfitFactor: Double = 0.0,
    val isMaxDdPct: Double = 0.0,
    val oosTrades: Int = 0,
    val oosWinRatePct: Double = 0.0,
    val oosMeanPct: Double = 0.0,
    val oosProfitFactor: Double = 0.0,
    val oosMaxDdPct: Double = 0.0,
    val oosRetentionRatio: Double? = null,
    val earlyMeanPct: Double? = null,
    val midMeanPct: Double? = null,
    val lateMeanPct: Double? = null,
    val oosDeltaPct: Double? = null,
    val oosStatus: String = "INSUFFICIENT_OOS_DATA"
) {
    fun resolvedDeltaPct(): Double = oosDeltaPct ?: (oosMeanPct - isMeanPct)
}

@Keep
@Serializable
data class DiagnosticSnapshotDto(
    val schemaVersion: Int = 1,
    val calculatorVersion: String = "2.1.0",
    val generatedAtMs: Long = 0L,
    val generatedAt: String? = null,
    val sourceLabel: String = "PerpRadarAnalyzer",
    val systemHealth: SystemHealthDto? = null,
    val schemaIntegrity: SchemaIntegrityDto? = null,
    val ruleDiagnostics: List<RuleDiagnosticDto> = emptyList(),
    val ruleOverlapMatrix: List<RuleOverlapEntryDto> = emptyList(),
    val portfolioValidation: PortfolioValidationDto? = null,
    val regimeDiagnostics: RegimeDiagnosticsDto? = null,
    val symbolDiagnostics: SymbolDiagnosticsDto? = null,
    val interactionDiagnostics: List<InteractionSliceDiagnosticDto> = emptyList(),
    val executionDiagnostics: ExecutionDiagnosticsDto? = null,
    val researchFindings: List<ResearchFindingDto> = emptyList(),
    val experimentCandidates: List<ExperimentCandidateDto> = emptyList(),
    val researchDecisions: ResearchDecisionsDto? = null,
    val deltaFromPrevious: DeltaFromPreviousDto? = null,
    // Legacy v1 flat fallback keys
    val baselines: BaselinesDto? = null,
    val shortBaseline: BaselineMetricDto? = null,
    val longBaseline: BaselineMetricDto? = null,
    val bullExhaustionParity: BullExhaustionParityDto? = null,
    val portfolioBacktest: PortfolioBacktestDto? = null,
    val portfolios: List<PortfolioResultDto> = emptyList(),
    val scoreTiers: List<ScoreTierDto> = emptyList(),
    val candidates: List<CandidateEvaluationDto> = emptyList(),
    val shortRegimeBreakdown: List<RegimeSliceDto> = emptyList(),
    val longRegimeBreakdown: List<RegimeSliceDto> = emptyList(),
    val regimeInteractions: List<RegimeInteractionDto> = emptyList(),
    val twoWayInteractions: List<RegimeInteractionDto> = emptyList(),
    val interactionMatrix: List<RegimeInteractionDto> = emptyList(),
    val machineFindings: List<MachineFindingDto> = emptyList(),
    val findings: List<MachineFindingDto> = emptyList()
)

@Keep
@Serializable
data class SystemHealthDto(
    val status: String = "WATCH",
    val statusReasons: List<String> = emptyList(),
    val totalSignals: Int = 0,
    val resolvedSignals: Int = 0,
    val unresolvedSignals: Int = 0,
    val directionalResolvedCount: Int = 0,
    val observationalAlertCount: Int = 0,
    val shortBaselineWinPct: Double? = null,
    val shortBaselineMeanPct: Double? = null,
    val longBaselineWinPct: Double? = null,
    val longBaselineMeanPct: Double? = null,
    val activePortfolioPf: Double? = null,
    val activePortfolioMaxDdPct: Double? = null,
    val activePortfolioOosMeanPct: Double? = null,
    val botClosedTrades: Int? = null,
    val botGrossExpectancyPct: Double? = null,
    val botNetExpectancyPct: Double? = null,
    val activeRuleCount: Int = 0,
    val healthyRuleCount: Int = 0,
    val bleedingRuleCount: Int = 0,
    val disabledRuleCount: Int = 0,
    val shortBaseline: BaselineMetricDto? = null,
    val longBaseline: BaselineMetricDto? = null
)

@Keep
@Serializable
data class BaselinesDto(
    val shortBaseline: BaselineMetricDto? = null,
    val longBaseline: BaselineMetricDto? = null
)

@Keep
@Serializable
data class BaselineMetricDto(
    val n: Int = 0,
    val winRatePct: Double = 0.0,
    val meanPct: Double = 0.0
)

@Keep
@Serializable
data class DeltaFromPreviousDto(
    val previousGeneratedAtMs: Long = 0L,
    val previousStatus: String = "WATCH",
    val deltaResolvedSignals: Int = 0,
    val deltaShortBaselineMeanPct: Double = 0.0,
    val deltaLongBaselineMeanPct: Double = 0.0,
    val deltaActivePortfolioPf: Double = 0.0,
    val deltaActivePortfolioOosMeanPct: Double = 0.0,
    val deltaBotClosedTrades: Int = 0,
    val deltaBotNetExpectancyPct: Double? = null,
    val newlyBleedingRules: List<String> = emptyList(),
    val newlyHealthyRules: List<String> = emptyList(),
    val summaryLine: String = ""
)

@Keep
@Serializable
data class SchemaIntegrityDto(
    val outcomesRowCount: Int = 0,
    val resolvedOutcomeCount: Int = 0,
    val unresolvedOutcomeCount: Int = 0,
    val droppedNonFiniteOutcomeCount: Int = 0,
    val hasSymbolColumn: Boolean = false,
    val hasTimeframeColumn: Boolean = false,
    val hasExpectedSideColumn: Boolean = false,
    val hasFlowRegimeColumn: Boolean = false,
    val hasTriggeredAtMsColumn: Boolean = false,
    val hasRuleIdColumn: Boolean = false,
    val botTradesRowCount: Int = 0,
    val hasBotNetPnlColumns: Boolean = false,
    val hasBotEntryCountColumn: Boolean = false,
    val hasTemporalOrder: Boolean = false,
    val warnings: List<String> = emptyList()
)

@Keep
@Serializable
data class RuleDiagnosticDto(
    val ruleId: String = "",
    val ruleName: String = "",
    val enabled: Boolean = true,
    val tag: String = "",
    val side: String = "",
    val worstDrawdownPct: Double = 0.0,
    val isUnderperforming: Boolean = false,
    val confidence: StatisticalConfidenceDto? = null,
    val isOos: IsOosSplitMetricsDto? = null,
    val operationalState: String = "",
    val researchState: String = "",
    val stability: String = "",
    val botTradesCount: Int = 0,
    val botWinRatePct: Double? = null,
    val botGrossMeanPct: Double? = null,
    val botNetMeanPct: Double? = null,
    val botAvgMaePct: Double? = null,
    val botAvgMfePct: Double? = null,
    // Legacy flat keys
    val status: String = "WATCH",
    val n: Int = 0,
    val winRatePct: Double = 0.0,
    val winCiLowPct: Double? = null,
    val winCiHighPct: Double? = null,
    val rawMeanPct: Double = 0.0,
    val winsorMeanPct: Double? = null,
    val probMeanGtZero: Double? = null,
    val isMeanPct: Double? = null,
    val oosMeanPct: Double? = null,
    val botTrades: Int = 0,
    val botGrossPct: Double? = null,
    val botNetPct: Double? = null
)

@Keep
@Serializable
data class BullExhaustionParityDto(
    val recorderBullExhaustionN: Int = 0,
    val recorderBullExhaustionWinPct: Double = 0.0,
    val recorderBullExhaustionMeanPct: Double = 0.0,
    val predicateMatchedN: Int = 0,
    val predicateMatchedWinPct: Double = 0.0,
    val predicateMatchedMeanPct: Double = 0.0,
    val overlappingTimestampCount: Int = 0,
    val liveRuleSummaries: List<String> = emptyList(),
    // Legacy keys
    val summary: String = "",
    val expectedCount: Int? = null,
    val matchedCount: Int? = null,
    val driftPct: Double? = null,
    val isParityBroken: Boolean = false
)

@Keep
@Serializable
data class RuleOverlapEntryDto(
    val ruleIdA: String = "",
    val ruleNameA: String = "",
    val ruleIdB: String = "",
    val ruleNameB: String = "",
    val overlapCount: Int = 0,
    val unionCount: Int = 0,
    val jaccardPct: Double? = null,
    // Legacy keys
    val ruleA: String = "",
    val ruleB: String = "",
    val jaccard: Double = 0.0,
    val note: String = ""
)

@Keep
@Serializable
data class PortfolioValidationDto(
    val rawFade: PortfolioEntryDiagnosticDto? = null,
    val hardFiltered: PortfolioEntryDiagnosticDto? = null,
    val weightedScore50: PortfolioEntryDiagnosticDto? = null,
    val weightedScore60: PortfolioEntryDiagnosticDto? = null,
    val weightedScoreTiers: List<PortfolioEntryDiagnosticDto> = emptyList(),
    val bullExhaustionParity: BullExhaustionParityDto? = null
)

@Keep
@Serializable
data class PortfolioEntryDiagnosticDto(
    val name: String = "",
    val totalTrades: Int = 0,
    val winRatePct: Double = 0.0,
    val avgReturnPct: Double = 0.0,
    val medianReturnPct: Double = 0.0,
    val profitFactor: Double = 0.0,
    val maxDrawdownPct: Double = 0.0,
    val expectancyPct: Double = 0.0,
    val longestLossStreak: Int = 0,
    val confidence: StatisticalConfidenceDto? = null,
    val isOos: IsOosSplitMetricsDto? = null,
    val stability: String = "INSUFFICIENT_SAMPLE"
)

@Keep
@Serializable
data class PortfolioBacktestDto(
    val portfolios: List<PortfolioResultDto> = emptyList(),
    val scoreTiers: List<ScoreTierDto> = emptyList(),
    val candidates: List<CandidateEvaluationDto> = emptyList()
)

@Keep
@Serializable
data class PortfolioResultDto(
    val id: String = "",
    val name: String = "",
    val trades: Int = 0,
    val winRatePct: Double = 0.0,
    val avgReturnPct: Double = 0.0,
    val profitFactor: Double? = null,
    val maxDrawdownPct: Double = 0.0,
    val oosSummary: String = "",
    val oosTrades: Int? = null,
    val oosWinRatePct: Double? = null,
    val oosMeanPct: Double? = null
)

@Keep
@Serializable
data class ScoreTierDto(
    val label: String = "",
    val trades: Int = 0,
    val winRatePct: Double = 0.0,
    val avgReturnPct: Double = 0.0,
    val summary: String = ""
)

@Keep
@Serializable
data class ExperimentCandidateDto(
    val candidateId: String = "",
    val candidateName: String = "",
    val side: String = "",
    val sliceLabel: String = "",
    val logicSummary: String = "",
    val incumbentName: String = "",
    val incumbentMeanPct: Double = 0.0,
    val status: String = "RETEST",
    val statusReason: String = "",
    val confidence: StatisticalConfidenceDto? = null,
    val isOos: IsOosSplitMetricsDto? = null,
    val stability: String = "INSUFFICIENT_SAMPLE",
    val isExecutable: Boolean = false
)

@Keep
@Serializable
data class CandidateEvaluationDto(
    val decision: String = "RETEST",
    val candidateName: String = "",
    val side: String = "",
    val n: Int = 0,
    val winRatePct: Double = 0.0,
    val meanPct: Double = 0.0,
    val probMeanGtZero: Double? = null,
    val incumbentName: String = "",
    val reason: String = ""
)

@Keep
@Serializable
data class RegimeDiagnosticsDto(
    val shortBaseline: RegimeSliceDiagnosticDto? = null,
    val shortMultiConditionFunnel: List<RegimeSliceDiagnosticDto> = emptyList(),
    val shortStageSlices: List<RegimeSliceDiagnosticDto> = emptyList(),
    val shortFlowRegimeSlices: List<RegimeSliceDiagnosticDto> = emptyList(),
    val shortVolatilitySlices: List<RegimeSliceDiagnosticDto> = emptyList(),
    val shortTradeabilitySlices: List<RegimeSliceDiagnosticDto> = emptyList(),
    val shortOi20bSlices: List<RegimeSliceDiagnosticDto> = emptyList(),
    val shortOiRegimeSlices: List<RegimeSliceDiagnosticDto> = emptyList(),
    val longBaseline: RegimeSliceDiagnosticDto? = null,
    val longStageSlices: List<RegimeSliceDiagnosticDto> = emptyList(),
    val longFlowRegimeSlices: List<RegimeSliceDiagnosticDto> = emptyList(),
    val longOiRegimeSlices: List<RegimeSliceDiagnosticDto> = emptyList(),
    val longTradeabilitySlices: List<RegimeSliceDiagnosticDto> = emptyList()
)

@Keep
@Serializable
data class RegimeSliceDiagnosticDto(
    val label: String = "",
    val worstReturnPct: Double = 0.0,
    val confidence: StatisticalConfidenceDto? = null,
    val isOos: IsOosSplitMetricsDto? = null,
    val stability: String = "INSUFFICIENT_SAMPLE"
)

@Keep
@Serializable
data class RegimeSliceDto(
    val dimension: String = "",
    val slice: String = "",
    val n: Int = 0,
    val winRatePct: Double = 0.0,
    val rawMeanPct: Double = 0.0,
    val winsorMeanPct: Double? = null,
    val probMeanGtZero: Double? = null,
    val stability: String = ""
)

@Keep
@Serializable
data class InteractionSliceDiagnosticDto(
    val matrixType: String = "",
    val side: String = "",
    val dimA: String = "",
    val dimB: String = "",
    val parentBaselineMeanPct: Double = 0.0,
    val upliftVsParentPct: Double = 0.0,
    val confidence: StatisticalConfidenceDto? = null,
    val isOos: IsOosSplitMetricsDto? = null,
    val stability: String = "INSUFFICIENT_SAMPLE"
)

@Keep
@Serializable
data class RegimeInteractionDto(
    val matrix: String = "",
    val dimA: String = "",
    val dimB: String = "",
    val n: Int = 0,
    val winRatePct: Double = 0.0,
    val meanPct: Double = 0.0,
    val upliftPct: Double = 0.0,
    val probMeanGtZero: Double? = null,
    val stability: String = ""
)

@Keep
@Serializable
data class SymbolDiagnosticsDto(
    val totalDistinctSymbols: Int = 0,
    val concentrationWarning: Boolean = false,
    val concentrationNote: String = "",
    val top1PositiveSharePct: Double? = null,
    val top3PositiveSharePct: Double? = null,
    val top5PositiveSharePct: Double? = null,
    val top1NegativeSharePct: Double? = null,
    val top3NegativeSharePct: Double? = null,
    val ruleTop1PositiveSharePct: Double = 0.0,
    val ruleTop1NegativeSharePct: Double = 0.0,
    val topContributors: List<SymbolSliceDto> = emptyList(),
    val worstDetractors: List<SymbolSliceDto> = emptyList()
)

@Keep
@Serializable
data class SymbolSliceDto(
    val symbol: String = "",
    val rawSumPct: Double? = null,
    val profitFactor: Double? = null,
    val maxDrawdownPct: Double = 0.0,
    val confidence: StatisticalConfidenceDto? = null,
    val botTradesCount: Int = 0,
    val botRealizedPnlUsdSum: Double? = null,
    val botGrossMeanPct: Double? = null,
    val botNetMeanPct: Double? = null,
    // Legacy flat keys
    val n: Int = 0,
    val winRatePct: Double = 0.0,
    val sumPct: Double = 0.0,
    val rawMeanPct: Double = 0.0,
    val winsorMeanPct: Double? = null,
    val botTrades: Int = 0,
    val botNetPct: Double? = null
)

@Keep
@Serializable
data class ExecutionDiagnosticsDto(
    val totalClosed: Int = 0,
    val grossExpectancyPct: Double? = null,
    val netExpectancyPct: Double? = null,
    val totalGrossPnlUsd: Double? = null,
    val totalFeesPaidUsd: Double? = null,
    val totalFundingPaidUsd: Double? = null,
    val totalNetPnlUsd: Double? = null,
    val overallMfeCaptureRatio: Double? = null,
    val overallAvgDurationMinutes: Double? = null,
    val overallMedianDurationMinutes: Double? = null,
    val exitReasonStats: List<ExitReasonSliceDto> = emptyList(),
    val contradictionScoreSlices: List<ExecutionSubSliceDto> = emptyList(),
    val contradictionStreakSlices: List<ExecutionSubSliceDto> = emptyList(),
    val dcaTrancheSlices: List<ExecutionSubSliceDto> = emptyList(),
    // Legacy keys
    val closedTrades: Int = 0,
    val botClosedTrades: Int? = null,
    val grossRoePct: Double? = null,
    val grossReturnPct: Double? = null,
    val netRoePct: Double? = null,
    val netReturnPct: Double? = null,
    val costDragSummary: String = "",
    val exitReasons: List<ExitReasonSliceDto> = emptyList(),
    val subSlices: List<ExecutionSubSliceDto> = emptyList()
)

@Keep
@Serializable
data class ExitReasonSliceDto(
    val exitReason: String = "",
    val n: Int = 0,
    val wins: Int = 0,
    val winRatePct: Double = 0.0,
    val avgGrossPnlPct: Double? = null,
    val avgNetPnlPct: Double? = null,
    val profitFactor: Double? = null,
    val totalFeesPaidUsd: Double? = null,
    val totalFundingPaidUsd: Double? = null,
    val avgMaePct: Double? = null,
    val worstMaePct: Double? = null,
    val avgMfePct: Double? = null,
    val mfeCaptureRatio: Double? = null,
    val avgDurationMinutes: Double? = null,
    val medianDurationMinutes: Double? = null,
    // Legacy keys
    val grossPct: Double? = null,
    val netPct: Double? = null,
    val mfeCapturePct: Double? = null,
    val avgDuration: String = ""
)

@Keep
@Serializable
data class ExecutionSubSliceDto(
    val label: String = "",
    val n: Int = 0,
    val wins: Int = 0,
    val winRatePct: Double = 0.0,
    val avgGrossPnlPct: Double? = null,
    val avgNetPnlPct: Double? = null,
    val avgMaePct: Double? = null,
    val avgDurationMinutes: Double? = null,
    // Legacy keys
    val grossRoePct: Double? = null,
    val netRoePct: Double? = null,
    val summary: String = ""
)

@Keep
@Serializable
data class ResearchFindingDto(
    val findingId: String = "",
    val findingType: String = "",
    val dimension: String = "",
    val slice: String = "",
    val sampleN: Int = 0,
    val baselineMeanPct: Double = 0.0,
    val candidateMeanPct: Double = 0.0,
    val oosMeanPct: Double? = null,
    val probMeanGtZero: Double = 0.0,
    val confidence: StatisticalConfidenceDto? = null,
    val warnings: List<String> = emptyList(),
    val category: String = "INSUFFICIENT_EVIDENCE",
    val priorityRank: Int = 0
)

@Keep
@Serializable
data class MachineFindingDto(
    val code: String = "",
    val title: String = "",
    val severity: String = "",
    val summary: String = "",
    val recommendation: String = ""
)

@Keep
@Serializable
data class ResearchDecisionRowDto(
    val entity: String = "",
    val finding: String = "",
    val sampleText: String = "",
    val evidence: String = "",
    val risk: String = "",
    val state: String = "",
    val recommendedAction: String = ""
)

@Keep
@Serializable
data class ResearchDecisionsDto(
    val confirmedStrengths: List<String> = emptyList(),
    val confirmedWeaknesses: List<String> = emptyList(),
    val uncertainLowSample: List<String> = emptyList(),
    val activeExperiments: List<String> = emptyList(),
    val candidateExperiments: List<String> = emptyList(),
    val doNotModify: List<String> = emptyList(),
    val rows: List<ResearchDecisionRowDto> = emptyList(),
    val activeExperimentsWithData: List<String> = emptyList(),
    val awaitingObservations: List<String> = emptyList()
)
