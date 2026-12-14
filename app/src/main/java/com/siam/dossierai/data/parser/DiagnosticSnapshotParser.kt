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
 * Deterministic parser for PerpRadarAnalyzer `DiagnosticSnapshot` v1 JSON payloads.
 * Decodes directly into canonical [ReportDocument] sections in pure Kotlin without LLM overhead.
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
        val shortBase = snapshot.shortBaseline ?: snapshot.baselines?.shortBaseline ?: health.shortBaseline
        val longBase = snapshot.longBaseline ?: snapshot.baselines?.longBaseline ?: health.longBaseline
        val portfolios = snapshot.portfolioBacktest?.portfolios?.takeIf { it.isNotEmpty() }
            ?: snapshot.portfolios
        val scoreTiers = snapshot.portfolioBacktest?.scoreTiers?.takeIf { it.isNotEmpty() }
            ?: snapshot.scoreTiers
        val candidates = snapshot.portfolioBacktest?.candidates?.takeIf { it.isNotEmpty() }
            ?: snapshot.candidates
        val p4Portfolio = portfolios.firstOrNull {
            it.id.equals("P4", ignoreCase = true) || it.name.contains("P4", ignoreCase = true)
        } ?: portfolios.lastOrNull()
        val exec = snapshot.executionDiagnostics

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
                    value = formatBaselineKpi(shortBase),
                    sentiment = sentimentForNumber(shortBase?.meanPct)
                )
            )
            add(
                KpiMetric(
                    label = "All Longs",
                    value = formatBaselineKpi(longBase),
                    sentiment = sentimentForNumber(longBase?.meanPct)
                )
            )
            val p4Pf = p4Portfolio?.profitFactor?.let { formatRatio(it) } ?: "--"
            val p4Oos = p4Portfolio?.oosMeanPct?.let { formatSignedPercent(it, 2) } ?: "--"
            add(
                KpiMetric(
                    label = "Active Portfolio P4",
                    value = "PF $p4Pf • OOS $p4Oos",
                    sentiment = sentimentForNumber(p4Portfolio?.oosMeanPct)
                )
            )
            val botClosed = exec?.closedTrades ?: exec?.botClosedTrades ?: 0
            val botNetOrGross = exec?.netRoePct ?: exec?.netReturnPct ?: exec?.grossRoePct ?: exec?.grossReturnPct
            val botValue = if (botNetOrGross != null) {
                "${formatSignedPercent(botNetOrGross, 2)} (n=$botClosed)"
            } else {
                "-- (n=$botClosed)"
            }
            add(
                KpiMetric(
                    label = "Paper Bot Net / Gross",
                    value = botValue,
                    sentiment = sentimentForNumber(botNetOrGross)
                )
            )
        }

        val sections = mutableListOf<ReportSection>()

        // Section 1 — System Health & Delta Summary
        val sec1Items = buildList {
            add(
                CalloutItem(
                    label = "Rule Fleet Health",
                    value = "Active: ${health.activeRuleCount} | Healthy: ${health.healthyRuleCount} | Bleeding: ${health.bleedingRuleCount} | Disabled: ${health.disabledRuleCount}",
                    sentiment = if (health.bleedingRuleCount > 0) Sentiment.NEGATIVE else Sentiment.POSITIVE
                )
            )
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
            snapshot.schemaIntegrity?.warnings?.takeIf { it.isNotEmpty() }?.let { warnings ->
                add(
                    CalloutItem(
                        label = "Schema Integrity Warnings",
                        value = warnings.joinToString(" | "),
                        sentiment = Sentiment.NEGATIVE
                    )
                )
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
                    val statusBadge = mapRuleStatusBadge(rule)
                    val ciText = if (rule.winCiLowPct != null && rule.winCiHighPct != null) {
                        "${formatPercent(rule.winRatePct, 1)} (${formatPercent(rule.winCiLowPct, 0)}..${formatPercent(rule.winCiHighPct, 0)})"
                    } else {
                        formatPercent(rule.winRatePct, 1)
                    }
                    val isOosText = if (rule.isMeanPct != null && rule.oosMeanPct != null) {
                        "${formatSignedPercent(rule.isMeanPct, 2)}->${formatSignedPercent(rule.oosMeanPct, 2)}"
                    } else {
                        "--"
                    }
                    val stabilityBadge = normalizeBracketBadge(
                        rule.stability.ifBlank {
                            if (rule.n < 10) "LOW_SAMPLE" else "WATCH"
                        }
                    )
                    val botText = if (rule.botTrades > 0) {
                        val gross = rule.botGrossPct?.let { formatSignedPercent(it, 2) } ?: "--"
                        val net = rule.botNetPct?.let { formatSignedPercent(it, 2) } ?: "--"
                        "${rule.botTrades} / $gross->$net"
                    } else {
                        "0 / --"
                    }
                    listOf(
                        TableCell(statusBadge),
                        TableCell(rule.ruleName.ifBlank { rule.ruleId }),
                        TableCell(rule.side.ifBlank { "--" }),
                        TableCell(rule.n.toString(), numericValue = rule.n.toDouble()),
                        TableCell(ciText, numericValue = rule.winRatePct),
                        TableCell(formatSignedPercent(rule.rawMeanPct, 2), numericValue = rule.rawMeanPct),
                        TableCell(formatSignedPercent(rule.winsorMeanPct ?: rule.rawMeanPct, 2), numericValue = rule.winsorMeanPct ?: rule.rawMeanPct),
                        TableCell(rule.probMeanGtZero?.let { formatProbability(it) } ?: "--", numericValue = rule.probMeanGtZero),
                        TableCell(isOosText),
                        TableCell(stabilityBadge),
                        TableCell(botText)
                    )
                }
            )
        }

        val parityAndOverlapItems = buildList {
            snapshot.bullExhaustionParity?.let { parity ->
                val detail = parity.summary.ifBlank {
                    "Expected=${parity.expectedCount ?: 0}, Matched=${parity.matchedCount ?: 0}, Drift=${parity.driftPct?.let { formatSignedPercent(it, 2) } ?: "0.00%"}"
                }
                add(
                    CalloutItem(
                        label = "Bull Exhaustion Parity",
                        value = detail,
                        sentiment = if (parity.isParityBroken) Sentiment.NEGATIVE else Sentiment.POSITIVE
                    )
                )
            }
            snapshot.ruleOverlapMatrix.forEach { overlap ->
                val jaccardPct = if (overlap.jaccard <= 1.0) overlap.jaccard * 100.0 else overlap.jaccard
                val isHighOverlap = jaccardPct >= 25.0
                if (isHighOverlap || overlap.note.isNotBlank()) {
                    val alertTag = if (isHighOverlap) "Jaccard >= 25% Alert: " else ""
                    add(
                        CalloutItem(
                            label = "Overlap: ${overlap.ruleA} vs ${overlap.ruleB}",
                            value = "$alertTag${String.format(Locale.US, "%.1f%%", jaccardPct)}",
                            detail = overlap.note.takeIf { it.isNotBlank() },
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
        if (portfolios.isNotEmpty()) {
            sections += DataTableSection(
                heading = "3. Portfolio Backtest (P1–P4)",
                columns = listOf(
                    TableColumn("Portfolio", ColumnSemantic.TEXT, alignRight = false),
                    TableColumn("Trades", ColumnSemantic.SAMPLE_COUNT, alignRight = true),
                    TableColumn("Win%", ColumnSemantic.TEXT, alignRight = true),
                    TableColumn("Avg%", ColumnSemantic.PNL_PERCENT, alignRight = true),
                    TableColumn("PF", ColumnSemantic.TEXT, alignRight = true),
                    TableColumn("MaxDD%", ColumnSemantic.DRAWDOWN_PERCENT, alignRight = true),
                    TableColumn("OOS (40%)", ColumnSemantic.TEXT, alignRight = false)
                ),
                rows = portfolios.map { p ->
                    val oosText = p.oosSummary.ifBlank {
                        val parts = buildList {
                            p.oosTrades?.let { add("n=$it") }
                            p.oosWinRatePct?.let { add("win=${formatPercent(it, 1)}") }
                            p.oosMeanPct?.let { add("avg=${formatSignedPercent(it, 2)}") }
                        }
                        parts.joinToString(", ").ifEmpty { "--" }
                    }
                    val negDd = -abs(p.maxDrawdownPct)
                    listOf(
                        TableCell(p.name.ifBlank { p.id }),
                        TableCell(p.trades.toString(), numericValue = p.trades.toDouble()),
                        TableCell(formatPercent(p.winRatePct, 1), numericValue = p.winRatePct),
                        TableCell(formatSignedPercent(p.avgReturnPct, 2), numericValue = p.avgReturnPct),
                        TableCell(p.profitFactor?.let { formatRatio(it) } ?: "--", numericValue = p.profitFactor),
                        TableCell(formatSignedPercent(negDd, 1), numericValue = negDd),
                        TableCell(oosText)
                    )
                }
            )
        }

        if (scoreTiers.isNotEmpty()) {
            sections += CalloutSection(
                title = "Weighted Score Tiers",
                items = scoreTiers.map { tier ->
                    val valText = tier.summary.ifBlank {
                        "n=${tier.trades} (${formatPercent(tier.winRatePct, 1)}, ${formatSignedPercent(tier.avgReturnPct, 2)})"
                    }
                    CalloutItem(
                        label = tier.label,
                        value = valText,
                        sentiment = sentimentForNumber(tier.avgReturnPct)
                    )
                }
            )
        }

        if (candidates.isNotEmpty()) {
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
                    TableColumn("Incumbent", ColumnSemantic.TEXT, alignRight = false),
                    TableColumn("Reason", ColumnSemantic.TEXT, alignRight = false)
                ),
                rows = candidates.map { c ->
                    val decisionBadge = normalizeBracketBadge(c.decision.ifBlank { "RETEST" })
                    listOf(
                        TableCell(decisionBadge),
                        TableCell(c.candidateName),
                        TableCell(c.side.ifBlank { "--" }),
                        TableCell(c.n.toString(), numericValue = c.n.toDouble()),
                        TableCell(formatPercent(c.winRatePct, 1), numericValue = c.winRatePct),
                        TableCell(formatSignedPercent(c.meanPct, 2), numericValue = c.meanPct),
                        TableCell(c.probMeanGtZero?.let { formatProbability(it) } ?: "--", numericValue = c.probMeanGtZero),
                        TableCell(c.incumbentName.ifBlank { "--" }),
                        TableCell(c.reason.ifBlank { "--" })
                    )
                }
            )
        }

        // Section 4 — Market Regime Breakdowns & 2-Way Interaction Matrix (N >= 15)
        if (snapshot.shortRegimeBreakdown.isNotEmpty()) {
            sections += buildRegimeBreakdownTable(
                heading = "4A. Short Regime Breakdown",
                slices = snapshot.shortRegimeBreakdown
            )
        }
        if (snapshot.longRegimeBreakdown.isNotEmpty()) {
            sections += buildRegimeBreakdownTable(
                heading = "4B. Long Regime Breakdown",
                slices = snapshot.longRegimeBreakdown
            )
        }
        val interactions = (snapshot.regimeInteractions.takeIf { it.isNotEmpty() }
            ?: snapshot.twoWayInteractions.takeIf { it.isNotEmpty() }
            ?: snapshot.interactionMatrix)
            .filter { it.n >= 15 }
        if (interactions.isNotEmpty()) {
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
                rows = interactions.map { item ->
                    listOf(
                        TableCell(item.matrix),
                        TableCell(item.dimA),
                        TableCell(item.dimB),
                        TableCell(item.n.toString(), numericValue = item.n.toDouble()),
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
            if (execution.exitReasons.isNotEmpty()) {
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
                    rows = execution.exitReasons.map { exit ->
                        val maeVal = -abs(exit.avgMaePct)
                        val mfeCap = exit.mfeCapturePct?.let { formatPercent(it, 1) } ?: "--"
                        listOf(
                            TableCell(exit.exitReason),
                            TableCell(exit.n.toString(), numericValue = exit.n.toDouble()),
                            TableCell(formatPercent(exit.winRatePct, 1), numericValue = exit.winRatePct),
                            TableCell(formatSignedPercent(exit.grossPct, 2), numericValue = exit.grossPct),
                            TableCell(formatSignedPercent(exit.netPct, 2), numericValue = exit.netPct),
                            TableCell(exit.profitFactor?.let { formatRatio(it) } ?: "--", numericValue = exit.profitFactor),
                            TableCell(formatSignedPercent(maeVal, 2), numericValue = maeVal),
                            TableCell(mfeCap, numericValue = exit.mfeCapturePct),
                            TableCell(exit.avgDuration.ifBlank { "--" })
                        )
                    }
                )
            }

            val subSliceItems = buildList {
                execution.subSlices.forEach { slice ->
                    val valText = slice.summary.ifBlank {
                        "n=${slice.n}, win=${formatPercent(slice.winRatePct, 1)}, Gross ${formatSignedPercent(slice.grossRoePct, 2)} -> Net ${formatSignedPercent(slice.netRoePct, 2)}"
                    }
                    add(
                        CalloutItem(
                            label = slice.label,
                            value = valText,
                            sentiment = sentimentForNumber(slice.netRoePct)
                        )
                    )
                }
                if (execution.costDragSummary.isNotBlank()) {
                    add(
                        CalloutItem(
                            label = "Cost Realism & Fee Drag",
                            value = execution.costDragSummary,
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
        val findings = snapshot.machineFindings.takeIf { it.isNotEmpty() } ?: snapshot.findings
        if (findings.isNotEmpty()) {
            sections += CalloutSection(
                title = "7A. Machine-Identified Findings",
                items = findings.map { f ->
                    val tag = normalizeBracketBadge(f.code.ifBlank { f.severity.ifBlank { "WATCH" } })
                    val findingSentiment = when {
                        tag.contains("OOS_DEGRADATION") || tag.contains("CRITICAL") || tag.contains("BLEEDING") ||
                            f.severity.equals("HIGH", ignoreCase = true) -> Sentiment.NEGATIVE
                        tag.contains("INTERACTION_EDGE") || tag.contains("HEALTHY") -> Sentiment.POSITIVE
                        else -> Sentiment.NEUTRAL
                    }
                    CalloutItem(
                        label = "$tag ${f.title}".trim(),
                        value = f.summary,
                        detail = f.recommendation.takeIf { it.isNotBlank() },
                        sentiment = findingSentiment
                    )
                }
            )
        }

        snapshot.researchDecisions?.let { dec ->
            val decisionItems = buildList {
                if (dec.confirmedStrengths.isNotEmpty()) {
                    add(
                        CalloutItem(
                            label = "Confirmed Strengths",
                            value = dec.confirmedStrengths.joinToString(" • "),
                            sentiment = Sentiment.POSITIVE
                        )
                    )
                }
                if (dec.confirmedWeaknesses.isNotEmpty()) {
                    add(
                        CalloutItem(
                            label = "Confirmed Weaknesses",
                            value = dec.confirmedWeaknesses.joinToString(" • "),
                            sentiment = Sentiment.NEGATIVE
                        )
                    )
                }
                if (dec.uncertainLowSample.isNotEmpty()) {
                    add(
                        CalloutItem(
                            label = "Uncertain / Low Sample",
                            value = dec.uncertainLowSample.joinToString(" • "),
                            sentiment = Sentiment.NEUTRAL
                        )
                    )
                }
                if (dec.activeExperiments.isNotEmpty()) {
                    add(
                        CalloutItem(
                            label = "Active Experiments",
                            value = dec.activeExperiments.joinToString(" • "),
                            sentiment = Sentiment.NEUTRAL
                        )
                    )
                }
                if (dec.candidateExperiments.isNotEmpty()) {
                    add(
                        CalloutItem(
                            label = "Candidate Experiments",
                            value = dec.candidateExperiments.joinToString(" • "),
                            sentiment = Sentiment.POSITIVE
                        )
                    )
                }
                if (dec.doNotModify.isNotEmpty()) {
                    add(
                        CalloutItem(
                            label = "Do Not Modify",
                            value = dec.doNotModify.joinToString(" • "),
                            sentiment = Sentiment.NEUTRAL
                        )
                    )
                }
            }
            if (decisionItems.isNotEmpty()) {
                sections += CalloutSection(
                    title = "7B. Final Research Decisions",
                    items = decisionItems
                )
            }
        }

        return ReportDocument(
            title = "PERP RADAR ANALYZER — DIAGNOSTIC DOSSIER (v${snapshot.schemaVersion})",
            subtitle = subtitleParts.joinToString(" • "),
            kpis = kpis,
            sections = sections
        )
    }

    private fun mapRuleStatusBadge(rule: RuleDiagnosticDto): String {
        val raw = normalizeBracketBadge(rule.status.ifBlank { "WATCH" })
        if (raw == "[DISABLED]") return "[DISABLED]"
        if (raw == "[BLEEDING]") return "[BLEEDING]"
        if (rule.n < 10) return "[LOW_SAMPLE]"
        if (raw == "[HEALTHY]") {
            val lowSampleUnder20 = rule.n < 20
            val lowProb = rule.probMeanGtZero != null && rule.probMeanGtZero < 0.80
            return if (lowSampleUnder20 || lowProb) "[WATCH]" else "[HEALTHY]"
        }
        return raw
    }

    private fun buildRegimeBreakdownTable(
        heading: String,
        slices: List<RegimeSliceDto>
    ): DataTableSection {
        return DataTableSection(
            heading = heading,
            columns = listOf(
                TableColumn("Dimension", ColumnSemantic.TEXT, alignRight = false),
                TableColumn("Slice", ColumnSemantic.TEXT, alignRight = false),
                TableColumn("N", ColumnSemantic.SAMPLE_COUNT, alignRight = true),
                TableColumn("Win%", ColumnSemantic.TEXT, alignRight = true),
                TableColumn("RawMean%", ColumnSemantic.PNL_PERCENT, alignRight = true),
                TableColumn("Winsor%", ColumnSemantic.PNL_PERCENT, alignRight = true),
                TableColumn("P(>0)", ColumnSemantic.TEXT, alignRight = true),
                TableColumn("Stability", ColumnSemantic.STATUS_BADGE, alignRight = false)
            ),
            rows = slices.map { s ->
                val winsor = s.winsorMeanPct ?: s.rawMeanPct
                listOf(
                    TableCell(s.dimension),
                    TableCell(s.slice),
                    TableCell(s.n.toString(), numericValue = s.n.toDouble()),
                    TableCell(formatPercent(s.winRatePct, 1), numericValue = s.winRatePct),
                    TableCell(formatSignedPercent(s.rawMeanPct, 2), numericValue = s.rawMeanPct),
                    TableCell(formatSignedPercent(winsor, 2), numericValue = winsor),
                    TableCell(s.probMeanGtZero?.let { formatProbability(it) } ?: "--", numericValue = s.probMeanGtZero),
                    TableCell(normalizeBracketBadge(s.stability.ifBlank { if (s.n < 10) "LOW_SAMPLE" else "WATCH" }))
                )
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
                val winsor = sym.winsorMeanPct ?: sym.rawMeanPct
                val negDd = -abs(sym.maxDrawdownPct)
                val botText = if (sym.botTrades > 0) {
                    "${sym.botTrades} / ${sym.botNetPct?.let { formatSignedPercent(it, 2) } ?: "--"}"
                } else {
                    "0 / --"
                }
                listOf(
                    TableCell(sym.symbol),
                    TableCell(sym.n.toString(), numericValue = sym.n.toDouble()),
                    TableCell(formatPercent(sym.winRatePct, 1), numericValue = sym.winRatePct),
                    TableCell(formatSignedPercent(sym.sumPct, 2), numericValue = sym.sumPct),
                    TableCell(formatSignedPercent(sym.rawMeanPct, 2), numericValue = sym.rawMeanPct),
                    TableCell(formatSignedPercent(winsor, 2), numericValue = winsor),
                    TableCell(formatSignedPercent(negDd, 2), numericValue = negDd),
                    TableCell(botText)
                )
            }
        )
    }

    private fun formatBaselineKpi(baseline: BaselineMetricDto?): String {
        if (baseline == null) return "--"
        return "${formatPercent(baseline.winRatePct, 1)} (${formatSignedPercent(baseline.meanPct, 2)})"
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
}

@Keep
@Serializable
data class DiagnosticSnapshotDto(
    val schemaVersion: Int = 1,
    val sourceLabel: String = "PerpRadarAnalyzer",
    val calculatorVersion: String = "v1",
    val generatedAt: String? = null,
    val systemHealth: SystemHealthDto? = null,
    val deltaFromPrevious: DeltaFromPreviousDto? = null,
    val schemaIntegrity: SchemaIntegrityDto? = null,
    val baselines: BaselinesDto? = null,
    val shortBaseline: BaselineMetricDto? = null,
    val longBaseline: BaselineMetricDto? = null,
    val ruleDiagnostics: List<RuleDiagnosticDto> = emptyList(),
    val bullExhaustionParity: BullExhaustionParityDto? = null,
    val ruleOverlapMatrix: List<RuleOverlapEntryDto> = emptyList(),
    val portfolioBacktest: PortfolioBacktestDto? = null,
    val portfolios: List<PortfolioResultDto> = emptyList(),
    val scoreTiers: List<ScoreTierDto> = emptyList(),
    val candidates: List<CandidateEvaluationDto> = emptyList(),
    val shortRegimeBreakdown: List<RegimeSliceDto> = emptyList(),
    val longRegimeBreakdown: List<RegimeSliceDto> = emptyList(),
    val regimeInteractions: List<RegimeInteractionDto> = emptyList(),
    val twoWayInteractions: List<RegimeInteractionDto> = emptyList(),
    val interactionMatrix: List<RegimeInteractionDto> = emptyList(),
    val symbolDiagnostics: SymbolDiagnosticsDto? = null,
    val executionDiagnostics: ExecutionDiagnosticsDto? = null,
    val machineFindings: List<MachineFindingDto> = emptyList(),
    val findings: List<MachineFindingDto> = emptyList(),
    val researchDecisions: ResearchDecisionsDto? = null
)

@Keep
@Serializable
data class SystemHealthDto(
    val status: String = "WATCH",
    val statusReasons: List<String> = emptyList(),
    val totalSignals: Int = 0,
    val resolvedSignals: Int = 0,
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
    val summaryLine: String = "",
    val newlyBleedingRules: List<String> = emptyList(),
    val newlyHealthyRules: List<String> = emptyList()
)

@Keep
@Serializable
data class SchemaIntegrityDto(
    val warnings: List<String> = emptyList()
)

@Keep
@Serializable
data class RuleDiagnosticDto(
    val ruleId: String = "",
    val ruleName: String = "",
    val side: String = "",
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
    val stability: String = "",
    val botTrades: Int = 0,
    val botGrossPct: Double? = null,
    val botNetPct: Double? = null
)

@Keep
@Serializable
data class BullExhaustionParityDto(
    val summary: String = "",
    val expectedCount: Int? = null,
    val matchedCount: Int? = null,
    val driftPct: Double? = null,
    val isParityBroken: Boolean = false
)

@Keep
@Serializable
data class RuleOverlapEntryDto(
    val ruleA: String = "",
    val ruleB: String = "",
    val jaccard: Double = 0.0,
    val note: String = ""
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
    val concentrationWarning: Boolean = false,
    val concentrationNote: String = "",
    val top1PositiveSharePct: Double? = null,
    val top3PositiveSharePct: Double? = null,
    val top5PositiveSharePct: Double? = null,
    val top1NegativeSharePct: Double? = null,
    val top3NegativeSharePct: Double? = null,
    val topContributors: List<SymbolSliceDto> = emptyList(),
    val worstDetractors: List<SymbolSliceDto> = emptyList()
)

@Keep
@Serializable
data class SymbolSliceDto(
    val symbol: String = "",
    val n: Int = 0,
    val winRatePct: Double = 0.0,
    val sumPct: Double = 0.0,
    val rawMeanPct: Double = 0.0,
    val winsorMeanPct: Double? = null,
    val maxDrawdownPct: Double = 0.0,
    val botTrades: Int = 0,
    val botNetPct: Double? = null
)

@Keep
@Serializable
data class ExecutionDiagnosticsDto(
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
    val winRatePct: Double = 0.0,
    val grossPct: Double = 0.0,
    val netPct: Double = 0.0,
    val profitFactor: Double? = null,
    val avgMaePct: Double = 0.0,
    val mfeCapturePct: Double? = null,
    val avgDuration: String = ""
)

@Keep
@Serializable
data class ExecutionSubSliceDto(
    val label: String = "",
    val n: Int = 0,
    val winRatePct: Double = 0.0,
    val grossRoePct: Double = 0.0,
    val netRoePct: Double = 0.0,
    val summary: String = ""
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
data class ResearchDecisionsDto(
    val confirmedStrengths: List<String> = emptyList(),
    val confirmedWeaknesses: List<String> = emptyList(),
    val uncertainLowSample: List<String> = emptyList(),
    val activeExperiments: List<String> = emptyList(),
    val candidateExperiments: List<String> = emptyList(),
    val doNotModify: List<String> = emptyList()
)
