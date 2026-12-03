@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
)

package dev.lyo.hortay.ui.channels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.ui.components.rememberExpandedSheetState
import dev.lyo.hortay.ui.discover.DiscoverSearchField
import dev.lyo.hortay.R
import dev.lyo.hortay.data.ChannelActionsRepository
import dev.lyo.hortay.data.discover.ChannelCardData
import dev.lyo.hortay.data.discover.ChannelDiscoveryRepository
import dev.lyo.hortay.data.discover.ChannelSuggestionsRepository
import dev.lyo.hortay.data.discover.DiscoverChannel
import dev.lyo.hortay.data.discover.RecommendedChannel
import dev.lyo.hortay.data.discover.RecommendedChannelsRepository
import dev.lyo.hortay.data.discover.SuggestedGroup
import dev.lyo.hortay.ui.discover.ChannelDiscoverRow
import dev.lyo.hortay.ui.discover.SectionHeader
import dev.lyo.hortay.ui.discover.discoverSuggestions
import dev.lyo.hortay.ui.discover.rememberHideKeyboardOnDrag
import dev.lyo.hortay.ui.timeline.formatSubscribers
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Authenticated-mode counterpart of [dev.lyo.hortay.ui.web.AddChannelSheet]. Shares
 * the curated catalog ([ChannelSuggestionsRepository]) and the row chrome
 * ([ChannelDiscoverRow] / [discoverSuggestions]) with guest mode, but every network
 * touch goes through TDLib ([ChannelDiscoveryRepository]) — authenticated mode never
 * calls t.me/s (the privacy boundary).
 *
 * Two surfaces share one scroll container:
 *  - empty query → curated suggestions, hydrated + member-filtered via TDLib;
 *  - non-empty query → live `SearchPublicChats` results, debounced.
 *
 * Subscribing is [ChannelActionsRepository.joinChat]; the channel then flows into the
 * feed through TDLib's update stream. Subscribed rows are dropped optimistically so
 * the tap reads as "done" without waiting for a membership re-resolve.
 */
@Composable
fun AddChannelTdSheet(
    suggestionsRepo: ChannelSuggestionsRepository,
    discovery: ChannelDiscoveryRepository,
    actions: ChannelActionsRepository,
    recommended: RecommendedChannelsRepository,
    locale: String,
    onDismiss: () -> Unit,
    /**
     * Opens a channel from a search result or the "Recommended by your channels" section;
     * null keeps rows inert. The channel screen is where "Read without joining" lives, so
     * the rows themselves keep a single Subscribe button.
     */
    onOpenChannel: ((Long) -> Unit)? = null,
    /** Channels read without joining: never recommended, the user already reads them. */
    followedIds: Set<Long> = emptySet(),
) {
    val sheetState = rememberExpandedSheetState()
    val scope = rememberCoroutineScope()

    var query by remember { mutableStateOf("") }

    // Curated catalog for this locale.
    val groups by produceState<ImmutableList<SuggestedGroup>>(persistentListOf(), locale) {
        value = suggestionsRepo.groups(locale)
    }

    // Live TDLib hydration of the curated handles (avatar / title / subscribers /
    // membership). Throttled inside [ChannelDiscoveryRepository]; the Semaphore here
    // just bounds how many resolve coroutines are outstanding at once.
    val hydrated = remember { mutableStateMapOf<String, ChannelCardData>() }
    // Channels the user just subscribed to from this sheet — hidden immediately so
    // the tap reads as committed.
    val justSubscribed = remember { mutableStateMapOf<String, Unit>() }

    LaunchedHydration(groups, hydrated, discovery)

    val visibleGroups by remember(groups) {
        derivedStateOf {
            groups.mapNotNull { g ->
                val remaining = g.channels.filter {
                    val key = it.username.lowercase()
                    hydrated[key]?.isMember != true && key !in justSubscribed
                }
                if (remaining.isEmpty()) null else g.copy(channels = remaining.toImmutableList())
            }
        }
    }

    // "Recommended by your channels": one scan request per sheet opening (the sheet opens on
    // the empty-query state where the section lives) — not on every return to that state
    // while typing, which would restart a scan the repository just stopped. The repository
    // paces, persists, resumes and holds a cooldown after a flood stop.
    val recommendedState by recommended.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { recommended.requestScan() }
    // Rows subscribed from this sheet: [holding] keeps one mounted through its "Subscribed"
    // confirmation even though the join already flipped its membership; [justJoined]
    // drops it after the hold, like the curated rows below.
    val holding = remember { mutableStateMapOf<Long, Unit>() }
    val justJoined = remember { mutableStateMapOf<Long, Unit>() }
    val visibleRecommended by remember(followedIds) {
        derivedStateOf {
            visibleRecommendations(recommendedState.items, justJoined.keys, holding.keys, followedIds)
        }
    }

    suspend fun subscribeRecommended(item: RecommendedChannel): Boolean {
        val id = item.channel.chatId
        holding[id] = Unit
        if (!actions.joinChat(id)) {
            holding.remove(id)
            return false
        }
        scope.launch {
            delay(SUBSCRIBE_CONFIRM_HOLD_MS)
            justJoined[id] = Unit
            holding.remove(id)
        }
        return true
    }

    // Debounced public-channel search.
    val searchResults = remember { mutableStateListOf<DiscoverChannel>() }
    var searching by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(query) {
        val q = query.trim()
        if (q.length < 2) {
            searchResults.clear()
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(350)
        val results = discovery.search(q)
        searchResults.clear()
        searchResults.addAll(results)
        searching = false
    }

    // Optimistic subscribe (DESIGN_POLISH M2): the row flips to its in-flight then
    // "Subscribed" state the moment the tap lands; the row's own state machine owns
    // that. We dispatch the join, hold the row mounted long enough for the check-circle
    // morph to read (SUBSCRIBE_CONFIRM_HOLD_MS), then drop it from the list. The returned
    // boolean is the join's real outcome: false rolls the row back to Idle (the error
    // itself surfaces through UserMessageBus from ChannelActionsRepository), so a failed
    // join never reads as subscribed.
    suspend fun subscribeByUsername(username: String): Boolean {
        val card = discovery.resolve(username) ?: return false
        if (!actions.joinChat(card.chatId)) return false
        scope.launch {
            delay(SUBSCRIBE_CONFIRM_HOLD_MS)
            justSubscribed[username.lowercase()] = Unit
        }
        return true
    }

    suspend fun subscribeResult(channel: DiscoverChannel): Boolean {
        if (!actions.joinChat(channel.chatId)) return false
        channel.username?.let { u ->
            scope.launch {
                delay(SUBSCRIBE_CONFIRM_HOLD_MS)
                justSubscribed[u.lowercase()] = Unit
            }
        }
        return true
    }

    // Hoisted: stringResource() is @Composable but the LazyListScope content lambda
    // (and discoverSuggestions args evaluated in it) is not.
    val subscribeLabel = stringResource(R.string.discover_subscribe)
    val subscribedLabel = stringResource(R.string.discover_subscribed)

    val windowHeightPx = LocalWindowInfo.current.containerSize.height
    val density = LocalDensity.current
    val sheetContentHeight = remember(windowHeightPx, density) {
        with(density) { (windowHeightPx * SHEET_HEIGHT_FRACTION).toDp() }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        // Inside the content: the sheet is its own window, and only its keyboard
        // controller reaches the IME the search field opened.
        val hideKeyboardOnDrag = rememberHideKeyboardOnDrag()
        LazyColumn(
            modifier = Modifier
                .nestedScroll(hideKeyboardOnDrag)
                .fillMaxWidth()
                // A fixed height, not a cap, as in the guest sheet: the sheet wraps its
                // content, so a cap let it shrink and grow as search results came and
                // went and the search field slid under the finger. Also gives the
                // LazyColumn the finite max constraint the wrap-content Column lacks.
                .height(sheetContentHeight)
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "title", contentType = "title") {
                Text(
                    text = stringResource(R.string.web_add_channel),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            item(key = "search", contentType = "search") {
                DiscoverSearchField(
                    value = query,
                    onValueChange = { query = it },
                    hint = stringResource(R.string.discover_search_hint),
                    onClear = { query = "" },
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            if (query.trim().length >= 2) {
                if (searching && searchResults.isEmpty()) {
                    item(key = "searching") {
                        Box(Modifier.fillMaxWidth().padding(16.dp), Alignment.Center) {
                            LoadingIndicator(Modifier.size(28.dp))
                        }
                    }
                } else if (searchResults.isEmpty()) {
                    item(key = "no_results") {
                        Text(
                            text = stringResource(R.string.discover_no_results),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                }
                items(
                    items = searchResults,
                    key = { "s_${it.chatId}" },
                    contentType = { "discover_row" },
                ) { channel ->
                    val subscribed = channel.isMember ||
                        channel.username?.lowercase() in justSubscribed
                    ChannelDiscoverRow(
                        name = channel.title,
                        handle = channel.username?.let { "@$it" } ?: "",
                        subscribers = channel.subscribers?.let { formatSubscribers(it) },
                        description = null,
                        avatarThumb = channel.avatarThumb,
                        avatarFileId = channel.avatarFileId,
                        avatarUrl = null,
                        actionLabel = subscribeLabel,
                        subscribedLabel = subscribedLabel,
                        actionEnabled = !subscribed,
                        onAction = remember(channel) { { subscribeResult(channel) } },
                        onClick = onOpenChannel?.let { open -> remember(channel.chatId, open) { { open(channel.chatId) } } },
                        peerId = channel.chatId,
                    )
                }
            } else {
                recommendedSection(
                    items = visibleRecommended,
                    showPlaceholder = recommendedState.scanning && recommendedState.items.isEmpty(),
                    addLabel = subscribeLabel,
                    subscribedLabel = subscribedLabel,
                    onAdd = { item -> subscribeRecommended(item) },
                    onOpen = onOpenChannel?.let { open ->
                        { item: RecommendedChannel ->
                            discovery.reportSimilarOpened(item.topVoter, item.channel.chatId)
                            open(item.channel.chatId)
                        }
                    },
                )
                discoverSuggestions(
                    groups = visibleGroups,
                    hydrated = hydrated,
                    addLabel = subscribeLabel,
                    subscribedLabel = subscribedLabel,
                    onAdd = { username -> subscribeByUsername(username) },
                )
            }
        }
    }
}

/**
 * "Recommended by your channels" above the curated groups: a header and one row per
 * candidate with who vouches for it. While the first scan runs with nothing to show yet,
 * one quiet placeholder line; with no candidates and no scan, nothing at all.
 */
private fun LazyListScope.recommendedSection(
    items: ImmutableList<RecommendedChannel>,
    showPlaceholder: Boolean,
    addLabel: String,
    subscribedLabel: String,
    onAdd: suspend (RecommendedChannel) -> Boolean,
    onOpen: ((RecommendedChannel) -> Unit)?,
) {
    if (items.isEmpty() && !showPlaceholder) return
    item(key = "rec_header", contentType = "discover_header") {
        SectionHeader(stringResource(R.string.discover_recommended_title))
    }
    if (items.isEmpty()) {
        item(key = "rec_placeholder", contentType = "rec_placeholder") {
            Text(
                text = stringResource(R.string.discover_recommended_finding),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
        return
    }
    items(
        items = items,
        key = { "rec_${it.channel.chatId}" },
        contentType = { "discover_row" },
    ) { item ->
        val channel = item.channel
        val topVoterTitle = item.topVoterTitle
        val vouched = if (item.votes == 1 && topVoterTitle != null) {
            stringResource(R.string.discover_recommended_by_one, topVoterTitle)
        } else {
            pluralStringResource(R.plurals.discover_recommended_by_count, item.votes, item.votes)
        }
        ChannelDiscoverRow(
            name = channel.title,
            handle = channel.username?.let { "@$it" }.orEmpty(),
            subscribers = channel.subscribers?.let { formatSubscribers(it) },
            description = vouched,
            avatarThumb = channel.avatarThumb,
            avatarFileId = channel.avatarFileId,
            avatarUrl = null,
            actionLabel = addLabel,
            subscribedLabel = subscribedLabel,
            actionEnabled = true,
            onAction = remember(item, onAdd) { { onAdd(item) } },
            onClick = onOpen?.let { open -> remember(item, open) { { open(item) } } },
            peerId = channel.chatId,
        )
    }
}

/**
 * Eager, bounded hydration of the curated handles via TDLib. Split out so the sheet
 * body stays readable; re-runs whenever [groups] changes and skips handles already
 * in [hydrated].
 */
@Composable
private fun LaunchedHydration(
    groups: ImmutableList<SuggestedGroup>,
    hydrated: androidx.compose.runtime.snapshots.SnapshotStateMap<String, ChannelCardData>,
    discovery: ChannelDiscoveryRepository,
) {
    androidx.compose.runtime.LaunchedEffect(groups) {
        val names = groups.flatMap { it.channels }.map { it.username }.distinct()
        val gate = Semaphore(3)
        coroutineScope {
            names.forEach { u ->
                if (hydrated.containsKey(u.lowercase())) return@forEach
                launch {
                    gate.withPermit {
                        val card = discovery.resolve(u) ?: return@withPermit
                        hydrated[u.lowercase()] = ChannelCardData(
                            title = card.title,
                            subscribersText = card.subscribers?.let { formatSubscribers(it) },
                            avatarThumb = card.avatarThumb,
                            avatarFileId = card.avatarFileId,
                            isMember = card.isMember,
                        )
                    }
                }
            }
        }
    }
}

// How long the row's "Subscribed" check-circle confirmation stays on screen before
// the row is dropped from the list (DESIGN_POLISH H1: "~1.5 s before the row leaves").
private const val SUBSCRIBE_CONFIRM_HOLD_MS = 1500L

// Share of the window height the sheet's content takes, in every state.
private const val SHEET_HEIGHT_FRACTION = 0.82f

/**
 * The "Recommended by your channels" rows to show: drops rows joined from this sheet once
 * their confirmation hold ended ([justJoined]), members (unless still [holding] their
 * "Subscribed" state) and channels the user already reads without joining ([followed]).
 */
internal fun visibleRecommendations(
    items: List<RecommendedChannel>,
    justJoined: Set<Long>,
    holding: Set<Long>,
    followed: Set<Long>,
): ImmutableList<RecommendedChannel> = items.filter { item ->
    val id = item.channel.chatId
    id !in justJoined && id !in followed && (!item.channel.isMember || id in holding)
}.toImmutableList()
