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

// Puts the file's pages in the page cache: reads, once and in order, the parts
// mincore reports missing. The weights run from the mapping, so a page not in
// the cache is read from flash by the page fault of the first request that
// touches it, which made the first generation after a load ten times slower.
// Cheap when the file is cached (no read). Never fails a load: a file it cannot
// open or map is left to the page faults.
struct PageInStats {
    size_t file_bytes = 0;
    size_t resident_bytes = 0; // before
    size_t read_bytes = 0;
    double seconds = 0;
};
PageInStats PageIn(const std::string& path);

// Loads the GGUF on the CPU, memory-mapped. nullptr on failure.
Runtime* Load(const std::string& path, const LoadOptions& options);
// Frees the kept context and the model.
void Free(Runtime* runtime);

// Abandons every Format call started before it: a running generation stops at
// its next token (or inside llama_decode, via its abort callback) and fails
// with "cancelled". Process-wide, like the bridge on iOS.
uint64_t CancelEpoch();
void CancelPending();

// While on, a Prewarm stops inside the decode it is in (its piece is read
// again later) and starts none: the Speech Model's transcription must not
// share the CPU with it, since ggml's threads wait for each other at every
// step. Process-wide; Format is never stopped by it.
void SetPrewarmYield(bool yield);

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

struct PrewarmStats {
    // The prompt prefix every request with these settings shares (the system
    // prompt and the control line), and how much of it the kept context held
    // before this step.
    int prefix_tokens = 0;
    int cached_tokens = 0;
    int read_tokens = 0;
    double seconds = 0;
    bool cancelled = false;
    // Stopped by SetPrewarmYield; the piece was not read.
    bool yielded = false;
    std::string error;
};

// Reads the next piece, at most `max_tokens` (up to 128), of the prompt prefix
// a request with these settings starts with into the kept context, creating
// it if needed, so the first request after a load reads only its transcript.
// Reading also pages in every weight the requests use. Returns the prefix
// tokens still to read (0: all of it is cached); -2 when SetPrewarmYield
// stopped it (call again once the yield is off); -1 on failure, cancellation
// (`epoch` as in Format) or without a kept context (LoadOptions::reuse_prompt
// false).
int Prewarm(Runtime* runtime, const std::string& styling, const std::string& context, int threads, uint64_t epoch,
            int max_tokens, PrewarmStats* stats);

struct Result {
    bool ok = false;
    // UTF-8, trimmed. Empty with ok: a successful cleanup with no output.
    std::string text;
    std::string error;
    Stats stats;
};

// One chunk (the caller chunks, as S1MiniFormatter does). `threads` read the
// prompt; at most 4 of them generate (s1mini.cpp, kGenerationThreads). `epoch`
// is CancelEpoch() as the caller read it when it made the request.
Result Format(Runtime* runtime, const std::string& transcript, const std::string& styling,
              const std::string& context, int threads, uint64_t epoch);

} // namespace codictate::s1mini
