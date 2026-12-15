package com.siam.dossierai.data.pdf

import com.siam.dossierai.domain.model.CalloutSection
import com.siam.dossierai.domain.model.CodeLogicSection
import com.siam.dossierai.domain.model.ColumnSemantic
import com.siam.dossierai.domain.model.DataTableSection
import com.siam.dossierai.domain.model.KpiMetric
import com.siam.dossierai.domain.model.ReportDocument
import com.siam.dossierai.domain.model.Sentiment
import com.siam.dossierai.domain.model.TableCell
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Stage 2 deterministic HTML5 + Print CSS generator for [ReportDocument].
 * Produces self-contained, vector-text-ready HTML optimized for Chromium WebView A4 pagination.
 */
class ReportHtmlBuilder {

    fun buildHtml(
        document: ReportDocument,
        engineLabel: String = "Deterministic Fast-Path",
        fallbackReason: String? = null
    ): String {
        val timestamp = ZonedDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z"))
        val isEdgeAi = engineLabel.startsWith("Edge AI", ignoreCase = true)
        val isLmStudio = engineLabel.startsWith("LM Studio", ignoreCase = true)
        val isSnapshot = engineLabel.contains("Snapshot", ignoreCase = true)
        val engineBadgeClass = when {
            isLmStudio -> "engine-badge engine-badge-lmstudio"
            isEdgeAi -> "engine-badge engine-badge-edge"
            isSnapshot -> "engine-badge engine-badge-det engine-badge-snapshot"
            else -> "engine-badge engine-badge-det"
        }
        val sb = StringBuilder(16_384)

        sb.append(
            """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>${escapeHtml(document.title)}</title>
              <style>
                @page {
                  size: A4 portrait;
                  margin: 14mm 12mm;
                }
                * {
                  box-sizing: border-box;
                }
                html, body {
                  margin: 0;
                  padding: 0;
                  background: #ffffff;
                  color: #0f172a;
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Helvetica Neue", Arial, sans-serif;
                  font-size: 9.5pt;
                  line-height: 1.45;
                  orphans: 3;
                  widows: 3;
                  -webkit-print-color-adjust: exact;
                  print-color-adjust: exact;
                }
                .page-container {
                  width: 100%;
                  max-width: 100%;
                  padding: 14px 16px;
                }
                @media print {
                  .page-container {
                    padding: 0;
                  }
                }
                .doc-header {
                  border-bottom: 1.5px solid #0f172a;
                  padding-bottom: 10px;
                  margin-bottom: 14px;
                  display: flex;
                  justify-content: space-between;
                  align-items: flex-end;
                  gap: 12px;
                }
                .doc-eyebrow {
                  font-size: 7.5pt;
                  font-weight: 700;
                  letter-spacing: 0.08em;
                  text-transform: uppercase;
                  color: #475569;
                  margin-bottom: 3px;
                }
                .doc-title {
                  margin: 0;
                  font-size: 17pt;
                  font-weight: 800;
                  letter-spacing: -0.02em;
                  color: #0f172a;
                  line-height: 1.15;
                }
                .doc-subtitle {
                  margin: 4px 0 0 0;
                  font-size: 8.5pt;
                  color: #475569;
                }
                .doc-meta {
                  text-align: right;
                  font-size: 7.5pt;
                  color: #64748b;
                  white-space: nowrap;
                  font-variant-numeric: tabular-nums;
                }
                .engine-badge {
                  display: inline-block;
                  margin-top: 3px;
                  padding: 1.5px 7px;
                  border-radius: 999px;
                  font-size: 6.8pt;
                  font-weight: 700;
                  letter-spacing: 0.03em;
                  border: 1px solid transparent;
                }
                .engine-badge-det {
                  background: #e2e8f0;
                  color: #334155;
                  border-color: #cbd5e1;
                }
                .engine-badge-snapshot {
                  background: #ecfdf5;
                  color: #065f46;
                  border-color: #a7f3d0;
                }
                .engine-badge-edge {
                  background: #ede9fe;
                  color: #5b21b6;
                  border-color: #ddd6fe;
                }
                .engine-badge-lmstudio {
                  background: #dbeafe;
                  color: #1e40af;
                  border-color: #bfdbfe;
                }
                .engine-fallback-note {
                  margin-top: 2px;
                  font-size: 6.7pt;
                  color: #64748b;
                  font-style: italic;
                }

                /* Executive KPI Banner */
                .kpi-grid {
                  display: grid;
                  grid-template-columns: repeat(3, minmax(0, 1fr));
                  gap: 8px;
                  margin-bottom: 16px;
                  break-inside: avoid;
                  page-break-inside: avoid;
                }
                .kpi-card {
                  background: #f8fafc;
                  border: 1px solid #e2e8f0;
                  border-top: 3px solid #64748b;
                  border-radius: 5px;
                  padding: 8px 10px;
                }
                .kpi-card.pos {
                  border-top-color: #16a34a;
                  background: #f7fdf9;
                }
                .kpi-card.neg {
                  border-top-color: #dc2626;
                  background: #fef8f8;
                }
                .kpi-card.neu {
                  border-top-color: #64748b;
                }
                .kpi-label {
                  font-size: 7pt;
                  font-weight: 700;
                  text-transform: uppercase;
                  letter-spacing: 0.05em;
                  color: #64748b;
                  margin-bottom: 2px;
                }
                .kpi-value {
                  font-size: 12pt;
                  font-weight: 700;
                  color: #0f172a;
                  font-variant-numeric: tabular-nums;
                }
                .kpi-card.pos .kpi-value { color: #15803d; }
                .kpi-card.neg .kpi-value { color: #b91c1c; }

                /* Sections */
                .report-section {
                  margin-bottom: 14px;
                }
                h2, h3, .section-heading, .callout-title {
                  break-after: avoid;
                  page-break-after: avoid;
                  break-inside: avoid;
                  page-break-inside: avoid;
                }
                .section-heading {
                  font-size: 11pt;
                  font-weight: 700;
                  color: #0f172a;
                  margin: 0 0 8px 0;
                  padding-bottom: 4px;
                  border-bottom: 1px solid #cbd5e1;
                }

                /* Quantitative Tables */
                .table-wrap {
                  width: 100%;
                }
                table.report-table {
                  width: 100%;
                  border-collapse: collapse;
                  font-size: 8.1pt;
                  table-layout: auto;
                }
                table.report-table.table-wide {
                  font-size: 7.0pt;
                }
                table.report-table thead {
                  display: table-header-group;
                  break-inside: avoid;
                  page-break-inside: avoid;
                }
                table.report-table tfoot {
                  display: table-footer-group;
                }
                table.report-table th {
                  background: #f1f5f9;
                  color: #334155;
                  font-weight: 700;
                  font-size: 7.1pt;
                  text-transform: uppercase;
                  letter-spacing: 0.03em;
                  text-align: left;
                  padding: 5.5px 6px;
                  border-top: 1px solid #cbd5e1;
                  border-bottom: 1.5px solid #94a3b8;
                  white-space: normal;
                  overflow-wrap: break-word;
                  line-height: 1.25;
                }
                table.report-table.table-wide th {
                  font-size: 6.3pt;
                  padding: 4px 3.5px;
                }
                table.report-table th.num,
                table.report-table td.num {
                  text-align: right;
                  font-variant-numeric: tabular-nums;
                  white-space: nowrap;
                }
                table.report-table th.num {
                  white-space: normal;
                }
                table.report-table tr {
                  break-inside: avoid;
                  page-break-inside: avoid;
                }
                table.report-table td {
                  padding: 5.5px 6px;
                  border-bottom: 1px solid #e2e8f0;
                  vertical-align: middle;
                  color: #1e293b;
                  overflow-wrap: break-word;
                  line-height: 1.32;
                }
                table.report-table.table-wide td {
                  padding: 4px 3.5px;
                }
                table.report-table td:not(.num):not(.mono-logic) {
                  white-space: normal;
                  overflow-wrap: break-word;
                  word-break: normal;
                }
                table.report-table tbody tr:nth-child(even) {
                  background: #fafbfc;
                }
                table.report-table tr.low-sample td {
                  color: #64748b !important;
                  font-style: italic;
                  background: #f8fafc;
                }
                table.report-table tr.low-sample td.pnl-pos,
                table.report-table tr.low-sample td.pnl-neg {
                  color: #64748b !important;
                  font-weight: 500;
                }
                table.report-table tr.low-sample .badge {
                  background: #e2e8f0 !important;
                  color: #475569 !important;
                  border-color: #cbd5e1 !important;
                  opacity: 0.9;
                }

                .pnl-pos {
                  color: #15803d;
                  font-weight: 600;
                }
                .pnl-neg {
                  color: #b91c1c;
                  font-weight: 600;
                }
                .dd-severe {
                  color: #991b1b;
                  background: #fef2f2;
                  font-weight: 700;
                  border-radius: 3px;
                }
                .dd-warn {
                  color: #9a3412;
                  background: #fff7ed;
                  font-weight: 600;
                }

                /* Status Badges */
                .badge {
                  display: inline-block;
                  padding: 1.5px 6.5px;
                  border-radius: 999px;
                  font-size: 6.8pt;
                  font-weight: 700;
                  letter-spacing: 0.03em;
                  text-transform: uppercase;
                  white-space: nowrap;
                  border: 1px solid transparent;
                }
                table.report-table.table-wide .badge {
                  font-size: 5.9pt;
                  padding: 1px 4px;
                }
                .badge-green,
                .badge-healthy {
                  background: #dcfce7;
                  color: #166534;
                  border-color: #bbf7d0;
                }
                .badge-amber,
                .badge-warning {
                  background: #fef3c7;
                  color: #92400e;
                  border-color: #fde68a;
                }
                .badge-red,
                .badge-critical {
                  background: #fee2e2;
                  color: #991b1b;
                  border-color: #fecaca;
                }
                .badge-gray,
                .badge-neutral {
                  background: #e2e8f0;
                  color: #475569;
                  border-color: #cbd5e1;
                }

                /* Monospace Rule Highlighting */
                .mono-logic {
                  font-family: "JetBrains Mono", "Fira Code", ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
                  font-size: 7.4pt;
                  line-height: 1.38;
                  color: #1e293b;
                  word-break: break-word;
                }
                .op-amp {
                  color: #0284c7;
                  font-weight: 700;
                }
                .op-arrow {
                  color: #7c3aed;
                  font-weight: 800;
                }

                .table-footnote {
                  margin-top: 5px;
                  font-size: 7.5pt;
                  color: #64748b;
                  font-style: italic;
                }

                /* Callout Boxes */
                .callout-box {
                  background: #f4f6f8;
                  border: 1px solid #dce3ea;
                  border-left: 3.5px solid #475569;
                  border-radius: 5px;
                  padding: 10px 12px;
                  margin-bottom: 12px;
                  break-inside: auto;
                  page-break-inside: auto;
                }
                .callout-box.callout-box-compact {
                  break-inside: avoid;
                  page-break-inside: avoid;
                }
                .callout-title {
                  font-size: 8.5pt;
                  font-weight: 700;
                  color: #1e293b;
                  margin: 0 0 6px 0;
                  text-transform: uppercase;
                  letter-spacing: 0.04em;
                }
                .callout-items,
                .callout-grid {
                  display: grid;
                  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
                  gap: 6px 12px;
                }
                .callout-grid.callout-grid-2col,
                .callout-grid-2col {
                  grid-template-columns: repeat(2, 1fr);
                }
                .callout-grid.callout-grid-3col,
                .callout-grid-3col,
                .callout-items-3col {
                  grid-template-columns: repeat(3, 1fr);
                }
                .final-summary-stack {
                  display: block;
                  width: 100%;
                }
                .callout-item {
                  background: #ffffff;
                  border: 1px solid #e2e8f0;
                  border-radius: 4px;
                  padding: 6px 8px;
                  break-inside: avoid;
                  page-break-inside: avoid;
                  overflow-wrap: anywhere;
                }
                .callout-item.final-summary-card {
                  display: block;
                  width: 100%;
                  margin-bottom: 7px;
                  padding: 8px 11px;
                  overflow-wrap: break-word;
                  word-break: normal;
                }
                .callout-item.final-summary-card:last-child {
                  margin-bottom: 0;
                }
                .callout-item.pos { border-left: 3px solid #16a34a; }
                .callout-item.neg { border-left: 3px solid #dc2626; }
                .callout-item.neu { border-left: 3px solid #64748b; }
                .callout-item-label {
                  font-size: 7.2pt;
                  font-weight: 700;
                  color: #475569;
                  margin-bottom: 2px;
                }
                .callout-item.final-summary-card .callout-item-label {
                  font-size: 7.6pt;
                  text-transform: uppercase;
                  letter-spacing: 0.04em;
                  overflow-wrap: break-word;
                  word-break: normal;
                }
                .callout-item-value {
                  font-size: 8.2pt;
                  color: #0f172a;
                  font-weight: 500;
                  font-variant-numeric: tabular-nums;
                  overflow-wrap: anywhere;
                  line-height: 1.4;
                }
                .callout-item.final-summary-card .callout-item-value {
                  overflow-wrap: break-word;
                  word-break: normal;
                }
                .callout-item-detail {
                  font-size: 7.5pt;
                  color: #64748b;
                  margin-top: 3px;
                  font-style: italic;
                  overflow-wrap: anywhere;
                }
                .callout-item.final-summary-card .callout-item-detail {
                  overflow-wrap: break-word;
                  word-break: normal;
                }

                /* Code Logic Section */
                .logic-list {
                  display: flex;
                  flex-direction: column;
                  gap: 7px;
                }
                .logic-entry {
                  background: #f8fafc;
                  border: 1px solid #e2e8f0;
                  border-radius: 5px;
                  padding: 8px 10px;
                  break-inside: avoid;
                  page-break-inside: avoid;
                }
                .logic-header {
                  display: flex;
                  justify-content: space-between;
                  align-items: center;
                  gap: 8px;
                  margin-bottom: 4px;
                }
                .logic-name {
                  font-size: 8pt;
                  font-weight: 700;
                  color: #0f172a;
                  letter-spacing: 0.02em;
                }
                .logic-metrics {
                  font-size: 7.5pt;
                  color: #475569;
                  font-variant-numeric: tabular-nums;
                }
                .logic-code {
                  display: block;
                  background: #ffffff;
                  border: 1px solid #e2e8f0;
                  border-radius: 4px;
                  padding: 5px 8px;
                }
                .doc-footer {
                  margin-top: 12px;
                  padding-top: 6px;
                  border-top: 1px solid #e2e8f0;
                  font-size: 7.2pt;
                  color: #94a3b8;
                  display: flex;
                  justify-content: space-between;
                  break-inside: avoid;
                  page-break-inside: avoid;
                }
              </style>
            </head>
            <body>
              <div class="page-container">
                <header class="doc-header">
                  <div>
                    <div class="doc-eyebrow">DossierAI Diagnostic Export</div>
                    <h1 class="doc-title">${escapeHtml(document.title)}</h1>
                    ${if (!document.subtitle.isNullOrBlank()) """<p class="doc-subtitle">${escapeHtml(document.subtitle)}</p>""" else ""}
                  </div>
                  <div class="doc-meta">
                    Generated: ${escapeHtml(timestamp)}<br/>
                    Vector A4 Layout<br/>
                    <span class="$engineBadgeClass">${escapeHtml(engineLabel)}</span>
                    ${if (!fallbackReason.isNullOrBlank()) """<div class="engine-fallback-note">${escapeHtml(fallbackReason)}</div>""" else ""}
                  </div>
                </header>
            """.trimIndent()
        )

        if (document.kpis.isNotEmpty()) {
            sb.append("""<section class="kpi-grid">""")
            for (kpi in document.kpis) {
                appendKpiCard(sb, kpi)
            }
            sb.append("</section>")
        }

        for (section in document.sections) {
            when (section) {
                is DataTableSection -> appendTableSection(sb, section)
                is CalloutSection -> appendCalloutSection(sb, section)
                is CodeLogicSection -> appendCodeLogicSection(sb, section)
            }
        }

        val footerRight = if (!fallbackReason.isNullOrBlank()) {
            "${escapeHtml(engineLabel)} (${escapeHtml(fallbackReason)})"
        } else {
            escapeHtml(engineLabel)
        }
        sb.append(
            """
                <footer class="doc-footer">
                  <span>DossierAI Offline Diagnostic Engine</span>
                  <span>$footerRight</span>
                </footer>
              </div>
            </body>
            </html>
            """.trimIndent()
        )

        return sb.toString()
    }

    private fun appendKpiCard(sb: StringBuilder, kpi: KpiMetric) {
        val sentimentClass = when (kpi.sentiment) {
            Sentiment.POSITIVE -> "pos"
            Sentiment.NEGATIVE -> "neg"
            Sentiment.NEUTRAL -> "neu"
        }
        sb.append(
            """
            <div class="kpi-card $sentimentClass">
              <div class="kpi-label">${escapeHtml(kpi.label)}</div>
              <div class="kpi-value">${escapeHtml(kpi.value)}</div>
            </div>
            """.trimIndent()
        )
    }

    private fun appendTableSection(sb: StringBuilder, section: DataTableSection) {
        sb.append("""<section class="report-section">""")
        sb.append("""<h2 class="section-heading">${escapeHtml(section.heading)}</h2>""")
        val tableClass = if (section.columns.size >= 9) "report-table table-wide" else "report-table"
        sb.append("""<div class="table-wrap"><table class="$tableClass"><thead><tr>""")

        for (col in section.columns) {
            val thClass = if (col.alignRight || col.semanticType.isNumeric()) " class=\"num\"" else ""
            sb.append("""<th$thClass>${escapeHtml(col.header)}</th>""")
        }
        sb.append("</tr></thead><tbody>")

        var hasLowSampleRow = false
        for (row in section.rows) {
            val isLowSample = section.columns.indices.any { idx ->
                val col = section.columns[idx]
                val cell = row.getOrNull(idx)
                col.semanticType == ColumnSemantic.SAMPLE_COUNT &&
                    ((cell?.numericValue != null && cell.numericValue < 10.0) ||
                        cell?.rawText?.trim()?.endsWith("*") == true)
            }
            if (isLowSample) hasLowSampleRow = true

            val rowClass = if (isLowSample) " class=\"low-sample\"" else ""
            sb.append("<tr$rowClass>")

            section.columns.forEachIndexed { colIdx, col ->
                val cell = row.getOrNull(colIdx) ?: TableCell("")
                val classes = mutableListOf<String>()
                if (col.alignRight || col.semanticType.isNumeric()) {
                    classes += "num"
                }

                when (col.semanticType) {
                    ColumnSemantic.PNL_PERCENT -> {
                        val v = cell.numericValue
                        if (v != null && v > 0.0) classes += "pnl-pos"
                        else if (v != null && v < 0.0) classes += "pnl-neg"
                    }
                    ColumnSemantic.DRAWDOWN_PERCENT -> {
                        val v = cell.numericValue
                        if (v != null && v <= -15.0) classes += "dd-severe"
                        else if (v != null && v <= -10.0) classes += "dd-warn"
                    }
                    ColumnSemantic.MONOSPACE_LOGIC -> classes += "mono-logic"
                    else -> Unit
                }

                val classAttr = if (classes.isNotEmpty()) " class=\"${classes.joinToString(" ")}\"" else ""
                sb.append("<td$classAttr>")

                when (col.semanticType) {
                    ColumnSemantic.STATUS_BADGE -> {
                        sb.append(renderStatusBadge(cell.rawText, isLowSampleRow = isLowSample))
                    }
                    ColumnSemantic.MONOSPACE_LOGIC -> {
                        sb.append(highlightLogicOperators(cell.rawText))
                    }
                    ColumnSemantic.SAMPLE_COUNT -> {
                        val display = if (isLowSample && !cell.rawText.endsWith("*")) {
                            "${cell.rawText}*"
                        } else {
                            cell.rawText
                        }
                        sb.append(escapeHtml(display))
                    }
                    ColumnSemantic.TEXT -> sb.append(formatTextWithInlineBadges(cell.rawText, isLowSampleRow = isLowSample))
                    else -> sb.append(escapeHtml(cell.rawText))
                }
                sb.append("</td>")
            }
            sb.append("</tr>")
        }

        sb.append("</tbody></table></div>")

        val footnotes = mutableListOf<String>()
        if (hasLowSampleRow) {
            footnotes += "* Low-sample slice (N < 10); metrics reflect limited observations."
        }
        if (!section.footnote.isNullOrBlank()) {
            footnotes += section.footnote
        }
        for (note in footnotes) {
            sb.append("""<div class="table-footnote">${escapeHtml(note)}</div>""")
        }

        sb.append("</section>")
    }

    private fun appendCalloutSection(sb: StringBuilder, section: CalloutSection) {
        val isFinalSummary = section.title?.let { title ->
            title.contains("Final Research Decision", ignoreCase = true) ||
                title.contains("Final Research Summary", ignoreCase = true)
        } == true

        if (isFinalSummary) {
            sb.append("""<section class="report-section final-summary-section">""")
            val summaryTitle = section.title
            if (summaryTitle.isNotBlank()) {
                sb.append("""<h2 class="section-heading">${escapeHtml(summaryTitle)}</h2>""")
            }
            sb.append("""<div class="final-summary-stack">""")
            for (item in section.items) {
                val sentimentClass = when (item.sentiment) {
                    Sentiment.POSITIVE -> "pos"
                    Sentiment.NEGATIVE -> "neg"
                    Sentiment.NEUTRAL -> "neu"
                }
                val renderedLabel = formatCalloutLabelWithBadges(item.label)
                val renderedValue = formatTextWithInlineBadges(item.value, isLowSampleRow = false)
                val renderedDetail = item.detail?.takeIf { it.isNotBlank() }?.let {
                    formatTextWithInlineBadges(it, isLowSampleRow = false)
                }
                sb.append(
                    """
                    <div class="callout-item final-summary-card $sentimentClass">
                      <div class="callout-item-label">$renderedLabel</div>
                      <div class="callout-item-value">$renderedValue</div>
                      ${if (renderedDetail != null) """<div class="callout-item-detail">$renderedDetail</div>""" else ""}
                    </div>
                    """.trimIndent()
                )
            }
            sb.append("</div></section>")
            return
        }

        val boxClass = if (section.items.size <= 3) "callout-box callout-box-compact" else "callout-box"
        sb.append("""<section class="$boxClass">""")
        if (!section.title.isNullOrBlank()) {
            sb.append("""<h3 class="callout-title">${escapeHtml(section.title)}</h3>""")
        }
        val gridClass = when {
            section.items.size == 3 -> "callout-grid callout-grid-3col callout-items callout-items-3col"
            section.items.size > 3 && section.items.size % 2 == 0 -> "callout-grid callout-grid-2col callout-items"
            else -> "callout-grid callout-items"
        }
        sb.append("""<div class="$gridClass">""")
        for (item in section.items) {
            val sentimentClass = when (item.sentiment) {
                Sentiment.POSITIVE -> "pos"
                Sentiment.NEGATIVE -> "neg"
                Sentiment.NEUTRAL -> "neu"
            }
            val renderedLabel = formatCalloutLabelWithBadges(item.label)
            val renderedValue = formatTextWithInlineBadges(item.value, isLowSampleRow = false)
            val renderedDetail = item.detail?.takeIf { it.isNotBlank() }?.let {
                formatTextWithInlineBadges(it, isLowSampleRow = false)
            }
            sb.append(
                """
                <div class="callout-item $sentimentClass">
                  <div class="callout-item-label">$renderedLabel</div>
                  <div class="callout-item-value">$renderedValue</div>
                  ${if (renderedDetail != null) """<div class="callout-item-detail">$renderedDetail</div>""" else ""}
                </div>
                """.trimIndent()
            )
        }
        sb.append("</div></section>")
    }

    private fun formatCalloutLabelWithBadges(label: String): String {
        return formatTextWithInlineBadges(label, isLowSampleRow = false)
    }

    private fun appendCodeLogicSection(sb: StringBuilder, section: CodeLogicSection) {
        sb.append("""<section class="report-section">""")
        sb.append("""<h2 class="section-heading">${escapeHtml(section.heading)}</h2>""")
        sb.append("""<div class="logic-list">""")
        for (entry in section.entries) {
            sb.append(
                """
                <div class="logic-entry">
                  <div class="logic-header">
                    <span class="logic-name">${escapeHtml(entry.name)}</span>
                    ${if (!entry.metricsSummary.isNullOrBlank()) """<span class="logic-metrics">${escapeHtml(entry.metricsSummary)}</span>""" else ""}
                  </div>
                  <code class="logic-code mono-logic">${highlightLogicOperators(entry.expression)}</code>
                </div>
                """.trimIndent()
            )
        }
        sb.append("</div></section>")
    }

    private fun renderStatusBadge(raw: String, isLowSampleRow: Boolean = false): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == "--") {
            return escapeHtml(raw)
        }
        if (isLowSampleRow) {
            return """<span class="badge badge-gray">${escapeHtml(raw)}</span>"""
        }
        val upper = trimmed.uppercase().trim('[', ']')
        val badgeClass = when {
            upper == "ACTIVE_HEALTHY" || upper == "HEALTHY" || upper == "STABLE_EDGE" ||
                upper == "IMPROVING_EDGE" || upper == "SURVIVED_OOS" ||
                upper == "PROMOTE_CANDIDATE" || upper.contains("PASS") ||
                upper == "OK" || upper.contains("OPTIMAL") ->
                if (upper == "HEALTHY" || upper == "ACTIVE_HEALTHY" || upper.contains("PASS") || upper == "OK" || upper.contains("OPTIMAL")) {
                    "badge-green badge-healthy"
                } else {
                    "badge-green"
                }

            upper == "WATCH" || upper == "ADVANCE_TO_VALIDATION" || upper == "RETEST" ||
                upper == "REGIME_DEPENDENT" || upper == "WEAKENED_OOS" ||
                upper == "OUTLIER_SENSITIVE" || upper == "DEPENDENCE_WARNING" ||
                upper == "CONCENTRATION_WARNING" || upper == "TOXIC_CONCENTRATION" ||
                upper == "EXECUTION_DRAG" || upper == "COST_EROSION" ||
                upper.contains("WARN") || upper.contains("CAUTION") ->
                if (upper.contains("WARN") &&
                    upper != "CONCENTRATION_WARNING" &&
                    upper != "DEPENDENCE_WARNING"
                ) {
                    "badge-amber badge-warning"
                } else {
                    "badge-amber"
                }

            upper == "ACTIVE_BLEEDING" || upper == "BLEEDING" || upper == "CRITICAL" ||
                upper == "DEGRADING" || upper == "REJECT" ||
                upper == "DETERIORATING_EDGE" || upper == "FAILED_OOS" ||
                upper == "OOS_DEGRADATION" ||
                upper.contains("CRIT") || upper.contains("FAIL") ||
                upper.contains("BREACH") || upper.contains("ERROR") ->
                if (upper == "CRITICAL" || upper.contains("CRIT") ||
                    (upper.contains("FAIL") && upper != "FAILED_OOS") ||
                    upper.contains("BREACH") || upper.contains("ERROR")
                ) {
                    "badge-red badge-critical"
                } else {
                    "badge-red"
                }

            upper == "DISABLED" || upper == "NO_DATA" || upper == "NOT_EVALUABLE" ||
                upper == "INSUFFICIENT_SAMPLE" || upper == "INSUFFICIENT_OOS_DATA" ||
                upper == "LOW_SAMPLE" ->
                "badge-gray"

            else -> "badge-gray badge-neutral"
        }
        return """<span class="badge $badgeClass">${escapeHtml(raw)}</span>"""
    }

    private fun formatTextWithInlineBadges(text: String, isLowSampleRow: Boolean): String {
        if (!text.contains('[')) return escapeHtml(text)
        val matches = INLINE_TAG_REGEX.findAll(text).toList()
        if (matches.isEmpty()) return escapeHtml(text)
        val out = StringBuilder(text.length + 32)
        var cursor = 0
        for (match in matches) {
            if (match.range.first > cursor) {
                out.append(escapeHtml(text.substring(cursor, match.range.first)))
            }
            val token = match.groupValues[1]
            if (token in KNOWN_INLINE_TAGS) {
                out.append(renderStatusBadge(match.value, isLowSampleRow = isLowSampleRow))
            } else {
                out.append(escapeHtml(match.value))
            }
            cursor = match.range.last + 1
        }
        if (cursor < text.length) {
            out.append(escapeHtml(text.substring(cursor)))
        }
        return out.toString()
    }

    private fun highlightLogicOperators(expr: String): String {
        val escaped = escapeHtml(expr)
        return escaped
            .replace("-&gt;", """<span class="op-arrow">-&gt;</span>""")
            .replace("&amp;&amp;", """<span class="op-amp">&amp;&amp;</span>""")
            .replace(" &amp; ", """ <span class="op-amp">&amp;</span> """)
    }

    private fun ColumnSemantic.isNumeric(): Boolean {
        return this == ColumnSemantic.SAMPLE_COUNT ||
            this == ColumnSemantic.PNL_PERCENT ||
            this == ColumnSemantic.DRAWDOWN_PERCENT
    }

    private fun escapeHtml(text: String): String {
        return buildString(text.length + 16) {
            for (ch in text) {
                when (ch) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    else -> append(ch)
                }
            }
        }
    }

    private companion object {
        val INLINE_TAG_REGEX = Regex("""\[([A-Z0-9_]+)]""")
        val KNOWN_INLINE_TAGS = setOf(
            "ACTIVE_HEALTHY", "HEALTHY", "STABLE_EDGE", "IMPROVING_EDGE", "SURVIVED_OOS",
            "WATCH", "ADVANCE_TO_VALIDATION", "RETEST", "REGIME_DEPENDENT", "WEAKENED_OOS",
            "OUTLIER_SENSITIVE", "DEPENDENCE_WARNING", "CONCENTRATION_WARNING",
            "TOXIC_CONCENTRATION", "EXECUTION_DRAG", "COST_EROSION",
            "ACTIVE_BLEEDING", "BLEEDING", "CRITICAL", "DEGRADING", "REJECT",
            "DETERIORATING_EDGE", "FAILED_OOS", "OOS_DEGRADATION",
            "DISABLED", "NO_DATA", "NOT_EVALUABLE", "INSUFFICIENT_SAMPLE",
            "INSUFFICIENT_OOS_DATA", "LOW_SAMPLE"
        )
    }
}
