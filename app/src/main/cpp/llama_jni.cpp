#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

#define LOG_TAG "VectorAI"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {
std::mutex g_mutex;
llama_model * g_model = nullptr;
const llama_vocab * g_vocab = nullptr;
bool g_backend_initialized = false;
std::string g_last_llama_error;

void llama_android_log(ggml_log_level level, const char * text, void *) {
    if (text == nullptr) return;
    const int priority = level >= GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR :
                         level == GGML_LOG_LEVEL_WARN ? ANDROID_LOG_WARN :
                         ANDROID_LOG_INFO;
    __android_log_write(priority, "llama.cpp", text);
    if (level >= GGML_LOG_LEVEL_WARN) {
        g_last_llama_error.append(text);
        if (g_last_llama_error.size() > 1800) {
            g_last_llama_error.erase(0, g_last_llama_error.size() - 1800);
        }
    }
}

void notify_progress(JNIEnv * env, jobject callback, const char * stage) {
    if (callback == nullptr) return;
    jclass callback_class = env->GetObjectClass(callback);
    if (callback_class == nullptr) return;
    jmethodID method = env->GetMethodID(callback_class, "onProgress", "(Ljava/lang/String;)V");
    if (method == nullptr) {
        env->DeleteLocalRef(callback_class);
        return;
    }
    jstring value = env->NewStringUTF(stage);
    if (value != nullptr) {
        env->CallVoidMethod(callback, method, value);
        env->DeleteLocalRef(value);
    }
    env->DeleteLocalRef(callback_class);
}

void throw_java(JNIEnv * env, const char * message) {
    jclass exception_class = env->FindClass("java/lang/IllegalStateException");
    if (exception_class != nullptr) {
        env->ThrowNew(exception_class, message);
    }
}

std::vector<llama_token> tokenize(const std::string & text, bool add_special) {
    if (text.empty()) return {};
    // Allocate enough room up front. This avoids relying on the negative-size
    // probe convention, which has varied across llama.cpp API generations.
    const size_t capacity = text.size() + 16;
    std::vector<llama_token> tokens(capacity);
    const int32_t actual = llama_tokenize(
        g_vocab, text.c_str(), static_cast<int32_t>(text.size()),
        tokens.data(), static_cast<int32_t>(tokens.size()), add_special, true
    );
    if (actual < 0) {
        tokens.resize(static_cast<size_t>(-actual));
        const int32_t retried = llama_tokenize(
            g_vocab, text.c_str(), static_cast<int32_t>(text.size()),
            tokens.data(), static_cast<int32_t>(tokens.size()), add_special, true
        );
        if (retried < 0) return {};
        tokens.resize(static_cast<size_t>(retried));
    } else {
        tokens.resize(static_cast<size_t>(actual));
    }
    return tokens;
}

// Decode tokens at their actual positions. llama_batch_get_one() resets
// positions when called for each generated token, which breaks KV-cache
// continuation; this helper keeps positions increasing across the sequence.
int decode_at_positions(
        llama_context * ctx,
        const llama_token * tokens,
        int32_t count,
        llama_pos first_position) {
    if (count <= 0) return 0;
    llama_batch batch = llama_batch_init(count, 0, 1);
    if (batch.token == nullptr || batch.pos == nullptr || batch.n_seq_id == nullptr ||
        batch.seq_id == nullptr || batch.logits == nullptr) {
        llama_batch_free(batch);
        return -1;
    }
    // llama_batch_init() allocates storage but leaves n_tokens at zero.
    // Set the active token count before passing the batch to llama_decode().
    batch.n_tokens = count;
    for (int32_t i = 0; i < count; ++i) {
        batch.token[i] = tokens[i];
        batch.pos[i] = first_position + i;
        batch.n_seq_id[i] = 1;
        batch.seq_id[i][0] = 0;
        batch.logits[i] = (i == count - 1) ? 1 : 0;
    }
    const int result = llama_decode(ctx, batch);
    llama_batch_free(batch);
    return result;
}

std::string token_piece(llama_token token) {
    std::vector<char> buffer(256);
    int32_t length = llama_token_to_piece(g_vocab, token, buffer.data(),
                                          static_cast<int32_t>(buffer.size()), 0, true);
    if (length < 0) {
        buffer.resize(static_cast<size_t>(-length));
        length = llama_token_to_piece(g_vocab, token, buffer.data(),
                                      static_cast<int32_t>(buffer.size()), 0, true);
    }
    if (length <= 0) {
        return {};
    }
    return std::string(buffer.data(), static_cast<size_t>(length));
}
}

extern "C" JNIEXPORT void JNICALL
Java_com_vectorai_square_LlamaEngine_nativeLoadModel(JNIEnv * env, jobject, jstring path_value) {
    const char * path = env->GetStringUTFChars(path_value, nullptr);
    if (path == nullptr) {
        throw_java(env, "Не удалось получить путь к модели");
        return;
    }

    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_model != nullptr) {
        env->ReleaseStringUTFChars(path_value, path);
        return;
    }

    if (!g_backend_initialized) {
        llama_log_set(llama_android_log, nullptr);
        llama_backend_init();
        g_backend_initialized = true;
    }

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    g_model = llama_model_load_from_file(path, model_params);
    env->ReleaseStringUTFChars(path_value, path);

    if (g_model == nullptr) {
        throw_java(env, "Не удалось загрузить GGUF-модель. Проверьте файл и свободную память.");
        return;
    }
    g_vocab = llama_model_get_vocab(g_model);
    if (g_vocab == nullptr) {
        llama_model_free(g_model);
        g_model = nullptr;
        throw_java(env, "В модели не найден словарь токенов.");
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_vectorai_square_LlamaEngine_nativeGenerate(
        JNIEnv * env, jobject, jstring prompt_value, jint max_tokens, jfloat temperature,
        jobject progress_callback) {
    const char * prompt_chars = env->GetStringUTFChars(prompt_value, nullptr);
    if (prompt_chars == nullptr) {
        throw_java(env, "Не удалось прочитать запрос");
        return nullptr;
    }
    const std::string prompt(prompt_chars);
    env->ReleaseStringUTFChars(prompt_value, prompt_chars);

    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_model == nullptr || g_vocab == nullptr) {
        throw_java(env, "Модель ещё не загружена. Сначала загрузите локальную модель.");
        return nullptr;
    }

    notify_progress(env, progress_callback, "Подготовка контекста модели…");
    llama_context_params context_params = llama_context_default_params();
    context_params.n_ctx = 2048;
    context_params.n_batch = 2048;
    context_params.n_ubatch = 512;
    context_params.n_threads = 4;
    context_params.n_threads_batch = 4;

    llama_context * ctx = llama_init_from_model(g_model, context_params);
    if (ctx == nullptr) {
        throw_java(env, "Не удалось создать контекст модели. Возможно, недостаточно памяти.");
        return nullptr;
    }

    std::string result;
    llama_sampler * sampler = nullptr;
    try {
        notify_progress(env, progress_callback, "Подготовка запроса…");
        std::vector<llama_token> prompt_tokens = tokenize(prompt, true);
        if (prompt_tokens.empty()) {
            llama_free(ctx);
            throw_java(env, "Не удалось преобразовать запрос в токены.");
            return nullptr;
        }

        const int generation_limit = std::max(1, std::min(static_cast<int>(max_tokens), 512));
        const size_t max_context_prompt = static_cast<size_t>(2048 - generation_limit - 8);
        if (prompt_tokens.size() > max_context_prompt) {
            prompt_tokens.erase(prompt_tokens.begin(),
                                prompt_tokens.end() - static_cast<long>(max_context_prompt));
        }

        g_last_llama_error.clear();
        LOGE("Starting prompt decode: tokens=%zu, vocab=%d, context=2048, batch=2048, ubatch=512",
             prompt_tokens.size(), llama_vocab_n_tokens(g_vocab));
        constexpr int32_t prompt_chunk_size = 64;
        int prompt_decode_result = 0;
        for (int32_t offset = 0; offset < static_cast<int32_t>(prompt_tokens.size()); offset += prompt_chunk_size) {
            const int32_t chunk_count = std::min(
                prompt_chunk_size,
                static_cast<int32_t>(prompt_tokens.size()) - offset
            );
            const int percent = static_cast<int>(
                (100LL * (offset + chunk_count)) / prompt_tokens.size()
            );
            const std::string stage = "Обработка запроса… " + std::to_string(percent) + "%";
            notify_progress(env, progress_callback, stage.c_str());
            prompt_decode_result = decode_at_positions(
                ctx, prompt_tokens.data() + offset, chunk_count, offset
            );
            if (prompt_decode_result != 0) break;
        }
        if (prompt_decode_result != 0) {
            LOGE("Prompt decode failed: code=%d, tokens=%zu, n_ctx=2048",
                 prompt_decode_result, prompt_tokens.size());
            llama_free(ctx);
            std::string diagnostic = g_last_llama_error;
            if (diagnostic.size() > 900) {
                diagnostic = diagnostic.substr(diagnostic.size() - 900);
            }
            const std::string message =
                "Не удалось обработать запрос (llama_decode=" +
                std::to_string(prompt_decode_result) +
                ", токенов=" + std::to_string(prompt_tokens.size()) +
                "). Внутренняя диагностика llama.cpp: " +
                (diagnostic.empty() ? std::string("нет сообщения от движка") : diagnostic);
            throw_java(env, message.c_str());
            return nullptr;
        }

        notify_progress(env, progress_callback, "Генерация ответа…");
        sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
        llama_sampler_chain_add(sampler, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(sampler, llama_sampler_init_top_p(0.90f, 1));
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(std::max(0.1f, temperature)));
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

        for (int i = 0; i < generation_limit; ++i) {
            const llama_token token = llama_sampler_sample(sampler, ctx, -1);
            if (llama_vocab_is_eog(g_vocab, token)) {
                break;
            }

            result += token_piece(token);
            llama_sampler_accept(sampler, token);
            if ((i + 1) % 8 == 0) {
                const std::string stage = "Генерация ответа… " +
                    std::to_string(i + 1) + "/" + std::to_string(generation_limit);
                notify_progress(env, progress_callback, stage.c_str());
            }

            if (decode_at_positions(ctx, &token, 1,
                                    static_cast<llama_pos>(prompt_tokens.size() + i)) != 0) {
                LOGE("llama_decode failed while processing generated token %d", i);
                break;
            }
        }
    } catch (...) {
        if (sampler != nullptr) llama_sampler_free(sampler);
        llama_free(ctx);
        throw_java(env, "Во время генерации ответа произошла ошибка.");
        return nullptr;
    }

    if (sampler != nullptr) {
        llama_sampler_free(sampler);
    }
    llama_free(ctx);

    if (result.empty()) {
        LOGE("Generation ended without printable output. Check GGUF model type and prompt template.");
        throw_java(env, "Модель завершила генерацию без текста. Проверьте, что загружена instruct-модель Qwen3, и повторите запрос.");
        return nullptr;
    }
    return env->NewStringUTF(result.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_vectorai_square_LlamaEngine_nativeUnloadModel(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_model != nullptr) {
        llama_model_free(g_model);
        g_model = nullptr;
        g_vocab = nullptr;
    }
}
