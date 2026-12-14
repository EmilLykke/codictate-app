// S1-mini on llama.cpp: the Android counterpart of the run in
// targets/codictateapp/S1MiniBridge.mm (prompt, limits, greedy decoding and
// output checks), with no JNI in it, so the standalone benchmark runs exactly
// this code. JNI: s1mini_jni.cpp. Kotlin: engine/formatting/S1MiniNative.kt.

#pragma once

#include <atomic>
#include <cstdint>
#include <string>

namespace codictate::s1mini {

// The model and the context kept with it. Not thread-safe: one caller at a
// time (S1MiniRunner's thread).
struct Runtime;

// Initialises llama.cpp's backend once per process and routes its log to
// `sink` (warnings and errors only; nullptr keeps llama.cpp's stderr log).
void InitBackend(void (*sink)(int level, const char* text));

struct LoadOptions {
    // Repacks Q4_K and Q6_K weights into llama.cpp's dotprod layout (anonymous
    // memory) instead of running from the mapped file.
    bool repack = false;
    // Keeps a context between requests and reads only the part of each prompt
    // that differs from the last one (see Format). false: a fresh context per
    // request that reads the whole prompt, the reference the benchmark checks
    // the output against.
    bool reuse_prompt = true;
};

// Loads the GGUF on the CPU, memory-mapped. nullptr on failure.
Runtime* Load(const std::string& path, const LoadOptions& options);
// Frees the kept context and the model.
void Free(Runtime* runtime);

// Abandons every Format call started before it: a running generation stops at
// its next token (or inside llama_decode, via its abort callback) and fails
// with "cancelled". Process-wide, like the bridge on iOS.
uint64_t CancelEpoch();
void CancelPending();

struct Stats {
    int prompt_tokens = 0;
    // Prompt tokens whose KV cells were kept from the previous request.
    int reused_tokens = 0;
    // The context the request ran in, in tokens, and whether it was the kept one.
    int context_tokens = 0;
    bool kept_context = false;
    int generated_tokens = 0;
    // Context creation (when there was one) and reading the prompt.
    double prefill_seconds = 0;
    double generate_seconds = 0;
    bool cancelled = false;
};

struct Result {
    bool ok = false;
    // UTF-8, trimmed. Empty with ok: a successful cleanup with no output.
    std::string text;
    std::string error;
    Stats stats;
};

// One chunk (the caller chunks, as S1MiniFormatter does). `epoch` is
// CancelEpoch() as the caller read it when it made the request.
Result Format(Runtime* runtime, const std::string& transcript, const std::string& styling,
              const std::string& context, int threads, uint64_t epoch);

} // namespace codictate::s1mini
