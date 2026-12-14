#include <android/log.h>
#include <jni.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>

#include "chat.h"
#include "common.h"
#include "llama.h"
#include "sampling.h"

#define LOG_TAG "DossierLlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::mutex g_mutex;
std::atomic<bool> g_cancel_requested{false};
bool g_backend_initialized = false;
llama_model * g_model = nullptr;
FILE * g_model_file = nullptr;

void android_llama_log(ggml_log_level level, const char * text, void * /*user_data*/) {
    if (!text) return;
    switch (level) {
        case GGML_LOG_LEVEL_ERROR:
            __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, "%s", text);
            break;
        case GGML_LOG_LEVEL_WARN:
            __android_log_print(ANDROID_LOG_WARN, LOG_TAG, "%s", text);
            break;
        default:
            break;
    }
}

void ensure_backend_initialized() {
    if (!g_backend_initialized) {
        llama_log_set(android_llama_log, nullptr);
        ggml_backend_load_all();
        llama_backend_init();
        g_backend_initialized = true;
        LOGI("llama.cpp backend initialized (backends=%zu)", ggml_backend_reg_count());
    }
}

void unload_locked() {
    if (g_model != nullptr) {
        llama_model_free(g_model);
        g_model = nullptr;
        LOGI("Unloaded native llama_model");
    }
    if (g_model_file != nullptr) {
        std::fclose(g_model_file);
        g_model_file = nullptr;
        LOGI("Closed GGUF FILE descriptor");
    }
}

llama_model_params make_model_params() {
    llama_model_params params = llama_model_default_params();
    params.n_gpu_layers = 0; // CPU inference on Snapdragon 870
    params.load_mode = LLAMA_LOAD_MODE_MMAP; // useMmap = true to avoid swap paging
    params.use_extra_bufts = true;
    return params;
}

llama_context * create_inference_context(
        llama_model * model,
        uint32_t requested_ctx,
        uint32_t requested_batch,
        int32_t requested_threads,
        bool use_q8_v_cache) {
    llama_context_params ctx_params = llama_context_default_params();
    const int32_t trained_ctx = llama_model_n_ctx_train(model);
    const uint32_t target_ctx = trained_ctx > 0
        ? std::min<uint32_t>(requested_ctx, static_cast<uint32_t>(trained_ctx))
        : requested_ctx;
    const uint32_t effective_batch = std::min<uint32_t>(requested_batch, target_ctx);

    ctx_params.n_ctx = target_ctx;
    ctx_params.n_batch = effective_batch;
    ctx_params.n_ubatch = effective_batch;
    ctx_params.n_threads = requested_threads;
    ctx_params.n_threads_batch = requested_threads;
    ctx_params.type_k = GGML_TYPE_Q8_0;
    ctx_params.type_v = use_q8_v_cache ? GGML_TYPE_Q8_0 : GGML_TYPE_F16;
    ctx_params.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
    ctx_params.no_perf = true;

    return llama_init_from_model(model, ctx_params);
}

std::string format_extraction_prompt(llama_model * model, const std::string & user_prompt) {
    const std::string system_instruction =
        "You are a precision quantitative diagnostic report parser. Convert input text into valid compact JSON matching the GBNF ReportDocument schema.";

    const char * raw_tmpl = llama_model_chat_template(model, nullptr);
    llama_chat_message msgs[2] = {
        {"system", system_instruction.c_str()},
        {"user", user_prompt.c_str()}
    };

    if (raw_tmpl != nullptr && raw_tmpl[0] != '\0') {
        std::vector<char> buf(user_prompt.size() * 2 + 1024);
        int32_t len = llama_chat_apply_template(raw_tmpl, msgs, 2, true, buf.data(), static_cast<int32_t>(buf.size()));
        if (len > static_cast<int32_t>(buf.size())) {
            buf.resize(static_cast<size_t>(len) + 1);
            len = llama_chat_apply_template(raw_tmpl, msgs, 2, true, buf.data(), static_cast<int32_t>(buf.size()));
        }
        if (len > 0) {
            return std::string(buf.data(), static_cast<size_t>(len));
        }

        // Fallback via Jinja chat templates if C template helper did not recognize the template
        try {
            auto tmpls = common_chat_templates_init(model, "");
            if (tmpls) {
                common_chat_templates_inputs inputs;
                inputs.use_jinja = true;
                inputs.add_generation_prompt = true;
                inputs.enable_thinking = false;

                common_chat_msg sys_msg;
                sys_msg.role = "system";
                sys_msg.content = system_instruction;
                inputs.messages.push_back(std::move(sys_msg));

                common_chat_msg usr_msg;
                usr_msg.role = "user";
                usr_msg.content = user_prompt;
                inputs.messages.push_back(std::move(usr_msg));

                common_chat_params rendered = common_chat_templates_apply(tmpls.get(), inputs);
                std::string formatted = rendered.prompt.str();
                if (!formatted.empty()) {
                    return formatted;
                }
            }
        } catch (const std::exception & e) {
            LOGW("common_chat_templates fallback failed: %s", e.what());
        }
    } else {
        // Default ChatML template when model metadata omits tokenizer.chat_template
        std::vector<char> buf(user_prompt.size() * 2 + 1024);
        int32_t len = llama_chat_apply_template(nullptr, msgs, 2, true, buf.data(), static_cast<int32_t>(buf.size()));
        if (len > static_cast<int32_t>(buf.size())) {
            buf.resize(static_cast<size_t>(len) + 1);
            len = llama_chat_apply_template(nullptr, msgs, 2, true, buf.data(), static_cast<int32_t>(buf.size()));
        }
        if (len > 0) {
            return std::string(buf.data(), static_cast<size_t>(len));
        }
    }

    return system_instruction + "\n\nInput:\n" + user_prompt + "\n\nJSON:\n";
}

bool is_valid_utf8(const std::string & str) {
    const auto * bytes = reinterpret_cast<const unsigned char *>(str.data());
    size_t i = 0;
    const size_t n = str.size();
    while (i < n) {
        int num = 0;
        if ((bytes[i] & 0x80) == 0x00) num = 1;
        else if ((bytes[i] & 0xE0) == 0xC0) num = 2;
        else if ((bytes[i] & 0xF0) == 0xE0) num = 3;
        else if ((bytes[i] & 0xF8) == 0xF0) num = 4;
        else return false;

        if (i + num > n) return false;
        for (int j = 1; j < num; ++j) {
            if ((bytes[i + j] & 0xC0) != 0x80) return false;
        }
        i += static_cast<size_t>(num);
    }
    return true;
}

jstring utf8_to_jstring(JNIEnv * env, const std::string & utf8) {
    std::vector<jchar> utf16;
    utf16.reserve(utf8.size());
    const auto * bytes = reinterpret_cast<const unsigned char *>(utf8.data());
    const size_t n = utf8.size();
    size_t i = 0;
    while (i < n) {
        uint32_t cp = 0xFFFD;
        unsigned char b0 = bytes[i];
        if ((b0 & 0x80) == 0x00) {
            cp = b0;
            i += 1;
        } else if ((b0 & 0xE0) == 0xC0 && i + 1 < n && (bytes[i + 1] & 0xC0) == 0x80) {
            cp = ((b0 & 0x1F) << 6) | (bytes[i + 1] & 0x3F);
            i += 2;
        } else if ((b0 & 0xF0) == 0xE0 && i + 2 < n &&
                   (bytes[i + 1] & 0xC0) == 0x80 && (bytes[i + 2] & 0xC0) == 0x80) {
            cp = ((b0 & 0x0F) << 12) | ((bytes[i + 1] & 0x3F) << 6) | (bytes[i + 2] & 0x3F);
            i += 3;
        } else if ((b0 & 0xF8) == 0xF0 && i + 3 < n &&
                   (bytes[i + 1] & 0xC0) == 0x80 && (bytes[i + 2] & 0xC0) == 0x80 &&
                   (bytes[i + 3] & 0xC0) == 0x80) {
            cp = ((b0 & 0x07) << 18) | ((bytes[i + 1] & 0x3F) << 12) |
                 ((bytes[i + 2] & 0x3F) << 6) | (bytes[i + 3] & 0x3F);
            i += 4;
        } else {
            i += 1;
        }

        if (cp <= 0xFFFF) {
            if (cp >= 0xD800 && cp <= 0xDFFF) cp = 0xFFFD;
            utf16.push_back(static_cast<jchar>(cp));
        } else if (cp <= 0x10FFFF) {
            cp -= 0x10000;
            utf16.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            utf16.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        } else {
            utf16.push_back(0xFFFD);
        }
    }
    return env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
}

class TelemetryEmitter {
public:
    TelemetryEmitter(JNIEnv * env, jobject callback)
        : m_env(env), m_callback(callback) {
        if (m_env != nullptr && m_callback != nullptr) {
            jclass cls = m_env->GetObjectClass(m_callback);
            if (cls != nullptr) {
                m_onStageChanged = m_env->GetMethodID(
                    cls, "onStageChanged", "(Ljava/lang/String;Ljava/lang/String;)V");
                m_onProgress = m_env->GetMethodID(
                    cls, "onProgress", "(Ljava/lang/String;IIFJ)V");
                m_onTokenChunk = m_env->GetMethodID(
                    cls, "onTokenChunk", "(Ljava/lang/String;)V");
                m_onComplete = m_env->GetMethodID(
                    cls, "onComplete", "(Ljava/lang/String;IIJJ)V");
                m_env->DeleteLocalRef(cls);
            }
            clearExceptionIfAny();
        }
    }

    void stage(const std::string & stageName, const std::string & detail) const {
        if (m_env == nullptr || m_callback == nullptr || m_onStageChanged == nullptr) return;
        jstring jStage = utf8_to_jstring(m_env, stageName);
        jstring jDetail = utf8_to_jstring(m_env, detail);
        if (jStage != nullptr && jDetail != nullptr) {
            m_env->CallVoidMethod(m_callback, m_onStageChanged, jStage, jDetail);
            clearExceptionIfAny();
        }
        if (jStage != nullptr) m_env->DeleteLocalRef(jStage);
        if (jDetail != nullptr) m_env->DeleteLocalRef(jDetail);
    }

    void progress(const std::string & stageName, int32_t current, int32_t total,
                  float tokensPerSec, int64_t elapsedMs) const {
        if (m_env == nullptr || m_callback == nullptr || m_onProgress == nullptr) return;
        jstring jStage = utf8_to_jstring(m_env, stageName);
        if (jStage != nullptr) {
            m_env->CallVoidMethod(
                m_callback,
                m_onProgress,
                jStage,
                static_cast<jint>(current),
                static_cast<jint>(total),
                static_cast<jfloat>(tokensPerSec),
                static_cast<jlong>(elapsedMs));
            clearExceptionIfAny();
            m_env->DeleteLocalRef(jStage);
        }
    }

    void tokenChunk(const std::string & chunk) const {
        if (m_env == nullptr || m_callback == nullptr || m_onTokenChunk == nullptr || chunk.empty()) return;
        jstring jChunk = utf8_to_jstring(m_env, chunk);
        if (jChunk != nullptr) {
            m_env->CallVoidMethod(m_callback, m_onTokenChunk, jChunk);
            clearExceptionIfAny();
            m_env->DeleteLocalRef(jChunk);
        }
    }

    void complete(const std::string & stopReason, int32_t promptTokens, int32_t generatedTokens,
                  int64_t prefillMs, int64_t decodeMs) const {
        if (m_env == nullptr || m_callback == nullptr || m_onComplete == nullptr) return;
        jstring jReason = utf8_to_jstring(m_env, stopReason);
        if (jReason != nullptr) {
            m_env->CallVoidMethod(
                m_callback,
                m_onComplete,
                jReason,
                static_cast<jint>(promptTokens),
                static_cast<jint>(generatedTokens),
                static_cast<jlong>(prefillMs),
                static_cast<jlong>(decodeMs));
            clearExceptionIfAny();
            m_env->DeleteLocalRef(jReason);
        }
    }

private:
    void clearExceptionIfAny() const {
        if (m_env->ExceptionCheck()) {
            m_env->ExceptionClear();
        }
    }

    JNIEnv * m_env = nullptr;
    jobject m_callback = nullptr;
    jmethodID m_onStageChanged = nullptr;
    jmethodID m_onProgress = nullptr;
    jmethodID m_onTokenChunk = nullptr;
    jmethodID m_onComplete = nullptr;
};

int64_t elapsed_ms_since(std::chrono::steady_clock::time_point t0) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - t0
    ).count();
}

class JsonRootCompletionTracker {
public:
    void feed(const std::string & chunk) {
        for (char c : chunk) {
            if (complete_) break;
            if (in_string_) {
                if (escaped_) {
                    escaped_ = false;
                } else if (c == '\\') {
                    escaped_ = true;
                } else if (c == '"') {
                    in_string_ = false;
                }
                continue;
            }
            if (c == '"') {
                in_string_ = true;
            } else if (c == '{') {
                started_ = true;
                depth_++;
            } else if (c == '}' && started_) {
                depth_--;
                if (depth_ <= 0) {
                    complete_ = true;
                }
            }
        }
    }

    bool is_complete() const { return complete_; }

private:
    bool started_ = false;
    bool in_string_ = false;
    bool escaped_ = false;
    int depth_ = 0;
    bool complete_ = false;
};

std::string sanitize_gbnf_grammar(std::string g) {
    if (g.size() >= 3 &&
        static_cast<unsigned char>(g[0]) == 0xEF &&
        static_cast<unsigned char>(g[1]) == 0xBB &&
        static_cast<unsigned char>(g[2]) == 0xBF) {
        g.erase(0, 3);
    }
    g.erase(std::remove(g.begin(), g.end(), '\r'), g.end());
    g.erase(std::remove(g.begin(), g.end(), '\0'), g.end());
    return g;
}

std::string diagnose_gbnf_failure(const std::string & g) {
    std::istringstream iss(g);
    std::string line;
    int line_no = 0;
    bool has_root = false;
    int paren_depth = 0;
    while (std::getline(iss, line)) {
        ++line_no;
        size_t first_non_ws = line.find_first_not_of(" \t");
        if (first_non_ws == std::string::npos || line[first_non_ws] == '#') {
            continue;
        }
        if (paren_depth == 0) {
            if (line.find("::=") == std::string::npos) {
                return "line " + std::to_string(line_no) + " missing '::=': " + line.substr(0, 64);
            }
            if (line.compare(first_non_ws, 4, "root") == 0) {
                has_root = true;
            }
        }
        bool in_quote = false;
        bool in_class = false;
        bool esc = false;
        for (size_t i = first_non_ws; i < line.size(); ++i) {
            char c = line[i];
            if (esc) { esc = false; continue; }
            if (c == '\\') { esc = true; continue; }
            if (in_quote) { if (c == '"') in_quote = false; continue; }
            if (in_class) { if (c == ']') in_class = false; continue; }
            if (c == '"') in_quote = true;
            else if (c == '[') in_class = true;
            else if (c == '(') paren_depth++;
            else if (c == ')') paren_depth--;
        }
        if (in_quote || in_class) {
            return "line " + std::to_string(line_no) + " unterminated literal/class: " + line.substr(0, 64);
        }
    }
    if (paren_depth != 0) {
        return "unbalanced parentheses in grammar";
    }
    if (!has_root) {
        return "missing 'root' rule";
    }
    return "syntax or undefined symbol in grammar (len=" + std::to_string(g.size()) + ")";
}

} // namespace

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_siam_dossierai_data_llm_LlamaNativeBridge_loadModel(
        JNIEnv * env,
        jobject /*thiz*/,
        jstring j_model_path) {
    if (j_model_path == nullptr) return JNI_FALSE;

    const char * path_cstr = env->GetStringUTFChars(j_model_path, nullptr);
    if (path_cstr == nullptr) return JNI_FALSE;
    std::string model_path(path_cstr);
    env->ReleaseStringUTFChars(j_model_path, path_cstr);

    std::lock_guard<std::mutex> lock(g_mutex);
    ensure_backend_initialized();
    unload_locked();

    LOGI("Loading GGUF model via mmap from path: %s", model_path.c_str());
    llama_model_params mparams = make_model_params();
    g_model = llama_model_load_from_file(model_path.c_str(), mparams);
    if (g_model == nullptr) {
        LOGE("llama_model_load_from_file failed for %s", model_path.c_str());
        return JNI_FALSE;
    }

    return JNI_TRUE;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_siam_dossierai_data_llm_LlamaNativeBridge_loadModelFromFd(
        JNIEnv * /*env*/,
        jobject /*thiz*/,
        jint fd) {
    if (fd < 0) return JNI_FALSE;

    std::lock_guard<std::mutex> lock(g_mutex);
    ensure_backend_initialized();
    unload_locked();

    // Duplicate fd so caller ParcelFileDescriptor can be closed independently
    int dup_fd = dup(fd);
    if (dup_fd < 0) {
        LOGE("dup(fd=%d) failed", fd);
        return JNI_FALSE;
    }

    FILE * fp = fdopen(dup_fd, "rb");
    if (fp == nullptr) {
        close(dup_fd);
        LOGE("fdopen failed for dup_fd=%d", dup_fd);
        return JNI_FALSE;
    }

    LOGI("Loading GGUF model via mmap from fd=%d", dup_fd);
    llama_model_params mparams = make_model_params();
    llama_model * loaded = llama_model_load_from_file_ptr(fp, mparams);
    if (loaded == nullptr) {
        std::fclose(fp);
        LOGE("llama_model_load_from_file_ptr failed");
        return JNI_FALSE;
    }

    g_model_file = fp;
    g_model = loaded;
    return JNI_TRUE;
}

extern "C"
JNIEXPORT void JNICALL
Java_com_siam_dossierai_data_llm_LlamaNativeBridge_cancelGeneration(
        JNIEnv * /*env*/,
        jobject /*thiz*/) {
    g_cancel_requested.store(true, std::memory_order_release);
    LOGI("Edge AI cancellation requested");
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_siam_dossierai_data_llm_LlamaNativeBridge_generateStructuredJson(
        JNIEnv * env,
        jobject /*thiz*/,
        jstring j_prompt,
        jstring j_grammar,
        jint j_context_size,
        jint j_max_output_tokens,
        jint j_threads,
        jint j_batch_size,
        jobject j_callback) {
    TelemetryEmitter emitter(env, j_callback);

    if (j_prompt == nullptr || j_grammar == nullptr) {
        emitter.stage("FAILED", "Invalid JNI arguments");
        return utf8_to_jstring(env, "ERROR: invalid_jni_arguments");
    }

    const char * prompt_cstr = env->GetStringUTFChars(j_prompt, nullptr);
    const char * grammar_cstr = env->GetStringUTFChars(j_grammar, nullptr);
    std::string user_prompt(prompt_cstr ? prompt_cstr : "");
    std::string grammar_str = sanitize_gbnf_grammar(grammar_cstr ? grammar_cstr : "");
    if (prompt_cstr) env->ReleaseStringUTFChars(j_prompt, prompt_cstr);
    if (grammar_cstr) env->ReleaseStringUTFChars(j_grammar, grammar_cstr);

    const uint32_t requested_ctx = static_cast<uint32_t>(std::clamp<int32_t>(j_context_size, 512, 32768));
    const int32_t requested_threads = std::clamp<int32_t>(j_threads, 1, 8);
    const uint32_t requested_batch = static_cast<uint32_t>(std::clamp<int32_t>(j_batch_size, 64, 2048));
    const int32_t requested_max_output = static_cast<int32_t>(j_max_output_tokens);

    std::lock_guard<std::mutex> lock(g_mutex);
    g_cancel_requested.store(false, std::memory_order_release);

    if (g_model == nullptr) {
        LOGE("generateStructuredJson called with no model loaded");
        emitter.stage("FAILED", "No GGUF model loaded");
        return utf8_to_jstring(env, "ERROR: model_not_loaded");
    }

    llama_context * ctx = create_inference_context(
        g_model, requested_ctx, requested_batch, requested_threads, /*use_q8_v_cache=*/true);
    if (ctx == nullptr) {
        LOGW("Context init with q8_0 V-cache failed; retrying with q8_0 K-cache + f16 V-cache");
        ctx = create_inference_context(
            g_model, requested_ctx, requested_batch, requested_threads, /*use_q8_v_cache=*/false);
    }
    if (ctx == nullptr) {
        LOGE("Failed to initialize llama_context");
        emitter.stage("FAILED", "ERROR: null_context");
        return utf8_to_jstring(env, "ERROR: null_context");
    }

    struct ContextGuard {
        llama_context * ptr;
        common_sampler * sampler = nullptr;
        ~ContextGuard() {
            if (sampler) common_sampler_free(sampler);
            if (ptr) llama_free(ptr);
        }
    } guard{ctx, nullptr};

    const uint32_t n_ctx = llama_n_ctx(ctx);
    const uint32_t n_batch = std::min<uint32_t>(requested_batch, n_ctx);
    const llama_vocab * vocab = llama_model_get_vocab(g_model);

    const std::string formatted_prompt = format_extraction_prompt(g_model, user_prompt);
    const std::vector<llama_token> prompt_tokens = common_tokenize(ctx, formatted_prompt, true, true);

    if (prompt_tokens.empty()) {
        LOGE("Tokenized prompt is empty");
        emitter.stage("FAILED", "ERROR: empty_prompt_tokens");
        return utf8_to_jstring(env, "ERROR: empty_prompt_tokens");
    }

    const size_t output_reserve = (requested_max_output > 0)
        ? std::min<size_t>(2048u, static_cast<size_t>(requested_max_output))
        : 256u;
    const size_t max_prompt_tokens = (n_ctx > output_reserve) ? (n_ctx - output_reserve) : 0u;
    if (prompt_tokens.size() >= max_prompt_tokens) {
        const std::string err = "ERROR: prompt_exceeds_context (prompt=" +
            std::to_string(prompt_tokens.size()) + ", n_ctx=" +
            std::to_string(n_ctx) + " — increase Context Window)";
        LOGE("%s", err.c_str());
        emitter.stage("FAILED", err);
        emitter.complete("PROMPT_EXCEEDS_CONTEXT", static_cast<int32_t>(prompt_tokens.size()), 0, 0, 0);
        return utf8_to_jstring(env, err);
    }

    const int32_t total_prompt_tokens = static_cast<int32_t>(prompt_tokens.size());
    emitter.stage("INIT_GRAMMAR", "Compiling GBNF grammar constraints");

    common_params_sampling sparams;
    sparams.temp = 0.15f;
    sparams.top_p = 0.90f;
    sparams.top_k = 40;
    sparams.min_p = 0.05f;
    if (!grammar_str.empty()) {
        sparams.grammar = common_grammar(COMMON_GRAMMAR_TYPE_USER, grammar_str);
    }

    try {
        guard.sampler = common_sampler_init(g_model, sparams);
    } catch (const std::exception & e) {
        const std::string detail = grammar_str.empty() ? std::string("none") : diagnose_gbnf_failure(grammar_str);
        LOGE("Failed to initialize GBNF sampler: %s (%s)", e.what(), detail.c_str());
        const std::string err = std::string("ERROR: grammar_init_failed: ") + e.what() + " [" + detail + "]";
        emitter.stage("FAILED", err);
        emitter.complete("GRAMMAR_ERROR", total_prompt_tokens, 0, 0, 0);
        return utf8_to_jstring(env, err);
    }
    if (guard.sampler == nullptr) {
        const std::string detail = grammar_str.empty() ? std::string("none") : diagnose_gbnf_failure(grammar_str);
        LOGE("common_sampler_init returned null (%s)", detail.c_str());
        const std::string err = std::string("ERROR: grammar_init_failed: null sampler [") + detail + "]";
        emitter.stage("FAILED", err);
        emitter.complete("GRAMMAR_ERROR", total_prompt_tokens, 0, 0, 0);
        return utf8_to_jstring(env, err);
    }

    const auto total_start = std::chrono::steady_clock::now();
    const auto prefill_start = total_start;

    emitter.stage(
        "PREFILLING",
        "Evaluating " + std::to_string(total_prompt_tokens) + " tokens (n_ctx=" +
        std::to_string(n_ctx) + ", threads=" + std::to_string(requested_threads) +
        ", batch=" + std::to_string(n_batch) + ")"
    );
    emitter.progress("PREFILLING", 0, total_prompt_tokens, 0.0f, 0);

    common_batch batch(ctx);
    for (size_t i = 0; i < prompt_tokens.size(); i += n_batch) {
        if (g_cancel_requested.load(std::memory_order_acquire)) {
            const int64_t prefill_ms = elapsed_ms_since(prefill_start);
            emitter.stage("CANCELLED", "Cancelled during prompt prefill");
            emitter.complete("CANCELLED", static_cast<int32_t>(i), 0, prefill_ms, 0);
            return utf8_to_jstring(env, "ERROR: cancelled_by_user");
        }

        const size_t cur = std::min<size_t>(n_batch, prompt_tokens.size() - i);
        batch.clear();
        for (size_t j = 0; j < cur; ++j) {
            const bool want_logit = (i + j + 1 == prompt_tokens.size());
            batch.add(prompt_tokens[i + j], static_cast<llama_pos>(i + j), 0, want_logit);
        }
        const int32_t rc = llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
        if (rc != 0) {
            const int64_t prefill_ms = elapsed_ms_since(prefill_start);
            LOGE("Prompt decode failed at offset %zu (rc=%d)", i, rc);
            const std::string err = "ERROR: prompt_eval_failed (tokens=" + std::to_string(total_prompt_tokens) +
                ", n_ctx=" + std::to_string(n_ctx) + ")";
            emitter.stage("FAILED", err);
            emitter.complete("PROMPT_EVAL_ERROR", static_cast<int32_t>(i), 0, prefill_ms, 0);
            return utf8_to_jstring(env, err);
        }

        const int32_t processed = static_cast<int32_t>(i + cur);
        const int64_t prefill_elapsed = std::max<int64_t>(1, elapsed_ms_since(prefill_start));
        const float prefill_tps = static_cast<float>(processed) * 1000.0f / static_cast<float>(prefill_elapsed);
        emitter.progress("PREFILLING", processed, total_prompt_tokens, prefill_tps, elapsed_ms_since(total_start));
    }

    const int64_t prefill_ms = elapsed_ms_since(prefill_start);
    llama_pos cur_pos = static_cast<llama_pos>(prompt_tokens.size());
    std::ostringstream output;
    std::string pending_utf8;
    JsonRootCompletionTracker tracker;

    const int32_t available_gen = static_cast<int32_t>(n_ctx) - total_prompt_tokens - 64;
    const int32_t effective_max_tokens = (requested_max_output <= 0)
        ? std::max<int32_t>(256, available_gen)
        : std::min<int32_t>(requested_max_output, std::max<int32_t>(256, available_gen));
    const int32_t gen_limit = std::min<int32_t>(
        effective_max_tokens,
        static_cast<int32_t>(n_ctx) - cur_pos - 2
    );
    if (gen_limit <= 0) {
        LOGE("No context budget left for generation (cur_pos=%d, n_ctx=%u)", cur_pos, n_ctx);
        const std::string err = "ERROR: prompt_exceeds_context (prompt=" +
            std::to_string(total_prompt_tokens) + ", n_ctx=" + std::to_string(n_ctx) +
            " — increase Context Window)";
        emitter.stage("FAILED", err);
        emitter.complete("PROMPT_EXCEEDS_CONTEXT", total_prompt_tokens, 0, prefill_ms, 0);
        return utf8_to_jstring(env, err);
    }

    const auto decode_start = std::chrono::steady_clock::now();
    emitter.stage("GENERATING", "Streaming GBNF-constrained JSON (max " + std::to_string(gen_limit) + " tok)");

    const bool use_grammar_first = !grammar_str.empty();
    int32_t decode_err = 0;
    int32_t generated_tokens = 0;
    bool cancelled = false;
    std::string stop_reason = "MAX_TOKENS";

    for (int32_t step = 0; step < gen_limit; ++step) {
        if (g_cancel_requested.load(std::memory_order_acquire)) {
            stop_reason = "CANCELLED";
            cancelled = true;
            break;
        }

        const llama_token next_tok = common_sampler_sample(guard.sampler, ctx, -1, use_grammar_first);
        common_sampler_accept(guard.sampler, next_tok, true);

        if (llama_vocab_is_eog(vocab, next_tok)) {
            stop_reason = "EOS";
            break;
        }

        generated_tokens++;
        const std::string piece = common_token_to_piece(ctx, next_tok, false);
        pending_utf8 += piece;

        if (is_valid_utf8(pending_utf8)) {
            output << pending_utf8;
            emitter.tokenChunk(pending_utf8);
            tracker.feed(pending_utf8);
            pending_utf8.clear();
            if (tracker.is_complete()) {
                stop_reason = "JSON_COMPLETE";
                break;
            }
        }

        if ((generated_tokens % 4) == 0) {
            const int64_t decode_elapsed = std::max<int64_t>(1, elapsed_ms_since(decode_start));
            const float decode_tps = static_cast<float>(generated_tokens) * 1000.0f / static_cast<float>(decode_elapsed);
            emitter.progress("GENERATING", generated_tokens, gen_limit, decode_tps, elapsed_ms_since(total_start));
        }

        batch.clear();
        batch.add(next_tok, cur_pos, 0, true);
        const int32_t rc = llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
        if (rc != 0) {
            LOGE("Token decode failed at step %d (rc=%d)", step, rc);
            decode_err = rc;
            stop_reason = "DECODE_ERROR";
            break;
        }
        cur_pos++;
    }

    if (!pending_utf8.empty() && is_valid_utf8(pending_utf8)) {
        output << pending_utf8;
        emitter.tokenChunk(pending_utf8);
    }

    const int64_t decode_ms = elapsed_ms_since(decode_start);
    const int64_t total_ms = elapsed_ms_since(total_start);
    const float final_decode_tps = decode_ms > 0
        ? static_cast<float>(generated_tokens) * 1000.0f / static_cast<float>(decode_ms)
        : 0.0f;

    if (cancelled) {
        emitter.progress("GENERATING", generated_tokens, gen_limit, final_decode_tps, total_ms);
        emitter.stage("CANCELLED", "Cancelled by user");
        emitter.complete("CANCELLED", total_prompt_tokens, generated_tokens, prefill_ms, decode_ms);
        return utf8_to_jstring(env, "ERROR: cancelled_by_user");
    }

    const std::string result = output.str();
    if (result.empty()) {
        if (decode_err != 0) {
            const std::string err = "ERROR: token_decode_failed (rc=" + std::to_string(decode_err) + ")";
            emitter.stage("FAILED", err);
            emitter.complete("DECODE_ERROR", total_prompt_tokens, generated_tokens, prefill_ms, decode_ms);
            return utf8_to_jstring(env, err);
        }
        LOGE("Zero tokens generated (prompt_tokens=%zu, n_ctx=%u)", prompt_tokens.size(), n_ctx);
        emitter.stage("FAILED", "ERROR: zero_tokens_generated");
        emitter.complete("ZERO_TOKENS", total_prompt_tokens, generated_tokens, prefill_ms, decode_ms);
        return utf8_to_jstring(env, "ERROR: zero_tokens_generated");
    }

    emitter.progress("GENERATING", generated_tokens, gen_limit, final_decode_tps, total_ms);
    emitter.complete(stop_reason, total_prompt_tokens, generated_tokens, prefill_ms, decode_ms);
    LOGI("Generated %zu bytes of GBNF-constrained JSON (stop=%s, prompt=%d, gen=%d, prefill=%lldms, decode=%lldms)",
         result.size(), stop_reason.c_str(), total_prompt_tokens, generated_tokens,
         static_cast<long long>(prefill_ms), static_cast<long long>(decode_ms));
    return utf8_to_jstring(env, result);
}

extern "C"
JNIEXPORT void JNICALL
Java_com_siam_dossierai_data_llm_LlamaNativeBridge_unloadModel(
        JNIEnv * /*env*/,
        jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    unload_locked();
}
