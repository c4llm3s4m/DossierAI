---
name: dossierai-architecture
description: Comprehensive architectural guide, domain schema, hybrid parsing pipeline (Deterministic Fast-Path, On-Device llama.cpp Edge AI, and LM Studio LAN Server), and vector A4 PDF export specifications for the DossierAI Android application. Use when discussing, extending, debugging, or reviewing any part of DossierAI.
---

# DossierAI — Project Skill & Architectural Reference

**DossierAI** (`com.siam.dossierai`) is an Android Jetpack Compose tablet application designed to convert quantitative diagnostic reports (e.g., *Perp Radar Analyzer* Markdown outputs) and unstructured logs into **vector-text ISO A4 PDF dossiers**.

## 1. Target Hardware & Build Environment
- **Primary Target Device:** Xiaomi Pad 6 (`arm64-v8a`, Snapdragon 870 / Cortex-A77, 8 GB physical RAM).
- **Android SDK / Toolchain:** `compileSdk = 37`, `targetSdk = 35`, `minSdk = 29`, Kotlin `2.2.10`, AGP `9.5.3`, Compose BOM `2026.02.01`.
- **Native Build:** NDK `30.0.16248370`, CMake `4.1.2`, C++17 (`c++_static`, `-O3`), compiling `app/src/main/cpp/llama.cpp` statically with `GGML_CPU_ARM_ARCH = armv8.2-a+dotprod+fp16` into `libdossier_llama.so`.
- **Manifest Flags:** `android:largeHeap="true"`, `android:usesCleartextTraffic="true"` (for LAN LM Studio HTTP), `android.permission.INTERNET`, and `FileProvider` (`${applicationId}.fileprovider`).

---

## 2. Two-Stage Hybrid Pipeline

```text
Raw Text / Clipboard / .txt / .md / Perp Radar Sample
   │
   ▼
[Stage 1: Structure Extraction]  (Auto | Deterministic | Edge AI | LM Studio)
   ├──► DeterministicReportParser  ──► ReportDocument (fast-path, pure Kotlin)
   ├──► EdgeLlmReportParser        ──► LlmReportDto ──► ReportDocument (GGUF + GBNF)
   └──► LmStudioReportParser       ──► LlmReportDto ──► ReportDocument (LAN SSE + JSON Schema)
   │
   ├──► [RAM Guard] Unload native llama_model & close FD before WebView inflation
   ▼
[Stage 2: Deterministic Vector PDF Rendering]
   ├──► ReportHtmlBuilder          ──► HTML5 + @page A4 Print CSS + Provenance Badge
   └──► WebViewPdfExporter         ──► PdfPrintBridge (794×1123 off-screen WebView -> 300 DPI PDF)
```

---

## 3. Core Components & Source Map

### Domain Schema (`domain/model/`)
- `app/src/main/java/com/siam/dossierai/domain/model/ReportSchema.kt`
  - `ReportDocument(title, subtitle, kpis, sections)`
  - `KpiMetric(label, value, sentiment)` (`Sentiment`: `POSITIVE`, `NEGATIVE`, `NEUTRAL`)
  - Sealed `ReportSection` hierarchy (`@SerialName`):
    - `DataTableSection("data_table")`: `heading`, `columns: List<TableColumn>`, `rows: List<List<TableCell>>`, `footnote`. `ColumnSemantic` values: `TEXT`, `STATUS_BADGE`, `SAMPLE_COUNT`, `PNL_PERCENT`, `DRAWDOWN_PERCENT`, `MONOSPACE_LOGIC`.
    - `CalloutSection("callout")`: `title`, `items: List<CalloutItem>` (`label`, `value`, `detail`, `sentiment`).
    - `CodeLogicSection("code_logic")`: `heading`, `entries: List<LogicEntry>` (`name`, `expression`, `metricsSummary`).

### Flattened LLM DTO (`data/parser/` & `assets/`)
- `app/src/main/java/com/siam/dossierai/data/parser/LlmReportDto.kt`
  - Lightweight wire DTO (`LlmReportDto`, `LlmDataTableSectionDto`, `LlmCalloutSectionDto`, `LlmCodeLogicSectionDto`) used by both **Edge AI** and **LM Studio** to cut generated tokens by ~65%.
  - Table `columns` are plain `List<String>` headers and `rows` are plain `List<List<String>>` arrays.
  - `LlmReportDto.toReportDocument()` infers `ColumnSemantic` and `alignRight` from column headers (`Win%`, `Mean%`, `Avg%`, `DD%`, `Squeeze%`, `MAE%`, `MFE%`, `N`, `Trades`, `PF`, `Status`, `Logic`) and computes `TableCell.numericValue` in Kotlin.
- `app/src/main/assets/report_schema.gbnf`
  - Strict single-line `llama.cpp` GBNF grammar matching `LlmReportDto`.
  - **Syntax constraint:** `llama-grammar.cpp` terminates top-level rules on newlines outside parentheses, so every rule must remain single-line, `ws ::= [ \t\n\r]*` is allowed only in `root ::= ws object ws` (compact single-line JSON), and files must have no UTF-8 BOM or NUL bytes.

### Stage 1 Parsers (`data/parser/`)
- `DeterministicReportParser.kt`
  - Zero-latency parser for *Perp Radar Analyzer* reports and general pipe-delimited Markdown tables with KPI lines/headings.
  - Includes PDF copy-paste resilience guards: isolates `"Benchmark Candidates"` from `Weighted Score Tiers` (`Tier A`, `Tier B`, `Tier C`), assigns `"Benchmark Candidates"` to a 5-column table following tiers even if `###` was stripped, merges Section 5 execution/invalidation callouts, and restores `--` placeholders on `n=0` slices (`Streak >= 3`, `DCA 2+`).
  - Contains `SampleReports.PERP_RADAR_SAMPLE`.
- `EdgeLlmReportParser.kt`
  - Loads `.gguf` via file path or SAF `ParcelFileDescriptor`, builds a concise extraction prompt, streams GBNF-constrained JSON via `LlamaNativeBridge`, guarantees `onBeforeUnload()` + `unload()` in `finally`, and throws `EdgeAiCancelledException` on user cancellation.
- `LmStudioReportParser.kt`
  - Connects over LAN HTTP (`HttpURLConnection`) to LM Studio's OpenAI-compatible API:
    - `detectModels(baseUrl)` -> `GET $baseUrl/v1/models`
    - `parse(...)` -> `POST $baseUrl/v1/chat/completions` with `"stream": true`, `stream_options.include_usage = true`, and `response_format` (`json_schema` enforcing `LlmReportDto`, with automatic fallback to `json_object` on HTTP 400).
  - Streams SSE `data: {...}` deltas into `LlamaTelemetryCallback` and supports immediate cancellation via `HttpURLConnection.disconnect()`.

### Native JNI, Config & Keep Rules (`data/llm/`, `cpp/`, `keepRules/`)
- `app/src/main/cpp/llama_jni.cpp` & `CMakeLists.txt`
  - Memory-mapped GGUF loading (`LLAMA_LOAD_MODE_MMAP`), `Q8_0` KV cache quantization (with `F16` V-cache fallback), user-configured `n_ctx` / `maxOutputTokens` / `n_threads` / `n_batch`, explicit `ERROR: prompt_exceeds_context` rejection instead of silent mid-report truncation, `JsonRootCompletionTracker` early stop, and atomic `g_cancel_requested`.
  - `TelemetryEmitter` converts UTF-8 to UTF-16 (`NewString`) and always calls `DeleteLocalRef` + `ExceptionCheck` to prevent ART local reference exhaustion.
- `LlamaNativeBridge.kt`: Declares `LlmRuntimeConfig` (`contextSize = 8192`, `maxOutputTokens = 2048`, `threads = 4`, `batchSize = 512`, `compactJson = true`), `LlamaTelemetryCallback`, and JNI bindings.
- `GgufModelStore.kt`: Persists SAF GGUF URI and maps file size to `RamSafetyTier` (`SAFE_IN_RAM` ≤ 2.6 GB, `TIGHT_RAM` ≤ 4.0 GB, `SWAP_RISK` > 4.0 GB).
- `LlmRuntimeConfigStore.kt`: Persists `LlmRuntimeConfig`, `ParserMode`, and `LmStudioConfig` (`serverUrl` defaulting to `http://192.168.1.100:1234`, `maxOutputTokens`, `detectedModelId`) in `SharedPreferences`.
- `app/src/main/keepRules/rules.keep`: Keeps `LlamaNativeBridge` natives, `LlamaTelemetryCallback`, `domain.model.**`, and `LlmReportDto*` classes under R8.

### Stage 2 PDF Rendering (`data/pdf/` & `android/print/`)
- `ReportHtmlBuilder.kt`: Emits self-contained HTML5 + `@page { size: A4 portrait; margin: 14mm 12mm; }` CSS with `tabular-nums`, status pills, PnL/drawdown heat coloring, low-sample (`N < 10`) row muting + `*` footnote, logic operator highlighting (`&`, `&&`, `->`), 2-col/3-col callout grids, and `.engine-badge` / `.engine-fallback-note` provenance tags.
- `WebViewPdfExporter.kt` & `PdfPrintBridge.java`: Pre-sizes an off-screen `WebView` (`794 × 1123 px`, JS disabled) and calls `PrintDocumentAdapter.onLayout` / `onWrite` directly to write 300 DPI vector A4 PDFs into `cacheDir/exports/`, plus `MediaStore.Downloads` export (`Download/DossierAI`).

### UI & ViewModel (`ui/` & `MainActivity.kt`)
- `DossierViewModel.kt`: Manages `StateFlow<DossierUiState>`, debounced (`250 ms`) deterministic live previews, `EdgeAiTelemetryState`, `LmStudioConnectionState`, `activeEngineLabel` / `fallbackReason` provenance, `isWebViewPreviewSuspended` RAM guard, and `cancelEdgeAiGeneration()`.
- `DossierScreen.kt`: Edge-to-edge Compose UI (`MainActivity.kt` calls `enableEdgeToEdge()`) with aspect-aware layout (`maxWidth > maxHeight && maxWidth >= 840.dp` for 44%/56% side-by-side landscape split; segmented `Source & Engine` / `A4 Preview & Export` tabs in portrait), 4-mode parser chips, collapsible `Runtime Parameters` card, `LmStudioServerCard`, and expandable `LiveEngineConsoleCard`.

---

## 4. Critical Engineering Invariants
When discussing or modifying DossierAI, always preserve these invariants:
1. **Never modify `app/src/main/cpp/llama.cpp/`** — keep all native adaptations strictly in `llama_jni.cpp` and `CMakeLists.txt`.
2. **Sequential RAM Lifecycle** — never inflate `WebView` preview or run `WebViewPdfExporter` while `llama.cpp` holds a `llama_model` or `llama_context` in RAM.
3. **Schema Synchronization** — any change to `ReportSchema.kt` or `LlmReportDto.kt` must be mirrored in both `report_schema.gbnf` (on-device GBNF) and `LmStudioReportParser.buildFlattenedReportJsonSchema()` (LAN JSON Schema).
4. **R8 & JNI Safety** — any new class/method serialized by `kotlinx.serialization` or invoked from JNI `GetMethodID` must be annotated `@Keep` and listed in `app/src/main/keepRules/rules.keep`, and JNI loops must release local `jstring` references with `DeleteLocalRef`.
5. **Verification Commands:**
   - JVM Unit Tests: `./gradlew :app:testDebugUnitTest` (tests in `app/src/test/java/com/siam/dossierai/PipelineUnitTest.kt`).
   - Build & Deploy: `./gradlew :app:testDebugUnitTest :app:installDebug`.
