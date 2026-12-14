// JNI bridge to crispasr's whisper C API, the Android counterpart of
// targets/codictateapp/WhisperBridge.mm. Kotlin side: engine/CrispAsrNative.kt
// (declarations) and engine/WhisperEngine.kt (threading, language, errors).
//
// Decode parameters match WhisperBridge.mm exactly, so a Dictation transcribes
// the same on both platforms, except that Android is CPU only (ADR-0006).

#include <jni.h>

#include <android/log.h>

#include <atomic>
#include <string>
#include <vector>

#include "crispasr.h"
#include "wav_reader.h"

namespace {

constexpr const char* kTag = "CrispAsr";

// One loaded model plus the flag that aborts its running whisper_full.
struct WhisperHandle {
    whisper_context* ctx = nullptr;
    std::atomic<bool> abort{false};
};

WhisperHandle* FromLong(jlong handle) { return reinterpret_cast<WhisperHandle*>(handle); }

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

// crispasr and ggml log to stderr, which Android drops. Warnings and errors go
// to logcat instead; info and debug lines (one per tensor at load) stay quiet.
void LogToLogcat(ggml_log_level level, const char* text, void*) {
    if (level != GGML_LOG_LEVEL_WARN && level != GGML_LOG_LEVEL_ERROR) return;
    __android_log_write(level == GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, kTag, text);
}

bool AbortRequested(void* user_data) {
    return static_cast<std::atomic<bool>*>(user_data)->load(std::memory_order_relaxed);
}

// Strict UTF-8 check. iOS builds each segment with -[NSString
// stringWithUTF8String:], which returns nil (and the segment is skipped) for
// invalid UTF-8, such as a multibyte character split across segments.
bool IsValidUtf8(const char* s) {
    const auto* p = reinterpret_cast<const unsigned char*>(s);
    while (*p) {
        int extra;
        unsigned int cp;
        if (*p < 0x80) {
            ++p;
            continue;
        } else if ((*p & 0xE0) == 0xC0) {
            extra = 1;
            cp = *p & 0x1F;
        } else if ((*p & 0xF0) == 0xE0) {
            extra = 2;
            cp = *p & 0x0F;
        } else if ((*p & 0xF8) == 0xF0) {
            extra = 3;
            cp = *p & 0x07;
        } else {
            return false;
        }
        ++p;
        for (int i = 0; i < extra; ++i, ++p) {
            if ((*p & 0xC0) != 0x80) return false;
            cp = (cp << 6) | (*p & 0x3F);
        }
        if ((extra == 1 && cp < 0x80) || (extra == 2 && cp < 0x800) || (extra == 3 && cp < 0x10000) ||
            cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) {
            return false;
        }
    }
    return true;
}

std::string TrimWhitespace(const std::string& s) {
    const char* ws = " \t\n\r\f\v";
    const size_t start = s.find_first_not_of(ws);
    if (start == std::string::npos) return {};
    const size_t end = s.find_last_not_of(ws);
    return s.substr(start, end - start + 1);
}

} // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM*, void*) {
    whisper_log_set(LogToLogcat, nullptr);
    return JNI_VERSION_1_6;
}

// Returns a handle, or 0 when the model cannot be loaded.
JNIEXPORT jlong JNICALL Java_app_codictate_dictation_engine_CrispAsrNative_whisperInit(JNIEnv* env, jobject,
                                                                                        jstring jModelPath) {
    const std::string path = ToStdString(env, jModelPath);
    whisper_context_params cparams = whisper_context_default_params();
    // CPU only: the library is built without a GPU backend (ADR-0006), and
    // asking for one would only make ggml probe for it.
    cparams.use_gpu = false;

    whisper_context* ctx = whisper_init_from_file_with_params(path.c_str(), cparams);
    if (!ctx) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "[Whisper] Failed to load model at: %s", path.c_str());
        return 0;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "[Whisper] Model loaded from: %s (CPU)", path.c_str());
    auto* handle = new WhisperHandle();
    handle->ctx = ctx;
    return reinterpret_cast<jlong>(handle);
}

JNIEXPORT void JNICALL Java_app_codictate_dictation_engine_CrispAsrNative_whisperFree(JNIEnv*, jobject,
                                                                                      jlong jHandle) {
    WhisperHandle* handle = FromLong(jHandle);
    if (!handle) return;
    whisper_free(handle->ctx);
    delete handle;
    __android_log_print(ANDROID_LOG_INFO, kTag, "[Whisper] Model unloaded.");
}

// Asks a running whisperTranscribe on this handle to stop. Safe from any thread.
JNIEXPORT void JNICALL Java_app_codictate_dictation_engine_CrispAsrNative_whisperAbort(JNIEnv*, jobject,
                                                                                       jlong jHandle) {
    WhisperHandle* handle = FromLong(jHandle);
    if (handle) handle->abort.store(true, std::memory_order_relaxed);
}

// Transcribes a WAV file. Returns the trimmed transcript as UTF-8 bytes (empty
// when nothing was heard), or throws IllegalStateException with the message
// the Host shows. Bytes, not a jstring: NewStringUTF takes Modified UTF-8,
// which mangles characters outside the BMP (emoji, some CJK).
JNIEXPORT jbyteArray JNICALL Java_app_codictate_dictation_engine_CrispAsrNative_whisperTranscribe(
    JNIEnv* env, jobject, jlong jHandle, jstring jWavPath, jstring jLanguage, jint nThreads) {
    WhisperHandle* handle = FromLong(jHandle);
    if (!handle || !handle->ctx) {
        ThrowIllegalState(env, "Whisper model is not loaded.");
        return nullptr;
    }

    std::vector<float> pcm;
    std::string read_error;
    if (!codictate::ReadWavAsPCMF32(ToStdString(env, jWavPath), pcm, read_error)) {
        ThrowIllegalState(env, read_error.empty() ? "Failed to read audio file." : read_error);
        return nullptr;
    }

    // Must outlive whisper_full: params.language points into it.
    const std::string language = jLanguage ? ToStdString(env, jLanguage) : "auto";

    // The same parameters as WhisperBridge.mm.
    whisper_full_params params = whisper_full_default_params(CRISPASR_SAMPLING_GREEDY);
    params.print_progress = false;
    params.print_realtime = false;
    params.print_timestamps = false;
    params.language = language.c_str();
    params.translate = false;
    params.n_threads = nThreads;
    params.single_segment = false;
    params.no_context = true;
    handle->abort.store(false, std::memory_order_relaxed);
    params.abort_callback = AbortRequested;
    params.abort_callback_user_data = &handle->abort;

    if (whisper_full(handle->ctx, params, pcm.data(), int(pcm.size())) != 0) {
        ThrowIllegalState(env, handle->abort.load() ? "Whisper transcription was cancelled."
                                                    : "Whisper transcription failed.");
        return nullptr;
    }

    std::string transcript;
    const int n_segments = whisper_full_n_segments(handle->ctx);
    for (int i = 0; i < n_segments; ++i) {
        const char* text = whisper_full_get_segment_text(handle->ctx, i);
        if (text && IsValidUtf8(text)) transcript += text;
    }
    transcript = TrimWhitespace(transcript);

    jbyteArray out = env->NewByteArray(jsize(transcript.size()));
    if (!out) return nullptr; // OutOfMemoryError is pending
    env->SetByteArrayRegion(out, 0, jsize(transcript.size()), reinterpret_cast<const jbyte*>(transcript.data()));
    return out;
}

} // extern "C"
