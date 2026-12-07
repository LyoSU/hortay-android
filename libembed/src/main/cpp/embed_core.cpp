#include "embed_core.h"

#include <climits>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <new>
#include <regex>
#include <utility>
#include <vector>

#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <unistd.h>

#include "ggml-backend.h"
#include "gguf.h"
#include "llama.h"

#if defined(__ANDROID__)
#include <android/log.h>
#endif

namespace hortay_embed {

namespace {

// Architectures the curated model list uses (EmbeddingGemma 1 and 2, multilingual-e5). Anything else
// is refused before load: the app never needs it, and a smaller surface is a smaller attack
// surface for a file that came over the network.
constexpr const char *ALLOWED_ARCHS[] = {"gemma-embedding", "gemma-embedding2", "bert"};

// Token budget of one batch and the sequences evaluated together in it. These embedding
// graphs are non-causal, so the whole batch is one ubatch and attention scratch grows with
// its square: 512 tokens keep it to a few MB.
constexpr uint32_t BATCH_TOKENS = 512;
constexpr uint32_t MAX_SEQS = 4;
constexpr int DEFAULT_THREADS = 2;
constexpr int DEFAULT_MAX_TOKENS = 256;

std::once_flag g_init_once;

void log_sink(enum ggml_log_level level, const char *text, void *) {
    // INFO and below is per-tensor chatter at load; only warnings and errors are kept — and
    // the few INFO lines that size the memory ("CPU_REPACK model buffer size = …", "CPU compute
    // buffer size = …", "output buffer size", flash attention on/off), once per load.
#if defined(__ANDROID__)
    if (level == GGML_LOG_LEVEL_ERROR) {
        __android_log_print(ANDROID_LOG_ERROR, "HortayEmbed", "%s", text);
    } else if (level == GGML_LOG_LEVEL_WARN) {
        __android_log_print(ANDROID_LOG_WARN, "HortayEmbed", "%s", text);
    } else if (level == GGML_LOG_LEVEL_INFO && text &&
               // CPU_Mapped comes once per mapped range — about a hundred lines when the
               // blocks' weights are repacked (they split the mapping); the file size says it.
               ((std::strstr(text, "buffer size") && !std::strstr(text, "CPU_Mapped")) ||
                std::strstr(text, "flash_attn") || std::strstr(text, "n_ctx "))) {
        __android_log_print(ANDROID_LOG_INFO, "HortayEmbed", "%s", text);
    }
#else
    if (level == GGML_LOG_LEVEL_ERROR || level == GGML_LOG_LEVEL_WARN) std::fputs(text, stderr);
#endif
}

long long file_size(const char *path) {
    FILE *f = std::fopen(path, "rb");
    if (!f) return -1;
    long long size = -1;
    if (std::fseek(f, 0, SEEK_END) == 0) size = std::ftell(f);
    std::fclose(f);
    return size;
}

void l2_normalise(const float *in, float *out, int n) {
    double sum = 0.0;
    for (int i = 0; i < n; ++i) sum += static_cast<double>(in[i]) * in[i];
    const float scale = sum > 0.0 ? static_cast<float>(1.0 / std::sqrt(sum)) : 0.0f;
    for (int i = 0; i < n; ++i) out[i] = in[i] * scale;
}

}  // namespace

struct Engine {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    llama_batch_ext *batch = nullptr;
    const llama_vocab *vocab = nullptr;
    int dim = 0;
    int max_tokens = 0;
    int last_tokens = 0;
    enum llama_pooling_type pooling = LLAMA_POOLING_TYPE_MEAN;
};

void init() {
    std::call_once(g_init_once, [] {
        llama_log_set(log_sink, nullptr);
        llama_backend_init();
    });
}

std::string validate(const char *path) {
    init();
    const long long size = file_size(path);
    if (size <= 0) return "model file missing or empty";

    gguf_init_params params{};
    params.no_alloc = true;
    params.ctx = nullptr;
    gguf_context *g = gguf_init_from_file(path, params);
    if (!g) return "not a valid GGUF file";

    std::string error;
    const int64_t arch_key = gguf_find_key(g, "general.architecture");
    if (arch_key < 0 || gguf_get_kv_type(g, arch_key) != GGUF_TYPE_STRING) {
        error = "GGUF has no architecture";
    } else {
        const std::string arch = gguf_get_val_str(g, arch_key);
        bool allowed = false;
        for (const char *a : ALLOWED_ARCHS) allowed = allowed || arch == a;
        if (!allowed) error = "unsupported model architecture: " + arch;
    }
    if (error.empty()) {
        const int64_t n_tensors = gguf_get_n_tensors(g);
        if (n_tensors <= 0) error = "GGUF has no tensors";
        const auto usize = static_cast<unsigned long long>(size);
        const unsigned long long data = gguf_get_data_offset(g);
        for (int64_t i = 0; error.empty() && i < n_tensors; ++i) {
            const unsigned long long off = gguf_get_tensor_offset(g, i);
            const unsigned long long len = gguf_get_tensor_size(g, i);
            // Overflow-safe form of data + off + len > size: a truncated download.
            if (data > usize || off > usize - data || len > usize - data - off) {
                error = "model file is truncated";
            }
        }
    }
    gguf_free(g);
    return error;
}

namespace {

#ifndef MADV_PAGEOUT
#define MADV_PAGEOUT 21
#endif

// The transformer blocks' matmul weights, by GGUF tensor name (llama-arch.cpp's
// LLM_TENSOR_ATTN_* / LLM_TENSOR_FFN_* names). Matched by llama.cpp with std::regex_search.
constexpr const char *LAYER_MATMUL_PATTERN =
    "^blk\\.[0-9]+\\.(attn_(q|k|v|qkv|output)|ffn_(gate|up|down))\\.weight$";

// The loader maps the whole GGUF with MAP_POPULATE, so the token table — 262k rows of which a
// post reads a few hundred (EmbeddingGemma: ~200 MB of its ~330 MB) — sits resident in the
// process for nothing. Hand those pages back after the load: MADV_PAGEOUT (Linux 5.4+)
// reclaims them, MADV_DONTNEED at least unmaps them; the rows a batch reads fault back in from
// the file. With OPEN_REPACK_LAYERS the blocks' matmul weights were copied into the repacked
// heap buffer at load and their mapped originals are never read again: they go too, so the
// repacked copy costs the process no more memory than the mapping it replaces. The mapping is
// found in /proc/self/maps by the file's inode, the ranges from the GGUF's own tensor table.
// Clean, read-only, file-backed pages: dropping them is always safe.
void release_unread_pages(const char *path, bool layers_repacked) {
    struct stat st {};
    if (::stat(path, &st) != 0) return;

    gguf_init_params params{};
    params.no_alloc = true;
    params.ctx = nullptr;
    gguf_context *g = gguf_init_from_file(path, params);
    if (!g) return;
    // File byte ranges [first, second) to release.
    std::vector<std::pair<unsigned long long, unsigned long long>> ranges;
    const unsigned long long data = gguf_get_data_offset(g);
    const std::regex layer(LAYER_MATMUL_PATTERN);
    const int64_t n = gguf_get_n_tensors(g);
    for (int64_t i = 0; i < n; ++i) {
        const char *name = gguf_get_tensor_name(g, i);
        const bool unread = std::strcmp(name, "token_embd.weight") == 0 || (layers_repacked && std::regex_search(name, layer));
        if (!unread) continue;
        const unsigned long long beg = data + gguf_get_tensor_offset(g, i);
        const unsigned long long len = gguf_get_tensor_size(g, i);
        if (len > 0) ranges.emplace_back(beg, beg + len);
    }
    gguf_free(g);
    if (ranges.empty()) return;

    FILE *maps = std::fopen("/proc/self/maps", "r");
    if (!maps) return;
    char line[1024];
    const unsigned long long page = static_cast<unsigned long long>(sysconf(_SC_PAGESIZE));
    while (std::fgets(line, sizeof(line), maps)) {
        unsigned long long start = 0, end = 0, offset = 0, inode = 0;
        char perms[8] = {0};
        unsigned dev_major = 0, dev_minor = 0;
        if (std::sscanf(line, "%llx-%llx %7s %llx %x:%x %llu", &start, &end, perms, &offset, &dev_major,
                        &dev_minor, &inode) != 7) {
            continue;
        }
        // The model file's own mappings only: an inode number is unique per device, not
        // system-wide, and a writable mapping is not the read-only weight map (the
        // MADV_DONTNEED fallback would discard a private writable mapping's changes).
        if (inode != static_cast<unsigned long long>(st.st_ino)) continue;
        if (makedev(dev_major, dev_minor) != st.st_dev) continue;
        if (perms[1] == 'w') continue;
        const unsigned long long map_len = end - start;
        for (const auto &r : ranges) {
            // This mapping's part of the range in file offsets, then in addresses; whole pages
            // only, so a page shared with a tensor still in use is kept.
            const unsigned long long lo = r.first > offset ? r.first : offset;
            const unsigned long long hi = r.second < (offset + map_len) ? r.second : (offset + map_len);
            if (lo >= hi) continue;
            unsigned long long a = start + (lo - offset);
            unsigned long long b = start + (hi - offset);
            a = (a + page - 1) & ~(page - 1);
            b &= ~(page - 1);
            if (a >= b) continue;
            void *addr = reinterpret_cast<void *>(a);
            if (madvise(addr, b - a, MADV_PAGEOUT) != 0) madvise(addr, b - a, MADV_DONTNEED);
        }
    }
    std::fclose(maps);
}

// ggml's CPU_REPACK buffer type, or null when the CPU backend offers none.
ggml_backend_buffer_type_t cpu_repack_buffer_type() {
    ggml_backend_dev_t cpu = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    if (!cpu) return nullptr;
    auto get_extra = reinterpret_cast<ggml_backend_dev_get_extra_bufts_t>(
        ggml_backend_reg_get_proc_address(ggml_backend_dev_backend_reg(cpu), "ggml_backend_dev_get_extra_bufts"));
    if (!get_extra) return nullptr;
    for (ggml_backend_buffer_type_t *b = get_extra(cpu); b && *b; ++b) {
        if (std::strcmp(ggml_backend_buft_name(*b), "CPU_REPACK") == 0) return *b;
    }
    return nullptr;
}

// True when every tensor LAYER_MATMUL_PATTERN names (at least one) is a 2-D Q8_0 matrix with a
// multiple of 4 rows — the shape CPU_REPACK's Q8_0 kernels take on every aarch64 core. A
// weight placed in that buffer which it can't repack would abort the load, so anything else
// (another quantisation, an odd shape) keeps the plain mapped load.
bool layers_repackable(const char *path) {
    ggml_context *meta = nullptr;
    gguf_init_params params{};
    params.no_alloc = true;
    params.ctx = &meta;
    gguf_context *g = gguf_init_from_file(path, params);
    if (!g) return false;
    const std::regex pattern(LAYER_MATMUL_PATTERN);
    int matched = 0;
    bool ok = meta != nullptr;
    const int64_t n = gguf_get_n_tensors(g);
    for (int64_t i = 0; ok && i < n; ++i) {
        const char *name = gguf_get_tensor_name(g, i);
        if (!std::regex_search(name, pattern)) continue;
        const ggml_tensor *t = ggml_get_tensor(meta, name);
        ok = t && t->type == GGML_TYPE_Q8_0 && ggml_n_dims(t) == 2 && t->ne[1] % 4 == 0;
        ++matched;
    }
    if (meta) ggml_free(meta);
    gguf_free(g);
    return ok && matched > 0;
}

}  // namespace

void close(Engine *e) {
    if (!e) return;
    if (e->batch) llama_batch_ext_free(e->batch);
    if (e->ctx) llama_free(e->ctx);
    if (e->model) llama_model_free(e->model);
    delete e;
}

Engine *open(const char *path, int threads, int max_tokens, int flags, std::string &error) {
    error = validate(path);
    if (!error.empty()) return nullptr;

    auto *e = new (std::nothrow) Engine();
    if (!e) {
        error = "out of memory";
        return nullptr;
    }
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.load_mode = LLAMA_LOAD_MODE_MMAP;  // weights stay in the page cache, off the Java heap
    mp.lazy_mode = LLAMA_LAZY_MODE_OFF;
    // Off: every weight stays a view of the mapped file (no heap copy, nothing to convert at
    // load). On: ggml repacks matmul weights into its interleaved layout on the heap.
    mp.use_extra_bufts = (flags & OPEN_REPACK_WEIGHTS) != 0;
    // OPEN_REPACK_LAYERS: no extra buffer types in general, but the blocks' matmul weights
    // go to CPU_REPACK by name. The override must outlive the load call only.
    llama_model_tensor_buft_override overrides[2] = {{nullptr, nullptr}, {nullptr, nullptr}};
    if (!mp.use_extra_bufts && (flags & OPEN_REPACK_LAYERS) != 0 && layers_repackable(path)) {
        if (ggml_backend_buffer_type_t repack = cpu_repack_buffer_type()) {
            overrides[0] = {LAYER_MATMUL_PATTERN, repack};
            mp.tensor_buft_overrides = overrides;
        }
    }
    e->model = llama_model_load_from_file(path, mp);
    if (!e->model) {
        close(e);
        error = "model failed to load";
        return nullptr;
    }
    if (llama_model_has_encoder(e->model) && llama_model_has_decoder(e->model)) {
        close(e);
        error = "encoder-decoder models are not supported";
        return nullptr;
    }

    int limit = max_tokens > 0 ? max_tokens : DEFAULT_MAX_TOKENS;
    const int ctx_train = llama_model_n_ctx_train(e->model);
    if (ctx_train > 0 && limit > ctx_train) limit = ctx_train;
    if (limit > static_cast<int>(BATCH_TOKENS)) limit = static_cast<int>(BATCH_TOKENS);
    e->max_tokens = limit;

    llama_context_params cp = llama_context_default_params();
    cp.embeddings = true;
    cp.n_ctx = BATCH_TOKENS;
    cp.n_batch = BATCH_TOKENS;
    cp.n_ubatch = BATCH_TOKENS;  // non-causal models need the whole batch in one ubatch
    cp.n_seq_max = MAX_SEQS;
    // These models keep no KV cache; a unified context just keeps n_ctx at 512 instead of
    // padding a per-sequence share up to 256 x MAX_SEQS.
    cp.kv_unified = true;
    cp.n_threads = threads > 0 ? threads : DEFAULT_THREADS;
    cp.n_threads_batch = cp.n_threads;
    cp.pooling_type = LLAMA_POOLING_TYPE_UNSPECIFIED;  // the GGUF's own pooling
    cp.no_perf = true;
    e->ctx = llama_init_from_model(e->model, cp);
    if (!e->ctx) {
        close(e);
        error = "inference context failed to start";
        return nullptr;
    }
    // With every weight repacked (OPEN_REPACK_WEIGHTS) ggml copied the same blocks' matmuls
    // the override names, so their mapped originals are just as unread.
    const bool layers_copied = mp.tensor_buft_overrides != nullptr || (mp.use_extra_bufts && layers_repackable(path));
    release_unread_pages(path, layers_copied);
    e->batch = llama_batch_ext_init(e->ctx);
    e->vocab = llama_model_get_vocab(e->model);
    e->dim = llama_model_n_embd_out(e->model);
    e->pooling = llama_pooling_type(e->ctx);
    if (!e->batch || !e->vocab || e->dim <= 0 || e->pooling == LLAMA_POOLING_TYPE_RANK) {
        close(e);
        error = "model is not a text-embedding model";
        return nullptr;
    }
    return e;
}

int dimension(const Engine *e) { return e ? e->dim : 0; }

int last_token_count(const Engine *e) { return e ? e->last_tokens : 0; }

namespace {

std::vector<llama_token> tokenize(const Engine &e, const std::string &text) {
    std::vector<llama_token> tokens(text.size() + 8);
    int32_t n = llama_tokenize(e.vocab, text.data(), static_cast<int32_t>(text.size()), tokens.data(),
                               static_cast<int32_t>(tokens.size()), /*add_special*/ true, /*parse_special*/ false);
    if (n < 0) {
        if (n == INT32_MIN) return {};
        tokens.resize(static_cast<size_t>(-n));
        n = llama_tokenize(e.vocab, text.data(), static_cast<int32_t>(text.size()), tokens.data(),
                           static_cast<int32_t>(tokens.size()), true, false);
        if (n < 0) return {};
    }
    tokens.resize(static_cast<size_t>(n));
    if (static_cast<int>(tokens.size()) > e.max_tokens) {
        // Keep the closing special token (EOS / SEP) the model pools over.
        const bool closes = llama_vocab_get_add_eos(e.vocab) || llama_vocab_get_add_sep(e.vocab);
        const llama_token last = tokens.back();
        tokens.resize(static_cast<size_t>(e.max_tokens));
        if (closes) tokens.back() = last;
    }
    return tokens;
}

// Evaluates seqs[first, first + count) in one batch and appends their pooled vectors to out.
bool run_batch(Engine &e, const std::vector<std::vector<llama_token>> &seqs, size_t first, size_t count,
               std::vector<float> &out) {
    llama_batch_ext_clear(e.batch);
    for (size_t s = 0; s < count; ++s) {
        const auto &tokens = seqs[first + s];
        const auto seq_id = static_cast<llama_seq_id>(s);
        for (size_t p = 0; p < tokens.size(); ++p) {
            const int32_t idx = llama_batch_ext_add_token(e.batch, seq_id, tokens[p]);
            if (idx < 0) return false;
            const llama_pos pos[4] = {static_cast<llama_pos>(p), 0, 0, 0};
            if (!llama_batch_ext_set_pos(e.batch, idx, pos)) return false;
            if (!llama_batch_ext_set_output_embd(e.batch, idx, true)) return false;
        }
    }
    llama_memory_clear(llama_get_memory(e.ctx), true);
    if (llama_process(e.ctx, LLAMA_PROCESS_TYPE_DECODE, e.batch) != 0) return false;

    std::vector<float> norm(static_cast<size_t>(e.dim));
    int32_t token_index = 0;
    for (size_t s = 0; s < count; ++s) {
        token_index += static_cast<int32_t>(seqs[first + s].size());
        const float *v = e.pooling == LLAMA_POOLING_TYPE_NONE
            // No pooling in the model: the sequence's last (closing) token stands for it.
            ? llama_get_embeddings_ith(e.ctx, token_index - 1)
            : llama_get_embeddings_seq(e.ctx, static_cast<llama_seq_id>(s));
        if (!v) return false;
        l2_normalise(v, norm.data(), e.dim);
        out.insert(out.end(), norm.begin(), norm.end());
    }
    return true;
}

}  // namespace

bool embed(Engine *e, const std::vector<std::string> &texts, std::vector<float> &out) {
    if (!e) return false;
    std::vector<std::vector<llama_token>> seqs;
    seqs.reserve(texts.size());
    for (const auto &t : texts) {
        std::vector<llama_token> tokens = tokenize(*e, t);
        if (tokens.empty()) return false;
        seqs.push_back(std::move(tokens));
    }
    out.clear();
    out.reserve(texts.size() * static_cast<size_t>(e->dim));
    int total = 0;
    for (const auto &s : seqs) total += static_cast<int>(s.size());
    size_t start = 0;
    while (start < seqs.size()) {
        size_t count = 0;
        size_t budget = 0;
        while (start + count < seqs.size() && count < MAX_SEQS &&
               budget + seqs[start + count].size() <= BATCH_TOKENS) {
            budget += seqs[start + count].size();
            ++count;
        }
        if (count == 0 || !run_batch(*e, seqs, start, count, out)) return false;
        start += count;
    }
    e->last_tokens = total;
    return true;
}

}  // namespace hortay_embed
