package com.siam.dossierai.data.llm

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.edit

enum class RamSafetyTier(val label: String) {
    NO_MODEL("No Model Selected"),
    SAFE_IN_RAM("RAM Safe · Fits Physical 8 GB"),
    TIGHT_RAM("Tight Fit · Close to 8 GB Cap"),
    SWAP_RISK("Swap Risk · Exceeds Recommended Size")
}

data class GgufModelInfo(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long,
    val safetyTier: RamSafetyTier
) {
    val formattedSize: String
        get() {
            if (sizeBytes <= 0L) return "Unknown size"
            val gb = sizeBytes / (1024.0 * 1024.0 * 1024.0)
            return if (gb >= 1.0) "%.2f GB".format(gb)
            else "%.0f MB".format(sizeBytes / (1024.0 * 1024.0))
        }
}

class GgufModelStore(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun savePersistedModelUri(uri: Uri): GgufModelInfo? {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            // Some SAF providers only grant transient read access; still attempt metadata resolution
        }
        prefs.edit { putString(KEY_MODEL_URI, uri.toString()) }
        return loadPersistedModelInfo()
    }

    fun loadPersistedModelInfo(): GgufModelInfo? {
        val rawUri = prefs.getString(KEY_MODEL_URI, null) ?: return null
        val uri = Uri.parse(rawUri)
        return resolveModelInfo(uri)
    }

    fun clearPersistedModel() {
        prefs.edit { remove(KEY_MODEL_URI) }
    }

    private fun resolveModelInfo(uri: Uri): GgufModelInfo? {
        return try {
            var name = uri.lastPathSegment ?: "model.gguf"
            var sizeBytes = -1L

            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) {
                        cursor.getString(nameIdx)?.let { name = it }
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }

            // Thresholds tuned for Xiaomi Pad 6 (8 GB physical RAM shared with Android/HyperOS + KV cache)
            val tier = when {
                sizeBytes <= 0L -> RamSafetyTier.SAFE_IN_RAM
                sizeBytes <= 2_600_000_000L -> RamSafetyTier.SAFE_IN_RAM
                sizeBytes <= 4_000_000_000L -> RamSafetyTier.TIGHT_RAM
                else -> RamSafetyTier.SWAP_RISK
            }

            GgufModelInfo(
                uri = uri,
                displayName = name,
                sizeBytes = sizeBytes,
                safetyTier = tier
            )
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    companion object {
        private const val PREFS_NAME = "dossier_model_prefs"
        private const val KEY_MODEL_URI = "persisted_gguf_uri"
    }
}
