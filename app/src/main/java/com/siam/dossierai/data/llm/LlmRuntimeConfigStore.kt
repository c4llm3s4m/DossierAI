package com.siam.dossierai.data.llm

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.siam.dossierai.data.parser.LmStudioReportParser
import com.siam.dossierai.ui.ParserMode

data class LmStudioConfig(
    val serverUrl: String = LmStudioReportParser.DEFAULT_SERVER_URL,
    val maxOutputTokens: Int = 2048,
    val detectedModelId: String? = null
) {
    fun sanitized(): LmStudioConfig = copy(
        serverUrl = serverUrl.trim().ifEmpty { LmStudioReportParser.DEFAULT_SERVER_URL },
        maxOutputTokens = maxOutputTokens.coerceIn(1024, 8192),
        detectedModelId = detectedModelId?.trim()?.takeIf { it.isNotEmpty() }
    )
}

class LlmRuntimeConfigStore(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    fun load(): LlmRuntimeConfig {
        return LlmRuntimeConfig(
            contextSize = prefs.getInt(KEY_CONTEXT_SIZE, LlmRuntimeConfig.DEFAULT_CONTEXT_SIZE),
            maxOutputTokens = prefs.getInt(KEY_MAX_OUTPUT_TOKENS, LlmRuntimeConfig.DEFAULT_MAX_OUTPUT_TOKENS),
            threads = prefs.getInt(KEY_THREADS, LlmRuntimeConfig.DEFAULT_THREADS),
            batchSize = prefs.getInt(KEY_BATCH_SIZE, LlmRuntimeConfig.DEFAULT_BATCH_SIZE),
            compactJson = prefs.getBoolean(KEY_COMPACT_JSON, true)
        ).sanitized()
    }

    fun save(config: LlmRuntimeConfig): LlmRuntimeConfig {
        val safe = config.sanitized()
        prefs.edit {
            putInt(KEY_CONTEXT_SIZE, safe.contextSize)
            putInt(KEY_MAX_OUTPUT_TOKENS, safe.maxOutputTokens)
            putInt(KEY_THREADS, safe.threads)
            putInt(KEY_BATCH_SIZE, safe.batchSize)
            putBoolean(KEY_COMPACT_JSON, safe.compactJson)
        }
        return safe
    }

    fun resetToRecommended(): LlmRuntimeConfig {
        return save(LlmRuntimeConfig())
    }

    fun loadParserMode(): ParserMode {
        val name = prefs.getString(KEY_PARSER_MODE, ParserMode.AUTO.name)
        return ParserMode.entries.firstOrNull { it.name == name } ?: ParserMode.AUTO
    }

    fun saveParserMode(mode: ParserMode) {
        prefs.edit { putString(KEY_PARSER_MODE, mode.name) }
    }

    fun loadLmStudioConfig(): LmStudioConfig {
        return LmStudioConfig(
            serverUrl = prefs.getString(KEY_LM_STUDIO_URL, LmStudioReportParser.DEFAULT_SERVER_URL)
                ?: LmStudioReportParser.DEFAULT_SERVER_URL,
            maxOutputTokens = prefs.getInt(KEY_LM_STUDIO_MAX_OUTPUT, 2048),
            detectedModelId = prefs.getString(KEY_LM_STUDIO_MODEL_ID, null)
        ).sanitized()
    }

    fun saveLmStudioConfig(config: LmStudioConfig): LmStudioConfig {
        val safe = config.sanitized()
        prefs.edit {
            putString(KEY_LM_STUDIO_URL, safe.serverUrl)
            putInt(KEY_LM_STUDIO_MAX_OUTPUT, safe.maxOutputTokens)
            if (safe.detectedModelId != null) {
                putString(KEY_LM_STUDIO_MODEL_ID, safe.detectedModelId)
            } else {
                remove(KEY_LM_STUDIO_MODEL_ID)
            }
        }
        return safe
    }

    companion object {
        private const val PREFS_NAME = "dossier_runtime_config_prefs"
        private const val KEY_CONTEXT_SIZE = "context_size"
        private const val KEY_MAX_OUTPUT_TOKENS = "max_output_tokens"
        private const val KEY_THREADS = "threads"
        private const val KEY_BATCH_SIZE = "batch_size"
        private const val KEY_COMPACT_JSON = "compact_json"
        private const val KEY_PARSER_MODE = "parser_mode"
        private const val KEY_LM_STUDIO_URL = "lm_studio_server_url"
        private const val KEY_LM_STUDIO_MAX_OUTPUT = "lm_studio_max_output"
        private const val KEY_LM_STUDIO_MODEL_ID = "lm_studio_detected_model_id"
    }
}
