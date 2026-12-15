package dev.lyo.hortay

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.StrictMode
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.memoryCacheMaxSizePercentWhileInBackground
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import dev.lyo.hortay.data.LocaleStore
import dev.lyo.hortay.data.media.WebmFrameCache
import dev.lyo.hortay.ui.media.LottieCompositionStore

class HortayApp : Application(), SingletonImageLoader.Factory, Configuration.Provider {

    lateinit var graph: AppGraph
        private set

    /**
     * On-demand WorkManager initialisation: the manifest removes the androidx.startup
     * `WorkManagerInitializer`, so WorkManager starts on the first `WorkManager.getInstance`
     * (scheduling a guest-mode bell check, or the job service waking the worker) instead of
     * in every process. The defaults are the same the startup initializer used.
     */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    // Wrap application context with the user-picked locale on API 26-32. Strings reached
    // through `applicationContext.resources` (TDLib error toasts, Coil error messages,
    // some Compose stringResource calls that resolve via the application config) need
    // this wrap; without it, only the activity-scoped lookups would localise. No-op on
    // API 33+ — see [LocaleStore].
    override fun attachBaseContext(base: Context) {
        unwrappedBase = base
        super.attachBaseContext(LocaleStore.wrap(base))
    }

    /** The context the system attached, before [LocaleStore.wrap]; re-wrapped on a language pick. */
    private var unwrappedBase: Context? = null

    /** The application context re-wrapped after an in-app language pick; null until one. */
    @Volatile
    private var relocalized: Context? = null

    /**
     * Re-localise the application's resources after an in-app language pick (API 26-32).
     *
     * The base context is wrapped once, at process start, and can't be swapped; a pick only
     * recreated the activity. Everything resolved through the application context — TDLib and
     * proxy errors, mapped placeholders, guest notifications, the update notification — stayed
     * in the old language until the process died. From here on [getResources] answers from a
     * context wrapped with the new choice instead (its configuration is kept up to date by the
     * system like any configuration context, so rotation or dark mode don't undo it), and the
     * graph's string resolvers read [getResources] on every lookup. Components with a context
     * of their own (a service, a broadcast receiver) are outside this and follow the next start.
     * On API 33+ the platform re-localises the whole process itself.
     */
    fun onAppLanguageChanged() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
        val base = unwrappedBase ?: return
        relocalized = LocaleStore.wrap(base)
    }

    override fun getResources(): Resources = relocalized?.resources ?: super.getResources()

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) enableStrictMode()
        // Before the graph builds the cache with its default budget.
        WebmFrameCache.configureForDevice(this)
        graph = AppGraph(this)
        // Audible playback continues in the background through PlaybackService (media
        // session + mediaPlayback foreground service); the session only needs to know the
        // foreground state to drop a round video's surface, cancel a download nobody would
        // see start, and pause when no service is attached. Returning never auto-resumes.
        val audio = graph.audioPlaybackSession
        val pool = graph.exoPlayerPool
        val processLifecycle = ProcessLifecycleOwner.get().lifecycle
        processLifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                audio.onAppForegrounded()
                // The ON_STOP drain left the pool empty; have one muted player ready before
                // the first inline video mounts (see ExoPlayerPool.prewarmWhenIdle).
                pool.prewarmWhenIdle { processLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
            }
            override fun onStop(owner: LifecycleOwner) {
                audio.onAppBackgrounded()
                // No UI visible. Same trim as onTrimMemory(UI_HIDDEN), which never arrives
                // while PlaybackService (background audio) runs as a foreground service.
                trimHiddenUiCaches()
            }
        })
    }

    // Drop idle pooled ExoPlayers under memory pressure — each pins MediaCodec decoders.
    // Players in use are untouched; the pool refills on the next acquire.
    //
    // From UI_HIDDEN up (nothing of ours on screen) the UI caches go too ([trimHiddenUiCaches]):
    // all pure caches, rebuilt when a sticker is drawn again. Not at the RUNNING_* levels — the
    // app is still visible there, and evicting on-screen WebM loops would blank them until they
    // re-decode. The same trim also runs on process ON_STOP: while a foreground service runs
    // (PlaybackService, background audio) the system delivers neither UI_HIDDEN nor BACKGROUND,
    // so a trim gated on this callback alone would never happen then.
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!::graph.isInitialized) return
        graph.exoPlayerPool.drainIdle()
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) trimHiddenUiCaches()
    }

    // Decoded WebM loops, idle custom-emoji entries and compositions parsed from local TGS files.
    // Main thread (both callers are), as customEmojiAnimator.trim() requires; the animator keeps
    // entries with a mounted consumer, and each entry's drawable holds its own composition, so
    // dropping the store's compositions never blanks an emoji already drawn. LottieUrlStore
    // (guest mode) is left alone: its compositions come from t.me, and re-reading one would be
    // a network request every time the app came back.
    private fun trimHiddenUiCaches() {
        graph.webmFrameCache.trim()
        graph.customEmojiAnimator.trim()
        LottieCompositionStore.trim()
    }

    // Catch accidental main-thread disk/network I/O and leaked Closeables/registrations
    // early, while the codebase is clean (no runBlocking; AppGraph init is async). DEBUG
    // only. penaltyLog — NOT penaltyDeath: TDLib JNI and profileinstaller produce a few
    // benign first-launch reads, and killing the process on those would be pure noise.
    // If a specific known-benign violation starts spamming the log, wrap its call site in
    // StrictMode.allowThreadDiskReads() rather than relaxing the policy globally.
    private fun enableStrictMode() {
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .detectNetwork()
                .penaltyLog()
                .build(),
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder()
                .detectLeakedClosableObjects()
                .detectLeakedRegistrationObjects()
                .penaltyLog()
                .build(),
        )
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .crossfade(true)
        // URL images (guest-mode CDN photos, avatars) go through the shared web client so they
        // follow the user's proxy (see WebProxyRouting) instead of Coil's own direct client.
        // A component added here takes precedence over the service-loaded default fetcher.
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { graph.webMediaHttpClient })) }
        .memoryCache {
            // 10% of Java heap leaves headroom for our MutableStateFlow snapshots, the
            // PersistentList feed, TDLib's working set and Compose buffers. 20% defaults
            // were too generous on low-end devices (256 MB heap → 50 MB cache alone).
            MemoryCache.Builder()
                .maxSizePercent(context, percent = 0.10)
                .build()
        }
        // Drop the memory cache's strong references whenever no UI is visible (process below
        // STARTED). Images a mounted AsyncImage still holds stay reachable through the cache's
        // weak references, so nothing on screen reloads. Driven by the process lifecycle, not by
        // trim callbacks, which a foreground service (background audio) suppresses.
        .memoryCacheMaxSizePercentWhileInBackground(0.0)
        .diskCache {
            // 2% of free disk on a typical mid-range phone (32-128 GB) lands in the
            // 50-250 MB range, which fits well alongside TDLib's 500 MB media cap.
            // Clamp to [32 MB, 256 MB] so a 1 TB device doesn't dedicate gigabytes
            // to web-mode thumbs and a 16 GB device doesn't shrink below a usable
            // working set. Hortay's primary image pipeline is TDLib (drawn directly
            // from minithumb byte arrays + on-disk file paths, with diskCachePolicy
            // explicitly DISABLED in TdMediaImage), so Coil's disk cache mainly
            // serves web-mode (`t.me/s/<u>` thumbs) and channel avatars rendered via
            // AsyncImage outside the TDLib path.
            DiskCache.Builder()
                .directory(cacheDir.resolve("coil"))
                .minimumMaxSizeBytes(32L * 1024 * 1024)
                .maxSizePercent(0.02)
                .maximumMaxSizeBytes(256L * 1024 * 1024)
                .build()
        }
        .build()
}
