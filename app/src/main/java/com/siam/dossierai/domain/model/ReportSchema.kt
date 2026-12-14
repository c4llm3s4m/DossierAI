package com.siam.dossierai.domain.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ReportDocument(
    val title: String,
    val subtitle: String? = null,
    val kpis: List<KpiMetric> = emptyList(),
    val sections: List<ReportSection> = emptyList()
)

@Serializable
data class KpiMetric(
    val label: String,
    val value: String,
    val sentiment: Sentiment = Sentiment.NEUTRAL
)

@Serializable
enum class Sentiment {
    POSITIVE,
    NEGATIVE,
    NEUTRAL
}

@Serializable
sealed interface ReportSection

@Serializable
@SerialName("data_table")
data class DataTableSection(
    val heading: String,
    val columns: List<TableColumn>,
    val rows: List<List<TableCell>>,
    val footnote: String? = null
) : ReportSection

@Serializable
@SerialName("callout")
data class CalloutSection(
    val title: String? = null,
    val items: List<CalloutItem>
) : ReportSection

@Serializable
data class CalloutItem(
    val label: String,
    val value: String,
    val detail: String? = null,
    val sentiment: Sentiment = Sentiment.NEUTRAL
)

@Serializable
@SerialName("code_logic")
data class CodeLogicSection(
    val heading: String,
    val entries: List<LogicEntry>
) : ReportSection

@Serializable
data class LogicEntry(
    val name: String,
    val expression: String,
    val metricsSummary: String? = null
)

@Serializable
data class TableColumn(
    val header: String,
    val semanticType: ColumnSemantic = ColumnSemantic.TEXT,
    val alignRight: Boolean = false
)

@Serializable
enum class ColumnSemantic {
    TEXT,
    STATUS_BADGE,
    SAMPLE_COUNT,
    PNL_PERCENT,
    DRAWDOWN_PERCENT,
    MONOSPACE_LOGIC
}

@Serializable
data class TableCell(
    val rawText: String,
    val numericValue: Double? = null
)
