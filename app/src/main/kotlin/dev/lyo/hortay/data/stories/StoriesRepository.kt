package dev.lyo.hortay.data.stories

import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.embed.EmbedderHolder
import dev.lyo.hortay.data.embed.EmbeddingCache
import dev.lyo.hortay.data.embed.EmbeddingModel
import dev.lyo.hortay.data.embed.SmartWorkStatus
import dev.lyo.hortay.data.embed.StoryEmbeddingPass
import dev.lyo.hortay.data.embed.TextEmbedder
import dev.lyo.hortay.data.embed.cachedStoryVectors
import dev.lyo.hortay.data.embed.embedStoryPosts
import dev.lyo.hortay.ui.timeline.StoryVectors
import dev.lyo.hortay.ui.timeline.feedKey
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Bursts of feed changes inside this window cost one digest pass. */
internal const val STORIES_DEBOUNCE_MS = 1_500L

/** Space between the per-chat read acks of "Mark read", as the Channels tab's mark-all does. */
internal const val STORY_MARK_READ_SPACING_MS = 150L

/**
 * The "Головне" digest as a flow ([digest]) over the feed pool, plus its one write action,
 * [markRead].
 *
 * **When it runs.** Only while someone collects [digest] (`WhileSubscribed`): the tab, the
 * story screen, or the "while you were away" card on screen. Nothing runs in the background,
 * and nothing asks the network: the input is the pool the app already holds.
 *
 * **What re-runs it.** The pool is first projected to what the digest reads apart from the
 * counters ([PoolSnapshot]: keys, dates, edits, album size, deletion) and repeats are
 * dropped, so a view / reaction tick — several a second in a busy feed — never starts a pass.
 * A real change is debounced by [STORIES_DEBOUNCE_MS], and the pass runs on
 * [Dispatchers.Default] one at a time: `debounce` keeps only the newest input while one runs.
 * View counts are read as they are when the pass runs; the ranking trails them slightly.
 *
 * **Sources.** A story needs the reader's [StoriesPrefs.minSources]; while they never chose
 * one and the pool is thin (about one post per channel, as right after a process start) two
 * are enough ([storyMinSources]) — the digest's [StoriesDigest.minSources] says which.
 *
 * **Session.** [reset] (register it with `AppGraph.session.onEnd`) bumps a generation: the
 * engine's memory is cleared before the next pass, a pass still running for the old account
 * is dropped instead of published, and [digest] falls back to null at once.
 *
 * @param pool the feed plus, signed in, the posts read back for the digest alone
 *   (`PostsRepository.storyPool`, fed by [StorySeenPosts]).
 * @param excludedBookmarkKeys rows [pool] carries only for the Saved tab
 *   (`PostsRepository.mutedSavedKeys`).
 * @param markReadInChat the feed's read path for one chat (`PostsRepository.viewMessages`,
 *   or the guest feed's local read cursor).
 *
 * **Smart grouping.** With the on-device embedding model installed ([EmbedderHolder]), each
 * pass first gathers post vectors — from the cache the feed's "Also covered by" pass fills,
 * embedding only what it lacks, on the model's own thread, reported to Settings through
 * [SmartWorkStatus] — and the model may then propose links that words, picture and time
 * confirm ([StoryEngine]). [updating] stays on while that runs. No model, or a model that
 * won't load or fails: the pass is the word-matching one.
 *
 * **Title language.** Among a story's good headlines, one in the reader's language
 * ([readerLanguage]: the app's language, else the system's) heads it — detected on the device
 * by the platform's language identification for the few posts in question, by script where
 * that is unavailable ([storyRepresentative]). A language switch shows from the next pass.
 *
 * **Across restarts.** The engine's memory (story per post, earliest date per story) is kept
 * in [StoryMemoryFile] — one file per instance, signed-in and guest apart, deleted by
 * [reset] — and seeded into the engine before the first pass of the process, so story ids,
 * "since" dates and the update baseline carry over. That first pass, when the model has
 * posts to embed, first publishes a digest from the restored memory and the vectors already
 * on disk ([cachedStoryVectors]), without opening the model: "Головне" shows the stories the
 * reader last saw (their posts come back from the pool) while the new posts are embedded,
 * then the full digest replaces it. A memory older than [STORY_MEMORY_MAX_AGE_MS] is ignored.
 *
 * Built twice in `AppGraph`: over the signed-in pool, and over the guest pool (`web.db`).
 * The guest one passes `cachedPictureFile` — its posts have no minithumb, so a picture counts
 * as evidence only when the image loader already holds it on disk (no request is made).
 */
class StoriesRepository internal constructor(
    private val pool: Flow<List<TimelinePost>>,
    private val excludedBookmarkKeys: Flow<Set<String>>,
    private val prefs: Flow<StoriesPrefs>,
    private val storyBreak: Flow<StoryBreak?>,
    private val markReadInChat: suspend (chatId: Long, messageIds: List<Long>) -> Unit,
    scope: CoroutineScope,
    private val engine: StoryEngine,
    private val clock: () -> Long,
    private val smartEmbedder: suspend () -> TextEmbedder? = { null },
    private val embeddingCache: EmbeddingCache = EmbeddingCache(),
    private val smartStatus: SmartWorkStatus? = null,
    /** The installed model WITHOUT opening it, for the restart paint from cached vectors. */
    private val smartModel: suspend () -> EmbeddingModel? = { null },
    private val memoryFile: StoryMemoryFile? = null,
    /** The reader's language, read once per pass off the main thread; null = no preference. */
    private val readerLanguage: () -> StoryReaderLanguage? = { null },
) {
    constructor(
        pool: Flow<List<TimelinePost>>,
        excludedBookmarkKeys: Flow<Set<String>>,
        prefs: Flow<StoriesPrefs>,
        storyBreak: Flow<StoryBreak?>,
        markReadInChat: suspend (chatId: Long, messageIds: List<Long>) -> Unit,
        scope: CoroutineScope,
        cachedPictureFile: ((url: String) -> java.io.File?)? = null,
        embedders: EmbedderHolder? = null,
        /** Where the engine's memory is kept across restarts (`noBackupFilesDir`); null = not kept. */
        memoryFile: java.io.File? = null,
        /** Posts' languages for the reader-language title tie-break; null = scripts only. */
        languageDetector: StoryLanguageDetector? = null,
        readerLanguage: () -> StoryReaderLanguage? = { null },
    ) : this(
        pool,
        excludedBookmarkKeys,
        prefs,
        storyBreak,
        markReadInChat,
        scope,
        StoryEngine(urlHasher = cachedPictureFile?.let { CachedFilePictureHasher(it) }, languageDetector = languageDetector),
        System::currentTimeMillis,
        smartEmbedder = { embedders?.current() },
        embeddingCache = embedders?.cache ?: EmbeddingCache(),
        smartStatus = embedders?.workStatus,
        smartModel = { embedders?.installedModel() },
        memoryFile = memoryFile?.let { StoryMemoryFile(it) },
        readerLanguage = readerLanguage,
    )

    private val generation = AtomicLong(0L)
    private val generationFlow = MutableStateFlow(0L)

    // Generation the engine's memory was filled under; guarded by the engine's monitor.
    // -1: nothing yet, so the first pass seeds the memory from [memoryFile].
    private var engineGeneration = -1L

    // Generation whose full digest has been published; until then a pass may paint first
    // from the restored memory and cached vectors.
    private val publishedGeneration = AtomicLong(-1L)

    // Guards [memoryFile] writes and deletes, and [lastSaved].
    private val fileLock = Any()
    private var lastSaved: StoryMemory? = null
    private var lastSavedAtMs = 0L

    private class Input(
        val posts: List<TimelinePost>,
        val excluded: Set<String>,
        val prefs: StoriesPrefs,
        val storyBreak: StoryBreak?,
        val generation: Long,
    )

    private class Result(val generation: Long, val digest: StoriesDigest?)

    private val _updating = MutableStateFlow(false)

    /**
     * True while a digest pass runs — for the tab header's quiet "updating" mark. Set by the
     * pass itself; nothing extra runs to produce it.
     */
    val updating: StateFlow<Boolean> = _updating

    // Guards [_digest] writes against [reset], so a pass result checked against the old
    // generation can't land after the reset's null.
    private val digestLock = Any()
    private val _digest = MutableStateFlow<StoriesDigest?>(null)

    /**
     * The current digest; null before the first pass and right after a session end — also
     * when nobody collects it: [reset] writes the null itself. A `stateIn(WhileSubscribed)`
     * kept replaying its last value after the sharing stopped, so an account signing in later
     * got the previous account's stories first.
     */
    val digest: StateFlow<StoriesDigest?> = _digest.asStateFlow()

    @OptIn(FlowPreview::class)
    private val digestPasses: Flow<Result> =
        combine(
            pool.map { PoolSnapshot(it) }.distinctUntilChanged(),
            excludedBookmarkKeys.distinctUntilChanged(),
            prefs.distinctUntilChanged(),
            storyBreak.distinctUntilChanged(),
            generationFlow,
        ) { snapshot, excluded, p, brk, gen -> Input(snapshot.posts, excluded, p, brk, gen) }
            .debounce(STORIES_DEBOUNCE_MS)
            .transform { input ->
                _updating.value = true
                try {
                    val digest = compute(input) { early -> emit(Result(input.generation, early)) }
                    emit(Result(input.generation, digest))
                } finally {
                    _updating.value = false
                }
            }
            .flowOn(Dispatchers.Default)

    init {
        // WhileSubscribed by hand: passes run only while [digest] has a collector, and stop
        // [STOP_TIMEOUT_MS] after the last one leaves.
        @OptIn(ExperimentalCoroutinesApi::class)
        scope.launch {
            _digest.subscriptionCount
                .map { it > 0 }
                .distinctUntilChanged()
                .transformLatest { active ->
                    if (!active) delay(STOP_TIMEOUT_MS)
                    emit(active)
                }
                .distinctUntilChanged()
                .collectLatest { active -> if (active) digestPasses.collect(::publish) }
        }
    }

    private fun publish(result: Result) = synchronized(digestLock) {
        _digest.value = result.digest.takeIf { result.generation == generation.get() }
    }

    /**
     * One pass. [early] receives the restart paint, when there is one: before the first full
     * digest of a generation, if the model has posts to embed, a digest from the vectors
     * already cached (and the restored memory) goes out first.
     */
    private suspend fun compute(input: Input, early: suspend (StoriesDigest) -> Unit): StoriesDigest? {
        if (input.generation != generation.get()) return null
        val now = clock()
        if (publishedGeneration.get() != input.generation) earlyDigest(input, now)?.let { early(it) }
        val smart = smartVectors(input, now)
        var published = false
        try {
            val digest = runEngine(input, now, smart?.vectors) ?: return null
            smart?.finished(digest.stories.filterNot { it.trending }.sumOf { it.posts.size })
            published = true
            publishedGeneration.set(input.generation)
            saveMemory(input.generation, now)
            return digest
        } finally {
            if (!published) smart?.aborted()
        }
    }

    /**
     * The restart paint: the digest from the vectors the cache holds (loaded from disk, no
     * model opened), or null when there is no model or nothing left to embed (the full pass
     * is then as quick).
     */
    private suspend fun earlyDigest(input: Input, now: Long): StoriesDigest? {
        val model = smartModel() ?: return null
        val posts = storyInput(storyRecent(storyFeed(input.posts, input.excluded), now))
        val cached = cachedStoryVectors(posts, model, embeddingCache)
        if (cached.missing.isEmpty()) return null
        return runEngine(input, now, StoryVectors(cached.vectors, model.storyCandidateThreshold, model.crossScriptLinkThreshold))
    }

    /** One engine pass under its monitor; null when the session ended. Seeds the memory first. */
    private fun runEngine(input: Input, now: Long, vectors: StoryVectors?): StoriesDigest? = synchronized(engine) {
        if (input.generation != generation.get()) return@synchronized null
        if (engineGeneration != input.generation) {
            engine.clear()
            // Only the process's first generation: after a reset the file was the previous
            // account's (and is being deleted).
            if (input.generation == 0L) memoryFile?.load(now)?.let(engine::restore)
            engineGeneration = input.generation
        }
        val prefs = effectivePrefs(input, now)
        StoryPoolDump.write(input.posts, input.excluded, prefs, input.storyBreak, now, vectors)
        val reader = runCatching(readerLanguage).getOrNull()
        val digest = engine.compute(input.posts, input.excluded, prefs, input.storyBreak, now, vectors, reader)
        digest.takeIf { input.generation == generation.get() }
    }

    /** [Input.prefs] with the sources a story needs in this pass ([storyMinSources]). */
    private fun effectivePrefs(input: Input, now: Long): StoriesPrefs {
        val min = storyMinSources(input.prefs, storyRecent(storyFeed(input.posts, input.excluded), now))
        return if (min == input.prefs.minSources) input.prefs else input.prefs.copy(minSources = min)
    }

    /** Keeps the engine's memory for the next process, when it changed (or is an hour old). */
    private suspend fun saveMemory(gen: Long, now: Long) {
        val file = memoryFile ?: return
        val memory = synchronized(engine) {
            if (engineGeneration != gen) return
            engine.memory()
        }
        withContext(Dispatchers.IO) {
            synchronized(fileLock) {
                if (gen != generation.get()) return@withContext
                if (memory == lastSaved && now - lastSavedAtMs < MEMORY_RESAVE_MS) return@withContext
                file.save(memory, now)
                lastSaved = memory
                lastSavedAtMs = now
            }
        }
    }

    /**
     * Post vectors for this pass when smart grouping's model is installed and loads: the
     * shared cache first (the feed's pass has usually embedded these posts already; with all
     * of them there the model is not even opened), the rest embedded on the model's own
     * thread. Null without a model, or when it fails — the pass then groups by words alone,
     * exactly as without the model.
     */
    private suspend fun smartVectors(input: Input, now: Long): StoryEmbeddingPass? {
        val posts = storyInput(storyRecent(storyFeed(input.posts, input.excluded), now))
        // The cache first: when it holds every post's vector the model (a few hundred MB of
        // mapped weights) is not opened at all.
        val model = smartModel() ?: return null
        val cached = cachedStoryVectors(posts, model, embeddingCache)
        if (input.generation != generation.get()) return null
        if (cached.missing.isEmpty()) {
            return StoryEmbeddingPass(StoryVectors(cached.vectors, model.storyCandidateThreshold, model.crossScriptLinkThreshold), smartStatus, token = null)
        }
        val embedder = smartEmbedder() ?: return null
        if (input.generation != generation.get()) return null
        return embedStoryPosts(posts, embedder, embeddingCache, smartStatus)
    }

    /**
     * Session end: drop the digest, the engine's memory and its file. Any thread but the main
     * one (deletes a small file; the session-end hooks run on a background dispatcher).
     */
    fun reset() {
        synchronized(digestLock) {
            generationFlow.value = generation.incrementAndGet()
            _digest.value = null
        }
        memoryFile?.let { file ->
            synchronized(fileLock) {
                file.delete()
                lastSaved = null
            }
        }
    }

    /**
     * Marks every post of [story] read: one read ack per chat carrying only the story's
     * highest message id there ([Story.readMarks]) — the server reads everything up to it,
     * like the feed's own dwell ack. Spaced by [STORY_MARK_READ_SPACING_MS]; no history
     * request. Note that a read cursor is a watermark, so older unread posts of those chats
     * are read too, exactly as when the reader scrolls past the story's posts in the feed.
     * Suspends until done — launch it in the session scope so logout cancels it.
     */
    suspend fun markRead(story: Story) {
        var first = true
        for ((chatId, messageId) in story.readMarks()) {
            if (!first) delay(STORY_MARK_READ_SPACING_MS)
            first = false
            markReadInChat(chatId, listOf(messageId))
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L

        /** An unchanged memory is written again after this, so its age stays honest. */
        const val MEMORY_RESAVE_MS = 60L * 60 * 1000
    }
}

/**
 * The pool as far as the digest is concerned: equal when no post was added, removed, edited,
 * deleted or grew an album — whatever the view, reaction or comment counters did. Holds the
 * list itself so the pass reads the newest counters.
 */
private class PoolSnapshot(val posts: List<TimelinePost>) {
    private val signature: List<Any> = posts.map {
        PostSignature(it.feedKey(), it.date, it.editDate, it.albumMessageIds.size, it.isDeleted)
    }

    override fun equals(other: Any?): Boolean = other is PoolSnapshot && other.signature == signature
    override fun hashCode(): Int = signature.hashCode()
}

private data class PostSignature(
    val key: String,
    val date: Long,
    val editDate: Long,
    val albumSize: Int,
    val deleted: Boolean,
)
