package com.siam.dossierai.data.parser

import com.siam.dossierai.domain.model.ColumnSemantic
import com.siam.dossierai.domain.model.DataTableSection
import com.siam.dossierai.domain.model.KpiMetric
import com.siam.dossierai.domain.model.ReportDocument
import com.siam.dossierai.domain.model.Sentiment
import com.siam.dossierai.domain.model.TableCell
import com.siam.dossierai.domain.model.TableColumn
import java.util.Locale
import kotlin.math.abs

/**
 * Pure-Kotlin, zero-allocation-friendly aggregator for large raw PerpRadarScanner CSV exports
 * (700 KB+ / 2,500+ rows). Computes deterministic performance slices off the main thread and
 * maps results directly into [ReportDocument] or a compact Markdown summary for LLM engines.
 */
object CsvTelemetryAggregator {

    private const val LARGE_INPUT_PREVIEW_LINES = 30
    private const val LARGE_INPUT_PREVIEW_MAX_CHARS = 4_000
    private const val COMPACT_MARKDOWN_MAX_CHARS = 7_900
    private const val TOP_SYMBOL_LIMIT = 20

    private const val COL_RULE = 0
    private const val COL_SYMBOL = 1
    private const val COL_IS_RESOLVED = 2
    private const val COL_STAGE = 3
    private const val COL_OI_REGIME = 4
    private const val COL_FLOW_REGIME = 5
    private const val COL_EXPECTED_SIDE = 6
    private const val COL_DIRECTIONAL_RETURN = 7
    private const val TARGET_FIELD_COUNT = 8

    data class InputMetrics(
        val charCount: Int,
        val wordCount: Int,
        val lineCount: Int,
        val isRawCsv: Boolean,
        val detectedCsvRowCount: Int,
        val previewSnippet: String,
        val estimatedSummaryChars: Int
    )

    private class MutableGroupStats(
        var trades: Int = 0,
        var wins: Int = 0,
        var netReturn: Double = 0.0
    )

    private data class AggregatedTelemetry(
        val totalSignalsLogged: Int,
        val resolvedTrades: Int,
        val unresolvedSignals: Int,
        val totalWins: Int,
        val totalNetReturn: Double,
        val byRule: List<Map.Entry<String, MutableGroupStats>>,
        val bySymbolTop20: List<Map.Entry<String, MutableGroupStats>>,
        val totalDistinctSymbols: Int,
        val byStage: List<Map.Entry<String, MutableGroupStats>>,
        val byOiRegime: List<Map.Entry<String, MutableGroupStats>>,
        val byFlowRegime: List<Map.Entry<String, MutableGroupStats>>,
        val byDirection: List<Map.Entry<String, MutableGroupStats>>
    )

    private data class LineSpan(
        val start: Int,
        val end: Int
    )

    private val GROUP_COMPARATOR = Comparator<Map.Entry<String, MutableGroupStats>> { a, b ->
        val tradeCmp = b.value.trades.compareTo(a.value.trades)
        if (tradeCmp != 0) return@Comparator tradeCmp
        val retCmp = b.value.netReturn.compareTo(a.value.netReturn)
        if (retCmp != 0) return@Comparator retCmp
        a.key.compareTo(b.key)
    }

    /**
     * Scans leading lines (ignoring UTF-8 BOM and blank lines) to detect PerpRadarScanner CSV headers
     * starting with `id,ruleId`. Rejects standard Markdown and unstructured text in O(1) time.
     */
    fun isRawTelemetryCsv(rawText: String): Boolean {
        return findHeaderSpan(rawText) != null
    }

    /**
     * Computes character, word, line, and CSV row counts plus a 30-line preview snippet in a single
     * fast pass without splitting the string into large collections.
     */
    fun inspectInput(rawText: String): InputMetrics {
        if (rawText.isEmpty()) {
            return InputMetrics(
                charCount = 0,
                wordCount = 0,
                lineCount = 0,
                isRawCsv = false,
                detectedCsvRowCount = 0,
                previewSnippet = "",
                estimatedSummaryChars = 0
            )
        }

        val len = rawText.length
        var wordCount = 0
        var inWord = false
        var lineCount = 1
        val preview = StringBuilder(minOf(len, LARGE_INPUT_PREVIEW_MAX_CHARS))
        var previewLines = 0
        var previewDone = false

        for (i in 0 until len) {
            val ch = rawText[i]
            if (ch == '\n') {
                lineCount++
                if (!previewDone) {
                    previewLines++
                    if (previewLines >= LARGE_INPUT_PREVIEW_LINES || preview.length >= LARGE_INPUT_PREVIEW_MAX_CHARS) {
                        previewDone = true
                    } else {
                        preview.append('\n')
                    }
                }
            } else if (ch != '\r' && !previewDone) {
                if (preview.length < LARGE_INPUT_PREVIEW_MAX_CHARS) {
                    preview.append(ch)
                } else {
                    previewDone = true
                }
            }

            if (ch.isWhitespace()) {
                inWord = false
            } else if (!inWord) {
                inWord = true
                wordCount++
            }
        }

        val headerSpan = findHeaderSpan(rawText)
        val isCsv = headerSpan != null
        val csvRows = if (headerSpan != null) countDataRowsAfterHeader(rawText, headerSpan.end) else 0
        // Compact summary for large telemetry CSVs stays around ~4,500-6,500 chars (~1,300-1,900 tokens)
        val estSummaryChars = if (isCsv) minOf(rawText.length, 6_000) else rawText.length

        return InputMetrics(
            charCount = len,
            wordCount = wordCount,
            lineCount = lineCount,
            isRawCsv = isCsv,
            detectedCsvRowCount = csvRows,
            previewSnippet = preview.toString(),
            estimatedSummaryChars = estSummaryChars
        )
    }

    fun parseToReportDocument(rawText: String): ReportDocument {
        val agg = aggregate(rawText)
        val winRate = if (agg.resolvedTrades > 0) {
            (agg.totalWins.toDouble() / agg.resolvedTrades) * 100.0
        } else {
            0.0
        }
        val avgReturn = if (agg.resolvedTrades > 0) {
            agg.totalNetReturn / agg.resolvedTrades
        } else {
            0.0
        }

        val kpis = listOf(
            KpiMetric(
                label = "Resolved Trades",
                value = agg.resolvedTrades.toString(),
                sentiment = if (agg.resolvedTrades > 0) Sentiment.NEUTRAL else Sentiment.NEGATIVE
            ),
            KpiMetric(
                label = "Overall Win Rate",
                value = formatWinRate(winRate),
                sentiment = when {
                    agg.resolvedTrades == 0 -> Sentiment.NEUTRAL
                    winRate >= 50.0 -> Sentiment.POSITIVE
                    else -> Sentiment.NEGATIVE
                }
            ),
            KpiMetric(
                label = "Net Return",
                value = formatSignedPercent(agg.totalNetReturn, decimals = 2),
                sentiment = when {
                    agg.resolvedTrades == 0 -> Sentiment.NEUTRAL
                    agg.totalNetReturn > 0.0 -> Sentiment.POSITIVE
                    agg.totalNetReturn < 0.0 -> Sentiment.NEGATIVE
                    else -> Sentiment.NEUTRAL
                }
            ),
            KpiMetric(
                label = "Avg Return / Trade",
                value = formatSignedPercent(avgReturn, decimals = 3),
                sentiment = when {
                    agg.resolvedTrades == 0 -> Sentiment.NEUTRAL
                    avgReturn > 0.0 -> Sentiment.POSITIVE
                    avgReturn < 0.0 -> Sentiment.NEGATIVE
                    else -> Sentiment.NEUTRAL
                }
            )
        )

        val symbolFootnote = if (agg.totalDistinctSymbols > TOP_SYMBOL_LIMIT) {
            val top20Trades = agg.bySymbolTop20.sumOf { it.value.trades }
            "Showing top $TOP_SYMBOL_LIMIT of ${agg.totalDistinctSymbols} symbols by resolved trade count ($top20Trades of ${agg.resolvedTrades} resolved trades)."
        } else {
            null
        }

        val sections = listOf(
            buildTableSection(
                heading = "Performance by Rule / Strategy",
                groupHeader = "Rule / Strategy",
                entries = agg.byRule
            ),
            buildTableSection(
                heading = "Performance by Symbol (Top 20)",
                groupHeader = "Symbol",
                entries = agg.bySymbolTop20,
                footnote = symbolFootnote
            ),
            buildTableSection(
                heading = "Performance by Market Stage",
                groupHeader = "Market Stage",
                entries = agg.byStage
            ),
            buildTableSection(
                heading = "Performance by OI Regime",
                groupHeader = "OI Regime",
                entries = agg.byOiRegime
            ),
            buildTableSection(
                heading = "Performance by Order Flow Regime",
                groupHeader = "Order Flow Regime",
                entries = agg.byFlowRegime
            ),
            buildTableSection(
                heading = "Performance by Direction (LONG vs SHORT)",
                groupHeader = "Direction",
                entries = agg.byDirection
            )
        )

        return ReportDocument(
            title = "Trading Telemetry Performance Report",
            subtitle = "Total Signals Logged: ${agg.totalSignalsLogged} | Resolved: ${agg.resolvedTrades} | Unresolved: ${agg.unresolvedSignals}",
            kpis = kpis,
            sections = sections
        )
    }

    /**
     * Compresses large multi-thousand-row CSV exports into a deterministic Markdown summary
     * (< 8,000 characters, ~1,500-2,000 tokens) preserving exact KPIs and breakdown tables so
     * Edge AI (4K/8K n_ctx) and LM Studio can generate executive analysis without context overflow.
     */
    fun toCompactMarkdownSummary(rawText: String): String {
        val doc = parseToReportDocument(rawText)
        val compact = renderMarkdownSummary(doc, paddedPipes = true)
        if (compact.length <= COMPACT_MARKDOWN_MAX_CHARS) {
            return compact
        }
        val tight = renderMarkdownSummary(doc, paddedPipes = false)
        if (tight.length <= COMPACT_MARKDOWN_MAX_CHARS) {
            return tight
        }
        return tight.take(COMPACT_MARKDOWN_MAX_CHARS)
    }

    private fun renderMarkdownSummary(doc: ReportDocument, paddedPipes: Boolean): String {
        val sb = StringBuilder(4_800)
        sb.append("# ").append(doc.title).append('\n')
        if (!doc.subtitle.isNullOrBlank()) {
            sb.append(doc.subtitle).append('\n')
        }
        if (doc.kpis.isNotEmpty()) {
            sb.append(
                doc.kpis.joinToString(" | ") { kpi -> "${kpi.label}: ${kpi.value}" }
            ).append("\n\n")
        }

        val sep = if (paddedPipes) " | " else "|"
        val edge = if (paddedPipes) "| " else "|"
        val endEdge = if (paddedPipes) " |" else "|"

        for (section in doc.sections) {
            if (section !is DataTableSection) continue
            sb.append("## ").append(section.heading).append('\n')
            sb.append(edge)
                .append(section.columns.joinToString(sep) { it.header })
                .append(endEdge)
                .append('\n')
            sb.append(edge)
                .append(section.columns.joinToString(sep) { if (it.alignRight) "---:" else "---" })
                .append(endEdge)
                .append('\n')

            for (row in section.rows) {
                sb.append(edge)
                    .append(row.joinToString(sep) { sanitizeMarkdownCell(it.rawText) })
                    .append(endEdge)
                    .append('\n')
            }
            if (!section.footnote.isNullOrBlank()) {
                sb.append("* ").append(section.footnote).append('\n')
            }
            sb.append('\n')
        }
        return sb.toString().trimEnd()
    }

    private fun sanitizeMarkdownCell(text: String): String {
        return text.replace("|", "/").replace('\n', ' ').trim()
    }

    private fun buildTableSection(
        heading: String,
        groupHeader: String,
        entries: List<Map.Entry<String, MutableGroupStats>>,
        footnote: String? = null
    ): DataTableSection {
        val columns = listOf(
            TableColumn(header = groupHeader, semanticType = ColumnSemantic.TEXT, alignRight = false),
            TableColumn(header = "Trades", semanticType = ColumnSemantic.SAMPLE_COUNT, alignRight = true),
            TableColumn(header = "Win Rate", semanticType = ColumnSemantic.TEXT, alignRight = true),
            TableColumn(header = "Net Return", semanticType = ColumnSemantic.PNL_PERCENT, alignRight = true),
            TableColumn(header = "Avg Return", semanticType = ColumnSemantic.PNL_PERCENT, alignRight = true)
        )

        val rows = entries.map { (groupName, stats) ->
            val winRate = if (stats.trades > 0) (stats.wins.toDouble() / stats.trades) * 100.0 else 0.0
            val avgReturn = if (stats.trades > 0) stats.netReturn / stats.trades else 0.0
            listOf(
                TableCell(rawText = groupName),
                TableCell(rawText = stats.trades.toString(), numericValue = stats.trades.toDouble()),
                TableCell(rawText = formatWinRate(winRate), numericValue = winRate),
                TableCell(rawText = formatSignedPercent(stats.netReturn, decimals = 2), numericValue = stats.netReturn),
                TableCell(rawText = formatSignedPercent(avgReturn, decimals = 3), numericValue = avgReturn)
            )
        }

        return DataTableSection(
            heading = heading,
            columns = columns,
            rows = rows,
            footnote = footnote
        )
    }

    private fun aggregate(rawText: String): AggregatedTelemetry {
        val headerSpan = findHeaderSpan(rawText)
            ?: return AggregatedTelemetry(
                totalSignalsLogged = 0,
                resolvedTrades = 0,
                unresolvedSignals = 0,
                totalWins = 0,
                totalNetReturn = 0.0,
                byRule = emptyList(),
                bySymbolTop20 = emptyList(),
                totalDistinctSymbols = 0,
                byStage = emptyList(),
                byOiRegime = emptyList(),
                byFlowRegime = emptyList(),
                byDirection = emptyList()
            )

        val headerFields = parseCsvFields(rawText, headerSpan.start, headerSpan.end)
        val headerIndexMap = HashMap<String, Int>(headerFields.size * 2)
        headerFields.forEachIndexed { idx, name ->
            val key = name.removePrefix("\uFEFF").trim().lowercase(Locale.US)
            if (key.isNotEmpty() && !headerIndexMap.containsKey(key)) {
                headerIndexMap[key] = idx
            }
        }

        val ruleIdx = headerIndexMap["rulename"] ?: headerIndexMap["ruleid"] ?: -1
        val symbolIdx = headerIndexMap["symbol"] ?: -1
        val isResolvedIdx = headerIndexMap["isresolved"] ?: -1
        val stageIdx = headerIndexMap["confirmedstage"] ?: -1
        val oiRegimeIdx = headerIndexMap["oiregime"] ?: -1
        val flowRegimeIdx = headerIndexMap["flowregime"] ?: -1
        val expectedSideIdx = headerIndexMap["expectedside"] ?: -1
        val directionalReturnIdx = headerIndexMap["directionalreturnpct"] ?: -1

        val ruleMap = HashMap<String, MutableGroupStats>(64)
        val symbolMap = HashMap<String, MutableGroupStats>(128)
        val stageMap = HashMap<String, MutableGroupStats>(16)
        val oiMap = HashMap<String, MutableGroupStats>(16)
        val flowMap = HashMap<String, MutableGroupStats>(16)
        val directionMap = HashMap<String, MutableGroupStats>(8)

        var totalSignalsLogged = 0
        var resolvedTrades = 0
        var totalWins = 0
        var totalNetReturn = 0.0

        val rowFields = Array(TARGET_FIELD_COUNT) { "" }
        val len = rawText.length
        var pos = headerSpan.end
        if (pos < len && rawText[pos] == '\n') {
            pos++
        }

        while (pos < len) {
            val nl = rawText.indexOf('\n', pos)
            val rawEnd = if (nl == -1) len else nl
            var lineEnd = rawEnd
            if (lineEnd > pos && rawText[lineEnd - 1] == '\r') {
                lineEnd--
            }
            val lineStart = pos
            pos = if (nl == -1) len else nl + 1

            if (isRangeBlank(rawText, lineStart, lineEnd)) continue
            if (!rangeContainsComma(rawText, lineStart, lineEnd)) continue

            totalSignalsLogged++

            for (k in 0 until TARGET_FIELD_COUNT) {
                rowFields[k] = ""
            }
            extractTargetFields(
                text = rawText,
                start = lineStart,
                end = lineEnd,
                ruleIdx = ruleIdx,
                symbolIdx = symbolIdx,
                isResolvedIdx = isResolvedIdx,
                stageIdx = stageIdx,
                oiRegimeIdx = oiRegimeIdx,
                flowRegimeIdx = flowRegimeIdx,
                expectedSideIdx = expectedSideIdx,
                directionalReturnIdx = directionalReturnIdx,
                out = rowFields
            )

            if (!rowFields[COL_IS_RESOLVED].trim().equals("true", ignoreCase = true)) {
                continue
            }
            val ret = rowFields[COL_DIRECTIONAL_RETURN].trim().toDoubleOrNull()
            if (ret == null || !ret.isFinite()) {
                continue
            }

            resolvedTrades++
            if (ret > 0.0) {
                totalWins++
            }
            totalNetReturn += ret

            val ruleKey = normalizeGroupKey(rowFields[COL_RULE])
            val symbolKey = normalizeGroupKey(rowFields[COL_SYMBOL])
            val stageKey = normalizeGroupKey(rowFields[COL_STAGE])
            val oiKey = normalizeGroupKey(rowFields[COL_OI_REGIME])
            val flowKey = normalizeGroupKey(rowFields[COL_FLOW_REGIME])
            val sideKey = normalizeGroupKey(rowFields[COL_EXPECTED_SIDE])

            accumulate(ruleMap, ruleKey, ret)
            accumulate(symbolMap, symbolKey, ret)
            accumulate(stageMap, stageKey, ret)
            accumulate(oiMap, oiKey, ret)
            accumulate(flowMap, flowKey, ret)
            accumulate(directionMap, sideKey, ret)
        }

        val sortedSymbols = symbolMap.entries.sortedWith(GROUP_COMPARATOR)
        return AggregatedTelemetry(
            totalSignalsLogged = totalSignalsLogged,
            resolvedTrades = resolvedTrades,
            unresolvedSignals = totalSignalsLogged - resolvedTrades,
            totalWins = totalWins,
            totalNetReturn = totalNetReturn,
            byRule = ruleMap.entries.sortedWith(GROUP_COMPARATOR),
            bySymbolTop20 = sortedSymbols.take(TOP_SYMBOL_LIMIT),
            totalDistinctSymbols = sortedSymbols.size,
            byStage = stageMap.entries.sortedWith(GROUP_COMPARATOR),
            byOiRegime = oiMap.entries.sortedWith(GROUP_COMPARATOR),
            byFlowRegime = flowMap.entries.sortedWith(GROUP_COMPARATOR),
            byDirection = directionMap.entries.sortedWith(GROUP_COMPARATOR)
        )
    }

    private fun accumulate(
        map: HashMap<String, MutableGroupStats>,
        key: String,
        directionalReturn: Double
    ) {
        val stats = map.getOrPut(key) { MutableGroupStats() }
        stats.trades++
        if (directionalReturn > 0.0) {
            stats.wins++
        }
        stats.netReturn += directionalReturn
    }

    private fun normalizeGroupKey(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.isEmpty()) "UNSPECIFIED" else trimmed
    }

    private fun findHeaderSpan(rawText: String): LineSpan? {
        val len = rawText.length
        var pos = 0
        while (pos < len) {
            val nl = rawText.indexOf('\n', pos)
            val rawEnd = if (nl == -1) len else nl
            var lineEnd = rawEnd
            if (lineEnd > pos && rawText[lineEnd - 1] == '\r') {
                lineEnd--
            }
            var lineStart = pos
            if (lineStart < lineEnd && rawText[lineStart] == '\uFEFF') {
                lineStart++
            }
            while (lineStart < lineEnd && rawText[lineStart].isWhitespace()) {
                lineStart++
            }
            while (lineEnd > lineStart && rawText[lineEnd - 1].isWhitespace()) {
                lineEnd--
            }

            if (lineStart < lineEnd) {
                val lineLen = lineEnd - lineStart
                val matchesPrefix = lineLen >= 9 &&
                    rawText.regionMatches(lineStart, "id,ruleId", 0, 9, ignoreCase = true) &&
                    (lineLen == 9 || rawText[lineStart + 9] == ',')
                return if (matchesPrefix) LineSpan(lineStart, rawEnd) else null
            }
            pos = if (nl == -1) len else nl + 1
        }
        return null
    }

    private fun countDataRowsAfterHeader(rawText: String, headerRawEnd: Int): Int {
        val len = rawText.length
        var pos = headerRawEnd
        if (pos < len && rawText[pos] == '\n') pos++
        var count = 0
        while (pos < len) {
            val nl = rawText.indexOf('\n', pos)
            val rawEnd = if (nl == -1) len else nl
            var lineEnd = rawEnd
            if (lineEnd > pos && rawText[lineEnd - 1] == '\r') {
                lineEnd--
            }
            if (!isRangeBlank(rawText, pos, lineEnd) && rangeContainsComma(rawText, pos, lineEnd)) {
                count++
            }
            pos = if (nl == -1) len else nl + 1
        }
        return count
    }

    private fun isRangeBlank(text: String, start: Int, end: Int): Boolean {
        for (i in start until end) {
            if (!text[i].isWhitespace()) return false
        }
        return true
    }

    private fun rangeContainsComma(text: String, start: Int, end: Int): Boolean {
        for (i in start until end) {
            if (text[i] == ',') return true
        }
        return false
    }

    private fun parseCsvFields(text: String, start: Int, end: Int): List<String> {
        val result = ArrayList<String>(32)
        var i = start
        while (i <= end) {
            if (i == end) {
                result.add("")
                break
            }
            if (text[i] == '"') {
                val sb = StringBuilder()
                i++ // opening quote
                while (i < end) {
                    val ch = text[i]
                    if (ch == '"') {
                        if (i + 1 < end && text[i + 1] == '"') {
                            sb.append('"')
                            i += 2
                        } else {
                            i++
                            break
                        }
                    } else {
                        sb.append(ch)
                        i++
                    }
                }
                while (i < end && text[i] != ',') {
                    i++
                }
                result.add(sb.toString())
                if (i < end && text[i] == ',') {
                    i++
                } else {
                    break
                }
            } else {
                val comma = findNextComma(text, i, end)
                val fieldEnd = if (comma == -1) end else comma
                result.add(if (fieldEnd > i) text.substring(i, fieldEnd) else "")
                if (comma != -1) {
                    i = comma + 1
                } else {
                    break
                }
            }
        }
        return result
    }

    private fun extractTargetFields(
        text: String,
        start: Int,
        end: Int,
        ruleIdx: Int,
        symbolIdx: Int,
        isResolvedIdx: Int,
        stageIdx: Int,
        oiRegimeIdx: Int,
        flowRegimeIdx: Int,
        expectedSideIdx: Int,
        directionalReturnIdx: Int,
        out: Array<String>
    ) {
        val maxNeededIdx = maxOf(
            ruleIdx,
            symbolIdx,
            isResolvedIdx,
            stageIdx,
            oiRegimeIdx,
            flowRegimeIdx,
            expectedSideIdx,
            directionalReturnIdx
        )
        if (maxNeededIdx < 0) return

        var colIdx = 0
        var i = start
        while (i <= end && colIdx <= maxNeededIdx) {
            val targetSlot = when (colIdx) {
                ruleIdx -> COL_RULE
                symbolIdx -> COL_SYMBOL
                isResolvedIdx -> COL_IS_RESOLVED
                stageIdx -> COL_STAGE
                oiRegimeIdx -> COL_OI_REGIME
                flowRegimeIdx -> COL_FLOW_REGIME
                expectedSideIdx -> COL_EXPECTED_SIDE
                directionalReturnIdx -> COL_DIRECTIONAL_RETURN
                else -> -1
            }

            if (i == end) {
                if (targetSlot != -1) out[targetSlot] = ""
                break
            }

            if (text[i] == '"') {
                val sb = if (targetSlot != -1) StringBuilder() else null
                i++ // skip opening quote
                while (i < end) {
                    val ch = text[i]
                    if (ch == '"') {
                        if (i + 1 < end && text[i + 1] == '"') {
                            sb?.append('"')
                            i += 2
                        } else {
                            i++
                            break
                        }
                    } else {
                        sb?.append(ch)
                        i++
                    }
                }
                while (i < end && text[i] != ',') {
                    i++
                }
                if (targetSlot != -1) {
                    out[targetSlot] = sb?.toString().orEmpty()
                }
                if (i < end && text[i] == ',') {
                    i++
                    colIdx++
                } else {
                    break
                }
            } else {
                val comma = findNextComma(text, i, end)
                val fieldEnd = if (comma == -1) end else comma
                if (targetSlot != -1 && fieldEnd > i) {
                    out[targetSlot] = text.substring(i, fieldEnd)
                }
                if (comma != -1) {
                    i = comma + 1
                    colIdx++
                } else {
                    break
                }
            }
        }
    }

    private fun findNextComma(text: String, start: Int, end: Int): Int {
        for (i in start until end) {
            if (text[i] == ',') return i
        }
        return -1
    }

    private fun formatWinRate(value: Double): String {
        return String.format(Locale.US, "%.1f%%", value)
    }

    private fun formatSignedPercent(value: Double, decimals: Int): String {
        val threshold = if (decimals == 2) 0.005 else 0.0005
        val normalized = if (abs(value) < threshold) 0.0 else value
        val sign = if (normalized >= 0.0) "+" else "-"
        return String.format(Locale.US, "%s%.${decimals}f%%", sign, abs(normalized))
    }
}
