// JNI bridge to parakeet.cpp's C API, the Android counterpart of
// targets/codictateapp/EkkoBridge.mm (Parakeet V3, Fluid Speech Pro and ekko).
// Kotlin side: engine/ParakeetCppEngine.kt (ParakeetNative declarations,
// slicing, threading, errors).
//
// Same calls as EkkoBridge.mm: parakeet_capi_load, then one
// parakeet_capi_transcribe_pcm per slice with the default decoder (0: the
// transducer for these models), at 16 kHz. Android is CPU only (ADR-0006) and
// sets the thread count with parakeet_capi_set_threads; when the last model is
// freed it also frees the process-wide backend's graph buffers with
// parakeet_capi_release_backend (both from our patch
// third-party/parakeet.cpp/0002-capi-threads-and-backend-release.patch). iOS
// keeps parakeet.cpp's default threads and never releases the backend.
//
// Its own library, libcodictate_parakeet_jni.so, linked only against
// libcodictate_parakeet.so: nothing here sees crispasr, and the two engines'
// ggml copies stay in their own libraries.

#include <jni.h>

#include <android/log.h>

#include <fcntl.h>
#include <unistd.h>

#include <cmath>
#include <cstdlib>
#include <mutex>
#include <string>
#include <vector>

#include "parakeet_capi.h"
#include "wav_reader.h"

namespace {

constexpr const char* kTag = "Parakeet";

// 0 picks the head by the model's architecture (the transducer for Parakeet V3,
// Fluid Speech Pro and ekko), what desktop's `parakeet-cli transcribe` runs with
// no `--decoder` flag. EkkoBridge.mm: kEkkoDefaultDecoder.
constexpr int kDefaultDecoder = 0;
constexpr int kSampleRate = 16000;

parakeet_ctx* FromLong(jlong handle) { return reinterpret_cast<parakeet_ctx*>(handle); }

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

// parakeet.cpp reads PARAKEET_ATT_CONTEXT with getenv on every forward pass and
// its thread count is process-wide, so both are set before every load and
// transcription with this lock held: two engines (ekko and Parakeet) never run
// with each other's values. EkkoBridge.mm: EkkoProcessLock.
std::mutex& ProcessLock() {
    static std::mutex lock;
    return lock;
}

// Loaded contexts in the process, under ProcessLock(). parakeet_capi_free keeps
// the process-wide backend and its graph buffers (about 100 MB after a 15 s
// slice, more after 30 s), so they are freed when this reaches 0: a release
// under memory pressure then gives back all of it.
int g_live_contexts = 0;

// Under ProcessLock(). `attention` is ekko's "128", or empty for the model's own
// attention (Parakeet V3, Fluid Speech Pro). The build has no GPU backend, so
// PARAKEET_DEVICE is never needed.
void SetEnvironment(const std::string& attention, int threads) {
    if (attention.empty()) {
        unsetenv("PARAKEET_ATT_CONTEXT");
    } else {
        setenv("PARAKEET_ATT_CONTEXT", attention.c_str(), 1);
    }
    parakeet_capi_set_threads(threads);
}

// The slice as desktop hands it to `parakeet-cli`: written as 16-bit PCM
// (scaled by 0x8000 below zero and 0x7fff above, rounded like Math.round) and
// read back as int16 / 32768, so the model hears exactly what desktop's
// benchmark measured. ParakeetCppEngine.swift: pcm16RoundTrip.
void Pcm16RoundTrip(std::vector<float>& samples) {
    for (float& sample : samples) {
        double s = sample;
        if (s < -1) s = -1;
        if (s > 1) s = 1;
        const double scaled = s < 0 ? s * 32768 : s * 32767;
        const double down = std::floor(scaled);
        const double quantised = scaled - down >= 0.5 ? down + 1 : down;
        sample = float(int16_t(quantised)) * (1.0f / 32768.0f);
    }
}

// With the mmap patch a load only maps the GGUF, and the weights are read from
// flash by the page faults of the first transcription. When the file was not in
// the page cache (after a reboot, or once the kernel dropped it) that added
// 3.6 s to a 4 s Parakeet V3 clip on the moto g06 power (5.8 s against 2.2 s).
// Reading the file once, sequentially, fills the page cache in 2.2 s (0.5 s for
// ekko), and the load runs in the warm-up while the user speaks; when the file
// is already cached it costs 0.2 s. posix_fadvise(WILLNEED) did nothing there.
// The pages stay clean and file-backed: the kernel may drop them again.
void ReadThrough(const std::string& path) {
    const int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return;
    std::vector<char> buffer(size_t(1) << 20);
    while (read(fd, buffer.data(), buffer.size()) > 0) {
    }
    close(fd);
}

} // namespace

extern "C" {

// Loads a GGUF on the CPU. Returns the context, or throws
// IllegalStateException with parakeet.cpp's reason (thread-local, so it is read
// right here).
JNIEXPORT jlong JNICALL Java_app_codictate_dictation_engine_ParakeetNative_load(JNIEnv* env, jobject,
                                                                                 jstring jModelPath, jint nThreads,
                                                                                 jstring jAttention) {
    const std::string path = ToStdString(env, jModelPath);
    const std::string attention = ToStdString(env, jAttention);
    // Outside the lock: it needs no parakeet.cpp state.
    ReadThrough(path);
    std::lock_guard<std::mutex> guard(ProcessLock());
    SetEnvironment(attention, int(nThreads));
    parakeet_ctx* ctx = parakeet_capi_load(path.c_str());
    if (!ctx) {
        const char* reason = parakeet_capi_load_error();
        const std::string message = (reason && *reason) ? reason : "unknown error";
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Failed to load model at %s: %s", path.c_str(),
                            message.c_str());
        if (g_live_contexts == 0) parakeet_capi_release_backend();
        ThrowIllegalState(env, "Could not load the speech model: " + message);
        return 0;
    }
    ++g_live_contexts;
    __android_log_print(ANDROID_LOG_INFO, kTag, "Model loaded from: %s (CPU, %d threads)", path.c_str(),
                        int(nThreads));
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL Java_app_codictate_dictation_engine_ParakeetNative_free(JNIEnv*, jobject, jlong jHandle) {
    parakeet_ctx* ctx = FromLong(jHandle);
    if (!ctx) return;
    std::lock_guard<std::mutex> guard(ProcessLock());
    parakeet_capi_free(ctx);
    if (--g_live_contexts == 0) parakeet_capi_release_backend();
    __android_log_print(ANDROID_LOG_INFO, kTag, "Model unloaded.");
}

// Reads a WAV as 16 kHz mono float32 PCM (wav_reader.cpp, shared with the
// crispasr bridges). Throws IllegalStateException when it cannot be read.
JNIEXPORT jfloatArray JNICALL Java_app_codictate_dictation_engine_ParakeetNative_readWav(JNIEnv* env, jobject,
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

// Transcribes samples[start, end) (16 kHz mono) with the default decoder.
// Returns the transcript exactly as parakeet.cpp wrote it, as raw UTF-8 bytes
// (lowercase and unpunctuated for ekko, possibly empty), or throws
// IllegalStateException with parakeet_capi_last_error. Bytes, not a jstring:
// NewStringUTF takes Modified UTF-8.
JNIEXPORT jbyteArray JNICALL Java_app_codictate_dictation_engine_ParakeetNative_transcribe(
    JNIEnv* env, jobject, jlong jHandle, jfloatArray jSamples, jint start, jint end, jint nThreads,
    jstring jAttention) {
    parakeet_ctx* ctx = FromLong(jHandle);
    if (!ctx) {
        ThrowIllegalState(env, "The speech model is not loaded.");
        return nullptr;
    }
    const jsize total = env->GetArrayLength(jSamples);
    if (start < 0 || end < start || end > total) {
        ThrowIllegalState(env, "Slice is out of range.");
        return nullptr;
    }
    std::vector<float> pcm(size_t(end - start));
    env->GetFloatArrayRegion(jSamples, start, end - start, pcm.data());
    Pcm16RoundTrip(pcm);
    const std::string attention = ToStdString(env, jAttention);

    std::string text;
    {
        std::lock_guard<std::mutex> guard(ProcessLock());
        SetEnvironment(attention, int(nThreads));
        char* raw = parakeet_capi_transcribe_pcm(ctx, pcm.data(), int(pcm.size()), kSampleRate, kDefaultDecoder);
        if (!raw) {
            const char* reason = parakeet_capi_last_error(ctx);
            const std::string message = (reason && *reason) ? reason : "unknown error";
            __android_log_print(ANDROID_LOG_ERROR, kTag, "Transcription failed: %s", message.c_str());
            ThrowIllegalState(env, "Transcription failed: " + message);
            return nullptr;
        }
        text = raw;
        parakeet_capi_free_string(raw);
    }

    jbyteArray out = env->NewByteArray(jsize(text.size()));
    if (!out) return nullptr; // OutOfMemoryError is pending
    env->SetByteArrayRegion(out, 0, jsize(text.size()), reinterpret_cast<const jbyte*>(text.data()));
    return out;
}

} // extern "C"
