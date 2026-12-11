package dev.lyo.hortay.data.discover

import dev.lyo.hortay.data.warnUnlessCancelled
import dev.lyo.hortay.data.web.stringCapped
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Source of the curated channel-suggestions catalog (see [SuggestionCatalog]).
 *
 * Two ways to read it:
 *  - [observeGroups] — paints at once and never waits on the network: it emits the best
 *    catalog on hand right away (in memory, else the last network payload persisted to
 *    [cacheFile], else the [FALLBACK] compiled into the app) and then the fresh remote
 *    catalog when a fetch lands. The first-run channel picker and the add-channel sheets
 *    read it, so a first open with no disk cache shows the bundled list instead of a
 *    spinner while jsDelivr answers.
 *  - [groups] — one suspending answer, cheapest-first: memory, then the disk cache (served
 *    IMMEDIATELY, a refresh launched in the background), then, with no cache, the network
 *    fetch awaited, then [FALLBACK].
 *
 * Every network fetch runs through one single-flight background job ([refreshJob]), so the
 * two readers never fetch twice. A failed fetch is remembered for [FAILURE_BACKOFF_MS]: a
 * blackholed CDN otherwise made every open of the add-channel sheet wait out the full
 * OkHttp connect + read timeouts (~20 s) before falling back. Inside the backoff window the
 * network is skipped and the cache / fallback is served at once. Only a fresh network
 * catalog is kept in memory; the disk cache and [FALLBACK] are stand-ins, so going online
 * later still fetches the real list.
 *
 * The catalog is intentionally *remote* so the maintainer can add/retire channels
 * without an app release — public channels go dead or disable their `t.me/s`
 * preview over time. The fetch is a read-only GET of a public file; no user data
 * leaves the device (documented in README/SECURITY). Both guest and authenticated
 * modes use the same source; hydration of avatars / subscriber counts is what
 * differs per mode (t.me/s vs TDLib), not the catalog.
 */
class ChannelSuggestionsRepository(
    private val http: OkHttpClient,
    private val cacheFile: File,
    private val appVersionCode: Int,
    private val catalogUrl: String = DEFAULT_URL,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Owns the network refresh; process-lived like this repository. */
    private val refreshScope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher),
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
    private val loadMutex = Mutex()

    /** The last fresh network catalog this process fetched; null until one lands. */
    private val remote = MutableStateFlow<SuggestionCatalog?>(null)

    /** Resolved, ordered, localized sections for [localeLang] (a language code). */
    suspend fun groups(localeLang: String): ImmutableList<SuggestedGroup> =
        catalog().resolve(localeLang, appVersionCode).toImmutableList()

    /**
     * Resolved sections for [localeLang], first from what is on hand (memory, disk cache or
     * [FALLBACK]) without touching the network, then again when a fresh remote catalog
     * arrives. Starts the single-flight background fetch when no fresh catalog is in memory
     * (unless inside the failure backoff). Equal consecutive results are not re-emitted, so
     * a remote list identical to the cache costs the UI nothing. Never completes.
     */
    fun observeGroups(localeLang: String): Flow<ImmutableList<SuggestedGroup>> = flow {
        val onHand = remote.value ?: loadMutex.withLock {
            remote.value ?: run {
                val cached = readCache()
                // The shared fetch may have landed while the cache was read: hand out the
                // fresh catalog, not the stale copy, and start nothing.
                remote.value ?: run {
                    launchBackgroundRefreshLocked()
                    cached ?: FALLBACK
                }
            }
        }
        emit(onHand)
        emitAll(remote.filterNotNull().filter { it !== onHand })
    }
        .map { it.resolve(localeLang, appVersionCode).toImmutableList() }
        .distinctUntilChanged()

    /** Wall-clock of the last failed network fetch; 0 = none. See [FAILURE_BACKOFF_MS]. */
    @Volatile
    private var lastFailureAtMs: Long = 0L

    /** Single-flight guard for the network fetch. Guarded by [loadMutex]. */
    private var refreshJob: Job? = null

    private suspend fun catalog(): SuggestionCatalog {
        remote.value?.let { return it }
        val pending: Job = loadMutex.withLock {
            remote.value?.let { return it }
            val cached = readCache()
            // The shared fetch may have landed while the cache was read.
            remote.value?.let { return it }
            if (cached != null) {
                // Stale-while-revalidate: the sheet paints from disk now; a fresh
                // catalog fetched in the background serves every later open.
                launchBackgroundRefreshLocked()
                return cached
            }
            if (inFailureBackoff()) return FALLBACK
            launchBackgroundRefreshLocked()
            refreshJob ?: return FALLBACK
        }
        // With nothing on disk, wait for the shared fetch (outside the lock: the fetch
        // never takes it, and other readers must not queue behind the network).
        pending.join()
        return remote.value ?: FALLBACK
    }

    private fun inFailureBackoff(): Boolean {
        val failedAt = lastFailureAtMs
        return failedAt != 0L && nowMs() - failedAt < FAILURE_BACKOFF_MS
    }

    /**
     * Starts the single-flight fetch unless one is running, a fresh catalog is already in
     * memory (a finished fetch must not be followed by another for a reader that was
     * waiting on [loadMutex] meanwhile), or a failure is inside [FAILURE_BACKOFF_MS].
     */
    private fun launchBackgroundRefreshLocked() {
        if (remote.value != null || refreshJob?.isActive == true || inFailureBackoff()) return
        refreshJob = refreshScope.launch { fetchAndRemember() }
    }

    private suspend fun fetchAndRemember(): SuggestionCatalog? {
        val fresh = fetchRemote()
        if (fresh != null) {
            lastFailureAtMs = 0L
            remote.value = fresh
        } else {
            lastFailureAtMs = nowMs()
        }
        return fresh
    }

    private suspend fun fetchRemote(): SuggestionCatalog? = withContext(ioDispatcher) {
        runCatching {
            // Revalidate every time: the CDN answers with a week-long max-age, so the
            // HTTP disk cache of the shared client served a channel removed from the list
            // for up to a week. no-cache still sends the stored validators — an unchanged
            // list costs a 304. Offline, the request fails and [cacheFile] / [FALLBACK]
            // stand in as before.
            val request = Request.Builder()
                .url(catalogUrl)
                .cacheControl(CacheControl.Builder().noCache().build())
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                // The list is ~10 KB; a body over the cap is no catalogue (a captive portal,
                // a broken mirror) and is treated like a failed fetch.
                val body = response.body.stringCapped(MAX_CATALOG_BYTES) ?: return@use null
                json.decodeFromString<SuggestionCatalog>(body).also {
                    runCatching { cacheFile.writeText(body) }
                        .warnUnlessCancelled(TAG, "cache write")
                }
            }
        }.warnUnlessCancelled(TAG, "fetchRemote").getOrNull()
    }

    private suspend fun readCache(): SuggestionCatalog? = withContext(ioDispatcher) {
        runCatching {
            if (!cacheFile.exists()) return@runCatching null
            json.decodeFromString<SuggestionCatalog>(cacheFile.readText())
        }.warnUnlessCancelled(TAG, "readCache").getOrNull()
    }

    companion object {
        private const val TAG = "ChannelSuggestions"

        /** Largest suggestions list read from the network; the real one is ~10 KB. */
        private const val MAX_CATALOG_BYTES = 1024L * 1024

        /** How long a failed catalog fetch suppresses further network attempts. */
        const val FAILURE_BACKOFF_MS = 5 * 60 * 1000L
        const val DEFAULT_URL =
            "https://cdn.jsdelivr.net/gh/LyoSU/hortay-android@main/suggestions.json"

        /**
         * Bundled copy of the catalog: the `en` and `uk` placements of the repo-root
         * `suggestions.json`, mirrored verbatim (usernames, sections, order, titles and
         * descriptions). Kept in step with that file by `SuggestionsFallbackDriftTest`, which
         * fails when the two differ.
         *
         * It used to be deliberately tiny (only the author's channels), on the grounds that
         * a bundled mirror defeats a remote list. The first-run channel picker changed that:
         * a new guest's very first screen is this list, and it has to paint instantly and
         * offline — waiting on the CDN (or showing two rows) left people at an empty screen.
         * The remote list still wins: [observeGroups] replaces this copy as soon as the
         * fetch lands, and a disk cache of an earlier fetch is preferred over it.
         */
        val FALLBACK = SuggestionCatalog(
            version = 1,
            defaultLocale = "en",
            categories = listOf(
                CatalogCategory(id = "featured", order = 0, title = mapOf("en" to "From the author", "uk" to "Від автора")),
                CatalogCategory(id = "news", order = 1, title = mapOf("en" to "News", "uk" to "Новини")),
                CatalogCategory(id = "frontline", order = 2, title = mapOf("en" to "Frontline & analysis", "uk" to "Фронт і аналітика")),
                CatalogCategory(id = "economy", order = 3, title = mapOf("en" to "Business & economy", "uk" to "Економіка і бізнес")),
                CatalogCategory(id = "tech", order = 4, title = mapOf("en" to "Technology", "uk" to "Технології")),
                CatalogCategory(id = "science", order = 5, title = mapOf("en" to "Science", "uk" to "Наука та історія")),
                CatalogCategory(id = "culture", order = 6, title = mapOf("en" to "Culture", "uk" to "Культура")),
                CatalogCategory(id = "sport", order = 7, title = mapOf("en" to "Sport", "uk" to "Спорт")),
                CatalogCategory(id = "humor", order = 8, title = mapOf("en" to "Humor", "uk" to "Гумор")),
                CatalogCategory(id = "official", order = 9, title = mapOf("en" to "Telegram", "uk" to "Telegram")),
                CatalogCategory(id = "world", order = 10, title = mapOf("en" to "World", "uk" to "Світові")),
            ),
            channels = listOf(
                CatalogChannel(
                    username = "LyBlog",
                    category = "featured",
                    locales = listOf("*"),
                    order = 0,
                    title = mapOf("en" to "LyChat"),
                    description = mapOf("en" to "AI, tech & personal notes", "uk" to "AI, технології, особисте"),
                ),
                CatalogChannel(
                    username = "suspilnenews",
                    category = "news",
                    locales = listOf("uk"),
                    description = mapOf("uk" to "Громадський мовник, новини"),
                ),
                CatalogChannel(
                    username = "ukrpravda_news",
                    category = "news",
                    locales = listOf("uk"),
                    order = 1,
                    description = mapOf("uk" to "Провідне новинне видання"),
                ),
                CatalogChannel(
                    username = "TCH_channel",
                    category = "news",
                    locales = listOf("uk"),
                    order = 2,
                    description = mapOf("uk" to "Новини ТСН"),
                ),
                CatalogChannel(
                    username = "hromadske_ua",
                    category = "news",
                    locales = listOf("uk"),
                    order = 3,
                    description = mapOf("uk" to "Незалежне медіа"),
                ),
                CatalogChannel(
                    username = "babel",
                    category = "news",
                    locales = listOf("uk"),
                    order = 4,
                    description = mapOf("uk" to "Новини без хайпу"),
                ),
                CatalogChannel(
                    username = "svoboda_radio",
                    category = "news",
                    locales = listOf("uk"),
                    order = 5,
                    description = mapOf("uk" to "Українська служба Радіо Свобода"),
                ),
                CatalogChannel(
                    username = "bbcukrainian",
                    category = "news",
                    locales = listOf("uk"),
                    order = 6,
                    description = mapOf("uk" to "BBC українською"),
                ),
                CatalogChannel(
                    username = "RBC_ua_news",
                    category = "news",
                    locales = listOf("uk"),
                    order = 7,
                    description = mapOf("uk" to "Новини України та світу"),
                ),
                CatalogChannel(
                    username = "ukrinform_news",
                    category = "news",
                    locales = listOf("uk"),
                    order = 8,
                    description = mapOf("uk" to "Державне інформагентство"),
                ),
                CatalogChannel(
                    username = "liganet",
                    category = "news",
                    locales = listOf("uk"),
                    order = 9,
                    description = mapOf("uk" to "Новини, бізнес, політика"),
                ),
                CatalogChannel(
                    username = "znua_live",
                    category = "news",
                    locales = listOf("uk"),
                    order = 10,
                    description = mapOf("uk" to "Дзеркало тижня"),
                ),
                CatalogChannel(
                    username = "EurointegrationComUA",
                    category = "news",
                    locales = listOf("uk"),
                    order = 11,
                    description = mapOf("uk" to "Європейська правда: ЄС і світ"),
                ),
                CatalogChannel(
                    username = "textyorgua",
                    category = "news",
                    locales = listOf("uk"),
                    order = 12,
                    description = mapOf("uk" to "Журналістика даних"),
                ),
                CatalogChannel(
                    username = "bihusinfo",
                    category = "news",
                    locales = listOf("uk"),
                    order = 13,
                    description = mapOf("uk" to "Антикорупційні розслідування"),
                ),
                CatalogChannel(
                    username = "gruntmedia",
                    category = "news",
                    locales = listOf("uk"),
                    order = 14,
                    description = mapOf("uk" to "Політика зрозумілою мовою"),
                ),
                CatalogChannel(
                    username = "novinach",
                    category = "news",
                    locales = listOf("uk"),
                    order = 15,
                    description = mapOf("uk" to "Оперативні новини"),
                ),
                CatalogChannel(
                    username = "regionality",
                    category = "news",
                    locales = listOf("uk"),
                    order = 16,
                    description = mapOf("uk" to "Драматичні новини з регіонів"),
                ),
                CatalogChannel(
                    username = "DeepStateUA",
                    category = "frontline",
                    locales = listOf("uk"),
                    description = mapOf("uk" to "Воєнна аналітика, мапа фронту"),
                ),
                CatalogChannel(
                    username = "GeneralStaffZSU",
                    category = "frontline",
                    locales = listOf("uk"),
                    order = 1,
                    description = mapOf("uk" to "Зведення Генштабу"),
                ),
                CatalogChannel(
                    username = "milinua",
                    category = "frontline",
                    locales = listOf("uk"),
                    order = 2,
                    description = mapOf("uk" to "Армія, зброя, оборонка"),
                ),
                CatalogChannel(
                    username = "DIUkraine",
                    category = "frontline",
                    locales = listOf("uk"),
                    order = 3,
                    description = mapOf("uk" to "Воєнна розвідка, офіційно"),
                ),
                CatalogChannel(
                    username = "epravda",
                    category = "economy",
                    locales = listOf("uk"),
                    description = mapOf("uk" to "Економічна правда"),
                ),
                CatalogChannel(
                    username = "Forbes_Ukraine_official",
                    category = "economy",
                    locales = listOf("uk"),
                    order = 1,
                    description = mapOf("uk" to "Бізнес і гроші"),
                ),
                CatalogChannel(
                    username = "Minfin_com_ua",
                    category = "economy",
                    locales = listOf("uk"),
                    order = 2,
                    description = mapOf("uk" to "Фінанси, курси, інвестиції"),
                ),
                CatalogChannel(
                    username = "costukraine",
                    category = "economy",
                    locales = listOf("uk"),
                    order = 3,
                    description = mapOf("uk" to "Економіка простими словами"),
                ),
                CatalogChannel(
                    username = "doucommunity",
                    category = "tech",
                    locales = listOf("uk"),
                    description = mapOf("uk" to "Спільнота українських айтівців"),
                ),
                CatalogChannel(
                    username = "ITCUA",
                    category = "tech",
                    locales = listOf("uk"),
                    order = 1,
                    description = mapOf("uk" to "Технології та гаджети"),
                ),
                CatalogChannel(
                    username = "tsyfrovi_vietnamky",
                    category = "tech",
                    locales = listOf("uk"),
                    order = 2,
                    description = mapOf("uk" to "Про ШІ людською мовою"),
                ),
                CatalogChannel(
                    username = "mezhamedia",
                    category = "tech",
                    locales = listOf("uk"),
                    order = 3,
                    description = mapOf("uk" to "Гаджети, огляди, ціни"),
                ),
                CatalogChannel(
                    username = "mintsyfra",
                    category = "tech",
                    locales = listOf("uk"),
                    order = 4,
                    description = mapOf("uk" to "Дія та цифрові послуги"),
                ),
                CatalogChannel(
                    username = "firstgamingnet",
                    category = "tech",
                    locales = listOf("uk"),
                    order = 5,
                    description = mapOf("uk" to "Ігри українською"),
                ),
                CatalogChannel(
                    username = "naukaua",
                    category = "science",
                    locales = listOf("uk"),
                    description = mapOf("uk" to "Новини науки українською"),
                ),
                CatalogChannel(
                    username = "alphacentaurichannel",
                    category = "science",
                    locales = listOf("uk"),
                    order = 1,
                    description = mapOf("uk" to "Космос та астрономія"),
                ),
                CatalogChannel(
                    username = "wasmedia_ua",
                    category = "science",
                    locales = listOf("uk"),
                    order = 2,
                    description = mapOf("uk" to "Популярна історія"),
                ),
                CatalogChannel(
                    username = "suspilne_culture",
                    category = "culture",
                    locales = listOf("uk"),
                    description = mapOf("uk" to "Кіно, література, мистецтво"),
                ),
                CatalogChannel(
                    username = "chytomo",
                    category = "culture",
                    locales = listOf("uk"),
                    order = 1,
                    description = mapOf("uk" to "Книжки та читання"),
                ),
                CatalogChannel(
                    username = "liroom",
                    category = "culture",
                    locales = listOf("uk"),
                    order = 2,
                    description = mapOf("uk" to "Музика, кіно, література"),
                ),
                CatalogChannel(
                    username = "klopotenkofood",
                    category = "culture",
                    locales = listOf("uk"),
                    order = 3,
                    description = mapOf("uk" to "Українська кухня"),
                ),
                CatalogChannel(
                    username = "sportsuspilne",
                    category = "sport",
                    locales = listOf("uk"),
                    description = mapOf("uk" to "Новини українського спорту"),
                ),
                CatalogChannel(
                    username = "uafukraine",
                    category = "sport",
                    locales = listOf("uk"),
                    order = 1,
                    description = mapOf("uk" to "Збірна і футбол України"),
                ),
                CatalogChannel(
                    username = "theukrfoot",
                    category = "sport",
                    locales = listOf("uk"),
                    order = 2,
                    description = mapOf("uk" to "Футбол: новини й результати"),
                ),
                CatalogChannel(
                    username = "torontotv",
                    category = "humor",
                    locales = listOf("uk"),
                    description = mapOf("uk" to "Сатира про новини"),
                ),
                CatalogChannel(
                    username = "memargam",
                    category = "humor",
                    locales = listOf("uk"),
                    order = 1,
                    description = mapOf("uk" to "Меми українською"),
                ),
                CatalogChannel(
                    username = "gonimems",
                    category = "humor",
                    locales = listOf("uk"),
                    order = 2,
                    description = mapOf("uk" to "Меми українською"),
                ),
                CatalogChannel(
                    username = "guardian",
                    category = "world",
                    locales = listOf("uk"),
                    description = mapOf("uk" to "The Guardian про війну в Україні (англ.)"),
                ),
                CatalogChannel(
                    username = "kyivindependent_official",
                    category = "world",
                    locales = listOf("uk"),
                    order = 1,
                    description = mapOf("uk" to "Новини про Україну англійською"),
                ),
                CatalogChannel(
                    username = "durov",
                    category = "world",
                    locales = listOf("uk"),
                    order = 2,
                    description = mapOf("uk" to "Засновник Telegram Павло Дуров (англ.)"),
                ),
                CatalogChannel(
                    username = "guardian",
                    category = "news",
                    locales = listOf("en"),
                    description = mapOf("en" to "The Guardian on the war in Ukraine"),
                ),
                CatalogChannel(
                    username = "kyivindependent_official",
                    category = "news",
                    locales = listOf("en"),
                    order = 1,
                    description = mapOf("en" to "English-language news from Ukraine"),
                ),
                CatalogChannel(
                    username = "united24media",
                    category = "news",
                    locales = listOf("en"),
                    order = 2,
                    description = mapOf("en" to "Firsthand reports from Ukraine"),
                ),
                CatalogChannel(
                    username = "tech",
                    category = "tech",
                    locales = listOf("en"),
                    description = mapOf("en" to "Startups & tech news"),
                ),
                CatalogChannel(
                    username = "thehackernews",
                    category = "tech",
                    locales = listOf("en"),
                    order = 1,
                    description = mapOf("en" to "Cybersecurity news"),
                ),
                CatalogChannel(
                    username = "hacker_news_feed",
                    category = "tech",
                    locales = listOf("en"),
                    order = 2,
                    description = mapOf("en" to "Top stories from Hacker News"),
                ),
                CatalogChannel(
                    username = "FabrizioRomanoTG",
                    category = "sport",
                    locales = listOf("en"),
                    description = mapOf("en" to "Football transfer news"),
                ),
                CatalogChannel(
                    username = "durov",
                    category = "official",
                    locales = listOf("en"),
                    description = mapOf("en" to "Telegram founder Pavel Durov"),
                ),
            ),
        )
    }
}
