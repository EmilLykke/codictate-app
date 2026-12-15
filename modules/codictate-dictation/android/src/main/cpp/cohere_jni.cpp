// JNI bridge to crispasr's cohere C API, the Android counterpart of
// targets/codictateapp/CohereBridge.mm (the Danish hviske). Kotlin side:
// engine/CohereEngine.kt (CohereNative declarations, threading, language,
// errors).
//
// Same parameters as CohereBridge.mm: the context's defaults (greedy, with
// punctuation) and cohere_transcribe with an explicit language, once per slice
// CohereEngine.kt cut (AudioSlicer), never over the whole recording. Android is CPU
// only (ADR-0006) and sets the thread count; iOS keeps crispasr's default.
// Silent, where iOS leaves the default verbosity: it only prints to stderr.
//
// JNI_OnLoad lives in whisper_jni.cpp; all three files build into one library.

#include <jni.h>

#include <android/log.h>

#include <cstdlib>
#include <string>
#include <vector>

#include "cohere.h"
#include "wav_reader.h"

namespace {

constexpr const char* kTag = "CrispAsr";

// hviske is Danish only. Never pass NULL or an empty language: upstream
// autodetect is unimplemented, and a wrong code yields a fluent wrong-language
// transcript with no error at all.
constexpr const char* kCohereFallbackLanguage = "da";

cohere_context* FromLong(jlong handle) { return reinterpret_cast<cohere_context*>(handle); }

void ThrowIllegalState(JNIEnv* env, const std::string& message) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls) env->ThrowNew(cls, message.c_str());
}

std::string ToStdString(JNIEnv* env, jstring value) {
    if (!value) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    std::string out = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(value, chars);
    return out;
}

} // namespace

extern "C" {

// Loads a hviske GGUF on the CPU with `nThreads` threads. Returns the context,
// or 0 when the model cannot be loaded.
JNIEXPORT jlong JNICALL Java_app_codictate_dictation_engine_CohereNative_load(JNIEnv* env, jobject,
                                                                               jstring jModelPath, jint nThreads) {
    const std::string path = ToStdString(env, jModelPath);
    cohere_context_params cparams = cohere_context_default_params();
    // CPU only: the library is built without a GPU backend (ADR-0006).
    cparams.use_gpu = false;
    cparams.n_threads = nThreads;
    cparams.verbosity = 0;

    cohere_context* ctx = cohere_init_from_file(path.c_str(), cparams);
    if (!ctx) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "[Cohere] Failed to load model at: %s", path.c_str());
        return 0;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "[Cohere] Model loaded from: %s (CPU, %d threads)", path.c_str(),
                        int(nThreads));
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL Java_app_codictate_dictation_engine_CohereNative_free(JNIEnv*, jobject, jlong jHandle) {
    cohere_context* ctx = FromLong(jHandle);
    if (!ctx) return;
    cohere_free(ctx);
    __android_log_print(ANDROID_LOG_INFO, kTag, "[Cohere] Model unloaded.");
}

// Reads a WAV as 16 kHz mono float PCM, or throws IllegalStateException with
// the message the Host shows.
JNIEXPORT jfloatArray JNICALL Java_app_codictate_dictation_engine_CohereNative_readWav(JNIEnv* env, jobject,
                                                                                      jstring jWavPath) {
    std::vector<float> pcm;
    std::string read_error;
    if (!codictate::ReadWavAsPCMF32(ToStdString(env, jWavPath), pcm, read_error)) {
        ThrowIllegalState(env, read_error.empty() ? "Failed to read audio file." : read_error);
        return nullptr;
    }
    jfloatArray out = env->NewFloatArray(jsize(pcm.size()));
    if (!out) return nullptr; // OutOfMemoryError is pending
    env->SetFloatArrayRegion(out, 0, jsize(pcm.size()), pcm.data());
    return out;
}

// Transcribes samples[start, end) (16 kHz mono, one slice) in `language`
// (ISO-639-1; empty means Danish). Returns the transcript as raw UTF-8 bytes
// (untrimmed; empty when nothing was heard), or throws IllegalStateException
// with the message the Host shows. Bytes, not a jstring: NewStringUTF takes
// Modified UTF-8.
JNIEXPORT jbyteArray JNICALL Java_app_codictate_dictation_engine_CohereNative_transcribe(JNIEnv* env, jobject,
                                                                                          jlong jHandle,
                                                                                          jfloatArray jSamples,
                                                                                          jint start, jint end,
                                                                                          jstring jLanguage) {
    cohere_context* ctx = FromLong(jHandle);
    if (!ctx) {
        ThrowIllegalState(env, "Danish model is not loaded.");
        return nullptr;
    }
    const jsize total = env->GetArrayLength(jSamples);
    if (start < 0 || end <= start || end > total) {
        ThrowIllegalState(env, "Slice is out of range.");
        return nullptr;
    }
    std::vector<float> pcm(size_t(end - start));
    env->GetFloatArrayRegion(jSamples, start, end - start, pcm.data());

    std::string language = ToStdString(env, jLanguage);
    if (language.empty()) language = kCohereFallbackLanguage;

    // A malloc'd UTF-8 string the caller owns.
    char* raw = cohere_transcribe(ctx, pcm.data(), int(pcm.size()), language.c_str());
    if (!raw) {
        ThrowIllegalState(env, "Danish transcription failed.");
        return nullptr;
    }
    const std::string text = raw;
    free(raw);

    jbyteArray out = env->NewByteArray(jsize(text.size()));
    if (!out) return nullptr; // OutOfMemoryError is pending
    env->SetByteArrayRegion(out, 0, jsize(text.size()), reinterpret_cast<const jbyte*>(text.data()));
    return out;
}

} // extern "C"
