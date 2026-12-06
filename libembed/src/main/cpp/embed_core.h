// JNI-free core of the text-embedding engine, so a host driver can exercise it against real
// GGUF files (same split as :libwebm's webm_decode.c). See embed_jni.cpp for the contract.
#pragma once

#include <string>
#include <vector>

namespace hortay_embed {

struct Engine;

// Installs the log sink and initialises the ggml backends; idempotent and thread-safe.
void init();

// Empty string when [path] is a GGUF this engine accepts, otherwise why not. Parses only the
// header and tensor table (ggml's bounds-checked reader), never the weights.
std::string validate(const char *path);

// [open] flag: keep ggml's repacked copies of the matmul weights (CPU_REPACK extra buffer
// types). Faster matmuls, but every repacked weight is a heap copy of the mapped file — and a
// model whose output head is its tied token embedding (EmbeddingGemma: 262k x 768) gets that
// head repacked too, ~200 MB that an embedding graph never reads.
constexpr int OPEN_REPACK_WEIGHTS = 1;

// [open] flag: repack only the transformer blocks' matmul weights (attention and feed-forward
// projections), leaving the token embedding and a tied output head as views of the mapped
// file. For EmbeddingGemma that is the speed of OPEN_REPACK_WEIGHTS for ~100 MB of heap
// instead of ~300 MB. Applied only when every weight it names is one the CPU_REPACK buffer can
// take (Q8_0, rows a multiple of 4); otherwise the model loads unrepacked. Ignored together
// with OPEN_REPACK_WEIGHTS.
constexpr int OPEN_REPACK_LAYERS = 2;

// Loads [path] (memory-mapped) for embedding. Null on failure with the reason in [error].
// [threads] <= 0 picks 2; [max_tokens] caps each text (clamped to the model and batch);
// [flags] is a set of OPEN_* bits.
Engine *open(const char *path, int threads, int max_tokens, int flags, std::string &error);

// Output vector length (0 for null).
int dimension(const Engine *engine);

// One L2-normalised vector per text, concatenated (texts.size() * dimension() floats).
// False on failure; [out] is then unspecified. Calls on one engine must not overlap.
bool embed(Engine *engine, const std::vector<std::string> &texts, std::vector<float> &out);

// Tokens evaluated by the last successful [embed] call (for timing logs); 0 for null.
int last_token_count(const Engine *engine);

void close(Engine *engine);

}  // namespace hortay_embed
