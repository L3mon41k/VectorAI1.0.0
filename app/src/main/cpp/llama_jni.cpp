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

void throw_java(JNIEnv * env, const char * message) {
    jclass exception_class = env->FindClass("java/lang/IllegalStateException");
    if (exception_class != nullptr) {
        env->ThrowNew(exception_class, message);
    }
}

std::vector<llama_token> tokenize(const std::string & text, bool add_special) {
    int32_t count = llama_tokenize(g_vocab, text.c_str(), static_cast<int32_t>(text.size()),
                                   nullptr, 0, add_special, true);
    if (count >= 0) {
        return {};
    }
    std::vector<llama_token> tokens(static_cast<size_t>(-count));
    const int32_t actual = llama_tokenize(g_vocab, text.c_str(), static_cast<int32_t>(text.size()),
                                          tokens.data(), static_cast<int32_t>(tokens.size()),
                                          add_special, true);
    if (actual < 0) {
        return {};
    }
    tokens.resize(static_cast<size_t>(actual));
    return tokens;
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
        JNIEnv * env, jobject, jstring prompt_value, jint max_tokens, jfloat temperature) {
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
        std::vector<llama_token> prompt_tokens = tokenize(prompt, true);
        if (prompt_tokens.empty()) {
            llama_free(ctx);
            throw_java(env, "Не удалось преобразовать запрос в токены.");
            return nullptr;
        }

        const size_t max_context_prompt = 1900;
        if (prompt_tokens.size() > max_context_prompt) {
            prompt_tokens.erase(prompt_tokens.begin(),
                                prompt_tokens.end() - static_cast<long>(max_context_prompt));
        }

        llama_batch batch = llama_batch_get_one(prompt_tokens.data(),
                                                 static_cast<int32_t>(prompt_tokens.size()));
        if (llama_decode(ctx, batch) != 0) {
            llama_free(ctx);
            throw_java(env, "Ошибка обработки запроса моделью.");
            return nullptr;
        }

        sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
        llama_sampler_chain_add(sampler, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(sampler, llama_sampler_init_top_p(0.90f, 1));
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(std::max(0.1f, temperature)));
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

        const int limit = std::max(1, std::min(static_cast<int>(max_tokens), 512));
        for (int i = 0; i < limit; ++i) {
            const llama_token token = llama_sampler_sample(sampler, ctx, -1);
            if (llama_vocab_is_eog(g_vocab, token)) {
                break;
            }

            result += token_piece(token);
            llama_sampler_accept(sampler, token);

            llama_token next_token = token;
            llama_batch next_batch = llama_batch_get_one(&next_token, 1);
            if (llama_decode(ctx, next_batch) != 0) {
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
        throw_java(env, "Модель не смогла сформировать ответ. Попробуйте изменить запрос.");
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
