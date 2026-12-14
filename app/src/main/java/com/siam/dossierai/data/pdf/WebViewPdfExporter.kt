package com.siam.dossierai.data.pdf

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.print.PdfPrintBridge
import android.print.PrintAttributes
import android.provider.MediaStore
import android.view.View
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Renders HTML5 + Print CSS into a crisp vector-text A4 PDF via an off-screen Chromium WebView.
 * Caller must ensure any native llama.cpp model context is unloaded before invoking [exportHtmlToPdf].
 */
class WebViewPdfExporter(private val context: Context) {

    data class ExportedPdf(
        val file: File,
        val fileProviderUri: Uri,
        val sizeBytes: Long
    )

    suspend fun exportHtmlToPdf(
        html: String,
        titleSlug: String
    ): ExportedPdf = withContext(Dispatchers.Main) {
        val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val safeSlug = titleSlug
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(40)
            .ifEmpty { "dossier_report" }
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outputFile = File(exportsDir, "${safeSlug}_${timestamp}.pdf")

        val generatedFile = renderWithOffscreenWebView(html, outputFile)
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            generatedFile
        )
        ExportedPdf(
            file = generatedFile,
            fileProviderUri = uri,
            sizeBytes = generatedFile.length()
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun renderWithOffscreenWebView(
        html: String,
        outputFile: File
    ): File = suspendCancellableCoroutine { continuation ->
        val mainHandler = Handler(Looper.getMainLooper())
        val cancellationSignal = CancellationSignal()
        val webView = WebView(context)
        var completed = false

        fun cleanupWebView() {
            mainHandler.post {
                try {
                    webView.stopLoading()
                    webView.loadUrl("about:blank")
                    webView.clearHistory()
                    webView.removeAllViews()
                    webView.destroy()
                } catch (_: Throwable) {
                }
            }
        }

        continuation.invokeOnCancellation {
            cancellationSignal.cancel()
            cleanupWebView()
        }

        with(webView.settings) {
            javaScriptEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            loadsImagesAutomatically = true
            useWideViewPort = true
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_NO_CACHE
        }

        // Pre-size WebView to A4 @ 96 DPI (794 x 1123 px) so CSS layout resolves cleanly off-screen
        val widthSpec = View.MeasureSpec.makeMeasureSpec(794, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(1123, View.MeasureSpec.EXACTLY)
        webView.measure(widthSpec, heightSpec)
        webView.layout(0, 0, 794, 1123)

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                if (completed || url == "about:blank") return

                // Give Chromium one frame to finalize layout tree before creating print adapter
                mainHandler.post {
                    if (completed) return@post
                    try {
                        val adapter = view.createPrintDocumentAdapter("DossierAI_Diagnostic")
                        val printAttributes = PrintAttributes.Builder()
                            .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                            .setResolution(PrintAttributes.Resolution("dossier_pdf", "PDF", 300, 300))
                            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                            .build()

                        PdfPrintBridge.writePdf(
                            adapter,
                            printAttributes,
                            outputFile,
                            cancellationSignal,
                            object : PdfPrintBridge.Callback {
                                override fun onSuccess(file: File) {
                                    if (!completed) {
                                        completed = true
                                        cleanupWebView()
                                        continuation.resume(file)
                                    }
                                }

                                override fun onFailure(reason: String) {
                                    if (!completed) {
                                        completed = true
                                        cleanupWebView()
                                        continuation.resumeWithException(IllegalStateException(reason))
                                    }
                                }
                            }
                        )
                    } catch (t: Throwable) {
                        if (!completed) {
                            completed = true
                            cleanupWebView()
                            continuation.resumeWithException(t)
                        }
                    }
                }
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                if (!completed && request.isForMainFrame) {
                    completed = true
                    cleanupWebView()
                    continuation.resumeWithException(
                        IllegalStateException("WebView load error: ${error.description}")
                    )
                }
            }
        }

        webView.loadDataWithBaseURL(
            "https://dossierai.local/",
            html,
            "text/html",
            "UTF-8",
            null
        )
    }

    suspend fun saveToDownloads(pdfFile: File): Uri = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val contentValues = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, pdfFile.name)
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/DossierAI")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
            ?: throw IllegalStateException("Unable to create entry in MediaStore.Downloads")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(pdfFile).use { input ->
                    input.copyTo(out)
                }
            } ?: throw IllegalStateException("Unable to open output stream for Downloads URI")

            contentValues.clear()
            contentValues.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, contentValues, null, null)
            uri
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
    }
}
