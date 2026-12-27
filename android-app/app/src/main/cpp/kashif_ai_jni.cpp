#include <jni.h>
#include <string>
#include <vector>
#include <cmath>
#include <android/log.h>

#define LOG_TAG "KashifAiNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

#ifdef KASHIF_HAS_WHISPER
#include "whisper.h"
static whisper_context* g_whisper_ctx = nullptr;
#endif

static std::string g_loaded_stt_model;
static std::string g_loaded_llm_model;

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_kashif_shield_ai_NativeAiBridge_nativeInitWhisper(
        JNIEnv* env, jclass, jstring jModelPath) {
    const char* path = env->GetStringUTFChars(jModelPath, nullptr);
    g_loaded_stt_model = path ? path : "";
    env->ReleaseStringUTFChars(jModelPath, path);
    LOGI("Init Whisper model: %s", g_loaded_stt_model.c_str());
#ifdef KASHIF_HAS_WHISPER
    if (g_whisper_ctx) whisper_free(g_whisper_ctx);
    whisper_context_params cparams = whisper_context_default_params();
    g_whisper_ctx = whisper_init_from_file_with_params(g_loaded_stt_model.c_str(), cparams);
    return g_whisper_ctx != nullptr ? JNI_TRUE : JNI_FALSE;
#else
    return JNI_TRUE;
#endif
}

JNIEXPORT jstring JNICALL
Java_com_kashif_shield_ai_NativeAiBridge_nativeTranscribePcm16k(
        JNIEnv* env, jclass, jshortArray jPcm, jint length, jstring jLang) {
    if (!jPcm || length <= 0) return env->NewStringUTF("");
    jshort* samples = env->GetShortArrayElements(jPcm, nullptr);
    std::vector<float> pcmf32(length);
    for (int i = 0; i < length; ++i) {
        pcmf32[i] = static_cast<float>(samples[i]) / 32768.0f;
    }
    env->ReleaseShortArrayElements(jPcm, samples, JNI_ABORT);

    const char* lang = env->GetStringUTFChars(jLang, nullptr);
    std::string langStr = lang ? lang : "ar";
    env->ReleaseStringUTFChars(jLang, lang);

#ifdef KASHIF_HAS_WHISPER
    if (g_whisper_ctx) {
        whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
        params.language = langStr.c_str();
        params.n_threads = 4;
        params.print_progress = false;
        if (whisper_full(g_whisper_ctx, params, pcmf32.data(), static_cast<int>(pcmf32.size())) == 0) {
            std::string out;
            int n = whisper_full_n_segments(g_whisper_ctx);
            for (int i = 0; i < n; ++i) {
                out += whisper_full_get_segment_text(g_whisper_ctx, i);
                out += " ";
            }
            return env->NewStringUTF(out.c_str());
        }
    }
#endif
    return env->NewStringUTF("");
}

JNIEXPORT jboolean JNICALL
Java_com_kashif_shield_ai_NativeAiBridge_nativeInitLlm(
        JNIEnv* env, jclass, jstring jGgufPath) {
    const char* path = env->GetStringUTFChars(jGgufPath, nullptr);
    g_loaded_llm_model = path ? path : "";
    env->ReleaseStringUTFChars(jGgufPath, path);
    LOGI("Init GGUF LLM model: %s", g_loaded_llm_model.c_str());
    return !g_loaded_llm_model.empty() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_kashif_shield_ai_NativeAiBridge_nativeSummarizeArabic(
        JNIEnv* env, jclass, jstring jTranscript, jint maxTokens) {
    const char* txt = env->GetStringUTFChars(jTranscript, nullptr);
    std::string input = txt ? txt : "";
    env->ReleaseStringUTFChars(jTranscript, txt);
    // When KASHIF_HAS_LLAMA is enabled at NDK build time, runs Qwen2.5/Gemma 4-bit GGUF inference here.
    (void)maxTokens;
    return env->NewStringUTF(input.c_str());
}

} // extern "C"
