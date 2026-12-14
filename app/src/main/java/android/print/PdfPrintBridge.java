package android.print;

import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.IOException;

/**
 * Bridge in package android.print to access PrintDocumentAdapter's package-private
 * LayoutResultCallback and WriteResultCallback constructors without launching system print UI.
 */
public final class PdfPrintBridge {

    public interface Callback {
        void onSuccess(File outputFile);
        void onFailure(String reason);
    }

    private PdfPrintBridge() {
    }

    public static void writePdf(
            final PrintDocumentAdapter adapter,
            final PrintAttributes attributes,
            final File outputFile,
            final CancellationSignal cancellationSignal,
            final Callback callback
    ) {
        adapter.onStart();
        adapter.onLayout(
                null,
                attributes,
                cancellationSignal,
                new PrintDocumentAdapter.LayoutResultCallback() {
                    @Override
                    public void onLayoutFinished(PrintDocumentInfo info, boolean changed) {
                        ParcelFileDescriptor pfd = null;
                        try {
                            File parent = outputFile.getParentFile();
                            if (parent != null && !parent.exists()) {
                                //noinspection ResultOfMethodCallIgnored
                                parent.mkdirs();
                            }
                            pfd = ParcelFileDescriptor.open(
                                    outputFile,
                                    ParcelFileDescriptor.MODE_CREATE
                                            | ParcelFileDescriptor.MODE_TRUNCATE
                                            | ParcelFileDescriptor.MODE_WRITE_ONLY
                            );
                        } catch (IOException e) {
                            safeFinish(adapter);
                            callback.onFailure("Failed to open output PDF descriptor: " + e.getMessage());
                            return;
                        }

                        final ParcelFileDescriptor targetPfd = pfd;
                        adapter.onWrite(
                                new PageRange[]{PageRange.ALL_PAGES},
                                targetPfd,
                                cancellationSignal,
                                new PrintDocumentAdapter.WriteResultCallback() {
                                    @Override
                                    public void onWriteFinished(PageRange[] pages) {
                                        closeQuietly(targetPfd);
                                        safeFinish(adapter);
                                        if (outputFile.exists() && outputFile.length() > 0L) {
                                            callback.onSuccess(outputFile);
                                        } else {
                                            callback.onFailure("WebView produced an empty PDF file.");
                                        }
                                    }

                                    @Override
                                    public void onWriteFailed(CharSequence error) {
                                        closeQuietly(targetPfd);
                                        safeFinish(adapter);
                                        callback.onFailure(error != null ? error.toString() : "PDF write failed.");
                                    }

                                    @Override
                                    public void onWriteCancelled() {
                                        closeQuietly(targetPfd);
                                        safeFinish(adapter);
                                        callback.onFailure("PDF write was cancelled.");
                                    }
                                }
                        );
                    }

                    @Override
                    public void onLayoutFailed(CharSequence error) {
                        safeFinish(adapter);
                        callback.onFailure(error != null ? error.toString() : "PDF layout failed.");
                    }

                    @Override
                    public void onLayoutCancelled() {
                        safeFinish(adapter);
                        callback.onFailure("PDF layout was cancelled.");
                    }
                },
                new Bundle()
        );
    }

    private static void safeFinish(PrintDocumentAdapter adapter) {
        try {
            adapter.onFinish();
        } catch (Throwable ignored) {
        }
    }

    private static void closeQuietly(ParcelFileDescriptor pfd) {
        if (pfd != null) {
            try {
                pfd.close();
            } catch (IOException ignored) {
            }
        }
    }
}
