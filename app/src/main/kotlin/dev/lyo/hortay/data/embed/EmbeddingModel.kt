package dev.lyo.hortay.data.embed

import androidx.compose.runtime.Immutable

/** Licence a curated model is distributed under; shown next to the Download button. */
enum class ModelLicense(val title: String, val url: String, val osiApproved: Boolean) {
    /**
     * Google's Gemma Terms of Use: free to use and redistribute, but with a use policy and
     * pass-through conditions — not an OSI licence. Never bundled with the app; the reader
     * downloads the weights from Hugging Face themselves.
     */
    GemmaTerms("Gemma Terms of Use", "https://ai.google.dev/gemma/terms", osiApproved = false),
    Mit("MIT", "https://opensource.org/license/mit", osiApproved = true),
    Apache2("Apache 2.0", "https://www.apache.org/licenses/LICENSE-2.0", osiApproved = true),
}

/**
 * One curated GGUF text-embedding model. Everything is pinned: the Hugging Face repository,
 * the revision COMMIT (not a branch, so the file can't change under the same URL), the byte
 * size and the SHA-256 the download must match before it is installed.
 *
 * @property queryPrefix prepended to every text before it is embedded. EmbeddingGemma and e5 were
 *   trained with task prefixes and give noticeably worse similarities without them; empty for
 *   a model that embeds text as it is ([EmbeddingModels.BgeM3]).
 * @property storyCandidateThreshold cosine at which the model PROPOSES a pair of posts as one
 *   story, for "Головне" and "Also covered by" alike ([dev.lyo.hortay.ui.timeline.StoryVectors],
 *   [SmartSimilarity.coveragePeers]); words, picture and time then decide. (A separate
 *   "Also covered by" threshold that linked on cosine alone — 0.87 for e5 — was removed in
 *   Dec 2026: it listed unrelated strikes as coverage.) Measured on the 80-post / 33-labelled dump (Dec 2026): every same-story pair
 *   scored ≥ 0.92 with e5 and ≥ 0.68 with EmbeddingGemma, but e5's unrelated pairs reach 0.98
 *   (it compresses everything into 0.9–1.0), so e5 needs 0.97 to keep the wrong merges at
 *   zero once corroborated; EmbeddingGemma at 0.86 found 3 more story posts than words alone
 *   with none wrong.
 * @property maxTokens tokens of each post the model reads (its lead: headline and first
 *   paragraph). Compute grows linearly with it, so it is the main speed knob per model.
 * @property repack which matmul weights ggml copies into its repacked (interleaved) heap
 *   layout for faster matmuls ([WeightRepack]).
 * @property crossScriptLinkThreshold cosine at which two posts written in different scripts
 *   (one Latin, one Cyrillic, `Prepared.crossScriptLinkable`) link WITHOUT word or picture confirmation, or
 *   null (every model but [EmbeddingModels.BgeM3]): such a pair shares too few words for the
 *   corroboration [dev.lyo.hortay.ui.timeline.StoryClusterer] asks of every other model link.
 *   The link also merges groups past the density and anchor checks of
 *   [dev.lyo.hortay.data.stories.groupStoryGraph]. Never applies between two posts of one
 *   script (Ukrainian and Russian), where same-template lookalikes live. Set per model: it is
 *   only as safe as that model's cross-language cosines, measured for BGE-M3 alone.
 */
@Immutable
data class EmbeddingModel(
    val id: String,
    val displayName: String,
    val repo: String,
    val revision: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val license: ModelLicense,
    val dimension: Int,
    val queryPrefix: String,
    val storyCandidateThreshold: Float,
    val maxTokens: Int = DEFAULT_MAX_TOKENS,
    val repack: WeightRepack = WeightRepack.All,
    val crossScriptLinkThreshold: Float? = null,
) {
    /**
     * Everything that decides a vector besides the text: a kept vector computed under another
     * revision, token cap, prefix or input cleaning ([EmbeddingInput]) is not reused ([EmbeddingVectorFile]).
     */
    val vectorSignature: String get() = "$revision/t$maxTokens/p${queryPrefix.hashCode()}/c${EmbeddingInput.VERSION}"

    /** The pinned download URL. huggingface.co redirects it to its CDN. */
    val downloadUrl: String get() = "https://huggingface.co/$repo/resolve/$revision/$fileName"

    /** The model's page, for the reader to read the card and licence. */
    val pageUrl: String get() = "https://huggingface.co/$repo"

    companion object {
        /** Tokens per text: a post's first ~180 words, which is where the story is told. */
        /**
         * A post's lead — headline and first paragraph — tells its story; 128 tokens is half
         * the compute of 256 (Dec 2026: ~2.4 s a post at 256 on an armv8.0 build). The story
         * thresholds were measured at 256 tokens without [EmbeddingInput] cleaning.
         */
        const val DEFAULT_MAX_TOKENS = 128
    }
}

/** Which weights the engine repacks for its faster matmul kernels (heap copies of the mapped file). */
enum class WeightRepack {
    /** Every weight ggml can repack (`EmbedNative.OPEN_REPACK_WEIGHTS`). */
    All,

    /**
     * Only the transformer blocks' matmul weights (`EmbedNative.OPEN_REPACK_LAYERS`): the
     * token embedding and a tied output head stay views of the mapped file.
     */
    Layers,

    /** Nothing: every weight is read from the mapped file as it is. */
    None,
}

/**
 * The curated list. [all] is what Settings offers for download, [default] first; the reader
 * picks one, at most one is active. [known] adds retired models ([legacy]): still resolvable
 * by id, so a reader who installed one keeps its file, vectors and pick, but never offered as
 * a new download.
 */
object EmbeddingModels {

    /**
     * Google EmbeddingGemma 2, Q8_0 (text-only GGUF, converted by ggml-org; arch
     * `gemma-embedding2`, supported by the pinned llama.cpp). 270M-parameter text backbone
     * (130M transformer + 140M per-layer embedder), mean pooling and a 512→768 projection:
     * 768-dim, Matryoshka-trained. The vision / audio encoders are separate mmproj files we
     * don't use. Apache 2.0, so the F-Droid build lists it too. Prompt from the model card
     * ("Clustering", symmetric).
     *
     * Threshold 0.92, measured on the Dec 2026 device dump replayed through the whole
     * [dev.lyo.hortay.data.stories.StoryEngine]: 178 of 274 same-event pairs (EmbeddingGemma
     * 300M at 0.86: 177), 18 of 36 cross-language (15), no wrong merge. At 0.90 and below
     * unrelated posts start merging (a 3-post junk story, a roundup joining a story), so 0.92
     * is the floor. Its pair AUC is 0.9943 (300M: 0.9940), but its cosines sit higher overall
     * — unrelated news p99 0.886 against 0.810 — hence a threshold above the 300M one.
     */
    val EmbeddingGemma2 = EmbeddingModel(
        id = "embeddinggemma-2-q8_0",
        displayName = "EmbeddingGemma 2",
        repo = "ggml-org/embeddinggemma-2-GGUF",
        revision = "6ea3e3a309d12a4779cfda98b8c19800d2d5da71",
        fileName = "embeddinggemma-2-Q8_0.gguf",
        sizeBytes = 309_855_456L,
        sha256 = "2188ac1deca4b77dffefd603c2776a9d76d9d74ec01841392982ebb840b09135",
        license = ModelLicense.Apache2,
        dimension = 768,
        queryPrefix = "task: clustering | query: ",
        storyCandidateThreshold = 0.92f,
        // The 262k-token embedding and the per-layer embedder must stay views of the mapped
        // file. [WeightRepack.Layers] names only `blk.N.attn_*` / `ffn_*` matmuls, and the
        // engine checks at load that every one is a Q8_0 matrix with rows % 4 == 0; a model
        // that doesn't qualify loads plainly mapped.
        repack = WeightRepack.Layers,
    )

    /**
     * Retired (Dec 2026, replaced by [EmbeddingGemma2]): kept in [legacy] for readers who
     * installed it — Settings shows it only while its file is on the device or it is the pick.
     *
     * Google EmbeddingGemma 300M, Q8_0, converted by ggml-org (the llama.cpp maintainers).
     * 768-dim, 100+ languages, Matryoshka-trained. Prompt from the model's
     * `config_sentence_transformers.json` ("Clustering"): grouping posts by story is what
     * the vectors are for.
     */
    val EmbeddingGemma300m = EmbeddingModel(
        id = "embeddinggemma-300m-q8_0",
        displayName = "EmbeddingGemma 300M",
        repo = "ggml-org/embeddinggemma-300M-GGUF",
        revision = "0f741b5a6585bd53aeb15cd1372c56f2a0f65e12",
        fileName = "embeddinggemma-300M-Q8_0.gguf",
        sizeBytes = 333_590_944L,
        sha256 = "b5ce9d77a3fc4b3b39ccb5643c36777911cc4eb46a66962eadfa3f5f60490d63",
        license = ModelLicense.GemmaTerms,
        dimension = 768,
        queryPrefix = "task: clustering | query: ",
        storyCandidateThreshold = 0.86f,
        // Its tied output head IS the 262k-token embedding: [WeightRepack.All] would copy it
        // too (~200 MB of heap an embedding never reads), [WeightRepack.None] ran ~2.2 ms a
        // token on a Snapdragon 8 Elite.
        repack = WeightRepack.Layers,
    )

    /**
     * intfloat multilingual-e5-small, Q8_0 (matches f16 to three decimals per the converter's
     * card). 384-dim, ~2.5x smaller than EmbeddingGemma. e5 expects "query: " on both sides of
     * a symmetric comparison. Its cosines sit in a high band (unrelated news ~0.75–0.79), hence
     * the higher threshold.
     *
     * Not the more-downloaded `cstr/multilingual-e5-small-GGUF`: that conversion targets
     * CrispEmbed and llama.cpp refuses it ("bert model needs to define token type count");
     * `keisuke-miyako/...-q8_0` loads but scores every pair 0.91–0.97 (broken tokenizer
     * metadata). This one was checked against the pinned llama.cpp.
     */
    val MultilingualE5Small = EmbeddingModel(
        id = "multilingual-e5-small-q8_0",
        displayName = "multilingual-e5-small",
        repo = "TwinSunsLLC/multilingual-e5-small-gguf",
        revision = "b6cac9615d4ecce28d7f22539b7322d695fc2886",
        fileName = "multilingual-e5-small-q8_0.gguf",
        sizeBytes = 132_439_008L,
        sha256 = "e011debc1208e31bf7b6aebee2d9fc8bd2ca11694a77ed66ac9d0c9d0a877c93",
        license = ModelLicense.Mit,
        dimension = 384,
        queryPrefix = "query: ",
        storyCandidateThreshold = 0.97f,
    )

    /**
     * BAAI BGE-M3, Q8_0, converted by ggml-org (the llama.cpp maintainers). 567M parameters,
     * arch `bert` with CLS pooling (the GGUF's own `bert.pooling_type` = 2, which the engine
     * uses as it is), 1024-dim, ~250k-token vocabulary. MIT, so the F-Droid build lists it too.
     * No query prefix: the model card embeds text as it is. The largest download offered.
     *
     * Threshold 0.64, measured on the Dec 07 device dump (1 492 posts, 274 hand-labelled
     * same-event pairs, 36 of them cross-language). Pair AUC 0.999, cross-language 0.999
     * (EmbeddingGemma 2: 0.994 / 0.979); at as many nominations as EmbeddingGemma 300M at 0.86
     * it nominates 94 % of the pairs and 33 of the 36 cross-language ones (EmbeddingGemma 2:
     * 68 %, 6 of 36). Replayed through the whole [dev.lyo.hortay.data.stories.StoryEngine]:
     * 184 of 274 pairs together, 18 of 36 cross-language, no wrong merge (EmbeddingGemma 2 at
     * 0.92: 178, 18, none).
     *
     * Cross-script rule at 0.72 ([EmbeddingModel.crossScriptLinkThreshold]): 190 of 274, 20
     * of 36, still no wrong merge; at 0.75, 181. A hand review of all 57 cross-script pairs at
     * ≥ 0.70 found none wrong at ≥ 0.72; below it one wrong (two different daily crypto price
     * roundups) and one doubtful. The link alone changed nothing: a post in another language
     * shares too few words with a group's core (anchor rule) and links to too few of its
     * members (density rule), so the rule's links skip both.
     */
    val BgeM3 = EmbeddingModel(
        id = "bge-m3-q8_0",
        displayName = "BGE-M3",
        repo = "ggml-org/bge-m3-Q8_0-GGUF",
        revision = "9eba04c5d75ba5a1595e45de734d36bef4e5cb98",
        fileName = "bge-m3-q8_0.gguf",
        sizeBytes = 634_553_760L,
        sha256 = "aa473d51f451a22f0fcf39ba3330c14bed38a385712b1113440f69df4047a173",
        license = ModelLicense.Mit,
        dimension = 1024,
        queryPrefix = "",
        storyCandidateThreshold = 0.64f,
        // As e5 (also `bert`): no tied output head, and the 250k-token embedding is only a
        // get_rows lookup, which ggml does not repack.
        crossScriptLinkThreshold = 0.72f,
    )

    /**
     * The models this build offers for download. The F-Droid build lists only OSI-licensed
     * weights ([ModelLicense.osiApproved]).
     */
    val all: List<EmbeddingModel> = offered(dev.lyo.hortay.BuildConfig.DISTRIBUTION)

    /** Retired models this build still recognises (never offered as a new download). */
    val legacy: List<EmbeddingModel> = retired(dev.lyo.hortay.BuildConfig.DISTRIBUTION)

    /** Every model an id may name: [all], then [legacy]. */
    val known: List<EmbeddingModel> = all + legacy

    val default: EmbeddingModel = all.first()

    fun byId(id: String?): EmbeddingModel? = known.firstOrNull { it.id == id }

    internal fun offered(distribution: String): List<EmbeddingModel> =
        listOf(EmbeddingGemma2, MultilingualE5Small, BgeM3).forDistribution(distribution)

    // The F-Droid build never offered EmbeddingGemma 300M (Gemma Terms), so nobody has it there.
    internal fun retired(distribution: String): List<EmbeddingModel> =
        listOf(EmbeddingGemma300m).forDistribution(distribution)

    private fun List<EmbeddingModel>.forDistribution(distribution: String) =
        if (distribution == "fdroid") filter { it.license.osiApproved } else this
}
