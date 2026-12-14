package dev.lyo.hortay.data

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

/**
 * User-curated set of channel chat ids whose posts should be hidden from the
 * main timeline. Survives across cold starts and across the auth ↔ guest
 * routing flip — the user's intent ("don't show me posts from this channel
 * in the home feed") is a preference, not session state.
 *
 * Key space: `Long` chat id, as the mode that hid the channel knew it. TDLib mode stores
 * real supergroup ids (`-1001234567890`); guest mode stores the synthetic id
 * [dev.lyo.hortay.data.web.WebPostAdapter.stableChatId] derives from the username
 * (a hash, NOT the real id — the t.me page has no id when a channel is first added, and
 * the guest post keys, bookmarks, read cursors and snapshot all depend on the synthetic id,
 * so it stays the guest row identity). The two ids of one channel therefore differ, and a
 * plain `chatId in ignored` test only matches the mode that did the hiding.
 *
 * Cross-mode matching goes through [ChannelIdAlias] pairs (guest id ↔ real id). The only
 * offline source of such pairs is web.db: a guest page fetch reads the channel's real id
 * from its view tokens into `channel.channel_id`
 * ([dev.lyo.hortay.data.web.WebFeedSource.channelAliases]). [expandAcrossModes] adds the
 * partner of every hidden id, so a feed filter fed by [ignoredAcrossModes] hides the
 * channel whichever mode hid it. Un-hiding ([remove], [removeAll], [toggle]) drops the
 * partners too, otherwise the other mode's entry would keep the channel hidden after the
 * reader un-hid it. Hiding stores only the id it was given — [ignored] stays one entry per
 * hide, so the Hidden channels count and list don't double up.
 *
 * Limitation: a pair exists only once guest mode has fetched the channel's page at least
 * once (in either session). A channel hidden while signed in and never opened as a guest,
 * or added as a guest but never fetched, matches in its own mode only until then.
 *
 * Scope: the filter only applies to the main feed surfaces — both
 * [PostsRepository.subscribedPosts] (TDLib) and the equivalent
 * [dev.lyo.hortay.data.web.WebFeedSource.posts] (guest). Explicit user intent
 * still wins: tapping a channel header, drilling into the channel via the
 * channels list, opening a deep link, or scrolling comments on a hidden
 * channel's post all bypass the filter. We hide noise from the merged feed,
 * we do not delete content.
 *
 * Filter applied at the read side (combine on the merged-feed flow), not at
 * ingest. Un-hiding a channel must surface previously-arrived posts
 * immediately without a refresh round-trip — dropping at ingest would force
 * a pull-to-refresh after every un-hide, which is a worse UX than the
 * trivial filter cost on a ~1000-row PersistentList.
 *
 * Storage: `Set<String>` of decimal chat-id strings. We serialise Longs as
 * strings because the DataStore Preferences API only ships set codecs for
 * String / Int / Long-as-scalar — no `longSetPreferencesKey`. Decimal is
 * portable across reinstalls and easy to inspect in DataStore tooling.
 *
 * Timed hides ("hide for a day") live in a second set of `chatId:untilEpochMillis`
 * entries. [ignored] is the union of the permanent set and the timed entries that have
 * not run out, so every consumer — both feed filters, the Channels tab, the Hidden
 * channels screen — treats a snoozed channel exactly like a hidden one and needs no
 * second code path. The flow re-emits by itself when an entry runs out.
 */
class IgnoredChannelsStore(
    context: Context,
    private val now: () -> Long = System::currentTimeMillis,
    /**
     * Cross-mode id pairs (see the class KDoc). A provider, not a flow, so the graph can
     * hand in a source built after this store (web.db's channel table); it is called
     * lazily, on the first collection or un-hide, never during construction. The default
     * knows no pairs: every id then matches in its own mode only.
     */
    private val aliases: () -> Flow<Collection<ChannelIdAlias>> = { flowOf(emptyList()) },
) {

    private val dataStore = context.applicationContext.ignoredChannelsDataStore

    /**
     * Persistent set of hidden chat ids. `ImmutableSet` exposed to consumers so
     * Compose stability inference treats the collection as a value and the
     * derived feed flow doesn't trigger spurious recompositions on equal sets.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val ignored: Flow<ImmutableSet<Long>> = dataStore.data
        .map { prefs ->
            val permanent = prefs[KEY_IGNORED]?.mapNotNullTo(HashSet()) { it.toLongOrNull() } ?: emptySet()
            permanent to parseSnoozes(prefs[KEY_SNOOZED])
        }
        .distinctUntilChanged()
        .transformLatest { (permanent, snoozes) ->
            while (true) {
                val at = now()
                emit(hiddenAt(permanent, snoozes, at))
                val nextExpiry = snoozes.values.filter { it > at }.minOrNull() ?: break
                // Re-checked at least once a minute rather than slept through in one go:
                // `delay` runs on a clock that stops in deep sleep, the expiry is wall time.
                delay((nextExpiry - at + 1).coerceAtMost(SNOOZE_RECHECK_MS))
            }
        }
        .distinctUntilChanged()

    /**
     * [ignored] plus the other-mode id of every hidden channel whose pair is known
     * ([expandAcrossModes]) — what a FEED FILTER (merged feed, notification eligibility)
     * must test against. Not for counting or listing hidden channels: one channel can be
     * in here under both of its ids. Timed hides expire here exactly as in [ignored], since
     * it is derived from it.
     */
    val ignoredAcrossModes: Flow<ImmutableSet<Long>> =
        combine(ignored, flow { emitAll(aliases()) }) { hidden, pairs -> expandAcrossModes(hidden, pairs) }
            .distinctUntilChanged()

    /**
     * [chatId] and its other-mode partners. Read once per un-hide; a source that fails
     * leaves just [chatId], so an un-hide never fails because web.db did.
     */
    private suspend fun withPartners(chatId: Long): Set<Long> = withPartners(setOf(chatId))

    private suspend fun withPartners(chatIds: Set<Long>): Set<Long> {
        val pairs = runCatching { aliases().first() }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrDefault(emptyList())
        return expandAcrossModes(chatIds, pairs)
    }

    /**
     * Running timed hides as chat id → wall-clock end (epoch millis), for showing when a
     * snoozed channel comes back ("Hidden until 18:40"). Channels also hidden for good are
     * left out — the permanent entry wins in [ignored]. Re-emits by itself as entries run
     * out, on the same clock as [ignored].
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val snoozedUntil: Flow<ImmutableMap<Long, Long>> = dataStore.data
        .map { prefs ->
            val permanent = prefs[KEY_IGNORED]?.mapNotNullTo(HashSet()) { it.toLongOrNull() } ?: emptySet()
            permanent to parseSnoozes(prefs[KEY_SNOOZED])
        }
        .distinctUntilChanged()
        .transformLatest { (permanent, snoozes) ->
            while (true) {
                val at = now()
                emit(runningSnoozes(permanent, snoozes, at))
                val nextExpiry = snoozes.values.filter { it > at }.minOrNull() ?: break
                delay((nextExpiry - at + 1).coerceAtMost(SNOOZE_RECHECK_MS))
            }
        }
        .distinctUntilChanged()

    /**
     * Hide [chatId] until [untilEpochMillis]. A channel that is already hidden for good
     * stays that way — the permanent entry wins in [ignored].
     */
    suspend fun snooze(chatId: Long, untilEpochMillis: Long) {
        if (chatId == 0L) return
        dataStore.edit { prefs ->
            val live = parseSnoozes(prefs[KEY_SNOOZED]).filterValues { it > now() }
            prefs[KEY_SNOOZED] = encodeSnoozes(live + (chatId to untilEpochMillis))
        }
    }

    suspend fun add(chatId: Long) {
        if (chatId == 0L) return
        dataStore.edit { prefs ->
            val current = prefs[KEY_IGNORED] ?: emptySet()
            prefs[KEY_IGNORED] = current + chatId.toString()
        }
    }

    /** Un-hide [chatId] — and its other-mode id, so the other mode's entry can't keep it hidden. */
    suspend fun remove(chatId: Long) {
        if (chatId == 0L) return
        val ids = withPartners(chatId)
        dataStore.edit { prefs ->
            val current = prefs[KEY_IGNORED] ?: emptySet()
            prefs[KEY_IGNORED] = current - ids.map(Long::toString).toSet()
            dropSnoozes(prefs, ids)
        }
    }

    /** Hide every id in [chatIds] at once — the "Hide all from feed" bulk action. */
    suspend fun addAll(chatIds: Collection<Long>) {
        val keys = chatIds.filter { it != 0L }.map(Long::toString)
        if (keys.isEmpty()) return
        dataStore.edit { prefs -> prefs[KEY_IGNORED] = (prefs[KEY_IGNORED] ?: emptySet()) + keys }
    }

    /**
     * Un-hide every id in [chatIds] at once — the "Show all in feed" bulk action. Scoped to
     * the caller's ids rather than wiping the set, because the store is shared with guest
     * mode and its hidden channels must survive a signed-in "Show all".
     */
    suspend fun removeAll(chatIds: Collection<Long>) {
        if (chatIds.isEmpty()) return
        val ids = withPartners(chatIds.toSet())
        val keys = ids.map(Long::toString).toSet()
        dataStore.edit { prefs ->
            prefs[KEY_IGNORED] = (prefs[KEY_IGNORED] ?: emptySet()) - keys
            dropSnoozes(prefs, ids)
        }
    }

    /**
     * Flip [chatId]; returns whether it is hidden afterwards. Hiding stores [chatId] alone;
     * un-hiding also drops its other-mode id, so the other mode's entry can't keep it hidden.
     *
     * [acrossModes] says which state the caller's row SHOWS, and so what "hidden now" means:
     * false (default) — [ignored], the id itself; true — [ignoredAcrossModes], the id or its
     * partner. It must match the caller's display: with a cross-mode display and an own-id
     * check, a tap on a channel the other mode hid would store a second entry and change
     * nothing on screen; with a raw display and a cross-mode check, a tap on "Hide" would
     * un-hide it.
     */
    suspend fun toggle(chatId: Long, acrossModes: Boolean = false): Boolean {
        if (chatId == 0L) return false
        val ids = withPartners(chatId)
        val judged = if (acrossModes) ids else setOf(chatId)
        var resultingState = false
        dataStore.edit { prefs ->
            val current = prefs[KEY_IGNORED] ?: emptySet()
            val snoozes = parseSnoozes(prefs[KEY_SNOOZED])
            val at = now()
            val hidden = judged.any { it.toString() in current || (snoozes[it] ?: 0L) > at }
            if (hidden) {
                prefs[KEY_IGNORED] = current - ids.map(Long::toString).toSet()
                dropSnoozes(prefs, ids)
                resultingState = false
            } else {
                prefs[KEY_IGNORED] = current + chatId.toString()
                resultingState = true
            }
        }
        return resultingState
    }

    private fun dropSnoozes(prefs: androidx.datastore.preferences.core.MutablePreferences, chatIds: Set<Long>) {
        val snoozes = parseSnoozes(prefs[KEY_SNOOZED])
        if (snoozes.isEmpty()) return
        prefs[KEY_SNOOZED] = encodeSnoozes(snoozes.filter { (id, until) -> id !in chatIds && until > now() })
    }

    internal companion object {
        private val KEY_IGNORED = stringSetPreferencesKey("ignored_channel_ids")
        private val KEY_SNOOZED = stringSetPreferencesKey("snoozed_channel_ids")
        private const val SNOOZE_RECHECK_MS = 60_000L

        /** `chatId:untilEpochMillis` entries → map; malformed entries are skipped. */
        internal fun parseSnoozes(raw: Set<String>?): Map<Long, Long> {
            if (raw.isNullOrEmpty()) return emptyMap()
            return raw.mapNotNull { entry ->
                val id = entry.substringBefore(':').toLongOrNull()
                val until = entry.substringAfter(':', "").toLongOrNull()
                if (id != null && until != null) id to until else null
            }.toMap()
        }

        internal fun encodeSnoozes(snoozes: Map<Long, Long>): Set<String> =
            snoozes.mapTo(HashSet(snoozes.size)) { (id, until) -> "$id:$until" }

        /** Snoozes still running at wall time [at] whose channel isn't hidden for good. */
        internal fun runningSnoozes(permanent: Set<Long>, snoozes: Map<Long, Long>, at: Long): ImmutableMap<Long, Long> =
            snoozes.filter { (id, until) -> until > at && id !in permanent }.toPersistentMap()

        /**
         * [hidden] plus the partner of every pair one of whose ids is in it. Pure; the
         * common case (no pair touches the hidden set) returns [hidden]'s contents unchanged.
         */
        internal fun expandAcrossModes(hidden: Set<Long>, pairs: Collection<ChannelIdAlias>): ImmutableSet<Long> {
            if (hidden.isEmpty() || pairs.isEmpty()) return hidden.toPersistentSet()
            val out = HashSet(hidden)
            for (pair in pairs) {
                if (pair.guestChatId in hidden) out += pair.realChatId
                if (pair.realChatId in hidden) out += pair.guestChatId
            }
            out -= 0L
            return out.toPersistentSet()
        }

        /** The hidden set at wall time [at]: permanent hides plus snoozes still running. */
        internal fun hiddenAt(permanent: Set<Long>, snoozes: Map<Long, Long>, at: Long): ImmutableSet<Long> =
            (permanent + snoozes.filterValues { it > at }.keys).toPersistentSet()
    }
}

/**
 * One channel under both of [IgnoredChannelsStore]'s key spaces: [guestChatId] is the
 * synthetic id guest mode keys it by ([dev.lyo.hortay.data.web.WebPostAdapter.stableChatId]),
 * [realChatId] the TDLib chat id (`-100<channel id>`).
 */
@androidx.compose.runtime.Immutable
data class ChannelIdAlias(val guestChatId: Long, val realChatId: Long)

private val Context.ignoredChannelsDataStore by preferencesDataStore(
    name = "ignored_channels",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
