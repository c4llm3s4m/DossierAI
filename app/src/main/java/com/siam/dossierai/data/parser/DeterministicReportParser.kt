package com.siam.dossierai.data.parser

import com.siam.dossierai.domain.model.CalloutItem
import com.siam.dossierai.domain.model.CalloutSection
import com.siam.dossierai.domain.model.CodeLogicSection
import com.siam.dossierai.domain.model.ColumnSemantic
import com.siam.dossierai.domain.model.DataTableSection
import com.siam.dossierai.domain.model.KpiMetric
import com.siam.dossierai.domain.model.LogicEntry
import com.siam.dossierai.domain.model.ReportDocument
import com.siam.dossierai.domain.model.ReportSection
import com.siam.dossierai.domain.model.Sentiment
import com.siam.dossierai.domain.model.TableCell
import com.siam.dossierai.domain.model.TableColumn

/**
 * Stage 1 Fast-Path deterministic parser for structured Markdown diagnostic reports
 * (such as PERP RADAR ANALYZER outputs or pipe-delimited Markdown tables with KPI lines).
 * Executes in pure Kotlin with zero LLM or native memory overhead.
 */
class DeterministicReportParser {

    fun canParse(rawText: String): Boolean {
        if (rawText.isBlank()) return false
        if (CsvTelemetryAggregator.isRawTelemetryCsv(rawText)) return true
        if (DiagnosticSnapshotParser.tryParseToReportDocument(rawText) != null) return true

        val trimmed = rawText.trim()
        val upper = trimmed.uppercase()
        if (upper.contains("# PERP RADAR ANALYZER") || upper.contains("PERP RADAR ANALYZER")) {
            return true
        }

        val lines = trimmed.lines()
        val hasMarkdownTable = hasPipeDelimitedTable(lines)
        val hasKpiLine = lines.any { isKpiHeaderLine(it) }
        val hasSectionHeading = lines.any { it.trimStart().startsWith("#") }

        return hasMarkdownTable && (hasKpiLine || hasSectionHeading)
    }

    fun parse(rawText: String): ReportDocument {
        if (CsvTelemetryAggregator.isRawTelemetryCsv(rawText)) {
            return CsvTelemetryAggregator.parseToReportDocument(rawText)
        }
        DiagnosticSnapshotParser.tryParseToReportDocument(rawText)?.let { return it }

        val lines = rawText.replace("\r\n", "\n").lines()
        var title = "Diagnostic Report"
        var subtitle: String? = null
        val kpis = mutableListOf<KpiMetric>()
        val sections = mutableListOf<ReportSection>()

        var currentHeading = "Overview"
        var index = 0
        var seenTopTitle = false

        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trim()

            if (trimmed.isEmpty()) {
                index++
                continue
            }

            // H1 Title
            if (trimmed.startsWith("# ") && !seenTopTitle) {
                title = trimmed.removePrefix("# ").trim()
                seenTopTitle = true
                index++
                // Optional subtitle immediately following H1
                while (index < lines.size && lines[index].trim().isEmpty()) {
                    index++
                }
                if (index < lines.size) {
                    val next = lines[index].trim()
                    if (!next.startsWith("#") &&
                        !isPipeTableLine(next) &&
                        !isKpiHeaderLine(next) &&
                        !isCodeFence(next)
                    ) {
                        subtitle = next.trim('*', '_', '`', ' ')
                        index++
                    }
                }
                continue
            }

            // H2 / H3 Section Header
            if (trimmed.startsWith("## ") || trimmed.startsWith("### ")) {
                currentHeading = trimmed.removePrefix("### ").removePrefix("## ").trim()
                index++
                continue
            }

            // KPI Header Line(s)
            if (isKpiHeaderLine(trimmed) && !isSubTableCalloutLine(trimmed)) {
                val parsedKpis = parseKpiLine(trimmed)
                if (parsedKpis.isNotEmpty() && kpis.size < 9) {
                    kpis.addAll(parsedKpis)
                    index++
                    continue
                }
            }

            // Pipe-delimited Markdown Table
            if (isPipeTableLine(trimmed) && index + 1 < lines.size && isTableSeparatorLine(lines[index + 1])) {
                val headerCells = splitPipeRow(trimmed)
                index += 2 // skip header + separator

                val rawRows = mutableListOf<List<String>>()
                while (index < lines.size && isPipeTableLine(lines[index].trim())) {
                    val rowLine = lines[index].trim()
                    if (!isTableSeparatorLine(rowLine)) {
                        rawRows.add(splitPipeRow(rowLine))
                    }
                    index++
                }

                // Optional footnote and sub-table scoring/invalidation callouts immediately under table
                var footnote: String? = null
                val tierCallouts = mutableListOf<CalloutItem>()
                val metricCallouts = mutableListOf<CalloutItem>()
                var activeCalloutHeader: String? = null
                var nextHeadingAfterCallouts: String? = null
                while (index < lines.size) {
                    val lookahead = lines[index].trim()
                    if (lookahead.isEmpty()) {
                        index++
                        continue
                    }
                    if (isCalloutBoundary(lookahead)) {
                        break
                    }
                    if (isCalloutHeaderOnlyLine(lookahead)) {
                        activeCalloutHeader = extractCalloutHeaderOnlyTitle(lookahead)
                        index++
                        continue
                    }
                    if (isSubTableCalloutLine(lookahead) || (activeCalloutHeader != null && isSubCalloutBulletItem(lookahead))) {
                        val parsed = parseCalloutItems(lookahead, defaultLabel = activeCalloutHeader)
                        if (isTierCalloutLine(lookahead) || isTierHeaderTitle(activeCalloutHeader)) {
                            tierCallouts.addAll(parsed.items)
                        } else {
                            metricCallouts.addAll(parsed.items)
                        }
                        index++
                        if (parsed.trailingHeading != null) {
                            nextHeadingAfterCallouts = parsed.trailingHeading
                            break
                        }
                    } else if (lookahead.startsWith("* ") || lookahead.startsWith("_Note:") || lookahead.startsWith("Note:")) {
                        footnote = lookahead.trimStart('*', '_', ' ')
                        index++
                    } else {
                        break
                    }
                }

                val resolvedTableHeading = if (
                    sections.lastOrNull().let { it is CalloutSection && it.title == "Weighted Score Tiers" } &&
                    headerCells.size == 5 &&
                    !currentHeading.equals("Benchmark Candidates", ignoreCase = true)
                ) {
                    "Benchmark Candidates"
                } else {
                    currentHeading
                }

                sections.add(buildTableSection(resolvedTableHeading, headerCells, rawRows, footnote))
                if (tierCallouts.isNotEmpty()) {
                    sections.add(
                        CalloutSection(
                            title = "Weighted Score Tiers",
                            items = tierCallouts
                        )
                    )
                }
                if (metricCallouts.isNotEmpty()) {
                    appendOrMergeCalloutSection(
                        sections = sections,
                        title = resolveCalloutTitle(currentHeading, metricCallouts),
                        items = metricCallouts
                    )
                }
                if (nextHeadingAfterCallouts != null) {
                    currentHeading = nextHeadingAfterCallouts
                }
                continue
            }

            // Fenced code or rule logic block
            if (isCodeFence(trimmed)) {
                index++
                val logicEntries = mutableListOf<LogicEntry>()
                var ruleIdx = 1
                while (index < lines.size && !isCodeFence(lines[index].trim())) {
                    val codeLine = lines[index].trim()
                    if (codeLine.isNotEmpty()) {
                        logicEntries.add(parseLogicLine(codeLine, ruleIdx++))
                    }
                    index++
                }
                if (index < lines.size && isCodeFence(lines[index].trim())) {
                    index++
                }
                if (logicEntries.isNotEmpty()) {
                    sections.add(CodeLogicSection(heading = currentHeading, entries = logicEntries))
                }
                continue
            }

            // Standalone boolean rule list
            if (isBooleanRuleLine(trimmed)) {
                val logicEntries = mutableListOf<LogicEntry>()
                var ruleIdx = 1
                while (index < lines.size) {
                    val candidate = lines[index].trim()
                    if (candidate.isEmpty()) {
                        index++
                        continue
                    }
                    if (isBooleanRuleLine(candidate)) {
                        logicEntries.add(parseLogicLine(candidate, ruleIdx++))
                        index++
                    } else {
                        break
                    }
                }
                if (logicEntries.isNotEmpty()) {
                    sections.add(CodeLogicSection(heading = currentHeading, entries = logicEntries))
                }
                continue
            }

            // Callout / Tier / Invalidation / DCA Tranche lines
            if (isSubTableCalloutLine(trimmed) || isCalloutHeaderOnlyLine(trimmed) || isBlockquoteCalloutLine(trimmed)) {
                val tierItems = mutableListOf<CalloutItem>()
                val metricItems = mutableListOf<CalloutItem>()
                var activeCalloutHeader: String? = null
                var nextHeadingAfterCallouts: String? = null
                while (index < lines.size) {
                    val candidate = lines[index].trim()
                    if (candidate.isEmpty()) {
                        index++
                        continue
                    }
                    if (isCalloutBoundary(candidate)) {
                        break
                    }
                    if (isCalloutHeaderOnlyLine(candidate)) {
                        activeCalloutHeader = extractCalloutHeaderOnlyTitle(candidate)
                        index++
                        continue
                    }
                    if (isSubTableCalloutLine(candidate) || isBlockquoteCalloutLine(candidate) ||
                        (activeCalloutHeader != null && isSubCalloutBulletItem(candidate))
                    ) {
                        val parsed = parseCalloutItems(candidate, defaultLabel = activeCalloutHeader)
                        if (isTierCalloutLine(candidate) || isTierHeaderTitle(activeCalloutHeader)) {
                            tierItems.addAll(parsed.items)
                        } else {
                            metricItems.addAll(parsed.items)
                        }
                        index++
                        if (parsed.trailingHeading != null) {
                            nextHeadingAfterCallouts = parsed.trailingHeading
                            break
                        }
                    } else {
                        break
                    }
                }
                if (tierItems.isNotEmpty()) {
                    sections.add(CalloutSection(title = "Weighted Score Tiers", items = tierItems))
                }
                if (metricItems.isNotEmpty()) {
                    appendOrMergeCalloutSection(
                        sections = sections,
                        title = resolveCalloutTitle(currentHeading, metricItems),
                        items = metricItems
                    )
                }
                if (nextHeadingAfterCallouts != null) {
                    currentHeading = nextHeadingAfterCallouts
                }
                continue
            }

            // Standalone non-metric label immediately preceding a pipe table (e.g., "Benchmark Candidates")
            if (!trimmed.contains("|") &&
                !isCodeFence(trimmed) &&
                !isBooleanRuleLine(trimmed) &&
                !isKpiHeaderLine(trimmed) &&
                isImmediatelyFollowedByPipeTable(lines, index)
            ) {
                currentHeading = cleanCalloutPrefix(trimmed).removeSuffix(":").trim()
                index++
                continue
            }

            // Fallback prose / bullet paragraph converted into a CalloutSection item so no diagnostic info is lost
            val proseLines = mutableListOf<String>()
            while (index < lines.size) {
                val candidate = lines[index].trim()
                if (candidate.isEmpty() ||
                    candidate.startsWith("#") ||
                    isPipeTableLine(candidate) ||
                    isCodeFence(candidate) ||
                    isBooleanRuleLine(candidate) ||
                    isSubTableCalloutLine(candidate) ||
                    isCalloutHeaderOnlyLine(candidate) ||
                    isKpiHeaderLine(candidate)
                ) {
                    break
                }
                proseLines.add(candidate.removePrefix("- ").removePrefix("* ").trim())
                index++
            }
            if (proseLines.isNotEmpty()) {
                val items = proseLines.mapIndexed { idx, text ->
                    val colonPos = text.indexOf(':')
                    if (colonPos in 2..36) {
                        val lbl = text.substring(0, colonPos).trim('*', '`', ' ')
                        val valText = sanitizeCalloutValue(text.substring(colonPos + 1).trim())
                        CalloutItem(
                            label = lbl,
                            value = valText,
                            sentiment = inferSentiment(lbl, valText)
                        )
                    } else {
                        val valText = sanitizeCalloutValue(text)
                        CalloutItem(
                            label = if (proseLines.size == 1) "Diagnostic Summary" else "Observation ${idx + 1}",
                            value = valText,
                            sentiment = inferSentiment(currentHeading, valText)
                        )
                    }
                }
                appendOrMergeCalloutSection(
                    sections = sections,
                    title = resolveCalloutTitle(currentHeading, items),
                    items = items
                )
            }
        }

        return ReportDocument(
            title = title,
            subtitle = subtitle,
            kpis = kpis,
            sections = sections
        )
    }

    private fun hasPipeDelimitedTable(lines: List<String>): Boolean {
        for (i in 0 until lines.size - 1) {
            if (isPipeTableLine(lines[i].trim()) && isTableSeparatorLine(lines[i + 1].trim())) {
                return true
            }
        }
        return false
    }

    private fun isPipeTableLine(line: String): Boolean {
        return line.startsWith("|") && line.count { it == '|' } >= 2
    }

    private fun isTableSeparatorLine(line: String): Boolean {
        val trimmed = line.trim()
        if (!trimmed.startsWith("|")) return false
        val stripped = trimmed.replace("|", "").replace("-", "").replace(":", "").trim()
        return stripped.isEmpty() && trimmed.contains("---")
    }

    private fun splitPipeRow(line: String): List<String> {
        val trimmed = line.trim().removePrefix("|").removeSuffix("|")
        return trimmed.split("|").map { it.trim() }
    }

    private fun isKpiHeaderLine(line: String): Boolean {
        val trimmed = line.trim()
        if (trimmed.startsWith("#") || isPipeTableLine(trimmed)) return false
        if (isSubTableCalloutLine(trimmed)) return false
        val parts = trimmed.split("|").map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size >= 2 && parts.all { it.contains(":") }) {
            return true
        }
        val kpiKeywords = listOf("NET PNL", "PNL", "DRAWDOWN", "MAX DD", "TRADES", "WIN RATE", "PROFIT FACTOR", "SHARPE", "STATUS", "EXPECTANCY")
        val upper = trimmed.uppercase()
        return trimmed.contains(":") && kpiKeywords.count { upper.contains(it) } >= 2
    }

    private fun parseKpiLine(line: String): List<KpiMetric> {
        val segments = line.split("|").map { it.trim() }.filter { it.isNotEmpty() }
        return segments.mapNotNull { seg ->
            val colonIdx = seg.indexOf(':')
            if (colonIdx <= 0) return@mapNotNull null
            val label = seg.substring(0, colonIdx).replace("**", "").trim()
            val value = seg.substring(colonIdx + 1).replace("**", "").trim()
            if (label.isEmpty() || value.isEmpty()) return@mapNotNull null
            KpiMetric(
                label = label,
                value = value,
                sentiment = inferSentiment(label, value)
            )
        }
    }

    private fun resolveCalloutTitle(currentHeading: String, items: List<CalloutItem>): String {
        val upperHeading = currentHeading.uppercase()
        val hasExecutionOrInvalidation = items.any { item ->
            val u = item.label.uppercase()
            u.contains("INVALIDATION") || u.contains("CONTRADICTION") || u.contains("DCA TRANCHE")
        }
        return if (upperHeading.contains("EXIT QUALITY") || upperHeading.contains("INVALIDATION") || hasExecutionOrInvalidation) {
            "Execution & Invalidation Metrics"
        } else {
            currentHeading
        }
    }

    private fun appendOrMergeCalloutSection(
        sections: MutableList<ReportSection>,
        title: String,
        items: List<CalloutItem>
    ) {
        val last = sections.lastOrNull()
        if (last is CalloutSection &&
            title != "Weighted Score Tiers" &&
            last.title == title
        ) {
            sections[sections.lastIndex] = last.copy(items = last.items + items)
        } else {
            sections.add(CalloutSection(title = title, items = items))
        }
    }

    private fun isBlockquoteCalloutLine(line: String): Boolean {
        val t = line.trim()
        if (!t.startsWith(">")) return false
        val inner = t.removePrefix(">").trim()
        return !inner.startsWith("#") && !isPipeTableLine(inner)
    }

    private fun isCalloutBoundary(line: String): Boolean {
        val t = line.trim()
        val unquoted = t.removePrefix(">").trim()
        if (t.startsWith("#") || unquoted.startsWith("#")) return true
        if (isPipeTableLine(t) || isPipeTableLine(unquoted)) return true
        if (isCodeFence(t)) return true
        val cleaned = cleanCalloutPrefix(t).removeSuffix(":").trim().uppercase()
        return cleaned == "BENCHMARK CANDIDATES"
    }

    private fun isImmediatelyFollowedByPipeTable(lines: List<String>, idx: Int): Boolean {
        var next = idx + 1
        while (next < lines.size && lines[next].trim().isEmpty()) {
            next++
        }
        return next + 1 < lines.size &&
            isPipeTableLine(lines[next].trim()) &&
            isTableSeparatorLine(lines[next + 1].trim())
    }

    private fun cleanCalloutPrefix(line: String): String {
        return line.trim()
            .removePrefix(">")
            .trim()
            .removePrefix("- ")
            .removePrefix("* ")
            .removePrefix("• ")
            .replace("**", "")
            .trim()
    }

    private fun isCalloutHeaderOnlyLine(line: String): Boolean {
        val upper = cleanCalloutPrefix(line).removeSuffix(":").trim().uppercase()
        return upper == "WEIGHTED SCORE TIERS" ||
            upper == "SCORE TIERS" ||
            upper == "INVALIDATION CONTRADICTION SCORE" ||
            upper == "INVALIDATION CONTRADICTION STREAK" ||
            upper == "DCA TRANCHES"
    }

    private fun extractCalloutHeaderOnlyTitle(line: String): String {
        return cleanCalloutPrefix(line).removeSuffix(":").trim()
    }

    private fun isTierHeaderTitle(title: String?): Boolean {
        val upper = title?.uppercase()?.trim() ?: return false
        return upper == "WEIGHTED SCORE TIERS" || upper == "SCORE TIERS"
    }

    private fun isSubCalloutBulletItem(line: String): Boolean {
        val trimmed = line.trim()
        if (isCalloutBoundary(trimmed) || isKpiHeaderLine(trimmed)) return false
        val cleaned = cleanCalloutPrefix(trimmed)
        if (cleaned.isEmpty()) return false
        val upper = cleaned.uppercase()
        return trimmed.startsWith("- ") ||
            trimmed.startsWith("* ") ||
            trimmed.startsWith("• ") ||
            upper.startsWith("TIER ") ||
            upper.startsWith("SCORE ") ||
            upper.startsWith("STREAK ") ||
            upper.startsWith("SINGLE-ENTRY") ||
            upper.startsWith("DCA ")
    }

    private fun isTierCalloutLine(line: String): Boolean {
        val upper = cleanCalloutPrefix(line).uppercase()
        return upper.startsWith("WEIGHTED SCORE") ||
            upper.startsWith("SCORE TIER") ||
            upper.startsWith("TIER ")
    }

    private fun isSubTableCalloutLine(line: String): Boolean {
        val upper = cleanCalloutPrefix(line).uppercase()
        return upper.startsWith("WEIGHTED SCORE") ||
            upper.startsWith("SCORE TIER") ||
            upper.startsWith("TIER ") ||
            upper.startsWith("INVALIDATION") ||
            upper.startsWith("CONTRADICTION") ||
            upper.startsWith("DCA TRANCHE") ||
            upper.startsWith("RISK GATE") ||
            upper.startsWith("DIAGNOSTIC NOTE")
    }

    private data class ParsedCalloutLine(
        val items: List<CalloutItem>,
        val trailingHeading: String? = null
    )

    private fun parseCalloutItems(line: String, defaultLabel: String? = null): ParsedCalloutLine {
        val clean = cleanCalloutPrefix(line)
        val colonIdx = clean.indexOf(':')
        val prefixTitle: String?
        val body: String
        if (colonIdx in 2..40 && clean.substring(colonIdx + 1).contains("|")) {
            prefixTitle = clean.substring(0, colonIdx).trim()
            body = clean.substring(colonIdx + 1).trim()
        } else {
            prefixTitle = null
            body = clean
        }

        val isTierPrefix = prefixTitle?.uppercase()?.let {
            it.contains("WEIGHTED SCORE") || it.contains("SCORE TIER")
        } == true

        var trailingHeading: String? = null
        val rawParts = body.split("|").map { it.trim() }.filter { it.isNotEmpty() }
        val filteredParts = mutableListOf<String>()
        for (rawPart in rawParts) {
            val cleanedPart = rawPart.replace("**", "").trim()
            if (isBenchmarkCandidatesToken(cleanedPart)) {
                trailingHeading = "Benchmark Candidates"
                continue
            }
            val strippedInlineHeading = cleanedPart.replace(TRAILING_BENCHMARK_HEADING_REGEX, "").trim()
            if (strippedInlineHeading.length != cleanedPart.length) {
                trailingHeading = "Benchmark Candidates"
            }
            if (strippedInlineHeading.isNotEmpty() && !isBenchmarkCandidatesToken(strippedInlineHeading)) {
                filteredParts.add(strippedInlineHeading)
            }
        }

        val items = filteredParts.mapIndexedNotNull { idx, cleanPart ->
            val innerColon = cleanPart.indexOf(':')
            val candidate = if (innerColon in 2..42) {
                val lbl = cleanPart.substring(0, innerColon).trim()
                val valText = sanitizeCalloutValue(cleanPart.substring(innerColon + 1).trim())
                val fullLabel = if (prefixTitle != null && !isTierPrefix && idx == 0 && !lbl.startsWith(prefixTitle)) {
                    "$prefixTitle · $lbl"
                } else {
                    lbl
                }
                CalloutItem(
                    label = fullLabel,
                    value = valText,
                    sentiment = inferSentiment(fullLabel, valText)
                )
            } else {
                val label = prefixTitle ?: defaultLabel ?: "Metric"
                val sanitizedValue = sanitizeCalloutValue(cleanPart)
                CalloutItem(
                    label = label,
                    value = sanitizedValue,
                    sentiment = inferSentiment(label, sanitizedValue)
                )
            }
            if (isBenchmarkCandidatesToken(candidate.label) || isBenchmarkCandidatesToken(candidate.value)) {
                trailingHeading = "Benchmark Candidates"
                null
            } else {
                candidate
            }
        }
        return ParsedCalloutLine(items = items, trailingHeading = trailingHeading)
    }

    private fun isBenchmarkCandidatesToken(text: String): Boolean {
        return text.trim('#', ':', '*', ' ', '\u00A0')
            .equals("Benchmark Candidates", ignoreCase = true)
    }

    private fun sanitizeCalloutValue(raw: String): String {
        return raw
            .replace(ZERO_SAMPLE_WIN_REGEX, "n=0, -- ")
            .replace(ZERO_SAMPLE_AVG_REGEX, "avg --")
            .replace(ZERO_SAMPLE_MAE_REGEX, "avgMAE --")
    }

    private fun isCodeFence(line: String): Boolean = line.trim().startsWith("```")

    private fun isBooleanRuleLine(line: String): Boolean {
        val clean = line.trim().removePrefix("- ").removePrefix("* ").trim()
        if (isPipeTableLine(clean)) return false
        if (clean.contains(" & ") || clean.contains("&&")) return true
        if (!clean.contains("->")) return false
        val hasLogicCondition = clean.uppercase().startsWith("RULE") ||
            BOOLEAN_COMPARISON_REGEX.containsMatchIn(clean)
        return hasLogicCondition
    }

    private fun parseLogicLine(line: String, index: Int): LogicEntry {
        val clean = line.trim().removePrefix("- ").removePrefix("* ").trim()
        // Format examples:
        // RULE_01: `a > b & c == d -> LONG` (N=42, PnL +12.4%)
        // R1 | `expr -> dir` | N=42 | +12.4%
        val pipeParts = clean.split("|").map { it.trim() }.filter { it.isNotEmpty() }
        if (pipeParts.size >= 2) {
            val name = pipeParts[0].replace("**", "").trim('`', ' ')
            val expr = pipeParts[1].trim('`', ' ')
            val summary = if (pipeParts.size > 2) pipeParts.drop(2).joinToString(" | ") else null
            return LogicEntry(name = name, expression = expr, metricsSummary = summary)
        }

        val colonIdx = clean.indexOf(':')
        if (colonIdx in 2..28 && !clean.substring(0, colonIdx).contains("->")) {
            val name = clean.substring(0, colonIdx).replace("**", "").trim('`', ' ')
            val rest = clean.substring(colonIdx + 1).trim()
            val parenIdx = rest.lastIndexOf('(')
            return if (parenIdx > 0 && rest.endsWith(")")) {
                val expr = rest.substring(0, parenIdx).trim('`', ' ')
                val summary = rest.substring(parenIdx + 1, rest.length - 1).trim()
                LogicEntry(name = name, expression = expr, metricsSummary = summary)
            } else {
                LogicEntry(name = name, expression = rest.trim('`', ' '), metricsSummary = null)
            }
        }

        return LogicEntry(
            name = "RULE_%02d".format(index),
            expression = clean.trim('`', ' '),
            metricsSummary = null
        )
    }

    private fun buildTableSection(
        heading: String,
        headers: List<String>,
        rawRows: List<List<String>>,
        footnote: String?
    ): DataTableSection {
        val columns = headers.mapIndexed { colIdx, header ->
            val colCells = rawRows.mapNotNull { it.getOrNull(colIdx) }
            val semantic = inferColumnSemantic(header, colCells)
            val isExplicitTextTitle = isExplicitTextTitleHeader(header)
            val alignRight = semantic == ColumnSemantic.SAMPLE_COUNT ||
                semantic == ColumnSemantic.PNL_PERCENT ||
                semantic == ColumnSemantic.DRAWDOWN_PERCENT ||
                (semantic == ColumnSemantic.TEXT && !isExplicitTextTitle && colCells.isNotEmpty() && colCells.all { extractNumber(it) != null })
            TableColumn(
                header = header.replace("**", "").trim(),
                semanticType = semantic,
                alignRight = alignRight
            )
        }

        val rows = rawRows.map { rawRow ->
            columns.indices.map { colIdx ->
                val raw = rawRow.getOrElse(colIdx) { "" }.trim('`', ' ')
                TableCell(
                    rawText = raw,
                    numericValue = extractNumber(raw)
                )
            }
        }

        return DataTableSection(
            heading = heading,
            columns = columns,
            rows = rows,
            footnote = footnote
        )
    }

    private fun isExplicitTextTitleHeader(header: String): Boolean {
        val h = header.lowercase().trim()
        val tokens = h.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        return h in TEXT_TITLE_HEADERS || tokens.any { it in TEXT_TITLE_HEADERS }
    }

    private fun inferColumnSemantic(header: String, sampleCells: List<String>): ColumnSemantic {
        val h = header.lowercase().trim()
        val tokens = h.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        return when {
            h.contains("status") || h.contains("health") || h.contains("severity") ||
                h.contains("verdict") || h.contains("decision") || h.contains("stability") ||
                h == "op state" || h == "research state" || h == "state" ->
                ColumnSemantic.STATUS_BADGE
            h == "n" || h.startsWith("n (") || h.contains("sample") ||
                h.contains("trades") || h.contains("count") || h.contains("obs") ->
                ColumnSemantic.SAMPLE_COUNT
            h.contains("drawdown") || h == "dd" || h == "dd%" || h.contains("max dd") ||
                h.contains("maxdd") || h.contains("mdd") || "dd" in tokens ||
                h.contains("squeeze") || h.contains("mae") ->
                ColumnSemantic.DRAWDOWN_PERCENT
            h.contains("pnl") || h.contains("return") || h.contains("roi") || h.contains("expectancy") ||
                h.contains("edge") || h == "mean%" || h == "avg%" || h == "mean" || h == "avg" ||
                h.contains("rawmean") || h.contains("winsor") || h == "sum%" ||
                h == "gross%" || h == "net%" || h.contains("uplift") ||
                h == "is mean" || h == "oos delta" ||
                h.endsWith("mean%") || h.endsWith("roe%") ->
                ColumnSemantic.PNL_PERCENT
            h in MONOSPACE_LOGIC_HEADERS || tokens.any { it in MONOSPACE_LOGIC_HEADERS } ->
                ColumnSemantic.MONOSPACE_LOGIC
            h in TEXT_TITLE_HEADERS || tokens.any { it in TEXT_TITLE_HEADERS } ->
                ColumnSemantic.TEXT
            sampleCells.any {
                val u = it.uppercase().trim().trim('[', ']', '`')
                u == "HEALTHY" || u == "ACTIVE_HEALTHY" || u == "WARNING" || u == "CRITICAL" ||
                    u == "PASS" || u == "FAIL" || u == "WATCH" || u == "DEGRADING" ||
                    u == "BLEEDING" || u == "ACTIVE_BLEEDING" || u == "DISABLED" ||
                    u == "NO_DATA" || u == "NOT_EVALUABLE" || u == "SURVIVED_OOS" ||
                    u == "WEAKENED_OOS" || u == "FAILED_OOS" || u == "INSUFFICIENT_OOS_DATA" ||
                    u == "PROMOTE_CANDIDATE" || u == "ADVANCE_TO_VALIDATION" ||
                    u == "RETEST" || u == "REJECT"
            } -> ColumnSemantic.STATUS_BADGE
            else -> ColumnSemantic.TEXT
        }
    }

    private fun extractNumber(raw: String): Double? {
        val trimmed = raw.trim().replace("*", "")
        val sampleMatch = N_WITH_EFF_REGEX.matchEntire(trimmed)
        if (sampleMatch != null) {
            return sampleMatch.groupValues[1].toDoubleOrNull()
        }
        val cleaned = trimmed
            .removePrefix("N=")
            .removePrefix("n=")
            .replace(",", "")
            .replace("%", "")
            .replace("$", "")
            .trim()
        return cleaned.toDoubleOrNull()
    }

    private fun inferSentiment(label: String, value: String): Sentiment {
        val upperVal = value.uppercase()
        val upperLabel = label.uppercase()

        if (upperVal.contains("CRITICAL") || upperVal.contains("FAIL") || upperVal.contains("BREACH") ||
            upperVal.contains("SEVERE") || upperVal.contains("DEGRAD") || upperVal.contains("WARNING") ||
            upperVal.contains("BLEEDING") || upperVal.contains("REJECT") || upperVal.contains("OOS_DEGRADATION") ||
            upperVal.contains("DETERIORATING_EDGE") || upperVal.contains("TOXIC_CONCENTRATION") ||
            upperVal.contains("EXECUTION_DRAG") || upperVal.contains("COST_EROSION") ||
            upperVal.contains("WEAKENED_OOS") || upperVal.contains("OUTLIER_SENSITIVE") ||
            upperVal.contains("DEPENDENCE_WARNING") ||
            upperLabel.contains("WEAKNESS") || upperLabel.contains("NEWLY BLEEDING") ||
            upperLabel.contains("TOXIC_CONCENTRATION") || upperLabel.contains("CONCENTRATION_WARNING")
        ) {
            return Sentiment.NEGATIVE
        }
        if (upperVal.contains("HEALTHY") || upperVal.contains("PASS") || upperVal.contains("OPTIMAL") ||
            upperVal.contains("ACTIVE_HEALTHY") || upperVal.contains("CLEAR") ||
            upperVal.contains("SURVIVED_OOS") || upperVal.contains("ADVANCE_TO_VALIDATION") ||
            upperVal.contains("PROMOTE_CANDIDATE") || upperVal.contains("STABLE_EDGE") ||
            upperVal.contains("IMPROVING_EDGE") || upperLabel.contains("STRENGTH") ||
            upperLabel.contains("NEWLY HEALTHY") || upperLabel.contains("CANDIDATE EXPERIMENT")
        ) {
            return Sentiment.POSITIVE
        }

        val num = extractNumber(value.split(" ").firstOrNull().orEmpty())
        if (num != null) {
            if (upperLabel.contains("DRAWDOWN") || upperLabel.contains("DD") || upperLabel.contains("CONTRADICTION")) {
                return when {
                    num <= -15.0 || (upperLabel.contains("CONTRADICTION") && num >= 0.35) -> Sentiment.NEGATIVE
                    num >= -5.0 && num <= 0.0 -> Sentiment.POSITIVE
                    else -> Sentiment.NEUTRAL
                }
            }
            if (upperLabel.contains("PNL") || upperLabel.contains("RETURN") || upperLabel.contains("EDGE")) {
                return when {
                    num > 0.0 -> Sentiment.POSITIVE
                    num < 0.0 -> Sentiment.NEGATIVE
                    else -> Sentiment.NEUTRAL
                }
            }
            if (upperLabel.contains("PROFIT FACTOR") || upperLabel.contains("SHARPE")) {
                return when {
                    num >= 1.5 -> Sentiment.POSITIVE
                    num < 1.0 -> Sentiment.NEGATIVE
                    else -> Sentiment.NEUTRAL
                }
            }
        }
        return Sentiment.NEUTRAL
    }

    fun resolveFastPathEngineLabel(rawText: String): String {
        return if (DiagnosticSnapshotParser.isDiagnosticSnapshotJson(rawText) &&
            DiagnosticSnapshotParser.tryParseToReportDocument(rawText) != null
        ) {
            "Deterministic Snapshot v${DiagnosticSnapshotParser.extractSchemaVersion(rawText)} Fast-Path"
        } else {
            "Deterministic Fast-Path"
        }
    }

    private companion object {
        val TEXT_TITLE_HEADERS = setOf(
            "rule", "candidate", "portfolio", "dimension", "slice",
            "symbol", "matrix", "incumbent", "reason", "side",
            "entity", "finding", "evidence", "risk", "next action", "flags"
        )
        val MONOSPACE_LOGIC_HEADERS = setOf("logic", "condition", "conditions", "expression", "predicate")
        val N_WITH_EFF_REGEX = Regex("""^(\d+)\s*\(\s*\d+\s*\)$""")
        val BOOLEAN_COMPARISON_REGEX = Regex("""[A-Za-z0-9_]+\s*(?:==|!=|>=|<=|=|>|<)\s*[A-Za-z0-9_.-]+""")
        val TRAILING_BENCHMARK_HEADING_REGEX = Regex("""(?i)(?:^|[\s\u00A0]+)#*[\s\u00A0]*\bBenchmark Candidates\b[\s\u00A0]*:?[\s\u00A0]*$""")
        val ZERO_SAMPLE_WIN_REGEX = Regex("""\bn\s*=\s*0\s*,\s*(?:[-–—]\s*)?(?=win\b)""", RegexOption.IGNORE_CASE)
        val ZERO_SAMPLE_AVG_REGEX = Regex("""\bavg\s*(?:[-–—]\s*)?(?=[,)]|$)""", RegexOption.IGNORE_CASE)
        val ZERO_SAMPLE_MAE_REGEX = Regex("""\bavgMAE\s*(?:[-–—](?![-0-9.])|(?=[,)]|$))""", RegexOption.IGNORE_CASE)
    }
}

object SampleReports {
    val PERP_RADAR_SAMPLE = """
# PERP RADAR ANALYZER — DIAGNOSTIC REPORT
Resolved: 1359 / 1359 | Short Baseline (n=345): 63.5% win (+0.87%) | All Longs (n=225): 44.4% win (-0.22%)

## 1. Active Rules Performance
| Status | Rule | Side | N | Win% | Mean% | Worst DD% |
| --- | --- | --- | ---: | ---: | ---: | ---: |
| [HEALTHY] | Crowded Liquid Exhaustion Fade | SHORT | 297 | 66.0% | +1.10% | -17.80% |
| [HEALTHY] | Crowded NEW SHORTS Exhaustion Fade | SHORT | 97 | 64.9% | +1.41% | -14.00% |
| [HEALTHY] | Compiled LATE-STAGE BEAR / SQUEEZE RISK Fade Short | SHORT | 111 | 64.9% | +1.18% | -8.62% |
| [HEALTHY] | Overextended Exhaustion Recorder | SHORT | 345 | 63.5% | +0.87% | -26.44% |
| [HEALTHY] | Thin-Ask Drift Exhaustion Fade | SHORT | 95 | 62.1% | +0.64% | -17.91% |
| [HEALTHY] | A+ Setup Outcome Harvester | LONG | 26 | 53.8% | +0.03% | -7.02% |
| [HEALTHY] | Bull Trend Continuation Harvester | LONG | 80 | 51.3% | +0.41% | -9.03% |
| [HEALTHY] | Pre-Expansion Early Bull Strict | LONG | 1 | 100.0% | +2.74% | +2.74% |
| [HEALTHY] | Elevated-OI New Shorts Fade | SHORT | 7 | 85.7% | +2.54% | -0.92% |
| [HEALTHY] | Bull Exhaustion Fade Short | SHORT | 3 | 66.7% | +5.18% | -1.17% |

## 2. Short Regime Breakdown (n = 345)
| Dimension | Slice | N | Win% | Mean% | Worst Squeeze% |
| --- | --- | ---: | ---: | ---: | ---: |
| Stage | RANGEBOUND / ROTATION | 121 | 62.0% | +0.71% | -26.44% |
| Stage | LATE-STAGE BULL | 83 | 63.9% | +1.12% | -22.41% |
| Stage | LATE-STAGE BEAR / SQUEEZE RISK | 69 | 63.8% | +1.05% | -16.57% |
| Stage | BULL EXHAUSTION | 36 | 72.2% | +0.98% | -13.13% |
| Stage | DISTRIBUTION | 24 | 62.5% | +1.10% | -5.73% |
| Stage | ESTABLISHED BULL | 8 | 62.5% | -0.37% | -17.01% |
| Flow | EXPANSIVE SELLING | 141 | 65.2% | +1.34% | -17.01% |
| Flow | THIN-BID DROP | 85 | 60.0% | +0.35% | -26.44% |
| OI | NEW SHORTS | 198 | 66.7% | +1.44% | -26.44% |
| Filter | trade >= 25 | 198 | 67.7% | +1.31% | -22.41% |

## 3. Long Regime Breakdown (n = 225)
| Dimension | Slice | N | Win% | Mean% | Worst DD% |
| --- | --- | ---: | ---: | ---: | ---: |
| Stage | EARLY BULL | 140 | 51.4% | +0.20% | -9.03% |
| Stage | RANGEBOUND / ROTATION | 55 | 36.4% | -0.64% | -8.72% |
| Stage | DISTRIBUTION | 9 | 22.2% | -1.35% | -5.07% |
| Flow | EXPANSIVE BUYING | 73 | 52.1% | -0.00% | -9.03% |
| OI | NEUTRAL | 160 | 48.1% | +0.09% | -9.03% |
| Filter | trade >= 50 | 152 | 49.3% | +0.15% | -9.03% |

## 4. Portfolio Backtest & Benchmark Candidates
| Portfolio | Trades | Win% | Avg% | PF | MaxDD% | OOS (40%) |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| P1: Raw Exhaustion Fade | 345 | 63.5% | +0.87% | 1.59 | 72.3% | n=138, win=63.8%, avg=+1.22% |
| P2: Hard-Filtered Reversal | 8 | 62.5% | -0.02% | 0.99 | 16.3% | n=4, win=50.0%, avg=-0.37% |
| P3: Weighted Score (>= 50) | 80 | 67.5% | +1.28% | 1.99 | 34.5% | n=32, win=68.8%, avg=+1.78% |
Weighted Score Tiers: Tier A (>= 70): n=12 (75.0%, +2.50%) | Tier B (60..69): n=31 (74.2%, +1.00%) | Tier C (50..59): n=37 (59.5%, +1.12%)

### Benchmark Candidates
| Candidate | Logic | N | Win% | Mean% |
| --- | --- | ---: | ---: | ---: |
| Compiled Crowded Liquid Exhaustion Fade | IS_DEAD_MARKET=false & CHANGE_24H_PCT>=18 & CROWD>=70 & TRADE>=25 & FLOW_REGIME!=ASK ABSORPTION -> SHORT 3x (SL 2.0% / TP 3.0%) | 172 | 68.6% | +1.41% |
| Compiled NEW SHORTS OI Fade Short | IS_DEAD_MARKET=false & CHANGE_24H_PCT>=18 & CROWD>=45 & TRADE>=25 & OI_REGIME=NEW SHORTS -> SHORT 3x (SL 2.0% / TP 3.0%) | 128 | 71.9% | +1.96% |

## 5. Paper Bot Exit Quality (n = 286)
| Exit Reason | N | Win% | Avg% | PF | Avg MAE% | Worst MAE% | Avg MFE% |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| TAKE_PROFIT | 126 | 100.0% | +10.25% | INF | -0.20% | -5.09% | +1.03% |
| STOP_LOSS | 103 | 0.0% | -6.44% | 0.00 | -0.56% | -6.87% | +0.20% |
| SIGNAL_INVALIDATED | 57 | 45.6% | +0.35% | 1.19 | -0.59% | -4.98% | +0.78% |
Invalidation Contradiction Score: Score 50..74 (n=15, 33.3% win, avg -0.31%, avgMAE -0.97%) | Score >= 75 (n=42, 50.0% win, avg +0.58%, avgMAE -0.46%)
Invalidation Contradiction Streak: Streak 2 (n=57, 45.6% win, avg +0.35%, avgMAE -0.59%) | Streak >= 3 (n=0, -- win, avg --, avgMAE --)
DCA Tranches: Single-Entry (n=286, 53.1% win, avg +2.27%, avgMAE -0.41%) | DCA 2+ (n=0, -- win, avg --, avgMAE --)
    """.trimIndent()
}
