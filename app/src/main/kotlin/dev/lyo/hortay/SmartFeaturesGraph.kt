package dev.lyo.hortay

import android.content.Context
import androidx.lifecycle.ProcessLifecycleOwner
import dev.lyo.hortay.data.AccountSession
import dev.lyo.hortay.data.LocaleStore
import dev.lyo.hortay.data.MediaCache
import dev.lyo.hortay.data.SettingsStore
import dev.lyo.hortay.data.TdClient
import dev.lyo.hortay.data.embed.DeviceEmbedGate
import dev.lyo.hortay.data.embed.EmbedderHolder
import dev.lyo.hortay.data.embed.EmbeddingModelStore
import dev.lyo.hortay.data.posts.PostsRepository
import dev.lyo.hortay.data.stories.StoriesRepository
import dev.lyo.hortay.data.stories.StoryBreakTracker
import dev.lyo.hortay.data.stories.STORY_POOL_HORIZON_MS
import dev.lyo.hortay.data.stories.StoryPoolDump
import dev.lyo.hortay.data.stories.StorySeenPosts
import dev.lyo.hortay.data.stories.platformStoryLanguageDetector
import dev.lyo.hortay.data.stories.readerStoryLanguage
import dev.lyo.hortay.data.transcribe.AsrModelStore
import dev.lyo.hortay.data.transcribe.OnDeviceTranscriber
import dev.lyo.hortay.data.transcribe.TelegramTranscriber
import dev.lyo.hortay.data.transcribe.TranscriptStore
import dev.lyo.hortay.data.transcribe.VoiceTranscription
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.Locale

/**
 * The on-device "smart" features' part of [AppGraph]: voice / round-video transcription, smart
 * grouping's embedding model and the "Головне" digest. Kept out of AppGraph so the graph stays
 * a readable list of singletons; built once by the graph, at the point where these singletons
 * used to be declared, so their [AccountSession.onEnd] hooks keep their place in the logout
 * order. The HTTP clients are read lazily — AppGraph declares them further down.
 */
class SmartFeaturesGraph internal constructor(
    context: Context,
    appScope: CoroutineScope,
    session: AccountSession,
    tdClient: TdClient,
    mediaCache: MediaCache,
    settingsStore: SettingsStore,
    foreground: StateFlow<Boolean>,
    postsRepository: PostsRepository,
    webMediaHttpClient: () -> OkHttpClient,
) {

    // Voice / round-video transcription (data/transcribe): Telegram's recognition, or an
    // on-device speech pack the reader downloaded. The Telegram transcriber binds eagerly —
    // TDLib sends UpdateSpeechRecognitionTrial once, early in the session.
    val transcriptStore: TranscriptStore = TranscriptStore()
    val telegramTranscriber: TelegramTranscriber =
        TelegramTranscriber(tdClient, floodWaitUntilMs = { tdClient.floodWaitUntilMs.value })
            .also { t ->
                t.bind(appScope)
                session.onEnd("speechTrial") { t.clear() }
            }
    // Downloads only while the app is in the foreground: leaving it pauses a speech-pack
    // transfer, coming back resumes it (README → Privacy: never in the background).
    val asrModels: AsrModelStore = AsrModelStore(context, httpClient = webMediaHttpClient, scope = appScope)
        .also { it.bindForeground(foreground) }
    val onDeviceTranscriber: OnDeviceTranscriber =
        OnDeviceTranscriber(
            context,
            asrModels,
            mediaCache,
            httpClient = webMediaHttpClient,
            appLanguage = { LocaleStore.read(context) ?: Locale.getDefault().toLanguageTag() },
        )
    val voiceTranscription: VoiceTranscription =
        VoiceTranscription(transcriptStore, telegramTranscriber, onDeviceTranscriber, asrModels, appScope)
            .also { vt -> session.onEnd("transcripts") { vt.clear() } }

    /**
     * `Context.noBackupFilesDir` without touching the disk: the platform builds it as
     * `<dataDir>/no_backup` but checks (and creates) the directory on every call, a StrictMode
     * disk read on the main thread, where this graph is built. Every writer below creates its
     * own directories.
     */
    private val noBackupDir: File = File(context.applicationInfo.dataDir, "no_backup")

    // Smart grouping (data/embed): an on-device text-embedding model, downloaded only on tap
    // and only while the app is in the foreground (paused on leaving, resumed on return).
    val embeddingModelStore: EmbeddingModelStore =
        EmbeddingModelStore(context, appScope, httpClient = webMediaHttpClient)
            .also { it.bindForeground(foreground) }
    val embedderHolder: EmbedderHolder =
        EmbedderHolder(
            embeddingModelStore,
            persistDir = File(noBackupDir, "embeddings"),
            gate = DeviceEmbedGate(context),
        ).also { holder ->
            // A few bytes: Settings shows the last finished pass from the start.
            appScope.launch(Dispatchers.IO) { holder.workStatus.restore() }
            holder.releaseInBackground(foreground, appScope)
            // The features that embed: "Also covered by" and the Top stories digest.
            holder.releaseWhenUnused(
                needed = combine(settingsStore.feedGrouping, settingsStore.storiesPrefs) { grouping, stories ->
                    grouping.coverage || stories.inFeed || stories.awayCard
                },
                scope = appScope,
            )
            session.onEnd("smartWorkStatus") { holder.workStatus.reset() }
            session.onEnd("embeddingCache") { holder.cache.wipe() }
        }

    /**
     * When the reader was last away ("Головне": the window the digest covers and the "While you
     * were away" card). Eager: the graph is built on the main thread in `HortayApp.onCreate`, so
     * the observer is attached there and the first foreground edge of the process is tracked.
     * Device state, not account state — no logout wipe (see the class KDoc).
     */
    val storyBreakTracker: StoryBreakTracker =
        StoryBreakTracker(settingsStore, appScope)
            .also { ProcessLifecycleOwner.get().lifecycle.addObserver(it) }

    /**
     * The posts "Головне" saw in its 36 h window, read back OFFLINE after a restart into a
     * stories-only side list (`PostsRepository.storyPool`). Eager, so it records while the
     * tab is closed too; it collects the feed only once local reads work for the session, and
     * only while Top stories is switched on (in the feed or as the away card — the same
     * condition `TimelineScreen` uses to collect the digest).
     */
    val storySeenPosts: StorySeenPosts =
        StorySeenPosts(
            live = flow { emitAll(postsRepository.subscribedPosts) },
            excluded = postsRepository.mutedSavedKeys,
            ready = flow { emitAll(postsRepository.localReadsReady) },
            hydrate = { ids ->
                postsRepository.hydrateStoryPosts(ids, olderThanMs = System.currentTimeMillis() - STORY_POOL_HORIZON_MS)
            },
            file = File(noBackupDir, "stories/signed_in_seen.txt"),
            enabled = settingsStore.storiesPrefs.map { it.inFeed || it.awayCard },
        ).also { seen ->
            seen.start(appScope)
            session.onEnd("storySeenPosts") { seen.reset() }
        }

    /** Where the signed-in digest keeps its memory across restarts ([StoriesRepository]). */
    private val storiesMemoryFile: File = File(noBackupDir, "stories/signed_in.json")

    init {
        // Eager, unlike [storiesRepository]: a session that never opened "Головне" in this
        // process still leaves the previous process's memory on disk, which the next
        // account's first pass would load. The repository's own reset clears what it holds.
        session.onEnd("storiesMemory") {
            storiesMemoryFile.delete()
            File(storiesMemoryFile.parentFile, "${storiesMemoryFile.name}.tmp").delete()
            if (BuildConfig.DEBUG) File(noBackupDir, STORY_DEBUG_DIR).deleteRecursively()
        }
    }

    /** The "Головне" digest: offline, computed from the feed pool; reset on logout. */
    val storiesRepository: StoriesRepository by lazy {
        StoriesRepository(
            pool = postsRepository.storyPool,
            excludedBookmarkKeys = postsRepository.mutedSavedKeys,
            prefs = settingsStore.storiesPrefs,
            storyBreak = storyBreakTracker.current,
            markReadInChat = postsRepository::viewMessages,
            scope = appScope,
            embedders = embedderHolder,
            memoryFile = storiesMemoryFile,
            languageDetector = platformStoryLanguageDetector(context),
            readerLanguage = { readerStoryLanguage(context) },
        ).also { r ->
            session.onEnd("stories") { r.reset() }
            if (BuildConfig.DEBUG) StoryPoolDump.dir = File(noBackupDir, STORY_DEBUG_DIR)
        }
    }
}

/** `no_backup/` folder of the debug-only digest dump ([StoryPoolDump]). */
private const val STORY_DEBUG_DIR = "story_debug"
