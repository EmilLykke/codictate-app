// JNI bridge to crispasr's cohere_v2 C API, the Android counterpart of
// targets/codictateapp/CohereV2Bridge.mm (Cohere Transcribe 2 Nano). Kotlin
// side: engine/CohereTranscribeEngine.kt (CohereV2Native declarations,
// threading, language, errors).
//
// Same parameters as CohereV2Bridge.mm: the context's defaults (greedy), no
// word timestamps, silent, and always the clean transcript mode. Android is CPU
// only (ADR-0006) and sets the thread count; iOS keeps crispasr's default.
//
// JNI_OnLoad lives in whisper_jni.cpp; all three files build into one library.

#include <jni.h>

#include <android/log.h>

#include <string>
#include <vector>

#include "cohere_v2.h"
#include "wav_reader.h"

namespace {

constexpr const char* kTag = "CrispAsr";

// Cohere Transcribe's Raw Transcript is always the clean one; there is no
// setting for the verbatim mode.
constexpr const char* kCohereV2Mode = "clean";

cohere_v2_context* FromLong(jlong handle) { return reinterpret_cast<cohere_v2_context*>(handle); }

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

// Loads a Cohere Transcribe 2 GGUF on the CPU with `nThreads` threads. Returns
// the context, or 0 when the model cannot be loaded.
JNIEXPORT jlong JNICALL Java_app_codictate_dictation_engine_CohereV2Native_load(JNIEnv* env, jobject,
                                                                                 jstring jModelPath, jint nThreads) {
    const std::string path = ToStdString(env, jModelPath);
    cohere_v2_context_params cparams = cohere_v2_context_default_params();
    // CPU only: the library is built without a GPU backend (ADR-0006).
    cparams.use_gpu = false;
    cparams.n_threads = nThreads;
    cparams.word_timestamps = false;
    cparams.verbosity = 0;

    cohere_v2_context* ctx = cohere_v2_init_from_file(path.c_str(), cparams);
    if (!ctx) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "[CohereV2] Failed to load model at: %s", path.c_str());
        return 0;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "[CohereV2] Model loaded from: %s (CPU, %d threads)", path.c_str(),
                        int(nThreads));
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL Java_app_codictate_dictation_engine_CohereV2Native_free(JNIEnv*, jobject, jlong jHandle) {
    cohere_v2_context* ctx = FromLong(jHandle);
    if (!ctx) return;
    cohere_v2_free(ctx);
    __android_log_print(ANDROID_LOG_INFO, kTag, "[CohereV2] Model unloaded.");
}

// Transcribes a WAV file in the clean mode with one of the model's language
// codes or "auto". Returns the transcript as raw UTF-8 bytes (untrimmed; empty
// when nothing was heard), or throws IllegalStateException with the message the
// Host shows. Bytes, not a jstring: NewStringUTF takes Modified UTF-8.
JNIEXPORT jbyteArray JNICALL Java_app_codictate_dictation_engine_CohereV2Native_transcribe(JNIEnv* env, jobject,
                                                                                            jlong jHandle,
                                                                                            jstring jWavPath,
                                                                                            jstring jLanguage) {
    cohere_v2_context* ctx = FromLong(jHandle);
    if (!ctx) {
        ThrowIllegalState(env, "Cohere Transcribe is not loaded.");
        return nullptr;
    }

    std::vector<float> pcm;
    std::string read_error;
    if (!codictate::ReadWavAsPCMF32(ToStdString(env, jWavPath), pcm, read_error) || pcm.empty()) {
        ThrowIllegalState(env, read_error.empty() ? "Failed to read audio file." : read_error);
        return nullptr;
    }

    std::string language = ToStdString(env, jLanguage);
    if (language.empty()) language = "auto";

    cohere_v2_result* result = cohere_v2_transcribe_ex(ctx, pcm.data(), int(pcm.size()), language.c_str(), kCohereV2Mode);
    if (!result) {
        ThrowIllegalState(env, "Cohere Transcribe failed.");
        return nullptr;
    }
    const std::string text = result->text ? result->text : "";
    cohere_v2_result_free(result);

    jbyteArray out = env->NewByteArray(jsize(text.size()));
    if (!out) return nullptr; // OutOfMemoryError is pending
    env->SetByteArrayRegion(out, 0, jsize(text.size()), reinterpret_cast<const jbyte*>(text.data()));
    return out;
}

} // extern "C"
