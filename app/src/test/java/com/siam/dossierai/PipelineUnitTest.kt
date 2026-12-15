package com.siam.dossierai

import android.content.SharedPreferences
import com.siam.dossierai.data.llm.LlmRuntimeConfig
import com.siam.dossierai.data.llm.LlmRuntimeConfigStore
import com.siam.dossierai.data.llm.LmStudioConfig
import com.siam.dossierai.data.parser.CsvTelemetryAggregator
import com.siam.dossierai.data.parser.DeterministicReportParser
import com.siam.dossierai.data.parser.DiagnosticSnapshotParser
import com.siam.dossierai.data.parser.LlmReportDto
import com.siam.dossierai.data.parser.LmStudioReportParser
import com.siam.dossierai.data.parser.SampleReports
import com.siam.dossierai.data.pdf.ReportHtmlBuilder
import com.siam.dossierai.domain.model.CalloutItem
import com.siam.dossierai.domain.model.CalloutSection
import com.siam.dossierai.domain.model.ColumnSemantic
import com.siam.dossierai.domain.model.DataTableSection
import com.siam.dossierai.domain.model.ReportDocument
import com.siam.dossierai.domain.model.Sentiment
import com.siam.dossierai.ui.ParserMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PipelineUnitTest {

    private val parser = DeterministicReportParser()
    private val htmlBuilder = ReportHtmlBuilder()
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    @Test
    fun deterministicParser_parsesSamplePerpRadarReport() {
        val sample = SampleReports.PERP_RADAR_SAMPLE
        assertTrue(parser.canParse(sample))

        val doc = parser.parse(sample)
        assertEquals("PERP RADAR ANALYZER — DIAGNOSTIC REPORT", doc.title)
        assertEquals(3, doc.kpis.size)
        assertEquals("Resolved", doc.kpis[0].label)
        assertEquals("Short Baseline (n=345)", doc.kpis[1].label)
        assertEquals("All Longs (n=225)", doc.kpis[2].label)

        val tables = doc.sections.filterIsInstance<DataTableSection>()
        assertEquals(6, tables.size)
        val activeRules = tables[0]
        assertEquals(7, activeRules.columns.size)
        assertEquals(10, activeRules.rows.size)
        assertEquals(ColumnSemantic.STATUS_BADGE, activeRules.columns[0].semanticType)
        assertEquals(ColumnSemantic.TEXT, activeRules.columns[1].semanticType)
        assertEquals(ColumnSemantic.SAMPLE_COUNT, activeRules.columns[3].semanticType)
        assertEquals(ColumnSemantic.PNL_PERCENT, activeRules.columns[5].semanticType)
        assertEquals(ColumnSemantic.DRAWDOWN_PERCENT, activeRules.columns[6].semanticType)

        val shortRegime = tables[1]
        assertEquals("Worst Squeeze%", shortRegime.columns[5].header)
        assertEquals(ColumnSemantic.DRAWDOWN_PERCENT, shortRegime.columns[5].semanticType)

        val benchmarkCandidates = tables[4]
        assertEquals("Benchmark Candidates", benchmarkCandidates.heading)
        assertEquals(5, benchmarkCandidates.columns.size)
        assertEquals(ColumnSemantic.TEXT, benchmarkCandidates.columns[0].semanticType)
        assertEquals(ColumnSemantic.MONOSPACE_LOGIC, benchmarkCandidates.columns[1].semanticType)

        val callouts = doc.sections.filterIsInstance<CalloutSection>()
        assertEquals(2, callouts.size)
        assertEquals("Weighted Score Tiers", callouts[0].title)
        assertEquals(3, callouts[0].items.size)
        assertEquals("Tier A (>= 70)", callouts[0].items[0].label)
        assertEquals("Tier B (60..69)", callouts[0].items[1].label)
        assertEquals("Tier C (50..59)", callouts[0].items[2].label)
        assertEquals("Execution & Invalidation Metrics", callouts[1].title)
        assertEquals(6, callouts[1].items.size)
    }

    @Test
    fun htmlBuilder_rendersLowSampleMutingSevereDdAndOperators() {
        val doc = parser.parse(SampleReports.PERP_RADAR_SAMPLE)
        val html = htmlBuilder.buildHtml(doc)

        assertTrue(html.contains("@page"))
        assertTrue(html.contains("tabular-nums"))
        assertTrue(html.contains("low-sample"))
        assertTrue(html.contains("* Low-sample slice (N &lt; 10)"))
        assertTrue(html.contains("""<td class="num dd-severe">-26.44%</td>"""))
        assertTrue(html.contains("""<td class="num dd-severe">-17.80%</td>"""))
        assertTrue(html.contains("""<td class="num dd-severe">-22.41%</td>"""))
        assertTrue(html.contains("badge-healthy"))
        assertTrue(html.contains("op-arrow"))
        assertTrue(html.contains("op-amp"))
        assertTrue(!html.contains("wide-section-break"))
    }

    @Test
    fun endToEnd_verbatimPerpRadarAnalyzerReport_rendersAllSectionsCleanly() {
        val doc = parser.parse(SampleReports.PERP_RADAR_SAMPLE)
        val html = htmlBuilder.buildHtml(doc)

        // All 5 numbered sections + Benchmark Candidates sub-section
        assertTrue(html.contains("""<h2 class="section-heading">1. Active Rules Performance</h2>"""))
        assertTrue(html.contains("""<h2 class="section-heading">2. Short Regime Breakdown (n = 345)</h2>"""))
        assertTrue(html.contains("""<h2 class="section-heading">3. Long Regime Breakdown (n = 225)</h2>"""))
        assertTrue(html.contains("""<h2 class="section-heading">4. Portfolio Backtest &amp; Benchmark Candidates</h2>"""))
        assertTrue(html.contains("""<h2 class="section-heading">Benchmark Candidates</h2>"""))
        assertTrue(html.contains("""<h2 class="section-heading">5. Paper Bot Exit Quality (n = 286)</h2>"""))

        // Section 1: Rule column is left-aligned sans-serif TEXT, not mono-logic
        assertTrue(html.contains("<td>Crowded Liquid Exhaustion Fade</td>"))
        assertTrue(!html.contains("""<td class="mono-logic">Crowded Liquid Exhaustion Fade</td>"""))

        // Section 4: Weighted Score Tiers (3-column) strictly precedes Benchmark Candidates heading & table
        val portfolioIdx = html.indexOf("4. Portfolio Backtest &amp; Benchmark Candidates")
        val tiersIdx = html.indexOf("Weighted Score Tiers")
        val tierCIdx = html.indexOf("Tier C (50..59)")
        val candidatesHeadingIdx = html.indexOf("""<h2 class="section-heading">Benchmark Candidates</h2>""")
        assertTrue(portfolioIdx in 0 until tiersIdx)
        assertTrue(tiersIdx < tierCIdx)
        assertTrue(tierCIdx < candidatesHeadingIdx)
        assertTrue(html.substring(tiersIdx, candidatesHeadingIdx).contains("callout-grid-3col"))
        assertTrue(!html.substring(tiersIdx, candidatesHeadingIdx).contains("Benchmark Candidates"))

        // Benchmark Candidates: Logic column highlights & and -> operators
        assertTrue(html.contains("""<span class="op-amp">&amp;</span>"""))
        assertTrue(html.contains("""<span class="op-arrow">-&gt;</span> SHORT 3x"""))

        // Section 5: Heading appears once, 6 paired items use 2-column grid, -- placeholders preserved
        val section5HeadingCount = Regex("5\\. Paper Bot Exit Quality \\(n = 286\\)").findAll(html).count()
        assertEquals(1, section5HeadingCount)
        val execIdx = html.indexOf("Execution &amp; Invalidation Metrics")
        assertTrue(execIdx >= 0)
        assertTrue(html.substring(execIdx).contains("callout-grid-2col"))
        assertTrue(html.contains("Streak &gt;= 3 (n=0, -- win, avg --, avgMAE --)"))
        assertTrue(html.contains("DCA 2+ (n=0, -- win, avg --, avgMAE --)"))
        assertTrue(!html.contains("avg ,"))
        assertTrue(!html.contains("-win"))
    }

    @Test
    fun pdfCopyPasteArtifacts_splitBenchmarkCandidatesAndNormalizeMissingDashes() {
        val copied = SampleReports.PERP_RADAR_SAMPLE
            .replace("\n\n### Benchmark Candidates", " | Benchmark Candidates")
            .replace("Streak >= 3 (n=0, -- win, avg --, avgMAE --)", "Streak >= 3 (n=0, win, avg, avgMAE -)")
            .replace("DCA 2+ (n=0, -- win, avg --, avgMAE --)", "DCA 2+ (n=0, win, avg --, avgMAE -)")

        val doc = parser.parse(copied)
        val tables = doc.sections.filterIsInstance<DataTableSection>()
        assertEquals(6, tables.size)
        assertEquals("Benchmark Candidates", tables[4].heading)
        assertEquals(5, tables[4].columns.size)

        val callouts = doc.sections.filterIsInstance<CalloutSection>()
        assertEquals(3, callouts[0].items.size)
        assertEquals("Tier A (>= 70)", callouts[0].items[0].label)
        assertEquals("Tier B (60..69)", callouts[0].items[1].label)
        assertEquals("Tier C (50..59)", callouts[0].items[2].label)
        assertTrue(callouts[0].items.none { it.label.equals("Benchmark Candidates", ignoreCase = true) || it.value.equals("Benchmark Candidates", ignoreCase = true) })
        assertEquals(6, callouts[1].items.size)
        assertTrue(callouts[1].items.any { it.value == "Score >= 75 (n=42, 50.0% win, avg +0.58%, avgMAE -0.46%)" })
        assertTrue(callouts[1].items.any { it.value == "Streak >= 3 (n=0, -- win, avg --, avgMAE --)" })
        assertTrue(callouts[1].items.any { it.value == "DCA 2+ (n=0, -- win, avg --, avgMAE --)" })

        val html = htmlBuilder.buildHtml(doc)
        assertTrue(html.contains("""<h2 class="section-heading">Benchmark Candidates</h2>"""))
        assertTrue(html.contains("DCA 2+ (n=0, -- win, avg --, avgMAE --)"))
    }

    @Test
    fun section4_omittedBenchmarkHeading_stillAssignsBenchmarkCandidatesHeadingAfterTiers() {
        val withoutHeading = SampleReports.PERP_RADAR_SAMPLE
            .replace("## 4. Portfolio Backtest & Benchmark Candidates", "## 4. Portfolio Backtest")
            .replace("\n### Benchmark Candidates\n", "\n")
        val doc = parser.parse(withoutHeading)

        val callouts = doc.sections.filterIsInstance<CalloutSection>()
        assertEquals("Weighted Score Tiers", callouts[0].title)
        assertEquals(3, callouts[0].items.size)

        val tables = doc.sections.filterIsInstance<DataTableSection>()
        assertEquals(6, tables.size)
        assertEquals("4. Portfolio Backtest", tables[3].heading)
        assertEquals("Benchmark Candidates", tables[4].heading)
    }

    @Test
    fun gbnfSchemaJson_deserializesIntoReportDocument() {
        val sampleJson = """
            {
              "title": "Latency Spike Analysis",
              "subtitle": "Node Cluster West-2",
              "kpis": [
                {"label": "P99 Latency", "value": "412 ms", "sentiment": "NEGATIVE"},
                {"label": "Error Rate", "value": "0.02%", "sentiment": "POSITIVE"}
              ],
              "sections": [
                {
                  "type": "data_table",
                  "heading": "Service Breakdown",
                  "columns": [
                    {"header": "Service", "semanticType": "TEXT", "alignRight": false},
                    {"header": "Samples", "semanticType": "SAMPLE_COUNT", "alignRight": true},
                    {"header": "Status", "semanticType": "STATUS_BADGE", "alignRight": false}
                  ],
                  "rows": [
                    [
                      {"rawText": "order-router", "numericValue": null},
                      {"rawText": "7", "numericValue": 7},
                      {"rawText": "WARNING", "numericValue": null}
                    ]
                  ],
                  "footnote": null
                },
                {
                  "type": "callout",
                  "title": "Root Cause",
                  "items": [
                    {"label": "Contention", "value": "Lock wait > 150ms", "detail": null, "sentiment": "NEGATIVE"}
                  ]
                },
                {
                  "type": "code_logic",
                  "heading": "Alert Predicates",
                  "entries": [
                    {"name": "P99_GATE", "expression": "p99_ms > 350 & queue_depth > 20 -> PAGE", "metricsSummary": "N=7"}
                  ]
                }
              ]
            }
        """.trimIndent()

        val doc = json.decodeFromString<ReportDocument>(sampleJson)
        assertEquals("Latency Spike Analysis", doc.title)
        assertEquals(2, doc.kpis.size)
        assertEquals(3, doc.sections.size)
        val html = htmlBuilder.buildHtml(doc)
        assertTrue(html.contains("Latency Spike Analysis"))
        assertTrue(html.contains("7*"))
    }

    @Test
    fun reportSchemaGbnf_hasValidSingleLineRulesAndAllReferencedSymbolsDefined() {
        val gbnfFile = listOf(
            File("src/main/assets/report_schema.gbnf"),
            File("app/src/main/assets/report_schema.gbnf")
        ).firstOrNull { it.exists() }
        assertTrue("report_schema.gbnf asset not found", gbnfFile != null)

        val raw = gbnfFile!!.readText(Charsets.UTF_8)
        assertFalse("Unexpected UTF-8 BOM in report_schema.gbnf", raw.startsWith("\uFEFF"))
        assertFalse("Unexpected NUL byte in report_schema.gbnf", raw.contains('\u0000'))

        val definedRules = mutableSetOf<String>()
        val referencedRules = mutableSetOf<String>()
        val ruleNameRegex = Regex("""^[a-zA-Z0-9-]+$""")

        for ((idx, rawLine) in raw.replace("\r\n", "\n").lines().withIndex()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

            val defIdx = trimmed.indexOf("::=")
            assertTrue("Line ${idx + 1} must be a complete single-line rule with '::=': $trimmed", defIdx > 0)

            val ruleName = trimmed.substring(0, defIdx).trim()
            assertTrue("Invalid rule name '$ruleName' on line ${idx + 1}", ruleNameRegex.matches(ruleName))
            assertTrue("Duplicate rule '$ruleName' on line ${idx + 1}", definedRules.add(ruleName))

            val body = trimmed.substring(defIdx + 3)
            var inQuote = false
            var inClass = false
            var escaped = false
            var parenDepth = 0
            val token = StringBuilder()

            fun flushToken() {
                if (token.isNotEmpty()) {
                    val sym = token.toString()
                    if (!sym.all { it.isDigit() }) {
                        referencedRules.add(sym)
                    }
                    token.clear()
                }
            }

            for (ch in body) {
                if (escaped) {
                    escaped = false
                    continue
                }
                if (ch == '\\' && (inQuote || inClass)) {
                    escaped = true
                    continue
                }
                if (inQuote) {
                    if (ch == '"') inQuote = false
                    continue
                }
                if (inClass) {
                    if (ch == ']') inClass = false
                    continue
                }
                when (ch) {
                    '"' -> {
                        flushToken()
                        inQuote = true
                    }
                    '[' -> {
                        flushToken()
                        inClass = true
                    }
                    '(' -> {
                        flushToken()
                        parenDepth++
                    }
                    ')' -> {
                        flushToken()
                        parenDepth--
                        assertTrue("Unmatched ')' on line ${idx + 1}", parenDepth >= 0)
                    }
                    '#' -> {
                        flushToken()
                        break
                    }
                    else -> {
                        if (ch.isLetterOrDigit() || ch == '-') {
                            token.append(ch)
                        } else {
                            flushToken()
                        }
                    }
                }
            }
            flushToken()
            assertFalse("Unterminated string literal on line ${idx + 1}", inQuote)
            assertFalse("Unterminated char class on line ${idx + 1}", inClass)
            assertEquals("Unbalanced parentheses on line ${idx + 1}", 0, parenDepth)
        }

        assertTrue("Missing 'root' rule", "root" in definedRules)
        assertTrue("Missing 'ws' rule", "ws" in definedRules)
        assertTrue("Missing 'object' rule", "object" in definedRules)
        val undefined = referencedRules - definedRules
        assertTrue("Undefined GBNF symbols: $undefined", undefined.isEmpty())

        // Verify compact single-line JSON enforcement: ws may appear only in root
        val nonRootLinesWithWs = raw.replace("\r\n", "\n").lines()
            .filter { line ->
                val t = line.trim()
                t.isNotEmpty() && !t.startsWith("#") && !t.startsWith("root ") && !t.startsWith("ws ")
            }
            .filter { Regex("""\bws\b""").containsMatchIn(it) }
        assertTrue("Internal GBNF rules must not emit ws tokens: $nonRootLinesWithWs", nonRootLinesWithWs.isEmpty())
    }

    @Test
    fun htmlBuilder_rendersEngineProvenanceBadgeAndFallbackNote() {
        val doc = parser.parse(SampleReports.PERP_RADAR_SAMPLE)

        val detHtml = htmlBuilder.buildHtml(doc)
        assertTrue(detHtml.contains("""class="engine-badge engine-badge-det""""))
        assertTrue(detHtml.contains("Deterministic Fast-Path"))
        assertFalse(detHtml.contains("""<div class="engine-fallback-note">"""))

        val edgeHtml = htmlBuilder.buildHtml(
            document = doc,
            engineLabel = "Edge AI · qwen2.5-3b-q4_k_m.gguf",
            fallbackReason = "Auto fallback: unstructured or non-tabular input"
        )
        assertTrue(edgeHtml.contains("""class="engine-badge engine-badge-edge""""))
        assertTrue(edgeHtml.contains("Edge AI · qwen2.5-3b-q4_k_m.gguf"))
        assertTrue(edgeHtml.contains("""<div class="engine-fallback-note">Auto fallback: unstructured or non-tabular input</div>"""))

        val lmHtml = htmlBuilder.buildHtml(
            document = doc,
            engineLabel = "LM Studio · qwen2.5-14b-instruct",
            fallbackReason = null
        )
        assertTrue(lmHtml.contains("""class="engine-badge engine-badge-lmstudio""""))
        assertTrue(lmHtml.contains("LM Studio · qwen2.5-14b-instruct"))
    }

    @Test
    fun flattenedLlmDto_mapsStringCellsToSemanticColumnsAndNumericValues() {
        val flattenedJson = """
            {"title":"Perp Radar","subtitle":null,"kpis":[{"label":"Win","value":"66.0%","sentiment":"POSITIVE"}],"sections":[{"type":"data_table","heading":"Active Rules","columns":["Status","Rule","N","Win%","Mean%","Worst DD%","Avg MAE%","PF"],"rows":[["[HEALTHY]","Exhaustion Fade","7*","85.7%","+2.54%","-17.80%","-0.46%","1.99"],["[HEALTHY]","Liquid Fade","25","64.0%","+1.41%","-8.20%","-0.30%","1.85"]],"footnote":null}]}
        """.trimIndent()

        val dto = json.decodeFromString<LlmReportDto>(flattenedJson)
        val doc = dto.toReportDocument()
        assertEquals("Perp Radar", doc.title)
        assertEquals(1, doc.sections.size)

        val table = doc.sections.first() as DataTableSection
        assertEquals(ColumnSemantic.STATUS_BADGE, table.columns[0].semanticType)
        assertEquals(ColumnSemantic.TEXT, table.columns[1].semanticType)
        assertFalse(table.columns[1].alignRight)
        assertEquals(ColumnSemantic.SAMPLE_COUNT, table.columns[2].semanticType)
        assertTrue(table.columns[2].alignRight)
        assertTrue(table.columns[3].alignRight) // Win%
        assertEquals(ColumnSemantic.PNL_PERCENT, table.columns[4].semanticType)
        assertEquals(ColumnSemantic.DRAWDOWN_PERCENT, table.columns[5].semanticType)
        assertEquals(ColumnSemantic.DRAWDOWN_PERCENT, table.columns[6].semanticType)
        assertTrue(table.columns[7].alignRight) // PF

        val row = table.rows.first()
        assertEquals(7.0, row[2].numericValue!!, 0.001)
        assertEquals(85.7, row[3].numericValue!!, 0.001)
        assertEquals(2.54, row[4].numericValue!!, 0.001)
        assertEquals(-17.80, row[5].numericValue!!, 0.001)
        assertEquals(-0.46, row[6].numericValue!!, 0.001)
        assertEquals(1.99, row[7].numericValue!!, 0.001)

        val html = htmlBuilder.buildHtml(doc, engineLabel = "LM Studio · qwen2.5-14b-instruct")
        assertTrue(html.contains("badge-healthy"))
        assertTrue(html.contains("badge-green"))
        assertTrue(html.contains("badge-gray"))
        assertTrue(html.contains("low-sample"))
        assertTrue(html.contains("pnl-pos"))
        assertTrue(html.contains("dd-severe"))
        assertTrue(html.contains("LM Studio · qwen2.5-14b-instruct"))
    }

    @Test
    fun lmStudioParser_normalizesUrlBuildsFlattenedSchemaAndPersistsConfig() {
        assertEquals("http://192.168.1.50:1234", LmStudioReportParser.normalizeBaseUrl("192.168.1.50:1234/v1/models"))
        assertEquals("http://192.168.1.100:1234", LmStudioReportParser.normalizeBaseUrl("http://192.168.1.100:1234/"))

        val lmParser = LmStudioReportParser()
        val payload = lmParser.buildChatCompletionPayload(
            rawText = "Sample diagnostic text",
            modelId = "qwen2.5-14b-instruct",
            maxOutputTokens = 4096,
            useStrictJsonSchema = true
        )
        assertEquals("qwen2.5-14b-instruct", payload["model"]?.jsonPrimitive?.content)
        assertEquals("true", payload["stream"]?.jsonPrimitive?.content)
        assertEquals(
            "json_schema",
            payload["response_format"]?.jsonObject?.get("type")?.jsonPrimitive?.content
        )

        val prefs = InMemorySharedPreferences()
        val store = LlmRuntimeConfigStore(prefs)
        assertEquals(ParserMode.AUTO, store.loadParserMode())
        store.saveParserMode(ParserMode.LM_STUDIO)
        assertEquals(ParserMode.LM_STUDIO, LlmRuntimeConfigStore(prefs).loadParserMode())

        val savedLm = store.saveLmStudioConfig(
            LmStudioConfig(
                serverUrl = "http://192.168.1.42:1234",
                maxOutputTokens = 4096,
                detectedModelId = "qwen2.5-14b-instruct"
            )
        )
        assertEquals(savedLm, LlmRuntimeConfigStore(prefs).loadLmStudioConfig())
    }

    @Test
    fun llmRuntimeConfig_persistsAndComputesDynamicBudgetMath() {
        val prefs = InMemorySharedPreferences()
        val store = LlmRuntimeConfigStore(prefs)

        val initial = store.load()
        assertEquals(8192, initial.contextSize)
        assertEquals(2048, initial.maxOutputTokens)
        assertEquals(4, initial.threads)
        assertEquals(512, initial.batchSize)
        assertTrue(initial.compactJson)

        val custom = LlmRuntimeConfig(
            contextSize = 16384,
            maxOutputTokens = 0, // Fill Remaining Context
            threads = 6,
            batchSize = 1024,
            compactJson = true
        )
        store.save(custom)

        val reloaded = LlmRuntimeConfigStore(prefs).load()
        assertEquals(custom, reloaded)
        assertEquals(16384 - 2450 - 64, reloaded.computeEffectiveMaxOutputTokens(2450))
        assertEquals(256, reloaded.computeEffectiveMaxOutputTokens(16300))
        assertTrue(reloaded.estimatedKvCacheMb() > initial.estimatedKvCacheMb())

        val fixedCap = reloaded.copy(contextSize = 8192, maxOutputTokens = 2048)
        assertEquals(2048, fixedCap.computeEffectiveMaxOutputTokens(2450))
        assertEquals(8192 - 7000 - 64, fixedCap.computeEffectiveMaxOutputTokens(7000))

        val reset = store.resetToRecommended()
        assertEquals(LlmRuntimeConfig(), reset)
        assertEquals(8192, store.load().contextSize)
    }

    @Test
    fun csvTelemetryAggregator_detectsScannerCsvHeaderAndRejectsMarkdown() {
        val csvHeader = "id,ruleId,ruleName,tag,symbol,timeframe,triggeredAtMs,trackOutcomeMinutes,targetAtMs,isResolved,entryPrice,resolvedPrice,forwardReturnPct,struct,tact,inv,crowd,trade,oiDeltaPct,oi20bPct,effortRatio,volScale,change24hPct,confirmedStage,oiRegime,flowRegime,expectedSide,directionalReturnPct"
        assertTrue(CsvTelemetryAggregator.isRawTelemetryCsv(csvHeader))
        assertTrue(CsvTelemetryAggregator.isRawTelemetryCsv("\uFEFF\n  \n$csvHeader\n"))
        assertFalse(CsvTelemetryAggregator.isRawTelemetryCsv(SampleReports.PERP_RADAR_SAMPLE))
        assertFalse(CsvTelemetryAggregator.isRawTelemetryCsv("## Diagnostic Summary\nid,ruleId mentioned in text"))
        assertTrue(parser.canParse("\uFEFF$csvHeader\n"))
    }

    @Test
    fun csvTelemetryAggregator_excludesUnresolvedAndEmptyReturnRowsFromMath() {
        val csv = buildString {
            appendLine("id,ruleId,ruleName,tag,symbol,timeframe,triggeredAtMs,trackOutcomeMinutes,targetAtMs,isResolved,entryPrice,resolvedPrice,forwardReturnPct,struct,tact,inv,crowd,trade,oiDeltaPct,oi20bPct,effortRatio,volScale,change24hPct,confirmedStage,oiRegime,flowRegime,expectedSide,directionalReturnPct")
            appendLine("1,r1,Alpha Fade,TAG,BTCUSDT,1m,1000,30,2000,true,100,102,2.0,10,10,0,90,60,0.1,1.0,0.5,1.0,5.0,EARLY BULL,NEW SHORTS,THIN-ASK DRIFT,LONG,2.00")
            appendLine("2,r1,Alpha Fade,TAG,ETHUSDT,1m,1000,30,2000,true,100,99,-1.0,10,10,0,90,60,0.1,1.0,0.5,1.0,5.0,EARLY BULL,NEW SHORTS,THIN-ASK DRIFT,SHORT,-1.00")
            appendLine("3,r1,Alpha Fade,TAG,SOLUSDT,1m,1000,30,2000,false,100,,,10,10,0,90,60,0.1,1.0,0.5,1.0,5.0,EARLY BULL,NEW SHORTS,THIN-ASK DRIFT,LONG,9.99")
            appendLine("4,r1,Alpha Fade,TAG,XRPUSDT,1m,1000,30,2000,true,100,,,10,10,0,90,60,0.1,1.0,0.5,1.0,5.0,EARLY BULL,NEW SHORTS,THIN-ASK DRIFT,SHORT,")
            appendLine("5,r1,Alpha Fade,TAG,DOGEUSDT,1m,1000,30,2000,TRUE,100,100,0.0,10,10,0,90,60,0.1,1.0,0.5,1.0,5.0,EARLY BULL,NEW SHORTS,THIN-ASK DRIFT,LONG,NaN")
        }

        val doc = parser.parse(csv)
        assertEquals("Trading Telemetry Performance Report", doc.title)
        assertEquals("Total Signals Logged: 5 | Resolved: 2 | Unresolved: 3", doc.subtitle)

        assertEquals(4, doc.kpis.size)
        assertEquals("Resolved Trades", doc.kpis[0].label)
        assertEquals("2", doc.kpis[0].value)
        assertEquals("Overall Win Rate", doc.kpis[1].label)
        assertEquals("50.0%", doc.kpis[1].value)
        assertEquals("Net Return", doc.kpis[2].label)
        assertEquals("+1.00%", doc.kpis[2].value)
        assertEquals("Avg Return / Trade", doc.kpis[3].label)
        assertEquals("+0.500%", doc.kpis[3].value)
    }

    @Test
    fun csvTelemetryAggregator_normalizesBlankExpectedSideToUnspecified() {
        val csv = """
            id,ruleId,ruleName,symbol,isResolved,confirmedStage,oiRegime,flowRegime,expectedSide,directionalReturnPct
            1,r1,Rule One,BTCUSDT,true,EARLY BULL,NEUTRAL,BALANCED FLOW,,1.25
            2,r1,Rule One,ETHUSDT,true,EARLY BULL,NEUTRAL,BALANCED FLOW,   ,-0.25
            3,r1,Rule One,SOLUSDT,true,EARLY BULL,NEUTRAL,BALANCED FLOW,SHORT,0.50
        """.trimIndent()

        val doc = CsvTelemetryAggregator.parseToReportDocument(csv)
        val tables = doc.sections.filterIsInstance<DataTableSection>()
        val directionTable = tables.last()
        assertEquals("Performance by Direction (LONG vs SHORT)", directionTable.heading)
        assertEquals(2, directionTable.rows.size)
        assertEquals("UNSPECIFIED", directionTable.rows[0][0].rawText)
        assertEquals("2", directionTable.rows[0][1].rawText)
        assertEquals("50.0%", directionTable.rows[0][2].rawText)
        assertEquals("+1.00%", directionTable.rows[0][3].rawText)
        assertEquals("+0.500%", directionTable.rows[0][4].rawText)
        assertEquals("SHORT", directionTable.rows[1][0].rawText)
    }

    @Test
    fun csvTelemetryAggregator_allBreakdownTablesReconcileToResolvedCountAndNetReturn() {
        val csv = """
            id,ruleId,ruleName,symbol,isResolved,confirmedStage,oiRegime,flowRegime,expectedSide,directionalReturnPct
            1,r1,Fade A,BTCUSDT,true,BULL EXHAUSTION,NEW SHORTS,EXPANSIVE SELLING,SHORT,3.20
            2,r1,Fade A,ETHUSDT,true,BULL EXHAUSTION,NEW SHORTS,THIN-BID DROP,SHORT,-1.10
            3,r2,Trend B,SOLUSDT,true,EARLY BULL,NEUTRAL,THIN-ASK DRIFT,LONG,2.45
            4,r2,Trend B,AVAXUSDT,true,DISTRIBUTION,LONG EXIT,BALANCED FLOW,LONG,-0.80
            5,r3,Snap C,MIRAUSDT,true,LATE-STAGE BEAR,NEW LONGS,SHORT TRAP,,0.75
            6,r3,Snap C,TAIKOUSDT,false,LATE-STAGE BEAR,NEW LONGS,SHORT TRAP,SHORT,5.00
        """.trimIndent()

        val doc = CsvTelemetryAggregator.parseToReportDocument(csv)
        val tables = doc.sections.filterIsInstance<DataTableSection>()
        assertEquals(6, tables.size)

        val expectedResolved = 5
        val expectedNetReturn = 3.20 - 1.10 + 2.45 - 0.80 + 0.75 // 4.50

        for (table in tables) {
            val totalTradesInTable = table.rows.sumOf { it[1].numericValue?.toInt() ?: 0 }
            val totalNetInTable = table.rows.sumOf { it[3].numericValue ?: 0.0 }
            assertEquals("Resolved count mismatch in ${table.heading}", expectedResolved, totalTradesInTable)
            assertEquals("Net return mismatch in ${table.heading}", expectedNetReturn, totalNetInTable, 1e-6)
        }

        val html = htmlBuilder.buildHtml(doc)
        assertTrue(html.contains("Trading Telemetry Performance Report"))
        assertTrue(html.contains("low-sample"))
        assertTrue(html.contains("pnl-pos"))
        assertTrue(html.contains("pnl-neg"))
    }

    @Test
    fun csvTelemetryAggregator_compactMarkdownSummaryCompressesLargeCsvUnderLimit() {
        val header = "id,ruleId,ruleName,tag,symbol,timeframe,triggeredAtMs,trackOutcomeMinutes,targetAtMs,isResolved,entryPrice,resolvedPrice,forwardReturnPct,struct,tact,inv,crowd,trade,oiDeltaPct,oi20bPct,effortRatio,volScale,change24hPct,confirmedStage,oiRegime,flowRegime,expectedSide,directionalReturnPct"
        val stages = listOf("EARLY BULL", "ESTABLISHED BULL", "LATE-STAGE BULL", "BULL EXHAUSTION", "DISTRIBUTION", "LATE-STAGE BEAR")
        val oiRegimes = listOf("NEW SHORTS", "NEW LONGS", "LONG EXIT", "SHORT EXIT", "NEUTRAL")
        val flowRegimes = listOf("THIN-ASK DRIFT", "EXPANSIVE SELLING", "EXPANSIVE BUYING", "BALANCED FLOW", "SHORT TRAP")

        val sb = StringBuilder(800_000)
        sb.appendLine(header)
        var expectedRule0Trades = 0
        var expectedRule0Return = 0.0

        for (i in 0 until 2600) {
            val ruleIdx = i % 25
            val ruleName = "Strategy Rule #$ruleIdx"
            val symbol = "SYM${i % 45}USDT"
            val resolved = (i % 50) != 0
            val ret = if (i % 3 == 0) -0.45 else 1.15
            val side = when (i % 10) {
                0 -> ""
                1, 2, 3, 4 -> "LONG"
                else -> "SHORT"
            }
            if (resolved && ruleIdx == 0) {
                expectedRule0Trades++
                expectedRule0Return += ret
            }
            sb.append("out_$i,rule_$ruleIdx,$ruleName,TAG,$symbol,1m,1797000000,30,1797001800,$resolved,1.0,1.01,0.5,50,50,20,80,60,0.2,5.0,0.4,1.0,12.0,")
                .append(stages[i % stages.size]).append(',')
                .append(oiRegimes[i % oiRegimes.size]).append(',')
                .append(flowRegimes[i % flowRegimes.size]).append(',')
                .append(side).append(',')
                .append(if (resolved) String.format(java.util.Locale.US, "%.4f", ret) else "")
                .append('\n')
        }

        val largeCsv = sb.toString()
        assertTrue(largeCsv.length > 400_000)

        val summary = CsvTelemetryAggregator.toCompactMarkdownSummary(largeCsv)
        assertTrue("Expected compact summary < 8000 chars, got ${summary.length}", summary.length < 8_000)
        assertTrue(summary.contains("Performance by Rule / Strategy"))
        assertTrue(summary.contains("Performance by Symbol (Top 20)"))
        assertTrue(summary.contains("Performance by Direction (LONG vs SHORT)"))
        assertTrue(summary.contains("UNSPECIFIED"))

        val expectedNetFormatted = String.format(java.util.Locale.US, "%+.2f%%", expectedRule0Return)
        assertTrue(
            "Expected Rule #0 total ($expectedRule0Trades, $expectedNetFormatted) in summary",
            summary.contains("Strategy Rule #0 | $expectedRule0Trades |") && summary.contains(expectedNetFormatted)
        )

        val inspection = CsvTelemetryAggregator.inspectInput(largeCsv)
        assertTrue(inspection.isRawCsv)
        assertEquals(2600, inspection.detectedCsvRowCount)
    }

    @Test
    fun deterministicParser_parsesDiagnosticSnapshotV1JsonIntoFullDossier() {
        val snapshotJson = sampleDiagnosticSnapshotV1Json()
        assertTrue(DiagnosticSnapshotParser.isDiagnosticSnapshotJson(snapshotJson))
        assertTrue(parser.canParse(snapshotJson))
        assertEquals("Deterministic Snapshot v1 Fast-Path", parser.resolveFastPathEngineLabel(snapshotJson))

        val doc = parser.parse(snapshotJson)
        assertEquals("PERP RADAR ANALYZER — DIAGNOSTIC DOSSIER (v1)", doc.title)
        val subtitle = doc.subtitle!!
        assertTrue(subtitle.contains("PerpRadarAnalyzer Export"))
        assertTrue(subtitle.contains("Calculator v3.2.0"))
        assertTrue(subtitle.contains("Delta +142 trades"))

        assertEquals(6, doc.kpis.size)
        assertEquals("System Health", doc.kpis[0].label)
        assertEquals("[WATCH]", doc.kpis[0].value)
        assertEquals("Resolved Signals", doc.kpis[1].label)
        assertEquals("1359 / 1420", doc.kpis[1].value)
        assertEquals("Active Portfolio P4", doc.kpis[4].label)
        assertTrue(doc.kpis[4].value.contains("PF 2.15"))
        assertEquals("Paper Bot Net / Gross", doc.kpis[5].label)
        assertTrue(doc.kpis[5].value.contains("+18.42% (n=286)"))

        val tables = doc.sections.filterIsInstance<DataTableSection>()
        assertTrue("Expected >= 7 tables in snapshot dossier, got ${tables.size}", tables.size >= 7)
        assertEquals("2. Active Rules Performance & Signal-vs-Bot Attribution", tables[0].heading)
        assertEquals(11, tables[0].columns.size)
        assertEquals(4, tables[0].rows.size)
        assertEquals("[HEALTHY]", tables[0].rows[0][0].rawText)
        assertEquals("[LOW_SAMPLE]", tables[0].rows[1][0].rawText) // n=2, win=100% must never be green
        assertEquals("[BLEEDING]", tables[0].rows[2][0].rawText)
        assertEquals("[DISABLED]", tables[0].rows[3][0].rawText)

        assertTrue(tables.any { it.heading == "3. Portfolio Backtest (P1–P4)" })
        assertTrue(tables.any { it.heading == "3B. Incumbent vs. Challenger Candidates" })
        assertTrue(tables.any { it.heading == "4A. Short Regime Breakdown" })
        assertTrue(tables.any { it.heading == "4B. Long Regime Breakdown" })
        assertTrue(tables.any { it.heading == "4C. 2-Way Cross-Dimension Interactions (N >= 15)" })
        assertTrue(tables.any { it.heading == "5A. Top Symbol Contributors" })
        assertTrue(tables.any { it.heading == "5B. Worst Symbol Detractors" })
        assertTrue(tables.any { it.heading == "6. Paper Bot Execution Quality & Cost Realism" })

        val callouts = doc.sections.filterIsInstance<CalloutSection>()
        assertTrue(callouts.any { it.title == "1. System Health & Delta Summary" })
        assertTrue(callouts.any { it.title == "Rule Parity & Overlap Diagnostics" })
        assertTrue(callouts.any { it.title == "Weighted Score Tiers" })
        assertTrue(callouts.any { it.title == "5. Symbol Contribution Concentration" })
        assertTrue(callouts.any { it.title == "6B. Execution & Contradiction Sub-Slices" })
        assertTrue(callouts.any { it.title == "7A. Machine-Identified Findings" })
        assertTrue(callouts.any { it.title == "7C. Final Research Decision Summary" })

        // Malformed JSON containing snapshot keys must fail gracefully without crashing
        val malformed = """{"schemaVersion":1,"systemHealth":{"status":"WATCH","ruleDiagnostics": [BROKEN"""
        assertFalse(parser.canParse(malformed))
        assertEquals(null, DiagnosticSnapshotParser.tryParseToReportDocument(malformed))
    }

    @Test
    fun reportHtmlBuilder_rendersFourTierBadgesAndMutesLowSampleRows() {
        val snapshotJson = sampleDiagnosticSnapshotV1Json()
        val doc = parser.parse(snapshotJson)
        val engineLabel = parser.resolveFastPathEngineLabel(snapshotJson)
        val html = htmlBuilder.buildHtml(doc, engineLabel = engineLabel)

        assertTrue(html.contains("Deterministic Snapshot v1 Fast-Path"))
        assertTrue(html.contains("badge-green"))
        assertTrue(html.contains("badge-amber"))
        assertTrue(html.contains("badge-red"))
        assertTrue(html.contains("badge-gray"))
        assertTrue(html.contains("tr.low-sample td.pnl-pos"))

        // Low-sample rule row (n=2, 100.0% win, +4.85%) must be muted as low-sample + badge-gray, never badge-green
        val tinyRuleIdx = html.indexOf("Tiny Sample Miracle")
        assertTrue(tinyRuleIdx > 0)
        val rowStart = html.lastIndexOf("<tr", tinyRuleIdx)
        val rowEnd = html.indexOf("</tr>", tinyRuleIdx)
        val tinyRowHtml = html.substring(rowStart, rowEnd)
        assertTrue(tinyRowHtml.contains("""class="low-sample""""))
        assertTrue(tinyRowHtml.contains("2*"))
        assertTrue(tinyRowHtml.contains("badge-gray"))
        assertFalse(tinyRowHtml.contains("badge-green"))
    }

    @Test
    fun deterministicParser_parsesUpgradedSevenSectionMarkdownDossierAndLegacyReports() {
        val markdownV1 = """
            # PERP RADAR ANALYZER — DIAGNOSTIC DOSSIER (v1)
            Source: PerpRadar Export • Calculator v3.2.0
            System Health: [WATCH] | Resolved Signals: 1359 / 1420 | Short Baseline: 63.5% (+0.87%) | Active Portfolio P4: PF 2.15

            ## 1. System Health & Delta Summary
            - Rule Fleet Health: Active: 8 | Healthy: 5 | Bleeding: 1 | Disabled: 2
            - Newly Bleeding Rules: Late Long Chase
            - Bot Gross -> Net Drift: +22.10% -> +18.42%

            ## 2. Active Rules Performance & Signal-vs-Bot Attribution
            | Status | Rule | Side | N | Win% | RawMean% | Winsor% | Stability |
            | --- | --- | --- | ---: | ---: | ---: | ---: | --- |
            | [HEALTHY] | Crowded Liquid Exhaustion Fade | SHORT | 297 | 66.0% | +1.10% | +0.94% | [STABLE_EDGE] |
            | [WATCH] | Thin-Ask Drift Exhaustion Fade | SHORT | 16 | 62.5% | +0.64% | +0.52% | [REGIME_DEPENDENT] |
            | [BLEEDING] | Late Long Chase | LONG | 44 | 34.1% | -0.88% | -0.74% | [DETERIORATING_EDGE] |
            | [DISABLED] | Legacy Scalp Rule | SHORT | 18 | 44.4% | -0.21% | -0.18% | [INSUFFICIENT_SAMPLE] |

            ## 3. Portfolio Backtest & Incumbent vs. Challenger
            | Portfolio | Trades | Win% | Avg% | PF | MaxDD% | OOS (40%) |
            | --- | ---: | ---: | ---: | ---: | ---: | --- |
            | P4: Weighted Score (>= 60) | 92 | 68.5% | +1.44% | 2.15 | -18.2% | n=37, win=70.3%, avg=+1.58% |
            Weighted Score Tiers: Tier A (>= 70): n=15 (73.3%, +2.20%) | Tier B (60..69): n=34 (70.6%, +1.35%) | Tier C (50..59): n=43 (58.1%, +0.90%)

            ### 3B. Incumbent vs. Challenger Candidates
            | Decision | Candidate | Side | N | Win% | Mean% | Reason |
            | --- | --- | --- | ---: | ---: | ---: | --- |
            | [PROMOTE_CANDIDATE] | Compiled OI Fade v2 | SHORT | 128 | 71.9% | +1.96% | Higher OOS PF |
            | [REJECT] | Unfiltered Momentum Long | LONG | 65 | 41.5% | -0.55% | Negative expectancy |

            ## 4. Market Regime Breakdowns & 2-Way Interaction Matrix
            | Dimension | Slice | N | Win% | RawMean% | Winsor% | Stability |
            | --- | --- | ---: | ---: | ---: | ---: | --- |
            | Stage | BULL EXHAUSTION | 36 | 72.2% | +0.98% | +0.86% | [STABLE_EDGE] |

            ## 5. Symbol Diagnostics & Contribution Concentration
            - [CONCENTRATION_WARNING] Top-3 Positive Share: 54.2% of total net edge
            | Symbol | N | Win% | Sum% | RawMean% | MaxDD% |
            | --- | ---: | ---: | ---: | ---: | ---: |
            | MIRAUSDT | 42 | 71.4% | +48.30% | +1.15% | -6.40% |

            ## 6. Paper Bot Execution Quality & Cost Realism
            | Exit Reason | N | Win% | Gross% | Net% | PF | Avg MAE% |
            | --- | ---: | ---: | ---: | ---: | ---: | ---: |
            | TAKE_PROFIT | 126 | 100.0% | +10.25% | +9.68% | 4.80 | -0.20% |

            ## 7. Machine-Identified Findings & Final Research Decisions
            - [TOXIC_CONCENTRATION] Concentrated Top-3 Symbol Dependence: Monitor sizing caps
            - Confirmed Strengths: Crowded Liquid Exhaustion Fade | Compiled OI Fade v2
            - Confirmed Weaknesses: Late Long Chase
        """.trimIndent()

        assertTrue(parser.canParse(markdownV1))
        val doc = parser.parse(markdownV1)
        assertEquals("PERP RADAR ANALYZER — DIAGNOSTIC DOSSIER (v1)", doc.title)
        assertTrue(doc.kpis.size >= 3)

        val tables = doc.sections.filterIsInstance<DataTableSection>()
        assertEquals(6, tables.size)
        assertEquals(ColumnSemantic.STATUS_BADGE, tables[0].columns[0].semanticType)
        assertEquals(ColumnSemantic.PNL_PERCENT, tables[0].columns[5].semanticType) // RawMean%
        assertEquals(ColumnSemantic.PNL_PERCENT, tables[0].columns[6].semanticType) // Winsor%
        assertEquals(ColumnSemantic.STATUS_BADGE, tables[0].columns[7].semanticType) // Stability
        assertEquals(ColumnSemantic.STATUS_BADGE, tables[2].columns[0].semanticType) // Decision

        val html = htmlBuilder.buildHtml(doc)
        assertTrue(html.contains("badge-green"))
        assertTrue(html.contains("badge-amber"))
        assertTrue(html.contains("badge-red"))
        assertTrue(html.contains("badge-gray"))
        assertTrue(html.contains("7. Machine-Identified Findings"))

        // Legacy 5-section report continues to parse identically
        val legacyDoc = parser.parse(SampleReports.PERP_RADAR_SAMPLE)
        assertEquals("PERP RADAR ANALYZER — DIAGNOSTIC REPORT", legacyDoc.title)
        assertEquals(6, legacyDoc.sections.filterIsInstance<DataTableSection>().size)
    }

    private fun sampleDiagnosticSnapshotV1Json(): String = """
        {
          "schemaVersion": 1,
          "sourceLabel": "PerpRadarAnalyzer Export",
          "calculatorVersion": "v3.2.0",
          "systemHealth": {
            "status": "WATCH",
            "statusReasons": ["Elevated symbol concentration on MIRAUSDT", "1 rule flagged bleeding"],
            "totalSignals": 1420,
            "resolvedSignals": 1359,
            "activeRuleCount": 8,
            "healthyRuleCount": 5,
            "bleedingRuleCount": 1,
            "disabledRuleCount": 2,
            "shortBaseline": {"n": 345, "winRatePct": 63.5, "meanPct": 0.87},
            "longBaseline": {"n": 225, "winRatePct": 44.4, "meanPct": -0.22}
          },
          "deltaFromPrevious": {
            "summaryLine": "Delta +142 trades vs prev snapshot",
            "newlyBleedingRules": ["Late Long Chase"],
            "newlyHealthyRules": ["Crowded NEW SHORTS Exhaustion Fade"]
          },
          "schemaIntegrity": {
            "warnings": ["2 rows missing optional effortRatio"]
          },
          "ruleDiagnostics": [
            {
              "ruleId": "crowded_exhaustion_fade_v1",
              "ruleName": "Crowded Liquid Exhaustion Fade",
              "side": "SHORT",
              "status": "HEALTHY",
              "n": 297,
              "winRatePct": 66.0,
              "winCiLowPct": 60.4,
              "winCiHighPct": 71.2,
              "rawMeanPct": 1.10,
              "winsorMeanPct": 0.94,
              "probMeanGtZero": 0.99,
              "isMeanPct": 1.02,
              "oosMeanPct": 1.21,
              "stability": "STABLE_EDGE",
              "botTrades": 112,
              "botGrossPct": 14.20,
              "botNetPct": 12.10
            },
            {
              "ruleId": "tiny_sample_miracle",
              "ruleName": "Tiny Sample Miracle",
              "side": "LONG",
              "status": "HEALTHY",
              "n": 2,
              "winRatePct": 100.0,
              "rawMeanPct": 4.85,
              "winsorMeanPct": 4.85,
              "probMeanGtZero": 0.72,
              "stability": "LOW_SAMPLE",
              "botTrades": 0
            },
            {
              "ruleId": "late_long_chase",
              "ruleName": "Late Long Chase",
              "side": "LONG",
              "status": "BLEEDING",
              "n": 44,
              "winRatePct": 34.1,
              "rawMeanPct": -0.88,
              "winsorMeanPct": -0.74,
              "probMeanGtZero": 0.08,
              "isMeanPct": -0.45,
              "oosMeanPct": -1.32,
              "stability": "DETERIORATING_EDGE",
              "botTrades": 18,
              "botGrossPct": -4.10,
              "botNetPct": -5.60
            },
            {
              "ruleId": "legacy_scalp",
              "ruleName": "Legacy Scalp",
              "side": "SHORT",
              "status": "DISABLED",
              "n": 18,
              "winRatePct": 44.4,
              "rawMeanPct": -0.21,
              "winsorMeanPct": -0.18,
              "probMeanGtZero": 0.35,
              "stability": "INSUFFICIENT_SAMPLE",
              "botTrades": 0
            }
          ],
          "bullExhaustionParity": {
            "summary": "Matched 36/36 signals (0.00% drift)",
            "expectedCount": 36,
            "matchedCount": 36,
            "driftPct": 0.0,
            "isParityBroken": false
          },
          "ruleOverlapMatrix": [
            {"ruleA": "Crowded Liquid Exhaustion Fade", "ruleB": "Overextended Exhaustion Recorder", "jaccard": 0.38, "note": "High overlap on short fades"}
          ],
          "portfolioBacktest": {
            "portfolios": [
              {"id": "P1", "name": "P1: Raw Exhaustion Fade", "trades": 345, "winRatePct": 63.5, "avgReturnPct": 0.87, "profitFactor": 1.59, "maxDrawdownPct": 32.3, "oosTrades": 138, "oosWinRatePct": 63.8, "oosMeanPct": 1.22},
              {"id": "P2", "name": "P2: Hard-Filtered Reversal", "trades": 28, "winRatePct": 57.1, "avgReturnPct": 0.42, "profitFactor": 1.28, "maxDrawdownPct": 14.0, "oosTrades": 11, "oosWinRatePct": 54.5, "oosMeanPct": 0.31},
              {"id": "P3", "name": "P3: Weighted Score (>= 50)", "trades": 140, "winRatePct": 67.1, "avgReturnPct": 1.25, "profitFactor": 1.98, "maxDrawdownPct": 22.1, "oosTrades": 56, "oosWinRatePct": 67.9, "oosMeanPct": 1.38},
              {"id": "P4", "name": "P4: Weighted Score (>= 60)", "trades": 92, "winRatePct": 68.5, "avgReturnPct": 1.44, "profitFactor": 2.15, "maxDrawdownPct": 18.2, "oosTrades": 37, "oosWinRatePct": 70.3, "oosMeanPct": 1.58}
            ],
            "scoreTiers": [
              {"label": "Tier A (>= 70)", "trades": 18, "winRatePct": 77.8, "avgReturnPct": 2.35},
              {"label": "Tier B (60..69)", "trades": 74, "winRatePct": 66.2, "avgReturnPct": 1.22},
              {"label": "Tier C (50..59)", "trades": 48, "winRatePct": 64.6, "avgReturnPct": 0.89}
            ],
            "candidates": [
              {"decision": "PROMOTE_CANDIDATE", "candidateName": "Compiled OI Fade v2", "side": "SHORT", "n": 128, "winRatePct": 71.9, "meanPct": 1.96, "probMeanGtZero": 0.99, "incumbentName": "Overextended Exhaustion", "reason": "Superior OOS Sharpe"},
              {"decision": "RETEST", "candidateName": "Thin-Ask Drift Tight SL", "side": "SHORT", "n": 34, "winRatePct": 58.8, "meanPct": 0.62, "probMeanGtZero": 0.78, "incumbentName": "Thin-Ask Drift", "reason": "Need larger OOS sample"},
              {"decision": "REJECT", "candidateName": "Unfiltered Momentum Long", "side": "LONG", "n": 65, "winRatePct": 41.5, "meanPct": -0.55, "probMeanGtZero": 0.12, "incumbentName": "Bull Trend Harvester", "reason": "Negative expectancy"}
            ]
          },
          "shortRegimeBreakdown": [
            {"dimension": "Stage", "slice": "BULL EXHAUSTION", "n": 36, "winRatePct": 72.2, "rawMeanPct": 0.98, "winsorMeanPct": 0.86, "probMeanGtZero": 0.96, "stability": "STABLE_EDGE"}
          ],
          "longRegimeBreakdown": [
            {"dimension": "Stage", "slice": "EARLY BULL", "n": 140, "winRatePct": 51.4, "rawMeanPct": 0.20, "winsorMeanPct": 0.16, "probMeanGtZero": 0.74, "stability": "REGIME_DEPENDENT"}
          ],
          "regimeInteractions": [
            {"matrix": "Stage x OI", "dimA": "LATE-STAGE BEAR", "dimB": "NEW SHORTS", "n": 58, "winRatePct": 70.7, "meanPct": 1.65, "upliftPct": 0.78, "probMeanGtZero": 0.98, "stability": "IMPROVING_EDGE"}
          ],
          "symbolDiagnostics": {
            "concentrationWarning": true,
            "concentrationNote": "Top 3 symbols generate >50% of positive PnL",
            "top1PositiveSharePct": 24.5,
            "top3PositiveSharePct": 54.2,
            "top5PositiveSharePct": 71.0,
            "top1NegativeSharePct": 19.4,
            "top3NegativeSharePct": 43.8,
            "topContributors": [
              {"symbol": "MIRAUSDT", "n": 42, "winRatePct": 71.4, "sumPct": 48.30, "rawMeanPct": 1.15, "winsorMeanPct": 1.02, "maxDrawdownPct": 6.40, "botTrades": 19, "botNetPct": 11.40}
            ],
            "worstDetractors": [
              {"symbol": "AIAUSDT", "n": 24, "winRatePct": 33.3, "sumPct": -16.80, "rawMeanPct": -0.70, "winsorMeanPct": -0.58, "maxDrawdownPct": 18.50, "botTrades": 10, "botNetPct": -6.20}
            ]
          },
          "executionDiagnostics": {
            "closedTrades": 286,
            "grossRoePct": 22.10,
            "netRoePct": 18.42,
            "costDragSummary": "Fees + funding reduced ROE by -3.68% across 286 fills",
            "exitReasons": [
              {"exitReason": "TAKE_PROFIT", "n": 126, "winRatePct": 100.0, "grossPct": 10.25, "netPct": 9.68, "profitFactor": 4.80, "avgMaePct": 0.20, "mfeCapturePct": 74.5, "avgDuration": "18m"},
              {"exitReason": "STOP_LOSS", "n": 103, "winRatePct": 0.0, "grossPct": -6.10, "netPct": -6.65, "profitFactor": 0.0, "avgMaePct": 0.56, "mfeCapturePct": 12.0, "avgDuration": "11m"}
            ],
            "subSlices": [
              {"label": "Invalidation Contradiction Score >= 75", "n": 42, "winRatePct": 50.0, "grossRoePct": 1.85, "netRoePct": 0.58},
              {"label": "DCA 2+ Entries", "n": 14, "winRatePct": 57.1, "grossRoePct": 2.40, "netRoePct": 1.12}
            ]
          },
          "machineFindings": [
            {"code": "TOXIC_CONCENTRATION", "title": "Top-3 Symbol Dominance", "severity": "MEDIUM", "summary": "MIRAUSDT drives 24.5% of gross edge.", "recommendation": "Cap single-symbol allocation"},
            {"code": "INTERACTION_EDGE", "title": "Bear Squeeze + New Shorts", "severity": "LOW", "summary": "2-way slice yields +1.65% mean.", "recommendation": "Prioritize in P4 scoring"},
            {"code": "OOS_DEGRADATION", "title": "Late Long Chase Decay", "severity": "HIGH", "summary": "OOS mean fell from -0.45% to -1.32%.", "recommendation": "Keep disabled"},
            {"code": "EXECUTION_DRAG", "title": "Contradiction Exit Slippage", "severity": "MEDIUM", "summary": "High MAE on early contradiction exits.", "recommendation": "Tighten trigger threshold"},
            {"code": "COST_EROSION", "title": "Funding & Taker Fee Drag", "severity": "MEDIUM", "summary": "Cost drag consumes 16.6% of gross ROE.", "recommendation": "Prefer limit exits"}
          ],
          "researchDecisions": {
            "confirmedStrengths": ["Crowded Liquid Exhaustion Fade", "Compiled OI Fade v2"],
            "confirmedWeaknesses": ["Late Long Chase"],
            "uncertainLowSample": ["Tiny Sample Miracle (n=2)"],
            "activeExperiments": ["Thin-Ask Drift Tight SL"],
            "candidateExperiments": ["Stage x OI P4 Weighting"],
            "doNotModify": ["Bull Exhaustion Benchmark Faithful v1"]
          }
        }
    """.trimIndent()

    @Test
    fun diagnosticSnapshotParser_deserializesExactPerpRadarAnalyzerSchema_withNestedConfidenceAndIsOos() {
        val realSnapshotJson = samplePerpRadarAnalyzerExactSnapshotJson()
        assertTrue(DiagnosticSnapshotParser.isDiagnosticSnapshotJson(realSnapshotJson))
        assertTrue(parser.canParse(realSnapshotJson))
        assertEquals("Deterministic Snapshot v1 Fast-Path", parser.resolveFastPathEngineLabel(realSnapshotJson))

        val doc = parser.parse(realSnapshotJson)
        assertEquals("PERP RADAR ANALYZER — DIAGNOSTIC DOSSIER (v1)", doc.title)
        val subtitle = doc.subtitle!!
        assertTrue(subtitle.contains("Calculator 2.1.0"))
        assertTrue(subtitle.contains("Delta +18 resolved"))

        assertEquals(6, doc.kpis.size)
        assertEquals("[DEGRADING]", doc.kpis[0].value)
        assertTrue(doc.kpis[4].value.contains("PF 2.18"))
        assertTrue(doc.kpis[4].value.contains("+1.45%"))
        assertTrue(doc.kpis[5].value.contains("+1.62% (n=48)"))

        val tables = doc.sections.filterIsInstance<DataTableSection>()
        val rulesTable = tables.first { it.heading == "2. Active Rules Performance & Signal-vs-Bot Attribution" }
        assertEquals(3, rulesTable.rows.size)
        assertEquals("[ACTIVE_HEALTHY]", rulesTable.rows[0][0].rawText)
        assertEquals("120 (88)", rulesTable.rows[0][3].rawText)
        assertEquals(120.0, rulesTable.rows[0][3].numericValue!!, 0.001)
        assertTrue(rulesTable.rows[0][1].rawText.contains("[OUTLIER_SENSITIVE]"))
        assertTrue(rulesTable.rows[0][8].rawText.contains("[SURVIVED_OOS]"))

        // N = 0 NO_DATA rule must emit "--" across numeric cells and never green
        val noDataRow = rulesTable.rows[1]
        assertEquals("[NO_DATA]", noDataRow[0].rawText)
        assertEquals("0 (0)", noDataRow[3].rawText)
        assertEquals(0.0, noDataRow[3].numericValue!!, 0.001)
        assertEquals("--", noDataRow[4].rawText)
        assertEquals("--", noDataRow[5].rawText)
        assertEquals("--", noDataRow[6].rawText)
        assertEquals("--", noDataRow[7].rawText)
        assertEquals("--", noDataRow[8].rawText)
        assertEquals("[NOT_EVALUABLE]", noDataRow[9].rawText)

        assertEquals("[ACTIVE_BLEEDING]", rulesTable.rows[2][0].rawText)

        val candidatesTable = tables.first { it.heading == "3B. Incumbent vs. Challenger Candidates" }
        assertEquals("[ADVANCE_TO_VALIDATION]", candidatesTable.rows[0][0].rawText)
        assertEquals("[RETEST]", candidatesTable.rows[1][0].rawText)
        assertEquals("[REJECT]", candidatesTable.rows[2][0].rawText)

        val decisionMatrix = tables.first { it.heading == "7B. Research Decision Matrix" }
        assertEquals(2, decisionMatrix.rows.size)
        assertEquals("Crowded Liquid Exhaustion Fade", decisionMatrix.rows[0][0].rawText)

        val callouts = doc.sections.filterIsInstance<CalloutSection>()
        val methodology = callouts.first { it.title == "8. Methodology & Metric Definitions" }
        assertEquals(9, methodology.items.size)
        assertTrue(methodology.items.any { it.label == "Operational vs. Research States" })

        val html = htmlBuilder.buildHtml(doc, engineLabel = parser.resolveFastPathEngineLabel(realSnapshotJson))
        assertTrue(html.contains("badge-green"))
        assertTrue(html.contains("badge-amber"))
        assertTrue(html.contains("badge-red"))
        assertTrue(html.contains("badge-gray"))
        assertTrue(html.contains("badge-amber\">[ADVANCE_TO_VALIDATION]"))
        assertTrue(html.contains("badge-green badge-healthy\">[ACTIVE_HEALTHY]"))
        assertTrue(html.contains("badge-red\">[ACTIVE_BLEEDING]"))
        assertTrue(html.contains("badge-amber\">[OUTLIER_SENSITIVE]"))
        assertTrue(html.contains("badge-green\">[SURVIVED_OOS]"))
        assertTrue(html.contains("badge-red\">[FAILED_OOS]"))
        assertTrue(html.contains("8. Methodology &amp; Metric Definitions"))

        // Verify N=0 row renders muted low-sample + badge-gray and never badge-green
        val noDataIdx = html.indexOf("Awaiting Observer Rule")
        assertTrue(noDataIdx > 0)
        val noDataRowHtml = html.substring(html.lastIndexOf("<tr", noDataIdx), html.indexOf("</tr>", noDataIdx))
        assertTrue(noDataRowHtml.contains("""class="low-sample""""))
        assertTrue(noDataRowHtml.contains("0 (0)*"))
        assertTrue(noDataRowHtml.contains("badge-gray"))
        assertFalse(noDataRowHtml.contains("badge-green"))
    }

    @Test
    fun deterministicParser_parsesPerpRadarV11MarkdownWithOpStateNEffNAndSection8() {
        val mdV11 = """
            # PERP RADAR ANALYZER — DIAGNOSTIC DOSSIER (v1)
            Source: Live Export | Calculator: 2.1.0

            ## 2. Active Rules Performance & Signal-vs-Bot Attribution
            | Op State | Rule | Side | N (Eff N) | Win% (Wilson 95% CI) | RawMean% | Winsor% | P(>0) | IS->OOS | Research State | Bot N / Gross->Net |
            | --- | --- | --- | ---: | --- | ---: | ---: | ---: | --- | --- | --- |
            | [ACTIVE_HEALTHY] | Crowded Liquid Fade | SHORT | 120 (88) | 66.7% (57.8%-74.5%) | +1.25% | +1.05% | 0.99 | +1.18%->+1.34% [SURVIVED_OOS] | STABLE_EDGE | n=32 (+2.10%->+1.82%) |
            | [NO_DATA] | Newly Added Rule | SHORT | 0 (0) | -- | -- | -- | -- | -- | NOT_EVALUABLE | -- |
            | [ACTIVE_BLEEDING] | Chasing Longs | LONG | 24 (19) | 33.3% (18.0%-53.3%) | -0.95% | -0.82% | 0.09 | -0.40%->-1.45% [FAILED_OOS] | DETERIORATING_EDGE | n=8 (-1.10%->-1.42%) |

            ### Incumbent vs. Challenger Candidates
            | Decision | Candidate | Side | N (Eff N) | Win% | Mean% | OOS Status | Reason |
            | --- | --- | --- | ---: | ---: | ---: | --- | --- |
            | `[ADVANCE_TO_VALIDATION]` | Tight OI Fade | SHORT | 55 (41) | 70.9% | +1.68% | [WEAKENED_OOS] | Needs paper-bot validation |

            ### Final Research Decision Summary
            | Entity | Finding | N (Eff N) | Evidence | Risk | State | Next Action |
            | --- | --- | --- | --- | --- | --- | --- |
            | Crowded Liquid Fade | Positive IS+OOS edge | 120 (88) | P(>0)=0.99 | DEPENDENCE_WARNING | ACTIVE_HEALTHY | Keep enabled |

            ## 8. Methodology & Metric Definitions
            - **RAW MEAN:** Arithmetic mean of directional forward returns.
        """.trimIndent()

        assertTrue(parser.canParse(mdV11))
        val doc = parser.parse(mdV11)
        val tables = doc.sections.filterIsInstance<DataTableSection>()
        assertEquals(3, tables.size)
        assertEquals(ColumnSemantic.STATUS_BADGE, tables[0].columns[0].semanticType)
        assertEquals(ColumnSemantic.SAMPLE_COUNT, tables[0].columns[3].semanticType)
        assertEquals(120.0, tables[0].rows[0][3].numericValue!!, 0.001)
        assertEquals(0.0, tables[0].rows[1][3].numericValue!!, 0.001)
        assertEquals(ColumnSemantic.STATUS_BADGE, tables[0].columns[9].semanticType)
        assertEquals(ColumnSemantic.STATUS_BADGE, tables[2].columns[5].semanticType)

        val html = htmlBuilder.buildHtml(doc)
        assertTrue(html.contains("badge-green badge-healthy\">[ACTIVE_HEALTHY]"))
        assertTrue(html.contains("badge-amber\">`[ADVANCE_TO_VALIDATION]`") || html.contains("badge-amber\">[ADVANCE_TO_VALIDATION]"))
        assertTrue(html.contains("badge-amber\">[WEAKENED_OOS]"))
        assertTrue(html.contains("badge-amber\">DEPENDENCE_WARNING") || html.contains("DEPENDENCE_WARNING"))
        assertTrue(html.contains("badge-red\">[ACTIVE_BLEEDING]"))
        assertTrue(html.contains("badge-gray\">[NO_DATA]"))
    }

    @Test(timeout = 5000L)
    fun deterministicParser_parsesFullMultiSectionV11MarkdownDossierWithH4HeadingsWrappedCellsAndBoldBullets() {
        val fullV11Dossier = """
            # PERP RADAR ANALYZER — DIAGNOSTIC DOSSIER (v1)
            Source: scanner_telemetry_sync | Calculator: 2.1.0

            ## 1. System Health & Executive Summary
            **Status:** `[WATCH]` — P4 PF 1.95 >= 1.10 but OOS mean -0.54% <= 0%; 2/6 active rules (N>=10) bleeding
            **Delta vs Previous:** Status WATCH->WATCH | Resolved +0 | ShortMean +0.00% | P4 OOS +0.00%
            - **Signals:** 2476 / 2500 resolved (Directional: 2476, Observational: 0, Unresolved: 24)
            - **Baselines:** Short (n=594) 58.1% win (+0.03%) | Long (n=404) 46.3% win (+0.03%)
            - **Active Portfolio (P4 >= 60):** PF 1.95, MaxDD 20.4%, OOS Mean -0.54%
            - **Paper Bot (714 closed):** Gross Exp +1.13% | Net Exp +1.12%
            - **Rules:** 28 active (5 healthy, 5 bleeding, 18 awaiting data), 8 disabled

            ## 2. Active Rules Performance & Signal-vs-Bot Attribution
            | Op State | Rule | Side | N (Eff N) | Win% (Wilson 95% CI) | RawMean% | Winsor% | P(>0) | IS->OOS | Research State | Bot N / Gross->Net |
            | --- | --- | --- | ---: | --- | ---: | ---: | ---: | --- | --- | --- |
            | [ACTIVE_HEALTHY] | Crowded Liquid Exhaustion Fade | SHORT | 615 (73) | 59.0%
            (55.1%-62.8%) | +0.19% | +0.52% | 0.75 | +0.78%->-0.70% [FAILED_OOS] | DETERIORATING_EDGE | n=229 (+1.24%->+1.24%) |
            | [ACTIVE_HEALTHY] | Overextended Exhaustion Recorder | SHORT | 594 (73) | 58.1% (54.1%-62.0%) | +0.03% | +0.41% | 0.56 | +0.34%->-0.45% [FAILED_OOS] | DETERIORATING_EDGE | -- |
            | [ACTIVE_BLEEDING] | Chasing Exhaustion Long | LONG | 44 (19) | 34.1% (21.9%-48.9%) | -0.88% | -0.74% | 0.08 | -0.45%->-1.32% [FAILED_OOS] | DETERIORATING_EDGE | n=18 (-1.10%->-1.42%) |
            | [NO_DATA] | Newly Added Observer | SHORT | 0 (0) | -- | -- | -- | -- | -- | NOT_EVALUABLE | -- |
            BULL EXHAUSTION Parity Audit: Recorder (n=36, 72.2%, +0.98%) | Predicate >=18/45/25 (n=36, 72.2%, +0.98%) | Overlap=36 | Live: crowded_fade
            Rule Overlap Alerts (Jaccard >= 25% within +/-60s):
            - Crowded Liquid Exhaustion Fade <-> Overextended Exhaustion Recorder: 84.2% (594/705)

            ## 3. Portfolio Backtest (P1-P4) & Incumbent vs. Challenger Evaluation
            | Portfolio | N (Eff N) | Win% | Avg% | Winsor% | PF | MaxDD% | P(>0) | IS Mean | OOS Mean | OOS Delta | OOS Status | Stability |
            | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- | ---: | --- | --- |
            | P1: Raw Exhaustion Fade | 594 (73) | 58.1% | +0.03% | +0.41% | 1.02 | 38.4% | 0.56 | +0.34% | n=238, -0.45% | -0.79% | [FAILED_OOS] | DETERIORATING_EDGE |
            | P4: Weighted Score (>= 60) | 140 (44) | 64.3% | +0.85% | +0.92% | 1.95 | 20.4% | 0.94 | +1.76% | n=56, -0.54% | -2.30% | [FAILED_OOS] | REGIME_DEPENDENT |
            Weighted Score Tiers: Tier A (>= 70): n=32 (71.9%, +1.40%) | Tier B (60..69): n=108 (62.0%, +0.68%) | Tier C (50..59): n=92 (56.5%, +0.25%)

            ### Incumbent vs. Challenger Candidates
            | Decision | Candidate | Side | N (Eff N) | Win% | Mean% | IS Mean | OOS Mean | OOS Delta | OOS Status | P(>0) | Incumbent | Reason |
            | --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | --- | ---: | --- | --- |
            | `[ADVANCE_TO_VALIDATION]` | Tight OI Fade v2 | SHORT | 128 (48) | 71.9% | +1.96% | +1.85% | +2.11% | +0.26% | [SURVIVED_OOS] | 0.99 | Overextended (+0.03%) | Survived OOS with effN >= 15 |

            ## 4. Market Regime Breakdowns & 2-Way Interaction Matrix (N >= 15)
            ### Short Regime Breakdown (n = 594, effN = 73)
            | Dimension | Slice | N (Eff N) | Win% | RawMean% | Winsor% | P(>0) | Stability | Flags |
            | --- | --- | ---: | ---: | ---: | ---: | ---: | --- | --- |
            | Stage | BULL EXHAUSTION | 36 (29) | 72.2% | +0.98% | +0.89% | 0.97 | STABLE_EDGE | -- |

            ### 2-Way Cross-Dimension Interactions (N >= 15)
            | Matrix | Dim A | Dim B | N (Eff N) | Win% | Mean% | Uplift | P(>0) | Stability | Flags |
            | --- | --- | --- | ---: | ---: | ---: | ---: | ---: | --- | --- |
            | Stage x OI | LATE-STAGE BEAR | NEW SHORTS | 58 (30) | 70.7% | +1.65% | +1.62% | 0.98 | IMPROVING_EDGE | -- |

            ## 5. Symbol Diagnostics & Contribution Concentration (45 symbols)
            - **Positive Concentration `[CONCENTRATION_WARNING]`:** Top-1 28.4% | Top-3 62.1% | Top-5 77.5%
            - **Negative Concentration:** Top-1 22.0% | Top-3 48.0%

            ### Top Contributors
            | Symbol | N (Eff N) | Win% | Sum% | RawMean% | Winsor% | MaxDD% | Flags | Bot N / Net% |
            | --- | ---: | ---: | ---: | ---: | ---: | ---: | --- | --- |
            | BTCUSDT | 42 (28) | 71.4% | +48.30% | +1.15% | +1.02% | 6.40% | -- | n=19 (+2.40%) |

            ## 6. Paper Bot Execution Quality & Cost Realism (n = 714)
            - **Totals:** Gross Exp +1.13% | Net Exp +1.12% | Fees ${'$'}14.20 | Funding ${'$'}3.10 | MFE Capture 0.68 | Avg Duration 16.5m
            | Exit Reason | N | Win% | Gross% | Net% | PF | Avg MAE% | MFE Capture | Avg Dur |
            | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |
            | TAKE_PROFIT | 380 | 100.0% | +4.20% | +4.18% | 99.00 | -0.20% | 0.84 | 18.0m |
            Invalidation Contradiction Streak: Streak 2 (n=57, 45.6% win, gross +0.35%, net +0.31%, avgMAE -0.59%) | Streak >= 3 (n=0, -- win, gross --, net --, avgMAE --)

            ## 7. Machine-Identified Research Opportunities & Final Decisions
            ### Machine-Identified Findings (Prioritized)
            #### IMMEDIATE_RISKS
            - `#1` `[TOXIC_CONCENTRATION]` (Symbol: BTCUSDT, n=42, effN=28, base=+0.03%, cand=+1.15%, P(>0)=0.96): Top-3 symbols drive 62.1%
            #### VALIDATION_CANDIDATES
            _None._
            #### DEPENDENT_CLUSTERED
            _None._
            #### OOS_DEGRADATION
            - `#2` `[OOS_DEGRADATION]` (Portfolio: P4, n=140, effN=44, base=+1.76%, cand=-0.54%, P(>0)=0.32): OOS retention negative
            #### EXECUTION_DRAG
            _None._
            #### INSUFFICIENT_EVIDENCE
            _None._
            ### Final Research Decision Summary
            | Entity | Finding | N (Eff N) | Evidence | Risk | State | Next Action |
            | --- | --- | --- | --- | --- | --- | --- |
            | Crowded Liquid Exhaustion Fade | Positive IS, negative OOS | 615 (73) | OOS -0.70% | DEPENDENCE_WARNING | ACTIVE_HEALTHY | Re-tune OOS filter |

            ## 8. Methodology & Metric Definitions
            - **RAW MEAN:** Arithmetic mean of directional forward returns.
            - **Operational vs. Research States:** Operational state (`ACTIVE_HEALTHY`, `ACTIVE_BLEEDING`, `DISABLED`, `NO_DATA`) tracks live rule behavior.

            | Stray Pipe Line Without Separator | Should Not Hang |
        """.trimIndent()

        assertTrue(parser.canParse(fullV11Dossier))
        val doc = parser.parse(fullV11Dossier)
        assertEquals("PERP RADAR ANALYZER — DIAGNOSTIC DOSSIER (v1)", doc.title)
        assertEquals("Source: scanner_telemetry_sync | Calculator: 2.1.0", doc.subtitle)

        val tables = doc.sections.filterIsInstance<DataTableSection>()
        assertTrue("Expected >= 7 tables, got ${tables.size}", tables.size >= 7)

        // Wrapped cell in Section 2 row 0 must stitch cleanly into 11 columns
        val activeRulesTable = tables.first { it.heading.startsWith("2. Active Rules Performance") }
        assertEquals(11, activeRulesTable.columns.size)
        assertEquals(4, activeRulesTable.rows.size)
        assertEquals("59.0% (55.1%-62.8%)", activeRulesTable.rows[0][4].rawText)
        assertEquals("+0.78%->-0.70% [FAILED_OOS]", activeRulesTable.rows[0][8].rawText)
        assertEquals(615.0, activeRulesTable.rows[0][3].numericValue!!, 0.001)
        assertEquals(0.0, activeRulesTable.rows[3][3].numericValue!!, 0.001)

        // Bold labels in Section 1 must parse cleanly as CalloutItems
        val callouts = doc.sections.filterIsInstance<CalloutSection>()
        val sec1Callout = callouts.first { it.title == "1. System Health & Executive Summary" }
        assertTrue(sec1Callout.items.any { it.label == "Status" && it.value.contains("[WATCH]") })
        assertTrue(sec1Callout.items.any { it.label == "Signals" && it.value.contains("2476 / 2500") })
        assertTrue(sec1Callout.items.any { it.label == "Active Portfolio (P4 >= 60)" })

        // Section 7 H4 findings & Section 8 Methodology parsed without hanging or empty _None._ clutter
        assertTrue(callouts.any { it.title == "IMMEDIATE_RISKS" })
        assertTrue(callouts.any { it.title == "OOS_DEGRADATION" })
        assertFalse(callouts.any { it.title == "VALIDATION_CANDIDATES" })
        assertTrue(callouts.any { it.title == "8. Methodology & Metric Definitions" })

        // No prose lines with & or <-> should leak into CodeLogicSection (RULE_01 / RULE_02)
        val codeSections = doc.sections.filterIsInstance<com.siam.dossierai.domain.model.CodeLogicSection>()
        assertTrue("Unexpected CodeLogicSection(s): $codeSections", codeSections.isEmpty())

        // Rule Overlap Alerts transition cleanly before Section 3 Portfolio Backtest without empty-value cards
        val overlapCallout = callouts.first { it.title?.startsWith("Rule Overlap Alerts") == true }
        assertTrue(overlapCallout.items.none { it.value.isBlank() })
        assertTrue(overlapCallout.items.any { it.label.contains("<->") && it.value.contains("84.2%") })

        // Clean transition into Section 3 Portfolio Backtest
        val portfolioTable = tables.first { it.heading.startsWith("3. Portfolio Backtest") }
        assertEquals(2, portfolioTable.rows.size)

        val html = htmlBuilder.buildHtml(doc)
        assertTrue(html.contains("badge-amber\">[WATCH]"))
        assertTrue(html.contains("badge-red\">[FAILED_OOS]"))
        assertTrue(html.contains("badge-green\">[SURVIVED_OOS]"))
        assertTrue(html.contains("badge-amber\">[ADVANCE_TO_VALIDATION]"))
        assertTrue(html.contains("badge-gray\">[NO_DATA]"))
        assertFalse("Leaked RULE_01 in HTML", html.contains("RULE_01"))
        assertFalse("Leaked raw ** bold syntax", html.contains("**"))
        assertFalse("Leaked raw #### heading syntax", html.contains("####"))
        val backtickIdx = html.indexOf('`')
        val backtickSnippet = if (backtickIdx >= 0) {
            html.substring(maxOf(0, backtickIdx - 40), minOf(html.length, backtickIdx + 40))
        } else {
            ""
        }
        assertFalse("Leaked raw backtick syntax near: $backtickSnippet", backtickIdx >= 0)
        assertFalse("Leaked raw stray pipe table line", html.contains("| Stray Pipe Line Without Separator"))
        assertTrue(html.contains("display: table-header-group;"))
        assertTrue(html.contains("break-after: avoid;"))
    }

    @Test
    fun v111_diagnosticSnapshot_preservesAllAnalyticalMetricsAndRebuildsFinalSummaryWithoutDuplicateAwaitingData() {
        // Inject duplicate awaiting-data entries into doNotModify + one independent protection reason to verify deduplication
        val baseJson = samplePerpRadarAnalyzerExactSnapshotJson().replace(
            """"doNotModify": ["P4 Weighted Score (>= 60)"],""",
            """"doNotModify": ["P4 Weighted Score (>= 60)", "Awaiting Observer Rule", "Awaiting Observer Rule (n=0)", "Awaiting Observer Rule (Manual Benchmark Lock)"],"""
        )
        val doc = parser.parse(baseJson)

        // 1. Verify all analytical KPIs & table values remain identical (zero analytical drift)
        assertEquals("[DEGRADING]", doc.kpis[0].value)
        assertEquals("590 / 640", doc.kpis[1].value)
        assertEquals("64.2% (+0.92%)", doc.kpis[2].value)
        assertEquals("45.0% (-0.18%)", doc.kpis[3].value)
        assertTrue(doc.kpis[4].value.contains("PF 2.18"))
        assertTrue(doc.kpis[4].value.contains("+1.45%"))
        assertEquals("+1.62% (n=48)", doc.kpis[5].value)

        val tables = doc.sections.filterIsInstance<DataTableSection>()
        val rulesTable = tables.first { it.heading == "2. Active Rules Performance & Signal-vs-Bot Attribution" }
        assertEquals("120 (88)", rulesTable.rows[0][3].rawText)
        assertEquals("66.7% (58%..75%)", rulesTable.rows[0][4].rawText)
        assertEquals("+1.25%", rulesTable.rows[0][5].rawText)
        assertEquals("+1.05%", rulesTable.rows[0][6].rawText)
        assertEquals("99%", rulesTable.rows[0][7].rawText)
        assertTrue(rulesTable.rows[0][8].rawText.contains("+1.18%->+1.34% [SURVIVED_OOS]"))

        val symTable = tables.first { it.heading == "5A. Top Symbol Contributors" }
        assertEquals("MIRAUSDT", symTable.rows[0][0].rawText)
        assertEquals("34 (26)", symTable.rows[0][1].rawText)

        val execTable = tables.first { it.heading == "6. Paper Bot Execution Quality & Cost Realism" }
        assertEquals("TAKE_PROFIT", execTable.rows[0][0].rawText)
        assertEquals("0.84", execTable.rows[0][7].rawText)

        // 2. Detailed Research Decision Matrix remains authoritative per-entity detail view
        val decisionMatrix = tables.first { it.heading == "7B. Research Decision Matrix" }
        assertEquals(2, decisionMatrix.rows.size)
        assertEquals("Awaiting Observer Rule", decisionMatrix.rows[1][0].rawText)
        assertEquals("0 (0)", decisionMatrix.rows[1][2].rawText)

        // 3. Rebuilt Final Research Decision Summary flows in exact order without duplicate N=0 enumeration
        val callouts = doc.sections.filterIsInstance<CalloutSection>()
        val finalSummary = callouts.first { it.title == "7C. Final Research Decision Summary" }
        assertEquals(
            listOf(
                "System Status",
                "Confirmed Strengths",
                "Confirmed Weaknesses",
                "Candidate Experiments",
                "Active Experiments",
                "Configured / Awaiting Data",
                "Do Not Modify"
            ),
            finalSummary.items.map { it.label }
        )

        val activeItem = finalSummary.items.first { it.label == "Active Experiments" }
        assertTrue(activeItem.value.contains("Crowded Liquid Exhaustion Fade"))
        assertFalse("Active Experiments must not duplicate N=0 awaiting rule", activeItem.value.contains("Awaiting Observer Rule"))

        val awaitingItem = finalSummary.items.first { it.label == "Configured / Awaiting Data" }
        assertEquals("Awaiting Observer Rule (SHORT, N=0)", awaitingItem.value)
        assertEquals(
            "All awaiting-data rules are protected from retuning until minimum evidence requirements are met.",
            awaitingItem.detail
        )

        val doNotModifyItem = finalSummary.items.first { it.label == "Do Not Modify" }
        assertTrue(doNotModifyItem.value.contains("P4 Weighted Score (>= 60)"))
        assertTrue(doNotModifyItem.value.contains("Awaiting Observer Rule (Manual Benchmark Lock)"))
        assertFalse(doNotModifyItem.value.contains("Awaiting Observer Rule (n=0)"))

        // 4. Section 8 Methodology remains intact
        val methodology = callouts.first { it.title == "8. Methodology & Metric Definitions" }
        assertEquals(9, methodology.items.size)

        // 5. HTML uses full-width horizontal final summary stack, repeating table headers, break-after avoid, and compact footer
        val html = htmlBuilder.buildHtml(doc, engineLabel = parser.resolveFastPathEngineLabel(baseJson))
        assertTrue(html.contains("final-summary-section"))
        assertTrue(html.contains("final-summary-stack"))
        assertTrue(html.contains("final-summary-card"))
        val summaryIdx = html.indexOf("final-summary-section")
        val methodologyIdx = html.indexOf("8. Methodology &amp; Metric Definitions")
        assertTrue(summaryIdx in 0 until methodologyIdx)
        val summaryHtml = html.substring(summaryIdx, methodologyIdx)
        assertFalse("Final summary must not use narrow multi-column grid", summaryHtml.contains("callout-grid-2col"))
        assertFalse("Final summary must not use 3-column grid", summaryHtml.contains("callout-grid-3col"))

        assertTrue(html.contains("display: table-header-group;"))
        assertTrue(html.contains("break-after: avoid;"))
        assertTrue(html.contains("overflow-wrap: break-word;"))
        assertTrue(html.contains("overflow-wrap: anywhere;"))
        assertTrue(html.contains("table-wide"))
        assertTrue(html.contains("<footer class=\"doc-footer\">"))
    }

    @Test
    fun v111_finalResearchDecisionSummary_consolidatesAwaitingDataAndRendersSingleColumnFullWidth() {
        val snapshotJson = samplePerpRadarAnalyzerExactSnapshotJson()
            .replace(
                """"confirmedStrengths": ["Crowded Liquid Exhaustion Fade"],""",
                """"confirmedStrengths": ["Crowded Liquid Exhaustion Fade", "Zero Strength Probe (n=0)", "Awaiting Observer Rule (awaiting observations)"],"""
            )
            .replace(
                """"confirmedWeaknesses": ["Chasing Longs"],""",
                """"confirmedWeaknesses": ["Chasing Longs", "Awaiting Observer Rule [AWAITING_OBSERVATIONS]", "Zero Bleed Probe (awaiting observations)"],"""
            )
            .replace(
                """"uncertainLowSample": ["Thin-Ask Micro (effN=14)"],""",
                """"uncertainLowSample": ["Thin-Ask Micro (effN=14)", "Zero Uncertain Probe (n=0)"],"""
            )
            .replace(
                """"activeExperiments": ["Awaiting Observer Rule"],""",
                """"activeExperiments": ["Awaiting Observer Rule", "Zero Bleed Probe (n=0)", "Ghost Active Zero (AWAITING_OBSERVATIONS)"],"""
            )
            .replace(
                """"candidateExperiments": ["OI Fade Strict v2"],""",
                """"candidateExperiments": ["OI Fade Strict v2", "Zero Candidate Probe (AWAITING_OBSERVATIONS)"],"""
            )
            .replace(
                """"doNotModify": ["P4 Weighted Score (>= 60)"],""",
                """"doNotModify": [
                    "P4 Weighted Score (>= 60)",
                    "Awaiting Observer Rule",
                    "Awaiting Observer Rule (n=0)",
                    "Awaiting Observer Rule (AWAITING_OBSERVATIONS)",
                    "Awaiting Observer Rule: protected from retuning until minimum evidence requirements are met",
                    "Zero Bleed Probe — awaiting observations",
                    "Awaiting Observer Rule (Manual Benchmark Lock)"
                ],"""
            )

        val doc = parser.parse(snapshotJson)
        val finalSummary = doc.sections
            .filterIsInstance<CalloutSection>()
            .first { it.title == "7C. Final Research Decision Summary" }

        assertEquals(
            listOf(
                "System Status",
                "Confirmed Strengths",
                "Confirmed Weaknesses",
                "Candidate Experiments",
                "Active Experiments",
                "Configured / Awaiting Data",
                "Do Not Modify"
            ),
            finalSummary.items.map { it.label }
        )

        val byLabel = finalSummary.items.associateBy { it.label }

        val strengths = byLabel.getValue("Confirmed Strengths").value
        assertTrue(strengths.contains("Crowded Liquid Exhaustion Fade"))
        assertFalse(strengths.contains("Zero Strength Probe"))
        assertFalse(strengths.contains("Awaiting Observer Rule"))

        val weaknesses = byLabel.getValue("Confirmed Weaknesses").value
        assertTrue(weaknesses.contains("Chasing Longs"))
        assertFalse(weaknesses.contains("Awaiting Observer Rule"))
        assertFalse(weaknesses.contains("Zero Bleed Probe"))

        val candidates = byLabel.getValue("Candidate Experiments").value
        assertTrue(candidates.contains("OI Fade Strict v2"))
        assertFalse(candidates.contains("Zero Candidate Probe"))

        val active = byLabel.getValue("Active Experiments").value
        assertTrue(active.contains("Crowded Liquid Exhaustion Fade"))
        assertFalse(active.contains("Awaiting Observer Rule"))
        assertFalse(active.contains("Zero Bleed Probe"))
        assertFalse(active.contains("Ghost Active Zero"))

        val awaiting = byLabel.getValue("Configured / Awaiting Data")
        assertTrue(awaiting.value.contains("Awaiting Observer Rule (SHORT, N=0)"))
        assertTrue(awaiting.value.contains("Zero Bleed Probe (N=0)"))
        assertTrue(awaiting.value.contains("Zero Strength Probe (N=0)"))
        assertTrue(awaiting.value.contains("Zero Uncertain Probe (N=0)"))
        assertTrue(awaiting.value.contains("Zero Candidate Probe (N=0)"))
        assertTrue(awaiting.value.contains("Ghost Active Zero (N=0)"))
        assertEquals(
            1,
            Regex("Awaiting Observer Rule").findAll(awaiting.value).count()
        )
        assertEquals(
            "All awaiting-data rules are protected from retuning until minimum evidence requirements are met.",
            awaiting.detail
        )

        val doNotModify = byLabel.getValue("Do Not Modify").value
        assertTrue(doNotModify.contains("P4 Weighted Score (>= 60)"))
        assertTrue(doNotModify.contains("Awaiting Observer Rule (Manual Benchmark Lock)"))
        assertFalse(doNotModify.contains("AWAITING_OBSERVATIONS"))
        assertFalse(doNotModify.contains("(n=0)"))
        assertFalse(doNotModify.contains("Zero Bleed Probe"))
        assertFalse(doNotModify.contains("protected from retuning"))

        // Verify ReportHtmlBuilder renders both "Final Research Decision Summary" and "Final Research Decisions"
        // in a single-column full-width stack with clean wrapping and zero multi-column grid compression
        val html = htmlBuilder.buildHtml(doc, engineLabel = parser.resolveFastPathEngineLabel(snapshotJson))
        val summaryStart = html.indexOf("<section class=\"report-section final-summary-section\">")
        val summaryEnd = html.indexOf("8. Methodology &amp; Metric Definitions")
        assertTrue(summaryStart in 0 until summaryEnd)
        val summaryHtml = html.substring(summaryStart, summaryEnd)
        assertTrue(summaryHtml.contains("final-summary-stack"))
        assertTrue(summaryHtml.contains("final-summary-card"))
        assertFalse(summaryHtml.contains("callout-grid-2col"))
        assertFalse(summaryHtml.contains("callout-grid-3col"))
        assertTrue(html.contains(".final-summary-stack {"))
        assertTrue(html.contains("display: block;"))
        assertTrue(html.contains("word-break: normal;"))

        val altDoc = ReportDocument(
            title = "Final Decisions Test",
            sections = listOf(
                CalloutSection(
                    title = "Final Research Decisions",
                    items = listOf(
                        CalloutItem(
                            label = "Configured / Awaiting Data",
                            value = "Rule A (SHORT, N=0) • Rule B (LONG, N=0)",
                            detail = "All awaiting-data rules are protected from retuning until minimum evidence requirements are met.",
                            sentiment = Sentiment.NEUTRAL
                        )
                    )
                )
            )
        )
        val altBody = htmlBuilder.buildHtml(altDoc).substringAfter("<body>")
        assertTrue(altBody.contains("final-summary-section"))
        assertTrue(altBody.contains("final-summary-stack"))
        assertTrue(altBody.contains("final-summary-card"))
        assertFalse(altBody.contains("callout-grid-2col"))
        assertFalse(altBody.contains("callout-grid-3col"))
    }

    private fun samplePerpRadarAnalyzerExactSnapshotJson(): String = """
        {
          "schemaVersion": 1,
          "calculatorVersion": "2.1.0",
          "generatedAtMs": 1797000000000,
          "sourceLabel": "PerpRadarAnalyzer",
          "systemHealth": {
            "status": "DEGRADING",
            "statusReasons": ["1 active bleeding rule", "Top-3 symbol concentration >= 60%"],
            "totalSignals": 640,
            "resolvedSignals": 590,
            "unresolvedSignals": 50,
            "directionalResolvedCount": 440,
            "observationalAlertCount": 150,
            "shortBaselineWinPct": 64.2,
            "shortBaselineMeanPct": 0.92,
            "longBaselineWinPct": 45.0,
            "longBaselineMeanPct": -0.18,
            "activePortfolioPf": 2.18,
            "activePortfolioMaxDdPct": 16.4,
            "activePortfolioOosMeanPct": 1.45,
            "botClosedTrades": 48,
            "botGrossExpectancyPct": 2.10,
            "botNetExpectancyPct": 1.62,
            "activeRuleCount": 3,
            "healthyRuleCount": 1,
            "bleedingRuleCount": 1,
            "disabledRuleCount": 0
          },
          "schemaIntegrity": {
            "outcomesRowCount": 640,
            "resolvedOutcomeCount": 590,
            "unresolvedOutcomeCount": 50,
            "droppedNonFiniteOutcomeCount": 2,
            "hasSymbolColumn": true,
            "hasTimeframeColumn": true,
            "hasExpectedSideColumn": true,
            "hasFlowRegimeColumn": true,
            "hasTriggeredAtMsColumn": true,
            "hasRuleIdColumn": true,
            "botTradesRowCount": 48,
            "hasBotNetPnlColumns": true,
            "hasBotEntryCountColumn": true,
            "hasTemporalOrder": true,
            "warnings": ["2 rows dropped due to non-finite forwardReturnPct"]
          },
          "ruleDiagnostics": [
            {
              "ruleId": "crowded_fade",
              "ruleName": "Crowded Liquid Exhaustion Fade",
              "enabled": true,
              "tag": "SHORT_FADE",
              "side": "SHORT",
              "worstDrawdownPct": 12.4,
              "isUnderperforming": false,
              "confidence": {
                "n": 120,
                "wins": 80,
                "winRatePct": 66.7,
                "wilsonCiLowPct": 57.8,
                "wilsonCiHighPct": 74.5,
                "rawMeanPct": 1.25,
                "medianPct": 0.95,
                "winsorizedMeanPct": 1.05,
                "bootstrapMeanCiLowPct": 0.55,
                "bootstrapMeanCiHighPct": 1.92,
                "probMeanGtZero": 0.99,
                "clusteredSharePct": 26.7,
                "sampleQuality": "HIGH",
                "effectiveN": 88,
                "isOutlierSensitive": true
              },
              "isOos": {
                "hasTemporalOrder": true,
                "isTrades": 72,
                "isWinRatePct": 65.3,
                "isMeanPct": 1.18,
                "isProfitFactor": 2.05,
                "isMaxDdPct": 10.2,
                "oosTrades": 48,
                "oosWinRatePct": 68.8,
                "oosMeanPct": 1.34,
                "oosProfitFactor": 2.31,
                "oosMaxDdPct": 6.8,
                "oosRetentionRatio": 1.14,
                "oosDeltaPct": 0.16,
                "oosStatus": "SURVIVED_OOS"
              },
              "operationalState": "ACTIVE_HEALTHY",
              "researchState": "STABLE_EDGE",
              "stability": "STABLE_EDGE",
              "botTradesCount": 32,
              "botWinRatePct": 68.8,
              "botGrossMeanPct": 2.10,
              "botNetMeanPct": 1.82
            },
            {
              "ruleId": "awaiting_observer",
              "ruleName": "Awaiting Observer Rule",
              "enabled": true,
              "tag": "EXP",
              "side": "SHORT",
              "worstDrawdownPct": 0.0,
              "isUnderperforming": false,
              "confidence": {
                "n": 0,
                "wins": 0,
                "winRatePct": 0.0,
                "wilsonCiLowPct": 0.0,
                "wilsonCiHighPct": 0.0,
                "rawMeanPct": 0.0,
                "medianPct": 0.0,
                "winsorizedMeanPct": 0.0,
                "bootstrapMeanCiLowPct": 0.0,
                "bootstrapMeanCiHighPct": 0.0,
                "probMeanGtZero": 0.0,
                "clusteredSharePct": 0.0,
                "sampleQuality": "INSUFFICIENT",
                "effectiveN": 0,
                "isOutlierSensitive": false
              },
              "operationalState": "NO_DATA",
              "researchState": "NOT_EVALUABLE",
              "stability": "NOT_EVALUABLE",
              "botTradesCount": 0
            },
            {
              "ruleId": "chasing_longs",
              "ruleName": "Chasing Longs",
              "enabled": true,
              "tag": "LONG",
              "side": "LONG",
              "worstDrawdownPct": 19.2,
              "isUnderperforming": true,
              "confidence": {
                "n": 24,
                "wins": 8,
                "winRatePct": 33.3,
                "wilsonCiLowPct": 18.0,
                "wilsonCiHighPct": 53.3,
                "rawMeanPct": -0.95,
                "medianPct": -0.70,
                "winsorizedMeanPct": -0.82,
                "bootstrapMeanCiLowPct": -1.65,
                "bootstrapMeanCiHighPct": -0.20,
                "probMeanGtZero": 0.09,
                "clusteredSharePct": 20.8,
                "sampleQuality": "MODERATE",
                "effectiveN": 19,
                "isOutlierSensitive": false
              },
              "isOos": {
                "hasTemporalOrder": true,
                "isTrades": 14,
                "isWinRatePct": 35.7,
                "isMeanPct": -0.40,
                "isProfitFactor": 0.65,
                "isMaxDdPct": 8.0,
                "oosTrades": 10,
                "oosWinRatePct": 30.0,
                "oosMeanPct": -1.45,
                "oosProfitFactor": 0.42,
                "oosMaxDdPct": 14.5,
                "oosRetentionRatio": null,
                "oosDeltaPct": -1.05,
                "oosStatus": "FAILED_OOS"
              },
              "operationalState": "ACTIVE_BLEEDING",
              "researchState": "DETERIORATING_EDGE",
              "stability": "DETERIORATING_EDGE",
              "botTradesCount": 16,
              "botWinRatePct": 31.3,
              "botGrossMeanPct": -1.10,
              "botNetMeanPct": -1.42
            }
          ],
          "ruleOverlapMatrix": [
            {
              "ruleIdA": "crowded_fade",
              "ruleNameA": "Crowded Liquid Exhaustion Fade",
              "ruleIdB": "awaiting_observer",
              "ruleNameB": "Awaiting Observer Rule",
              "overlapCount": 19,
              "unionCount": 50,
              "jaccardPct": 38.0
            }
          ],
          "portfolioValidation": {
            "rawFade": {
              "name": "P1: Raw Exhaustion Fade",
              "totalTrades": 240,
              "winRatePct": 62.5,
              "avgReturnPct": 0.88,
              "medianReturnPct": 0.72,
              "profitFactor": 1.62,
              "maxDrawdownPct": 24.5,
              "expectancyPct": 0.88,
              "longestLossStreak": 5,
              "confidence": {"n": 240, "wins": 150, "winRatePct": 62.5, "rawMeanPct": 0.88, "winsorizedMeanPct": 0.80, "probMeanGtZero": 0.98, "sampleQuality": "HIGH", "effectiveN": 180},
              "isOos": {"hasTemporalOrder": true, "isTrades": 144, "isWinRatePct": 61.8, "isMeanPct": 0.82, "oosTrades": 96, "oosWinRatePct": 63.5, "oosMeanPct": 0.97, "oosStatus": "SURVIVED_OOS"},
              "stability": "STABLE_EDGE"
            },
            "hardFiltered": {
              "name": "P2: Hard-Filtered Reversal",
              "totalTrades": 32,
              "winRatePct": 59.4,
              "avgReturnPct": 0.65,
              "medianReturnPct": 0.50,
              "profitFactor": 1.44,
              "maxDrawdownPct": 12.1,
              "expectancyPct": 0.65,
              "longestLossStreak": 3,
              "confidence": {"n": 32, "wins": 19, "winRatePct": 59.4, "rawMeanPct": 0.65, "winsorizedMeanPct": 0.58, "probMeanGtZero": 0.89, "sampleQuality": "MODERATE", "effectiveN": 25},
              "isOos": {"hasTemporalOrder": true, "isTrades": 19, "isWinRatePct": 63.2, "isMeanPct": 0.84, "oosTrades": 13, "oosWinRatePct": 53.8, "oosMeanPct": 0.37, "oosStatus": "WEAKENED_OOS"},
              "stability": "REGIME_DEPENDENT"
            },
            "weightedScore50": {
              "name": "P3: Weighted Score (>= 50)",
              "totalTrades": 110,
              "winRatePct": 66.4,
              "avgReturnPct": 1.24,
              "medianReturnPct": 1.02,
              "profitFactor": 1.96,
              "maxDrawdownPct": 18.0,
              "expectancyPct": 1.24,
              "longestLossStreak": 4,
              "confidence": {"n": 110, "wins": 73, "winRatePct": 66.4, "rawMeanPct": 1.24, "winsorizedMeanPct": 1.12, "probMeanGtZero": 0.99, "sampleQuality": "HIGH", "effectiveN": 82},
              "isOos": {"hasTemporalOrder": true, "isTrades": 66, "isWinRatePct": 65.2, "isMeanPct": 1.19, "oosTrades": 44, "oosWinRatePct": 68.2, "oosMeanPct": 1.32, "oosStatus": "SURVIVED_OOS"},
              "stability": "IMPROVING_EDGE"
            },
            "weightedScore60": {
              "name": "P4: Weighted Score (>= 60)",
              "totalTrades": 75,
              "winRatePct": 69.3,
              "avgReturnPct": 1.48,
              "medianReturnPct": 1.20,
              "profitFactor": 2.18,
              "maxDrawdownPct": 16.4,
              "expectancyPct": 1.48,
              "longestLossStreak": 3,
              "confidence": {"n": 75, "wins": 52, "winRatePct": 69.3, "rawMeanPct": 1.48, "winsorizedMeanPct": 1.30, "probMeanGtZero": 0.99, "sampleQuality": "HIGH", "effectiveN": 58},
              "isOos": {"hasTemporalOrder": true, "isTrades": 45, "isWinRatePct": 68.9, "isMeanPct": 1.50, "oosTrades": 30, "oosWinRatePct": 70.0, "oosMeanPct": 1.45, "oosStatus": "SURVIVED_OOS"},
              "stability": "STABLE_EDGE"
            },
            "weightedScoreTiers": [
              {"name": "Tier A (>= 70)", "totalTrades": 20, "winRatePct": 75.0, "avgReturnPct": 2.10, "confidence": {"n": 20, "effectiveN": 17, "winRatePct": 75.0, "rawMeanPct": 2.10}, "stability": "STABLE_EDGE"},
              {"name": "Tier B (60..69)", "totalTrades": 55, "winRatePct": 67.3, "avgReturnPct": 1.25, "confidence": {"n": 55, "effectiveN": 41, "winRatePct": 67.3, "rawMeanPct": 1.25}, "stability": "STABLE_EDGE"},
              {"name": "Tier C (50..59)", "totalTrades": 0, "winRatePct": 0.0, "avgReturnPct": 0.0, "confidence": {"n": 0, "effectiveN": 0}, "stability": "NOT_EVALUABLE"}
            ],
            "bullExhaustionParity": {
              "recorderBullExhaustionN": 36,
              "recorderBullExhaustionWinPct": 72.2,
              "recorderBullExhaustionMeanPct": 0.98,
              "predicateMatchedN": 36,
              "predicateMatchedWinPct": 72.2,
              "predicateMatchedMeanPct": 0.98,
              "overlappingTimestampCount": 36,
              "liveRuleSummaries": ["crowded_fade (36/36)"]
            }
          },
          "regimeDiagnostics": {
            "shortBaseline": {
              "label": "Short Baseline",
              "worstReturnPct": -16.4,
              "confidence": {"n": 240, "wins": 154, "winRatePct": 64.2, "rawMeanPct": 0.92, "winsorizedMeanPct": 0.85, "probMeanGtZero": 0.99, "sampleQuality": "HIGH", "effectiveN": 180},
              "stability": "STABLE_EDGE"
            },
            "shortMultiConditionFunnel": [],
            "shortStageSlices": [
              {"label": "BULL EXHAUSTION", "worstReturnPct": -8.2, "confidence": {"n": 36, "wins": 26, "winRatePct": 72.2, "rawMeanPct": 0.98, "winsorizedMeanPct": 0.89, "probMeanGtZero": 0.97, "sampleQuality": "MODERATE", "effectiveN": 29}, "stability": "STABLE_EDGE"}
            ],
            "shortFlowRegimeSlices": [],
            "shortVolatilitySlices": [],
            "shortTradeabilitySlices": [],
            "shortOi20bSlices": [],
            "shortOiRegimeSlices": [],
            "longBaseline": {
              "label": "Long Baseline",
              "worstReturnPct": -12.1,
              "confidence": {"n": 100, "wins": 45, "winRatePct": 45.0, "rawMeanPct": -0.18, "winsorizedMeanPct": -0.14, "probMeanGtZero": 0.31, "sampleQuality": "HIGH", "effectiveN": 78},
              "stability": "DETERIORATING_EDGE"
            },
            "longStageSlices": [
              {"label": "EARLY BULL", "worstReturnPct": -9.0, "confidence": {"n": 64, "wins": 33, "winRatePct": 51.6, "rawMeanPct": 0.22, "winsorizedMeanPct": 0.18, "probMeanGtZero": 0.76, "sampleQuality": "HIGH", "effectiveN": 51}, "stability": "REGIME_DEPENDENT"}
            ],
            "longFlowRegimeSlices": [],
            "longOiRegimeSlices": [],
            "longTradeabilitySlices": []
          },
          "symbolDiagnostics": {
            "totalDistinctSymbols": 32,
            "top1PositiveSharePct": 28.4,
            "top3PositiveSharePct": 62.1,
            "top5PositiveSharePct": 77.5,
            "top1NegativeSharePct": 22.0,
            "top3NegativeSharePct": 48.0,
            "concentrationWarning": true,
            "topContributors": [
              {"symbol": "MIRAUSDT", "rawSumPct": 44.2, "profitFactor": 3.10, "maxDrawdownPct": 5.4, "confidence": {"n": 34, "wins": 25, "winRatePct": 73.5, "rawMeanPct": 1.30, "winsorizedMeanPct": 1.15, "effectiveN": 26}, "botTradesCount": 14, "botNetMeanPct": 2.40}
            ],
            "worstDetractors": [
              {"symbol": "AIAUSDT", "rawSumPct": -14.5, "profitFactor": 0.45, "maxDrawdownPct": 16.0, "confidence": {"n": 18, "wins": 6, "winRatePct": 33.3, "rawMeanPct": -0.81, "winsorizedMeanPct": -0.68, "effectiveN": 14}, "botTradesCount": 8, "botNetMeanPct": -1.90}
            ]
          },
          "interactionDiagnostics": [
            {
              "matrixType": "Stage x OI",
              "side": "SHORT",
              "dimA": "LATE-STAGE BEAR",
              "dimB": "NEW SHORTS",
              "parentBaselineMeanPct": 0.92,
              "upliftVsParentPct": 0.78,
              "confidence": {"n": 42, "wins": 30, "winRatePct": 71.4, "rawMeanPct": 1.70, "winsorizedMeanPct": 1.45, "probMeanGtZero": 0.99, "effectiveN": 30},
              "stability": "IMPROVING_EDGE"
            }
          ],
          "executionDiagnostics": {
            "totalClosed": 48,
            "grossExpectancyPct": 2.10,
            "netExpectancyPct": 1.62,
            "totalGrossPnlUsd": 140.50,
            "totalFeesPaidUsd": 22.10,
            "totalFundingPaidUsd": 4.20,
            "totalNetPnlUsd": 114.20,
            "overallMfeCaptureRatio": 0.68,
            "overallAvgDurationMinutes": 16.5,
            "overallMedianDurationMinutes": 12.0,
            "exitReasonStats": [
              {"exitReason": "TAKE_PROFIT", "n": 28, "wins": 28, "winRatePct": 100.0, "avgGrossPnlPct": 6.20, "avgNetPnlPct": 5.65, "profitFactor": 99.0, "avgMaePct": -0.25, "mfeCaptureRatio": 0.84, "avgDurationMinutes": 18.0}
            ],
            "contradictionScoreSlices": [
              {"label": "Score >= 75", "n": 12, "wins": 6, "winRatePct": 50.0, "avgGrossPnlPct": 1.20, "avgNetPnlPct": 0.75, "avgMaePct": -0.55}
            ],
            "contradictionStreakSlices": [
              {"label": "Streak >= 3", "n": 0, "wins": 0, "winRatePct": 0.0, "avgGrossPnlPct": 0.0, "avgNetPnlPct": null, "avgMaePct": null}
            ],
            "dcaTrancheSlices": [
              {"label": "Single-Entry", "n": 48, "wins": 29, "winRatePct": 60.4, "avgGrossPnlPct": 2.10, "avgNetPnlPct": 1.62, "avgMaePct": -0.42}
            ]
          },
          "researchFindings": [
            {
              "findingId": "f1",
              "findingType": "TOXIC_CONCENTRATION",
              "dimension": "Symbol",
              "slice": "Top-3 Concentration",
              "sampleN": 34,
              "baselineMeanPct": 0.92,
              "candidateMeanPct": 1.30,
              "probMeanGtZero": 0.96,
              "confidence": {"n": 34, "effectiveN": 26},
              "warnings": ["Top-3 symbols generate 62.1% of positive edge"],
              "category": "IMMEDIATE_RISKS",
              "priorityRank": 1
            }
          ],
          "experimentCandidates": [
            {
              "candidateId": "c1",
              "candidateName": "OI Fade Strict v2",
              "side": "SHORT",
              "sliceLabel": "NEW SHORTS",
              "logicSummary": "CROWD>=70 & OI=NEW_SHORTS -> SHORT",
              "incumbentName": "Crowded Fade",
              "incumbentMeanPct": 1.25,
              "status": "ADVANCE_TO_VALIDATION",
              "statusReason": "Passed IS+OOS checks",
              "confidence": {"n": 55, "wins": 39, "winRatePct": 70.9, "rawMeanPct": 1.68, "probMeanGtZero": 0.98, "effectiveN": 41},
              "isOos": {"hasTemporalOrder": true, "isTrades": 33, "isMeanPct": 1.72, "oosTrades": 22, "oosMeanPct": 1.61, "oosStatus": "SURVIVED_OOS"},
              "stability": "STABLE_EDGE",
              "isExecutable": true
            },
            {
              "candidateId": "c2",
              "candidateName": "Thin-Ask Micro",
              "side": "SHORT",
              "sliceLabel": "THIN-BID DROP",
              "logicSummary": "FLOW=THIN_BID -> SHORT",
              "incumbentName": "Crowded Fade",
              "incumbentMeanPct": 1.25,
              "status": "RETEST",
              "statusReason": "Insufficient OOS sample",
              "confidence": {"n": 18, "wins": 11, "winRatePct": 61.1, "rawMeanPct": 0.72, "probMeanGtZero": 0.81, "effectiveN": 14},
              "isOos": {"hasTemporalOrder": true, "isTrades": 11, "isMeanPct": 0.85, "oosTrades": 7, "oosMeanPct": 0.51, "oosStatus": "WEAKENED_OOS"},
              "stability": "REGIME_DEPENDENT",
              "isExecutable": false
            },
            {
              "candidateId": "c3",
              "candidateName": "Chasing Longs",
              "side": "LONG",
              "sliceLabel": "DISTRIBUTION",
              "logicSummary": "STAGE=DIST -> LONG",
              "incumbentName": "Long Baseline",
              "incumbentMeanPct": -0.18,
              "status": "REJECT",
              "statusReason": "Negative OOS expectancy",
              "confidence": {"n": 24, "wins": 8, "winRatePct": 33.3, "rawMeanPct": -0.95, "probMeanGtZero": 0.09, "effectiveN": 19},
              "isOos": {"hasTemporalOrder": true, "isTrades": 14, "isMeanPct": -0.40, "oosTrades": 10, "oosMeanPct": -1.45, "oosStatus": "FAILED_OOS"},
              "stability": "DETERIORATING_EDGE",
              "isExecutable": false
            }
          ],
          "researchDecisions": {
            "confirmedStrengths": ["Crowded Liquid Exhaustion Fade"],
            "confirmedWeaknesses": ["Chasing Longs"],
            "uncertainLowSample": ["Thin-Ask Micro (effN=14)"],
            "activeExperiments": ["Awaiting Observer Rule"],
            "candidateExperiments": ["OI Fade Strict v2"],
            "doNotModify": ["P4 Weighted Score (>= 60)"],
            "activeExperimentsWithData": ["Crowded Liquid Exhaustion Fade (n=120)"],
            "awaitingObservations": ["Awaiting Observer Rule (n=0)"],
            "rows": [
              {
                "entity": "Crowded Liquid Exhaustion Fade",
                "finding": "Positive IS+OOS edge",
                "sampleText": "120 (88)",
                "evidence": "P(>0)=0.99, SURVIVED_OOS",
                "risk": "OUTLIER_SENSITIVE",
                "state": "ACTIVE_HEALTHY",
                "recommendedAction": "Keep active"
              },
              {
                "entity": "Awaiting Observer Rule",
                "finding": "No resolved signals yet",
                "sampleText": "0 (0)",
                "evidence": "--",
                "risk": "INSUFFICIENT_SAMPLE",
                "state": "NO_DATA",
                "recommendedAction": "Collect >= 20 samples"
              }
            ]
          },
          "deltaFromPrevious": {
            "previousGeneratedAtMs": 1796900000000,
            "previousStatus": "WATCH",
            "deltaResolvedSignals": 18,
            "deltaShortBaselineMeanPct": 0.05,
            "deltaLongBaselineMeanPct": -0.02,
            "deltaActivePortfolioPf": 0.04,
            "deltaActivePortfolioOosMeanPct": 0.06,
            "deltaBotClosedTrades": 4,
            "deltaBotNetExpectancyPct": 0.12,
            "newlyBleedingRules": ["Chasing Longs"],
            "newlyHealthyRules": [],
            "summaryLine": "Delta +18 resolved vs prev"
          }
        }
    """.trimIndent()

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            @Suppress("UNCHECKED_CAST") (data[key] as? MutableSet<String>) ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = EditorImpl()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private inner class EditorImpl : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) data.clear()
                for ((k, v) in pending) {
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }
    }
}
