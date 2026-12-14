// See s1mini.h. Every limit and check here is S1MiniBridge.mm's, so a
// transcript is cleaned the same way on both platforms; the differences are
// Android's: CPU only, the thread count, the context's size, and a context
// kept between requests, which reads only the part of a prompt that differs
// from the last one (the system prompt, and the control line while the
// settings stay, are read once, by Prewarm while the user speaks).

#include "s1mini.h"

#include "llama.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <mutex>
#include <vector>

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

namespace codictate::s1mini {
namespace {

std::atomic<uint64_t> g_cancel_epoch{0};
// SetPrewarmYield: a Prewarm decode stops for the Speech Model.
std::atomic<bool> g_prewarm_yield{false};
void (*g_log_sink)(int, const char*) = nullptr;

constexpr const char* kSystemPrompt =
    "You are a text normalizer for speech-to-text transcripts. The input begins with a control line "
    "specifying the styling, structure, and context settings; clean the transcript to match those "
    "settings and output only the cleaned text.";

// The start of S1-mini's documented prompt, up to the transcript: the same for
// every request with these settings. `[Structure: lists]` is always sent
// (ADR-0002): bullets when the transcript calls for a list, prose otherwise.
std::string PrefixFor(const std::string& styling, const std::string& context) {
    std::string prompt;
    prompt.reserve(512);
    prompt += "<|im_start|>system\n";
    prompt += kSystemPrompt;
    prompt += "<|im_end|>\n<|im_start|>user\n[Styling: ";
    prompt += styling;
    prompt += "] [Structure: lists] [Context: ";
    prompt += context;
    prompt += "]\n";
    return prompt;
}

// S1-mini's documented prompt.
std::string PromptFor(const std::string& transcript, const std::string& styling, const std::string& context) {
    std::string prompt = PrefixFor(styling, context);
    prompt += transcript;
    prompt += "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n";
    return prompt;
}

bool Tokenize(const llama_vocab* vocab, const std::string& text, std::vector<llama_token>& tokens) {
    int32_t count = llama_tokenize(vocab, text.data(), int32_t(text.size()), nullptr, 0, true, true);
    if (count >= 0) return false;
    tokens.resize(size_t(-count));
    count = llama_tokenize(vocab, text.data(), int32_t(text.size()), tokens.data(), int32_t(tokens.size()), true, true);
    if (count < 0) return false;
    tokens.resize(size_t(count));
    return true;
}

bool AppendPiece(const llama_vocab* vocab, llama_token token, std::string& output) {
    std::vector<char> buffer(64);
    int32_t size = llama_token_to_piece(vocab, token, buffer.data(), int32_t(buffer.size()), 0, false);
    if (size < 0) {
        buffer.resize(size_t(-size));
        size = llama_token_to_piece(vocab, token, buffer.data(), int32_t(buffer.size()), 0, false);
    }
    if (size < 0) return false;
    output.append(buffer.data(), size_t(size));
    return true;
}

// Strict UTF-8 (no overlongs, surrogates or values past U+10FFFF), as
// NSString's initWithBytes:encoding:NSUTF8StringEncoding rejects.
bool IsValidUtf8(const std::string& text) {
    const auto* s = reinterpret_cast<const unsigned char*>(text.data());
    size_t i = 0;
    const size_t n = text.size();
    while (i < n) {
        const unsigned char c = s[i];
        size_t extra;
        uint32_t cp;
        if (c < 0x80) { ++i; continue; }
        if ((c & 0xE0) == 0xC0) { extra = 1; cp = c & 0x1F; }
        else if ((c & 0xF0) == 0xE0) { extra = 2; cp = c & 0x0F; }
        else if ((c & 0xF8) == 0xF0) { extra = 3; cp = c & 0x07; }
        else return false;
        if (i + extra >= n) return false;
        for (size_t k = 1; k <= extra; ++k) {
            if ((s[i + k] & 0xC0) != 0x80) return false;
            cp = (cp << 6) | (s[i + k] & 0x3F);
        }
        if ((extra == 1 && cp < 0x80) || (extra == 2 && cp < 0x800) || (extra == 3 && cp < 0x10000)) return false;
        if (cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) return false;
        i += extra + 1;
    }
    return true;
}

std::string Trim(const std::string& text) {
    const char* space = " \t\n\r\f\v";
    const size_t first = text.find_first_not_of(space);
    if (first == std::string::npos) return {};
    const size_t last = text.find_last_not_of(space);
    return text.substr(first, last - first + 1);
}

double SecondsSince(std::chrono::steady_clock::time_point start) {
    return std::chrono::duration<double>(std::chrono::steady_clock::now() - start).count();
}

struct AbortState {
    std::atomic<uint64_t> epoch{0};
    // Set while Prewarm decodes, which g_prewarm_yield stops too.
    std::atomic<bool> prewarming{false};
};

bool ShouldAbort(void* data) {
    const auto* state = static_cast<AbortState*>(data);
    if (state->prewarming.load() && g_prewarm_yield.load()) return true;
    return g_cancel_epoch.load() != state->epoch.load();
}

void LogTrampoline(enum ggml_log_level level, const char* text, void*) {
    if (g_log_sink && (level == GGML_LOG_LEVEL_WARN || level == GGML_LOG_LEVEL_ERROR)) g_log_sink(int(level), text);
}

// Prompt tokens per llama_decode call (and per ubatch). Keeps the transient
// compute buffer modest, as on iOS.
constexpr int32_t kBatch = 128;

// The kept context, in tokens. A request fits when its prompt plus its token
// limit fits: a prompt of up to 233 tokens, a transcript of about 600
// characters (three sentences are about 120). Its f16 KV cache is 112 KB a
// token (Qwen3-0.6B), 56 MB, held while S1-mini is loaded. A larger request
// runs in a context of its own, sized to it, as every request did before.
constexpr uint32_t kKeptContextTokens = 512;

// Threads that generate (one token per decode). Generating a token reads every
// weight once and little else, so it is bound by memory, not the cores: on the
// moto g06 power (2x A75 + 6x A55) 4 threads generate as fast as 6 on an idle
// phone (13.2 tok/s), and with two cores busy elsewhere 6 threads sometimes
// collapsed (2.8 tok/s for a whole turn) while 4 held 11 tok/s. Reading the
// prompt is bound by the cores and keeps every thread the caller gives.
constexpr int kGenerationThreads = 4;

llama_context* NewContext(llama_model* model, uint32_t n_ctx, int threads, AbortState* abort) {
    llama_context_params params = llama_context_default_params();
    params.n_ctx = n_ctx;
    params.n_batch = std::min<uint32_t>(kBatch, n_ctx);
    params.n_ubatch = params.n_batch;
    params.n_threads = std::min(threads, kGenerationThreads);
    params.n_threads_batch = threads;
    params.no_perf = true;
    params.abort_callback = ShouldAbort;
    params.abort_callback_data = abort;
    return llama_init_from_model(model, params);
}

// How many of `prompt`'s first tokens can keep the KV cells `kept` left, so
// that the rest gives the logits a fresh context reading the whole prompt
// gives, bit for bit: all the tokens the two share, but the last two.
//
// Our ggml patch (third-party/llama.cpp/0001-cpu-flash-attn-batch-invariant.patch)
// reads every batch of two or more tokens with the same f32 flash-attention
// kernel, which treats each token on its own, as everything else ggml does on
// the CPU here does (matrix products of the mapped Q4_K and Q6_K weights,
// norms, RoPE; LoadOptions::repack's kernels are not checked). So a token's KV
// cells and logits do not depend on the batch that read it, and the cells sit
// in the same order in both contexts. Only a lone token takes other kernels
// (one-row and split-KV, rounding to f16), so no prompt batch is ever one token
// (NextBatchEnd), and at least two tokens are read here: the last one's logits
// pick the first output token. Without the patch, reusing everything changed 4
// of 38 outputs on the moto g06 power (a list among them).
size_t ReusableTokens(const std::vector<llama_token>& kept, const std::vector<llama_token>& prompt) {
    if (prompt.size() < 2) return 0;
    const size_t limit = std::min(kept.size(), prompt.size() - 2);
    size_t n = 0;
    while (n < limit && kept[n] == prompt[n]) ++n;
    return n;
}

// Where the batch of prompt tokens starting at `offset` ends: at most `max`
// (up to kBatch) tokens, never leaving a lone token after it. `size - offset`
// must be at least 2.
size_t NextBatchEnd(size_t offset, size_t size, size_t max) {
    size_t end = std::min(size, offset + max);
    if (size - end == 1) end = end - offset > 2 ? end - 1 : size;
    return end;
}

} // namespace

struct Runtime {
    llama_model* model = nullptr;
    bool reuse_prompt = true;
    // The kept context, its thread count, and the prompt tokens in its KV
    // cells [0, size) (the generated tokens after them are dropped on the next
    // request).
    llama_context* kept = nullptr;
    int kept_threads = 0;
    std::vector<llama_token> kept_tokens;
    // The kept context's abort callback data; its epoch is set per request.
    AbortState abort;

    void DropKept() {
        if (kept) llama_free(kept);
        kept = nullptr;
        kept_threads = 0;
        kept_tokens.clear();
    }

    // The kept context for `threads`, created when there is none (nullptr when
    // that fails). A different thread count makes a new one.
    llama_context* EnsureKept(int threads) {
        if (kept && kept_threads != threads) DropKept();
        if (!kept) {
            kept = NewContext(model, kKeptContextTokens, threads, &abort);
            kept_threads = kept ? threads : 0;
        }
        return kept;
    }
};

void InitBackend(void (*sink)(int, const char*)) {
    static std::once_flag once;
    std::call_once(once, [sink] {
        g_log_sink = sink;
        if (sink) llama_log_set(LogTrampoline, nullptr);
        llama_backend_init();
    });
}

Runtime* Load(const std::string& path, const LoadOptions& options) {
    llama_model_params params = llama_model_default_params();
    params.n_gpu_layers = 0;
    params.use_mmap = true;
    params.use_extra_bufts = options.repack;
    llama_model* model = llama_model_load_from_file(path.c_str(), params);
    if (!model) return nullptr;
    auto* runtime = new Runtime;
    runtime->model = model;
    runtime->reuse_prompt = options.reuse_prompt;
    return runtime;
}

void Free(Runtime* runtime) {
    if (!runtime) return;
    runtime->DropKept();
    llama_model_free(runtime->model);
    delete runtime;
}

PageInStats PageIn(const std::string& path) {
    PageInStats stats;
    const auto start = std::chrono::steady_clock::now();
    const int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return stats;
    struct stat st {};
    if (fstat(fd, &st) != 0 || st.st_size <= 0) {
        close(fd);
        return stats;
    }
    const size_t size = size_t(st.st_size);
    stats.file_bytes = size;
    const size_t page = size_t(sysconf(_SC_PAGESIZE));
    const size_t pages = (size + page - 1) / page;
    std::vector<unsigned char> resident(pages, 0);
    // A mapping of our own, only for mincore: it never touches the pages. If
    // mincore fails, everything counts as missing and the whole file is read.
    void* map = mmap(nullptr, size, PROT_READ, MAP_SHARED, fd, 0);
    if (map != MAP_FAILED) {
        if (mincore(map, size, resident.data()) != 0) std::fill(resident.begin(), resident.end(), 0);
        munmap(map, size);
    }
    std::vector<char> buffer(size_t(1) << 20);
    size_t i = 0;
    while (i < pages) {
        if (resident[i] & 1) {
            stats.resident_bytes += std::min(page, size - i * page);
            ++i;
            continue;
        }
        size_t j = i;
        while (j < pages && !(resident[j] & 1)) ++j;
        // Pages [i, j) are missing: read them in order.
        off_t offset = off_t(i * page);
        const off_t end = off_t(std::min(size, j * page));
        while (offset < end) {
            const ssize_t got = pread(fd, buffer.data(), std::min(buffer.size(), size_t(end - offset)), offset);
            if (got <= 0) break;
            offset += got;
            stats.read_bytes += size_t(got);
        }
        i = j;
    }
    close(fd);
    stats.seconds = SecondsSince(start);
    return stats;
}

int Prewarm(Runtime* runtime, const std::string& styling, const std::string& context, int threads, uint64_t epoch,
            int max_tokens, PrewarmStats* stats) {
    PrewarmStats local;
    PrewarmStats& out = stats ? *stats : local;
    const auto start = std::chrono::steady_clock::now();
    if (!runtime->reuse_prompt) return -1;
    if (g_cancel_epoch.load() != epoch) {
        out.cancelled = true;
        return -1;
    }
    std::vector<llama_token> prefix;
    if (!Tokenize(llama_model_get_vocab(runtime->model), PrefixFor(styling, context), prefix) || prefix.size() < 2) {
        out.error = "S1-mini prompt tokenization failed.";
        return -1;
    }
    out.prefix_tokens = int(prefix.size());
    llama_context* ctx = runtime->EnsureKept(threads);
    if (!ctx) {
        out.error = "S1-mini context creation failed.";
        return -1;
    }
    std::vector<llama_token>& cells = runtime->kept_tokens;
    size_t n = 0;
    const size_t limit = std::min(cells.size(), prefix.size());
    while (n < limit && cells[n] == prefix[n]) ++n;
    out.cached_tokens = int(n);
    // The cells past the prefix (a previous transcript) stay until a request
    // replaces them.
    if (n == prefix.size()) return 0;
    // Never one token alone (see ReusableTokens).
    if (prefix.size() - n == 1) --n;
    llama_memory_t memory = llama_get_memory(ctx);
    if (!llama_memory_seq_rm(memory, 0, llama_pos(n), -1)) {
        llama_memory_seq_rm(memory, -1, -1, -1);
        n = 0;
    }
    cells.resize(n);
    if (g_prewarm_yield.load()) {
        out.yielded = true;
        return -2;
    }
    const size_t end = NextBatchEnd(n, prefix.size(), size_t(std::clamp(max_tokens, 2, int(kBatch))));
    runtime->abort.epoch.store(epoch);
    runtime->abort.prewarming.store(true);
    llama_batch batch = llama_batch_get_one(prefix.data() + n, int32_t(end - n));
    const int32_t status = llama_decode(ctx, batch);
    runtime->abort.prewarming.store(false);
    out.seconds = SecondsSince(start);
    if (status != 0) {
        // llama_decode has dropped this batch's cells; the earlier ones stay.
        out.cancelled = g_cancel_epoch.load() != epoch;
        if (out.cancelled) return -1;
        if (g_prewarm_yield.load()) {
            out.yielded = true;
            return -2;
        }
        out.error = "S1-mini prompt evaluation failed.";
        runtime->DropKept();
        return -1;
    }
    cells.assign(prefix.begin(), prefix.begin() + std::ptrdiff_t(end));
    out.read_tokens = int(end - n);
    return int(prefix.size() - end);
}

uint64_t CancelEpoch() { return g_cancel_epoch.load(); }

void SetPrewarmYield(bool yield) { g_prewarm_yield.store(yield); }

void CancelPending() { g_cancel_epoch.fetch_add(1); }

Result Format(Runtime* runtime, const std::string& transcript, const std::string& styling,
              const std::string& context, int threads, uint64_t epoch) {
    Result result;
    if (g_cancel_epoch.load() != epoch) {
        result.error = "S1-mini request was cancelled.";
        result.stats.cancelled = true;
        return result;
    }
    const llama_vocab* vocab = llama_model_get_vocab(runtime->model);
    std::vector<llama_token> transcript_tokens;
    if (!Tokenize(vocab, transcript, transcript_tokens) || transcript_tokens.size() > 1000) {
        result.error = "S1-mini input exceeds its supported chunk size.";
        return result;
    }
    std::vector<llama_token> prompt_tokens;
    if (!Tokenize(vocab, PromptFor(transcript, styling, context), prompt_tokens) || prompt_tokens.empty()) {
        result.error = "S1-mini prompt tokenization failed.";
        return result;
    }
    result.stats.prompt_tokens = int(prompt_tokens.size());

    const int32_t input_estimate = std::max<int32_t>(1, int32_t(prompt_tokens.size()) - 45);
    const int32_t max_new_tokens = int32_t(std::ceil(input_estimate * 1.3)) + 32;
    // iOS sizes the context at max(2048, prompt + 1400). The KV cache is
    // 112 KB a token for S1-mini (Qwen3-0.6B, f16), so 2048 would be 224 MB on
    // a phone that has none to spare; the request never needs more than the
    // prompt plus the token limit, and greedy decoding gives the same text.
    const uint32_t needed = uint32_t(prompt_tokens.size()) + uint32_t(max_new_tokens) + 1;

    const auto prefill_start = std::chrono::steady_clock::now();
    llama_context* ctx = nullptr;
    // In the kept context: the prompt tokens its cells hold, kept up to date.
    std::vector<llama_token>* cells = nullptr;
    AbortState own_abort;
    size_t reused = 0;
    if (runtime->reuse_prompt && needed <= kKeptContextTokens) {
        ctx = runtime->EnsureKept(threads);
        if (ctx) {
            runtime->abort.epoch.store(epoch);
            cells = &runtime->kept_tokens;
            reused = ReusableTokens(*cells, prompt_tokens);
            llama_memory_t memory = llama_get_memory(ctx);
            if (!llama_memory_seq_rm(memory, 0, llama_pos(reused), -1)) {
                llama_memory_seq_rm(memory, -1, -1, -1);
                reused = 0;
            }
            cells->resize(reused);
            result.stats.kept_context = true;
            result.stats.context_tokens = int(kKeptContextTokens);
        }
    } else {
        // Frees the kept cells before a larger context takes their memory.
        runtime->DropKept();
        const uint32_t n_ctx = (needed + 255) / 256 * 256;
        own_abort.epoch.store(epoch);
        ctx = NewContext(runtime->model, n_ctx, threads, &own_abort);
        result.stats.context_tokens = int(n_ctx);
    }
    if (!ctx) {
        result.error = "S1-mini context creation failed.";
        return result;
    }
    result.stats.reused_tokens = int(reused);

    bool prefill_failed = false;
    bool decode_failed = false;
    bool cancelled = false;
    for (size_t offset = reused; offset < prompt_tokens.size();) {
        const size_t end = NextBatchEnd(offset, prompt_tokens.size(), size_t(kBatch));
        llama_batch batch = llama_batch_get_one(prompt_tokens.data() + offset, int32_t(end - offset));
        const int32_t status = llama_decode(ctx, batch);
        if (status != 0) {
            // llama_decode has dropped this batch's cells; the earlier ones stay.
            cancelled = g_cancel_epoch.load() != epoch;
            prefill_failed = !cancelled;
            break;
        }
        if (cells) cells->assign(prompt_tokens.begin(), prompt_tokens.begin() + std::ptrdiff_t(end));
        offset = end;
    }
    result.stats.prefill_seconds = SecondsSince(prefill_start);
    decode_failed = prefill_failed;

    const auto generate_start = std::chrono::steady_clock::now();
    std::string output;
    bool reached_end = false;
    int32_t generated = 0;
    if (!decode_failed && !cancelled) {
        llama_sampler* sampler = llama_sampler_init_greedy();
        for (; generated < max_new_tokens; ++generated) {
            if (g_cancel_epoch.load() != epoch) { cancelled = true; break; }
            llama_token token = llama_sampler_sample(sampler, ctx, -1);
            llama_sampler_accept(sampler, token);
            if (llama_vocab_is_eog(vocab, token)) { reached_end = true; break; }
            if (!AppendPiece(vocab, token, output)) { decode_failed = true; break; }
            llama_batch next = llama_batch_get_one(&token, 1);
            if (llama_decode(ctx, next) != 0) {
                cancelled = g_cancel_epoch.load() != epoch;
                decode_failed = !cancelled;
                break;
            }
        }
        llama_sampler_free(sampler);
    }
    if (!cells) llama_free(ctx);
    result.stats.generated_tokens = generated;
    result.stats.generate_seconds = SecondsSince(generate_start);
    result.stats.cancelled = cancelled;

    if (cancelled) {
        result.error = "S1-mini request was cancelled.";
        return result;
    }
    if (decode_failed) {
        // A failed decode is not expected to leave the kept cells usable.
        if (cells) runtime->DropKept();
        result.error = prefill_failed ? "S1-mini prompt evaluation failed." : "S1-mini generation failed.";
        return result;
    }
    if (!reached_end) {
        result.error = "S1-mini output reached its token limit.";
        return result;
    }
    if (!IsValidUtf8(output)) {
        result.error = "S1-mini returned invalid UTF-8.";
        return result;
    }
    if (output.find("<|im_") != std::string::npos || output.find("<think") != std::string::npos ||
        output.find("</think") != std::string::npos) {
        result.error = "S1-mini returned malformed protocol output.";
        return result;
    }
    result.ok = true;
    result.text = Trim(output);
    return result;
}

} // namespace codictate::s1mini
