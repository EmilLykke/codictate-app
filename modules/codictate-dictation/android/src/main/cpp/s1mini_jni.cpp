// JNI bridge to S1-mini (s1mini.cpp on llama.cpp's C API), the Android
// counterpart of targets/codictateapp/S1MiniBridge.mm. Kotlin side:
// engine/formatting/S1MiniNative.kt and S1MiniRunner.kt (one thread, load and
// release, cancellation).
//
// Its own library, libcodictate_llama_jni.so, linked only against
// libcodictate_llama.so: nothing here sees crispasr or parakeet.cpp, and the
// engines' ggml copies stay in their own libraries.

#include <jni.h>

#include <android/log.h>

#include <string>

#include "s1mini.h"

namespace {

constexpr const char* kTag = "S1Mini";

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

// Raw UTF-8 bytes, not a jstring: GetStringUTFChars gives Modified UTF-8,
// which encodes an emoji as two surrogates the tokenizer would not know.
std::string ToStdString(JNIEnv* env, jbyteArray value) {
    if (!value) return {};
    const jsize size = env->GetArrayLength(value);
    std::string out(size_t(size), '\0');
    env->GetByteArrayRegion(value, 0, size, reinterpret_cast<jbyte*>(out.data()));
    return out;
}

void LogSink(int level, const char* text) {
    __android_log_print(level >= 4 ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, kTag, "llama.cpp: %s", text);
}

codictate::s1mini::Runtime* FromLong(jlong handle) { return reinterpret_cast<codictate::s1mini::Runtime*>(handle); }

} // namespace

extern "C" {

// Maps the GGUF and loads S1-mini on the CPU. Returns the model with the
// context kept beside it (s1mini.h's Runtime), or throws IllegalStateException.
JNIEXPORT jlong JNICALL Java_app_codictate_dictation_engine_formatting_S1MiniNative_load(JNIEnv* env, jobject,
                                                                                         jstring jModelPath,
                                                                                         jboolean jRepack) {
    codictate::s1mini::InitBackend(LogSink);
    const std::string path = ToStdString(env, jModelPath);
    codictate::s1mini::LoadOptions options;
    options.repack = jRepack == JNI_TRUE;
    codictate::s1mini::Runtime* runtime = codictate::s1mini::Load(path, options);
    if (!runtime) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "[S1Mini] model load failed: %s", path.c_str());
        ThrowIllegalState(env, "S1-mini could not be loaded.");
        return 0;
    }
    return reinterpret_cast<jlong>(runtime);
}

// Reads the parts of the GGUF the page cache misses (s1mini.h's PageIn).
// Returns {file bytes, bytes resident before, bytes read, milliseconds}.
JNIEXPORT jlongArray JNICALL Java_app_codictate_dictation_engine_formatting_S1MiniNative_pageIn(JNIEnv* env, jobject,
                                                                                                jstring jModelPath) {
    const auto stats = codictate::s1mini::PageIn(ToStdString(env, jModelPath));
    const jlong values[4] = {jlong(stats.file_bytes), jlong(stats.resident_bytes), jlong(stats.read_bytes),
                             jlong(stats.seconds * 1000.0)};
    jlongArray out = env->NewLongArray(4);
    if (out) env->SetLongArrayRegion(out, 0, 4, values);
    return out;
}

// Reads the next piece of the prompt prefix into the kept context (s1mini.h's
// Prewarm). Returns {tokens still to read (0: cached, -2: yielded, -1: failed
// or cancelled), prefix tokens, tokens cached before, tokens read}.
JNIEXPORT jintArray JNICALL Java_app_codictate_dictation_engine_formatting_S1MiniNative_prewarm(
    JNIEnv* env, jobject, jlong jHandle, jstring jStyling, jstring jContext, jint nThreads, jlong epoch,
    jint maxTokens) {
    codictate::s1mini::Runtime* runtime = FromLong(jHandle);
    codictate::s1mini::PrewarmStats stats;
    const int remaining =
        runtime ? codictate::s1mini::Prewarm(runtime, ToStdString(env, jStyling), ToStdString(env, jContext),
                                             int(nThreads), uint64_t(epoch), int(maxTokens), &stats)
                : -1;
    if (remaining < 0 && !stats.error.empty()) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "[S1Mini] prewarm failed: %s", stats.error.c_str());
    }
    const jint values[4] = {jint(remaining), jint(stats.prefix_tokens), jint(stats.cached_tokens),
                            jint(stats.read_tokens)};
    jintArray out = env->NewIntArray(4);
    if (out) env->SetIntArrayRegion(out, 0, 4, values);
    return out;
}

JNIEXPORT void JNICALL Java_app_codictate_dictation_engine_formatting_S1MiniNative_free(JNIEnv*, jobject,
                                                                                        jlong jHandle) {
    codictate::s1mini::Free(FromLong(jHandle));
}

JNIEXPORT jlong JNICALL Java_app_codictate_dictation_engine_formatting_S1MiniNative_cancelEpoch(JNIEnv*, jobject) {
    return jlong(codictate::s1mini::CancelEpoch());
}

JNIEXPORT void JNICALL Java_app_codictate_dictation_engine_formatting_S1MiniNative_cancelPending(JNIEnv*, jobject) {
    codictate::s1mini::CancelPending();
}

JNIEXPORT void JNICALL Java_app_codictate_dictation_engine_formatting_S1MiniNative_setPrewarmYield(JNIEnv*, jobject,
                                                                                                   jboolean yield) {
    codictate::s1mini::SetPrewarmYield(yield == JNI_TRUE);
}

// Cleans one chunk. Returns the cleaned text as UTF-8 bytes (empty: a
// successful cleanup with no output), or throws IllegalStateException with
// the reason. `epoch` is cancelEpoch() as read when the request was made.
JNIEXPORT jbyteArray JNICALL Java_app_codictate_dictation_engine_formatting_S1MiniNative_format(
    JNIEnv* env, jobject, jlong jHandle, jbyteArray jTranscript, jstring jStyling, jstring jContext, jint nThreads,
    jlong epoch) {
    codictate::s1mini::Runtime* runtime = FromLong(jHandle);
    if (!runtime) {
        ThrowIllegalState(env, "S1-mini is not loaded.");
        return nullptr;
    }
    const auto result = codictate::s1mini::Format(runtime, ToStdString(env, jTranscript), ToStdString(env, jStyling),
                                                  ToStdString(env, jContext), int(nThreads), uint64_t(epoch));
    const auto& s = result.stats;
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "[S1Mini] CPU (%d threads): prompt %d tokens (%d kept) in %.2f s, %s context of %d, "
                        "generated %d tokens in %.2f s (%.1f tok/s)%s",
                        int(nThreads), s.prompt_tokens, s.reused_tokens, s.prefill_seconds,
                        s.kept_context ? "kept" : "own", s.context_tokens, s.generated_tokens, s.generate_seconds,
                        s.generate_seconds > 0 ? s.generated_tokens / s.generate_seconds : 0.0,
                        result.ok ? "" : (", " + result.error).c_str());
    if (!result.ok) {
        ThrowIllegalState(env, result.error);
        return nullptr;
    }
    jbyteArray out = env->NewByteArray(jsize(result.text.size()));
    if (!out) return nullptr; // OutOfMemoryError is pending
    env->SetByteArrayRegion(out, 0, jsize(result.text.size()), reinterpret_cast<const jbyte*>(result.text.data()));
    return out;
}

} // extern "C"
