package com.siam.dossierai.data.parser

import androidx.annotation.Keep
import com.siam.dossierai.domain.model.CalloutItem
import com.siam.dossierai.domain.model.CalloutSection
import com.siam.dossierai.domain.model.CodeLogicSection
import com.siam.dossierai.domain.model.ColumnSemantic
import com.siam.dossierai.domain.model.DataTableSection
import com.siam.dossierai.domain.model.KpiMetric
import com.siam.dossierai.domain.model.LogicEntry
import com.siam.dossierai.domain.model.ReportDocument
import com.siam.dossierai.domain.model.ReportSection
import com.siam.dossierai.domain.model.TableCell
import com.siam.dossierai.domain.model.TableColumn
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Lightweight flattened DTO for LLM structured generation (on-device GBNF and LM Studio JSON Schema).
 * Emits plain string headers and plain string-array rows, cutting generated tokens by ~65%
 * compared to per-cell `{rawText, numericValue}` objects.
 */
@Keep
@Serializable
data class LlmReportDto(
    val title: String,
    val subtitle: String? = null,
    val kpis: List<KpiMetric> = emptyList(),
    val sections: List<LlmReportSectionDto> = emptyList()
) {
    fun toReportDocument(): ReportDocument {
        return ReportDocument(
            title = title,
            subtitle = subtitle,
            kpis = kpis,
            sections = sections.map { it.toReportSection() }
        )
    }
}

@Keep
@Serializable
sealed interface LlmReportSectionDto {
    fun toReportSection(): ReportSection
}

@Keep
@Serializable
@SerialName("data_table")
data class LlmDataTableSectionDto(
    val heading: String,
    val columns: List<String> = emptyList(),
    val rows: List<List<String>> = emptyList(),
    val footnote: String? = null
) : LlmReportSectionDto {
    override fun toReportSection(): ReportSection {
        val mappedColumns = columns.mapIndexed { colIdx, header ->
            val colCells = rows.mapNotNull { it.getOrNull(colIdx) }
            val semantic = inferColumnSemantic(header, colCells)
            val alignRight = shouldAlignRight(header, semantic, colCells)
            TableColumn(
                header = header.trim(),
                semanticType = semantic,
                alignRight = alignRight
            )
        }

        val mappedRows = rows.map { rawRow ->
            val colCount = maxOf(mappedColumns.size, rawRow.size)
            (0 until colCount).map { idx ->
                val raw = rawRow.getOrElse(idx) { "" }.trim()
                TableCell(
                    rawText = raw,
                    numericValue = parseNumericCellValue(raw)
                )
            }
        }

        return DataTableSection(
            heading = heading,
            columns = mappedColumns,
            rows = mappedRows,
            footnote = footnote
        )
    }
}

@Keep
@Serializable
@SerialName("callout")
data class LlmCalloutSectionDto(
    val title: String? = null,
    val items: List<CalloutItem> = emptyList()
) : LlmReportSectionDto {
    override fun toReportSection(): ReportSection {
        return CalloutSection(title = title, items = items)
    }
}

@Keep
@Serializable
@SerialName("code_logic")
data class LlmCodeLogicSectionDto(
    val heading: String,
    val entries: List<LogicEntry> = emptyList()
) : LlmReportSectionDto {
    override fun toReportSection(): ReportSection {
        return CodeLogicSection(heading = heading, entries = entries)
    }
}

internal object LlmDtoMapperHelpers {
    private val TEXT_TITLE_HEADERS = setOf(
        "rule", "candidate", "portfolio", "dimension", "slice",
        "symbol", "matrix", "incumbent", "reason", "side"
    )
    private val MONOSPACE_LOGIC_HEADERS = setOf("logic", "condition", "conditions", "expression", "predicate")
    private val RIGHT_ALIGNED_NUMERIC_HEADERS = setOf("win%", "win", "pf", "sharpe", "trades", "n", "p(>0)")

    fun inferColumnSemantic(header: String, sampleCells: List<String>): ColumnSemantic {
        val h = header.lowercase().trim()
        val tokens = h.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()

        return when {
            h.contains("status") || h.contains("health") || h.contains("severity") ||
                h.contains("verdict") || h.contains("decision") || h.contains("stability") ->
                ColumnSemantic.STATUS_BADGE
            h == "n" || h.contains("sample") || h.contains("trades") || h.contains("count") || h.contains("obs") ->
                ColumnSemantic.SAMPLE_COUNT
            h.contains("drawdown") || h == "dd" || h == "dd%" || h.contains("max dd") ||
                h.contains("maxdd") || h.contains("mdd") || "dd" in tokens ||
                h.contains("squeeze") || h.contains("mae") ->
                ColumnSemantic.DRAWDOWN_PERCENT
            h.contains("pnl") || h.contains("return") || h.contains("roi") || h.contains("expectancy") ||
                h.contains("edge") || h == "mean%" || h == "avg%" || h == "mean" || h == "avg" ||
                h.contains("mfe") || h.contains("rawmean") || h.contains("winsor") ||
                h == "sum%" || h == "gross%" || h == "net%" || h.contains("uplift") ||
                h.endsWith("mean%") || h.endsWith("roe%") ->
                ColumnSemantic.PNL_PERCENT
            h in MONOSPACE_LOGIC_HEADERS || tokens.any { it in MONOSPACE_LOGIC_HEADERS } ->
                ColumnSemantic.MONOSPACE_LOGIC
            h in TEXT_TITLE_HEADERS || tokens.any { it in TEXT_TITLE_HEADERS } ->
                ColumnSemantic.TEXT
            sampleCells.any {
                val u = it.uppercase().trim().trim('[', ']')
                u == "HEALTHY" || u == "WARNING" || u == "CRITICAL" || u == "PASS" || u == "FAIL" ||
                    u == "WATCH" || u == "BLEEDING" || u == "DISABLED" ||
                    u == "PROMOTE_CANDIDATE" || u == "RETEST" || u == "REJECT"
            } -> ColumnSemantic.STATUS_BADGE
            else -> ColumnSemantic.TEXT
        }
    }

    fun shouldAlignRight(
        header: String,
        semantic: ColumnSemantic,
        sampleCells: List<String>
    ): Boolean {
        if (semantic == ColumnSemantic.SAMPLE_COUNT ||
            semantic == ColumnSemantic.PNL_PERCENT ||
            semantic == ColumnSemantic.DRAWDOWN_PERCENT
        ) {
            return true
        }
        if (semantic != ColumnSemantic.TEXT) return false
        val h = header.lowercase().trim()
        val tokens = h.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        if (h in TEXT_TITLE_HEADERS || tokens.any { it in TEXT_TITLE_HEADERS }) {
            return false
        }
        if (h in RIGHT_ALIGNED_NUMERIC_HEADERS) return true
        return sampleCells.isNotEmpty() && sampleCells.all { parseNumericCellValue(it) != null }
    }

    fun parseNumericCellValue(rawText: String): Double? {
        val cleaned = rawText
            .replace("%", "")
            .replace("*", "")
            .replace(",", "")
            .replace("$", "")
            .trim()
            .removePrefix("N=")
            .removePrefix("n=")
            .trim()
        return cleaned.toDoubleOrNull()
    }
}

private fun inferColumnSemantic(header: String, sampleCells: List<String>): ColumnSemantic =
    LlmDtoMapperHelpers.inferColumnSemantic(header, sampleCells)

private fun shouldAlignRight(
    header: String,
    semantic: ColumnSemantic,
    sampleCells: List<String>
): Boolean = LlmDtoMapperHelpers.shouldAlignRight(header, semantic, sampleCells)

private fun parseNumericCellValue(rawText: String): Double? =
    LlmDtoMapperHelpers.parseNumericCellValue(rawText)
