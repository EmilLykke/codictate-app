// See s1mini.h. Every limit and check here is S1MiniBridge.mm's, so a
// transcript is cleaned the same way on both platforms; the differences are
// Android's: CPU only, the thread count, the context's size, and a context
// kept between requests, which reads only the part of a prompt that differs
// from the last one (the system prompt, and the control line while the
// settings stay, are read once).

#include "s1mini.h"

#include "llama.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <mutex>
#include <vector>

namespace codictate::s1mini {
namespace {

std::atomic<uint64_t> g_cancel_epoch{0};
void (*g_log_sink)(int, const char*) = nullptr;

constexpr const char* kSystemPrompt =
    "You are a text normalizer for speech-to-text transcripts. The input begins with a control line "
    "specifying the styling, structure, and context settings; clean the transcript to match those "
    "settings and output only the cleaned text.";

// S1-mini's documented prompt. `[Structure: lists]` is always sent (ADR-0002):
// bullets when the transcript calls for a list, prose otherwise.
std::string PromptFor(const std::string& transcript, const std::string& styling, const std::string& context) {
    std::string prompt;
    prompt.reserve(transcript.size() + 512);
    prompt += "<|im_start|>system\n";
    prompt += kSystemPrompt;
    prompt += "<|im_end|>\n<|im_start|>user\n[Styling: ";
    prompt += styling;
    prompt += "] [Structure: lists] [Context: ";
    prompt += context;
    prompt += "]\n";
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
};

bool ShouldAbort(void* data) {
    return g_cancel_epoch.load() != static_cast<AbortState*>(data)->epoch.load();
}

void LogTrampoline(enum ggml_log_level level, const char* text, void*) {
    if (g_log_sink && (level == GGML_LOG_LEVEL_WARN || level == GGML_LOG_LEVEL_ERROR)) g_log_sink(int(level), text);
}

// Prompt tokens per llama_decode call (and per ubatch). Keeps the transient
// compute buffer modest, as on iOS.
constexpr int32_t kBatch = 128;

// ggml's CPU flash attention runs a ubatch of at least this many tokens through
// its tiled kernel (GGML_FA_TILE_Q) and a smaller one through the one-row
// kernel, which rounds Q to f16 and sums V in f16, so a token's KV and logits
// depend on which kernel read it. Both kernels treat each token on its own.
// Reading only the tokens after the common prefix, in one short batch, changed
// 4 of 38 outputs on the moto g06 power (a list among them); see ReusableTokens.
constexpr size_t kTiledRows = 64;

// The kept context, in tokens. A request fits when its prompt plus its token
// limit fits: a prompt of up to 233 tokens, a transcript of about 600
// characters (three sentences are about 120). Its f16 KV cache is 112 KB a
// token (Qwen3-0.6B), 56 MB, held while S1-mini is loaded. A larger request
// runs in a context of its own, sized to it, as every request did before.
constexpr uint32_t kKeptContextTokens = 512;

llama_context* NewContext(llama_model* model, uint32_t n_ctx, int threads, AbortState* abort) {
    llama_context_params params = llama_context_default_params();
    params.n_ctx = n_ctx;
    params.n_batch = std::min<uint32_t>(kBatch, n_ctx);
    params.n_ubatch = params.n_batch;
    params.n_threads = threads;
    params.n_threads_batch = threads;
    params.no_perf = true;
    params.abort_callback = ShouldAbort;
    params.abort_callback_data = abort;
    return llama_init_from_model(model, params);
}

// How many of `prompt`'s first tokens can keep the KV cells `kept` left, so
// that the rest, read in the batches below, gives the logits a fresh context
// reading the whole prompt gives, bit for bit.
//
// A fresh context reads the prompt in batches [0, 128), [128, 256), ... This
// reads the tokens after the kept ones in the same batches, except that the
// first starts later; that batch must stay on the same side of kTiledRows as
// the one it shortens, and keep at least two tokens (a lone token can take the
// split-KV kernel), so some kept tokens may be read again. Everything else
// ggml does on the CPU here (matrix products of the mapped Q4_K and Q6_K
// weights, norms, RoPE) treats each token on its own (LoadOptions::repack's
// kernels are not checked), and the cells sit in the
// same order in both contexts, so the attention window is the same.
size_t ReusableTokens(const std::vector<llama_token>& kept, const std::vector<llama_token>& prompt) {
    // At least the last token is read: its logits pick the first output token.
    const size_t limit = std::min(kept.size(), prompt.size() - 1);
    size_t n = 0;
    while (n < limit && kept[n] == prompt[n]) ++n;
    const size_t batch = size_t(kBatch);
    const size_t start = n / batch * batch;
    if (n == start) return n;
    const size_t end = std::min(prompt.size(), start + batch);
    if (end - start >= kTiledRows) return std::min(n, end - kTiledRows);
    return std::min(n, end - 2);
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

uint64_t CancelEpoch() { return g_cancel_epoch.load(); }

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
        if (runtime->kept && runtime->kept_threads != threads) runtime->DropKept();
        if (!runtime->kept) {
            runtime->kept = NewContext(runtime->model, kKeptContextTokens, threads, &runtime->abort);
            runtime->kept_threads = runtime->kept ? threads : 0;
        }
        ctx = runtime->kept;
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
        // Ends where a fresh context's batch ends (see ReusableTokens).
        const size_t end = std::min(prompt_tokens.size(), (offset / size_t(kBatch) + 1) * size_t(kBatch));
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
