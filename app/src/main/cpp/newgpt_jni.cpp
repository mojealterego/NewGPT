#include "llama.h"
#include <jni.h>
#include <algorithm>
#include <atomic>
#include <cstdint>
#include <limits>
#include <mutex>
#include <new>
#include <string>
#include <vector>

static std::once_flag g_backendInit;
static constexpr int32_t MAX_CHAT_TEMPLATE_BYTES = 1'048'576;
static constexpr jsize MAX_CHAT_MESSAGES = 128;
static constexpr jsize MAX_MESSAGE_UTF16_UNITS = 131'072;
static constexpr jsize MAX_TOTAL_MESSAGE_UTF16_UNITS = 1'048'576;
static constexpr jsize MAX_PROMPT_UTF16_UNITS = 1'048'576;
static constexpr int MAX_PROMPT_TOKENS = 32'768;
static constexpr jsize MAX_MODEL_PATH_UTF16_UNITS = 4'096;

static void appendUtf8(std::string& output, uint32_t codePoint) {
    if (codePoint <= 0x7f) {
        output.push_back(static_cast<char>(codePoint));
    } else if (codePoint <= 0x7ff) {
        output.push_back(static_cast<char>(0xc0 | (codePoint >> 6)));
        output.push_back(static_cast<char>(0x80 | (codePoint & 0x3f)));
    } else if (codePoint <= 0xffff) {
        output.push_back(static_cast<char>(0xe0 | (codePoint >> 12)));
        output.push_back(static_cast<char>(0x80 | ((codePoint >> 6) & 0x3f)));
        output.push_back(static_cast<char>(0x80 | (codePoint & 0x3f)));
    } else {
        output.push_back(static_cast<char>(0xf0 | (codePoint >> 18)));
        output.push_back(static_cast<char>(0x80 | ((codePoint >> 12) & 0x3f)));
        output.push_back(static_cast<char>(0x80 | ((codePoint >> 6) & 0x3f)));
        output.push_back(static_cast<char>(0x80 | (codePoint & 0x3f)));
    }
}

static std::string jstringToUtf8(JNIEnv* env, jstring value) {
    std::string output;
    if (!value) return output;
    const jsize length = env->GetStringLength(value);
    const jchar* chars = env->GetStringChars(value, nullptr);
    if (!chars) return output;
    output.reserve(static_cast<size_t>(length) * 3);
    for (jsize i = 0; i < length; ++i) {
        uint32_t codePoint = chars[i];
        if (codePoint >= 0xd800 && codePoint <= 0xdbff) {
            if (i + 1 < length && chars[i + 1] >= 0xdc00 && chars[i + 1] <= 0xdfff) {
                codePoint = 0x10000 + ((codePoint - 0xd800) << 10) + (chars[++i] - 0xdc00);
            } else {
                codePoint = 0xfffd;
            }
        } else if (codePoint >= 0xdc00 && codePoint <= 0xdfff) {
            codePoint = 0xfffd;
        }
        appendUtf8(output, codePoint);
    }
    env->ReleaseStringChars(value, chars);
    return output;
}

static jstring utf8ToJstring(JNIEnv* env, const std::string& input) {
    std::vector<jchar> output;
    output.reserve(input.size());
    size_t i = 0;
    while (i < input.size()) {
        const auto first = static_cast<unsigned char>(input[i]);
        uint32_t codePoint = 0xfffd;
        size_t width = 1;
        if (first <= 0x7f) {
            codePoint = first;
        } else if (first >= 0xc2 && first <= 0xdf && i + 1 < input.size()) {
            const auto b1 = static_cast<unsigned char>(input[i + 1]);
            if ((b1 & 0xc0) == 0x80) {
                codePoint = ((first & 0x1f) << 6) | (b1 & 0x3f);
                width = 2;
            }
        } else if (first >= 0xe0 && first <= 0xef && i + 2 < input.size()) {
            const auto b1 = static_cast<unsigned char>(input[i + 1]);
            const auto b2 = static_cast<unsigned char>(input[i + 2]);
            if ((b1 & 0xc0) == 0x80 && (b2 & 0xc0) == 0x80 &&
                !(first == 0xe0 && b1 < 0xa0) && !(first == 0xed && b1 >= 0xa0)) {
                codePoint = ((first & 0x0f) << 12) | ((b1 & 0x3f) << 6) | (b2 & 0x3f);
                width = 3;
            }
        } else if (first >= 0xf0 && first <= 0xf4 && i + 3 < input.size()) {
            const auto b1 = static_cast<unsigned char>(input[i + 1]);
            const auto b2 = static_cast<unsigned char>(input[i + 2]);
            const auto b3 = static_cast<unsigned char>(input[i + 3]);
            if ((b1 & 0xc0) == 0x80 && (b2 & 0xc0) == 0x80 && (b3 & 0xc0) == 0x80 &&
                !(first == 0xf0 && b1 < 0x90) && !(first == 0xf4 && b1 > 0x8f)) {
                codePoint = ((first & 0x07) << 18) | ((b1 & 0x3f) << 12) |
                    ((b2 & 0x3f) << 6) | (b3 & 0x3f);
                width = 4;
            }
        }
        i += width;
        if (codePoint <= 0xffff) {
            output.push_back(static_cast<jchar>(codePoint));
        } else {
            codePoint -= 0x10000;
            output.push_back(static_cast<jchar>(0xd800 + (codePoint >> 10)));
            output.push_back(static_cast<jchar>(0xdc00 + (codePoint & 0x3ff)));
        }
    }
    if (output.size() > static_cast<size_t>(std::numeric_limits<jsize>::max())) return nullptr;
    return env->NewString(output.data(), static_cast<jsize>(output.size()));
}

struct NativeContext {
    llama_model* model = nullptr;
    llama_context* context = nullptr;
    std::atomic<bool> stopRequested{false};
};

static void notifyToken(JNIEnv* env, jobject callback, const std::string& token) {
    if (token.empty()) return;
    jclass clazz = env->GetObjectClass(callback);
    jmethodID method = env->GetMethodID(clazz, "onToken", "(Ljava/lang/String;)V");
    if (!method) {
        env->DeleteLocalRef(clazz);
        return;
    }
    jstring value = utf8ToJstring(env, token);
    env->CallVoidMethod(callback, method, value);
    env->DeleteLocalRef(value);
    env->DeleteLocalRef(clazz);
}

static void notifyComplete(JNIEnv* env, jobject callback) {
    jclass clazz = env->GetObjectClass(callback);
    jmethodID method = env->GetMethodID(clazz, "onComplete", "()V");
    if (method) env->CallVoidMethod(callback, method);
    env->DeleteLocalRef(clazz);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_mojealterego_newgpt_data_local_gguf_GgufNativeEngine_loadModelNative(
        JNIEnv* env, jobject, jstring modelPath, jint gpuLayers) {
    if (!modelPath) return 0;

    if (env->GetStringLength(modelPath) > MAX_MODEL_PATH_UTF16_UNITS) return 0;
    const std::string path = jstringToUtf8(env, modelPath);
    if (path.empty()) return 0;

    std::call_once(g_backendInit, []() {
        llama_backend_init();
        ggml_backend_load_all();
    });

    llama_model_params modelParams = llama_model_default_params();
    modelParams.n_gpu_layers = std::max(0, static_cast<int>(gpuLayers));

    llama_model* model = llama_model_load_from_file(path.c_str(), modelParams);

    if (!model) return 0;

    auto* native = new (std::nothrow) NativeContext();
    if (!native) {
        llama_model_free(model);
        return 0;
    }
    native->model = model;
    return reinterpret_cast<jlong>(native);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_mojealterego_newgpt_data_local_gguf_GgufNativeEngine_formatChatNative(
        JNIEnv* env, jobject, jlong contextPtr, jobjectArray roles, jobjectArray contents) {
    if (!contextPtr || !roles || !contents) return nullptr;

    auto* native = reinterpret_cast<NativeContext*>(contextPtr);
    if (!native->model) return nullptr;

    const jsize roleCount = env->GetArrayLength(roles);
    const jsize contentCount = env->GetArrayLength(contents);
    if (roleCount <= 0 || roleCount > MAX_CHAT_MESSAGES || roleCount != contentCount) return nullptr;

    jlong totalUtf16Units = 0;
    for (jsize i = 0; i < roleCount; ++i) {
        auto role = static_cast<jstring>(env->GetObjectArrayElement(roles, i));
        auto content = static_cast<jstring>(env->GetObjectArrayElement(contents, i));
        if (!role || !content) {
            if (role) env->DeleteLocalRef(role);
            if (content) env->DeleteLocalRef(content);
            return nullptr;
        }
        const jsize roleLength = env->GetStringLength(role);
        const jsize contentLength = env->GetStringLength(content);
        env->DeleteLocalRef(role);
        env->DeleteLocalRef(content);
        if (roleLength > 32 || contentLength > MAX_MESSAGE_UTF16_UNITS) return nullptr;
        totalUtf16Units += static_cast<jlong>(roleLength) + contentLength;
        if (totalUtf16Units > MAX_TOTAL_MESSAGE_UTF16_UNITS) return nullptr;
    }

    const char* tmpl = llama_model_chat_template(native->model, nullptr);
    if (!tmpl || !*tmpl) return nullptr;

    std::vector<std::string> roleStorage;
    std::vector<std::string> contentStorage;
    std::vector<llama_chat_message> messages;
    roleStorage.reserve(static_cast<size_t>(roleCount));
    contentStorage.reserve(static_cast<size_t>(contentCount));
    messages.reserve(static_cast<size_t>(roleCount));

    for (jsize i = 0; i < roleCount; ++i) {
        auto roleObj = static_cast<jstring>(env->GetObjectArrayElement(roles, i));
        auto contentObj = static_cast<jstring>(env->GetObjectArrayElement(contents, i));
        if (!roleObj || !contentObj) {
            if (roleObj) env->DeleteLocalRef(roleObj);
            if (contentObj) env->DeleteLocalRef(contentObj);
            return nullptr;
        }

        roleStorage.emplace_back(jstringToUtf8(env, roleObj));
        contentStorage.emplace_back(jstringToUtf8(env, contentObj));
        env->DeleteLocalRef(roleObj);
        env->DeleteLocalRef(contentObj);

        messages.push_back({
            roleStorage.back().c_str(),
            contentStorage.back().c_str()
        });
    }

    int32_t required = llama_chat_apply_template(
        tmpl, messages.data(), messages.size(), true, nullptr, 0);
    if (required < 0 || required > MAX_CHAT_TEMPLATE_BYTES) return nullptr;

    std::vector<char> buffer(static_cast<size_t>(required) + 1);
    int32_t written = llama_chat_apply_template(
        tmpl, messages.data(), messages.size(), true, buffer.data(), required + 1);
    if (written < 0) return nullptr;

    return utf8ToJstring(env, std::string(buffer.data(), static_cast<size_t>(written)));
}

extern "C" JNIEXPORT void JNICALL
Java_com_mojealterego_newgpt_data_local_gguf_GgufNativeEngine_generateNative(
        JNIEnv* env, jobject, jlong contextPtr, jstring prompt, jobject callback,
        jint contextSize, jint maxTokens, jfloat temperature, jfloat topP, jint threads) {
    if (!contextPtr || !prompt || !callback) return;
    if (env->GetStringLength(prompt) > MAX_PROMPT_UTF16_UNITS) {
        notifyComplete(env, callback);
        return;
    }

    auto* native = reinterpret_cast<NativeContext*>(contextPtr);
    if (!native->model) return;

    std::string promptText = jstringToUtf8(env, prompt);

    const llama_vocab* vocab = llama_model_get_vocab(native->model);
    const int nPrompt = -llama_tokenize(
        vocab, promptText.c_str(), promptText.size(), nullptr, 0, true, true);

    if (nPrompt <= 0) {
        notifyComplete(env, callback);
        return;
    }

    if (nPrompt > MAX_PROMPT_TOKENS || nPrompt > std::max(1024, static_cast<int>(contextSize))) {
        notifyComplete(env, callback);
        return;
    }
    std::vector<llama_token> promptTokens(static_cast<size_t>(nPrompt));
    const int tokenCount = llama_tokenize(
        vocab, promptText.c_str(), promptText.size(),
        promptTokens.data(), promptTokens.size(), true, true);

    if (tokenCount < 0) {
        notifyComplete(env, callback);
        return;
    }
    promptTokens.resize(static_cast<size_t>(tokenCount));

    llama_context_params contextParams = llama_context_default_params();
    contextParams.n_ctx = std::max(1024, static_cast<int>(contextSize));
    contextParams.n_batch =
        static_cast<uint32_t>(std::min<size_t>(promptTokens.size(), static_cast<size_t>(contextParams.n_ctx)));
    contextParams.n_threads = std::max(1, static_cast<int>(threads));
    contextParams.n_threads_batch = std::max(1, static_cast<int>(threads));

    if (native->context) {
        llama_free(native->context);
        native->context = nullptr;
    }

    native->context = llama_init_from_model(native->model, contextParams);
    if (!native->context) {
        notifyComplete(env, callback);
        return;
    }

    llama_sampler_chain_params samplerParams = llama_sampler_chain_default_params();
    llama_sampler* sampler = llama_sampler_chain_init(samplerParams);
    if (!sampler) {
        notifyComplete(env, callback);
        return;
    }
    llama_sampler* temperatureSampler =
        llama_sampler_init_temp(std::max(0.0f, static_cast<float>(temperature)));
    llama_sampler* topPSampler =
        llama_sampler_init_top_p(std::clamp(static_cast<float>(topP), 0.05f, 1.0f), 1);
    llama_sampler* distributionSampler = llama_sampler_init_dist(1234);
    if (!temperatureSampler || !topPSampler || !distributionSampler) {
        if (temperatureSampler) llama_sampler_free(temperatureSampler);
        if (topPSampler) llama_sampler_free(topPSampler);
        if (distributionSampler) llama_sampler_free(distributionSampler);
        llama_sampler_free(sampler);
        notifyComplete(env, callback);
        return;
    }
    llama_sampler_chain_add(sampler, temperatureSampler);
    llama_sampler_chain_add(sampler, topPSampler);
    llama_sampler_chain_add(sampler, distributionSampler);

    llama_batch batch = llama_batch_get_one(promptTokens.data(), promptTokens.size());
    const int generationLimit = std::max(64, std::min(8192, static_cast<int>(maxTokens)));

    for (int generated = 0;
         generated < generationLimit &&
         !native->stopRequested.load(std::memory_order_acquire);
         ++generated) {
        if (llama_decode(native->context, batch) != 0) break;

        if (native->stopRequested.load(std::memory_order_acquire)) break;

        llama_token token = llama_sampler_sample(sampler, native->context, -1);
        if (llama_vocab_is_eog(vocab, token)) break;

        char buffer[512];
        const int written =
            llama_token_to_piece(vocab, token, buffer, sizeof(buffer), 0, true);
        if (written > 0) notifyToken(env, callback, std::string(buffer, written));

        batch = llama_batch_get_one(&token, 1);
    }

    llama_sampler_free(sampler);
    notifyComplete(env, callback);
}

extern "C" JNIEXPORT void JNICALL
Java_com_mojealterego_newgpt_data_local_gguf_GgufNativeEngine_resetGenerationNative(
        JNIEnv*, jobject, jlong contextPtr) {
    if (!contextPtr) return;
    auto* native = reinterpret_cast<NativeContext*>(contextPtr);
    native->stopRequested.store(false, std::memory_order_release);
}

extern "C" JNIEXPORT void JNICALL
Java_com_mojealterego_newgpt_data_local_gguf_GgufNativeEngine_stopGenerationNative(
        JNIEnv*, jobject, jlong contextPtr) {
    if (!contextPtr) return;
    auto* native = reinterpret_cast<NativeContext*>(contextPtr);
    native->stopRequested.store(true, std::memory_order_release);
}

extern "C" JNIEXPORT void JNICALL
Java_com_mojealterego_newgpt_data_local_gguf_GgufNativeEngine_freeModelNative(
        JNIEnv*, jobject, jlong contextPtr) {
    if (!contextPtr) return;
    auto* native = reinterpret_cast<NativeContext*>(contextPtr);
    native->stopRequested.store(true, std::memory_order_release);
    if (native->context) llama_free(native->context);
    if (native->model) llama_model_free(native->model);
    delete native;
}
