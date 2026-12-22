package dev.lyo.hortay.ui.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import dev.lyo.hortay.data.FeedOrder
import dev.lyo.hortay.data.ReadCursors
import dev.lyo.hortay.data.isUnreadIn
import kotlinx.collections.immutable.PersistentList

/**
 * Source-of-truth for what TimelineScreen renders. Built from the same
 * `List<FeedItem>` the LazyColumn renders — scope/bookmark/service filters,
 * and `groupReplies` have already been applied by the caller.
 *
 * The scroll anchor index lives in row-space (FeedItem indices), not
 * post-space, so first paint of the LazyColumn lands at the correct row
 * in one frame.
 *
 * Three states:
 *   • [Loading] — refresh in flight with empty items, OR the source's first
 *     content is still on its way with empty items (see [buildTimelineUiState]'s
 *     `contentPending`), OR reverse-feed items present but cursors not yet
 *     landed. UI renders a [SkeletonFeed].
 *   • [Ready]   — items non-empty, [initialIndex] computed against
 *     [frozenCursors]. The LazyColumn mounts with this initialIndex. Subsequent
 *     emissions update [items] but the caller treats [initialIndex] as
 *     one-shot — it's only consumed at LazyListState construction time.
 *   • [Empty]   — refresh finished, nothing pending, zero items. Render an
 *     empty-state hero.
 */
@Immutable
sealed interface TimelineUiState {
    @Immutable data object Loading : TimelineUiState
    @Immutable data object Empty : TimelineUiState

    @Immutable
    data class Ready(
        val items: PersistentList<FeedItem>,
        val initialIndex: Int,
        val frozenCursors: ReadCursors,
    ) : TimelineUiState
}

/**
 * Pure function: derive [TimelineUiState] from already-filtered, already-ordered,
 * already-grouped [items]. Stateless — recomputes [Ready.initialIndex] on
 * every call. The Composable caller is responsible for one-shot latching of
 * the index (only consumed at LazyListState construction) and for capturing
 * [frozenCursors] at the moment of the first Ready transition.
 *
 * Reverse-feed cursors-landed gate: in [FeedOrder.OldestUnreadFirst] mode,
 * rendering items at index 0 (= oldest in asc-by-date sort) before cursors
 * arrive was the source of the "starts on a random ancient post" symptom.
 * Holding Loading until cursorsLanded is the type-level fix.
 *
 * Nothing unread qualifies when caught up. Both orders map that to
 * index 0: post data is always descending (newest = index 0), and the
 * LazyColumn uses reverseLayout=true so index 0 appears at the bottom of
 * the viewport — the "you're caught up, here's the latest" landing.
 *
 * [minUnreadDate] is the recency floor of the landing. An aggregated feed over 100+ channels
 * has a dormant channel with a weeks-old unread post near the bottom of the descending list,
 * which would pull the anchor there; older unread posts stay in the feed but are never a
 * landing target. `0` disables the floor.
 *
 * [contentPending]: the source is still delivering its first content — TDLib mode's
 * session-start chat-list sync, or a guest channel's first fetch right after it was
 * added. An empty list then means "not here yet", not "nothing to read", so it maps
 * to Loading. Without it a fresh sign-in painted the "subscribe to channels" hero
 * (with its Open Telegram button) for the seconds before the first post arrived:
 * `refreshing` only covers pull-to-refresh, never the cold-start sync. The caller
 * caps how long it reports pending so an offline sync can't hold the skeleton forever.
 */
fun buildTimelineUiState(
    items: PersistentList<FeedItem>,
    cursorsLanded: Boolean,
    frozenCursors: ReadCursors,
    feedOrder: FeedOrder,
    refreshing: Boolean,
    minUnreadDate: Long = 0L,
    annotations: Map<String, FeedAnnotation> = emptyMap(),
    contentPending: Boolean = false,
): TimelineUiState {
    if (items.isEmpty()) {
        return if (refreshing || contentPending) TimelineUiState.Loading else TimelineUiState.Empty
    }
    if (feedOrder == FeedOrder.OldestUnreadFirst && !cursorsLanded) {
        return TimelineUiState.Loading
    }
    // Row-space scan over [items] (which may include a [FeedItem.Boundary]
    // divider inserted by [withBoundary]). The boundary row carries no post
    // and is treated as "not unread"; only [FeedItem.Post] rows contribute
    // to the scan. Album anchor semantics ([isUnreadIn] reads the highest
    // member id) flow through unchanged. [minUnreadDate] is the recency
    // floor — older unread posts don't qualify as landing targets.
    //
    // Both FeedOrder values use [indexOfLast]. Data is descending (newest = idx 0),
    // so the boundary = oldest unread = the LAST qualifying row.
    // [annotations]: a row folding unread posts ([clusterFeed]) counts as unread — same
    // rule as [withBoundary] ([rowNeedsVisit]), so the landing and the divider agree.
    val qualifies: (FeedItem) -> Boolean = { row ->
        val post = (row as? FeedItem.Post)?.post
        val annotation = if (post == null || annotations.isEmpty()) null else annotations[row.key]
        when {
            post == null -> false
            annotation != null -> rowNeedsVisit(post, annotation, minUnreadDate) { frozenCursors[it] }
            else -> post.isUnreadIn(frozenCursors) &&
                (minUnreadDate <= 0L || post.date >= minUnreadDate)
        }
    }
    val boundaryPost = items.indexOfLast(qualifies)
    // Cold-entry landing target: the [FeedItem.Boundary] divider row, NOT the
    // boundary post itself. [withBoundary] inserts the divider at boundaryPost + 1
    // (after the oldest unread in iteration order). Under reverseLayout this places
    // the divider visually ABOVE the boundary post — so anchoring the divider at
    // the viewport top puts the divider at the top of the screen with the oldest
    // unread post immediately below it and the unread queue continuing down. That
    // is the canonical "you came in here, unread is on this side of the line"
    // landing the user expects; anchoring the boundary POST instead leaves the
    // divider off-screen above the viewport (higher data index = higher visually
    // in reverseLayout) and the user never sees it.
    //
    // Falls back to the boundary post itself when the divider isn't present (it
    // is always inserted alongside an unread block, so this guards against a feed
    // ingest race where the scan finds an unread post but withBoundary hasn't
    // re-grouped yet). Falls back to 0 (newest) when no unread qualifies.
    val initialIndex = when {
        boundaryPost < 0 -> 0
        boundaryPost + 1 <= items.lastIndex && items[boundaryPost + 1] is FeedItem.Boundary ->
            boundaryPost + 1
        else -> boundaryPost
    }
    return TimelineUiState.Ready(
        items = items,
        initialIndex = initialIndex,
        frozenCursors = frozenCursors,
    )
}

/**
 * The `contentPending` input of [buildTimelineUiState]: an empty list means "not here yet"
 * rather than "nothing to read".
 *
 *  - [postsLoaded] false — the feed's posts haven't been read yet (TimelineViewModel's
 *    `posts` still null). Pending on every route, Saved included.
 *  - The session-start sync is running ([syncDone] false) and its wait hasn't run out
 *    ([syncWaitExpired]), or a just-added guest channel is on its first fetch
 *    ([firstFetchPending]) — the merged feed only; an empty Saved list is never loading.
 */
internal fun feedContentPending(
    postsLoaded: Boolean,
    showOnlyBookmarked: Boolean,
    syncDone: Boolean,
    syncWaitExpired: Boolean,
    firstFetchPending: Boolean,
): Boolean = !postsLoaded ||
    (!showOnlyBookmarked && ((!syncDone && !syncWaitExpired) || firstFetchPending))

/**
 * True while the tab the feed mounted on can't be filled yet, so the feed must stay Loading
 * instead of painting "All" (or half an archive) and then swapping it under the reader.
 *
 * [folderId] is the folder the feed mounted on, null when it wasn't one. The folder list and the
 * folder's members arrive separately; a list that has landed without the folder means it was
 * deleted, and the feed shows All at once. The archive fills chat by chat during the
 * session-start sync, so it waits for [syncDone].
 */
internal fun startTabPending(
    folderId: Int?,
    archive: Boolean,
    knownFolderIds: Collection<Int>,
    membershipKnown: Boolean,
    syncDone: Boolean,
): Boolean = when {
    archive -> !syncDone
    folderId == null -> false
    knownFolderIds.isEmpty() -> true
    folderId !in knownFolderIds -> false
    else -> !membershipKnown
}

/**
 * Pure reducer: one-shot latching for [TimelineUiState.Ready.initialIndex] and
 * re-latching of [TimelineUiState.Ready.frozenCursors] at PTR completion.
 *
 * Why [initialIndex] is ALWAYS preserved across Ready→Ready transitions: the
 * LazyColumn's scroll position is owned by the user the moment first paint
 * lands. Re-keying [rememberSaveable] on a fresh [initialIndex] would yank the
 * user — explicitly forbidden by the "pull-to-refresh while scrolled preserves
 * position" promise. [refreshJustCompleted] only re-latches [frozenCursors] so
 * the unread-boundary divider can update; the user's scroll anchor is theirs
 * to move via [smartScrollTo] from an explicit user intent (home tap, pill).
 *
 * Live cursor advances (dwell-acks) and post arrivals must not trigger
 * auto-scroll — they only update [items]. LazyColumn's keyed-scroll
 * preservation handles the visual anchor: every feed row is keyed through
 * [FeedItem.key] which is stable across every ingest path
 * ([PostsRepository.loadChannelHistory] backfills, [TdApi.UpdateNewMessage]
 * arrivals, album coalesce upgrades), so the previous-emission's
 * `firstVisibleItemKey` reliably resolves in the new emission and the user's
 * scroll position stays anchored without any overlay-window freeze.
 */
internal fun reduceTimelineUiState(
    previous: TimelineUiState?,
    candidate: TimelineUiState,
    refreshJustCompleted: Boolean,
): TimelineUiState {
    if (previous is TimelineUiState.Ready && candidate is TimelineUiState.Ready) {
        return candidate.copy(
            initialIndex = previous.initialIndex,
            frozenCursors = if (refreshJustCompleted) candidate.frozenCursors else previous.frozenCursors,
        )
    }
    return candidate
}

/**
 * Composable wrapper: maintain a latched [TimelineUiState] via [remember] +
 * [LaunchedEffect]. Caller passes the live [candidate] from [buildTimelineUiState],
 * the current [refreshing] flag, and a [routeKey] that resets the latch when
 * navigation context changes (e.g. Home ↔ Saved tab switch).
 *
 * Falling-edge detection on `refreshing` produces the [refreshJustCompleted]
 * signal that re-latches at PTR completion.
 */
@Composable
internal fun rememberLatchedTimelineUiState(
    candidate: TimelineUiState,
    refreshing: Boolean,
    routeKey: Any,
): TimelineUiState {
    // Initialise with the current [candidate], NOT a hardcoded Loading. The
    // hardcoded variant flashed a one-frame Skeleton on every scope swap
    // (Archive ↔ All, folder ↔ folder) because `scopeKey` is part of
    // [routeKey]: a swap resets this `remember`, the composition paints
    // Loading immediately, and the LaunchedEffect-driven reducer only
    // writes the real Ready value on the NEXT frame. Seeding the state
    // with `candidate` lets the first frame paint Ready directly when
    // the builder already produced one — which it does as soon as
    // `cursorsHaveLanded` is true for the route (and on a scope swap
    // that gate is already long-stable).
    val effective = remember(routeKey) {
        mutableStateOf(candidate)
    }
    val previousRefreshing = remember(routeKey) {
        mutableStateOf(false)
    }
    LaunchedEffect(candidate, refreshing, routeKey) {
        val refreshJustCompleted = previousRefreshing.value && !refreshing
        previousRefreshing.value = refreshing
        effective.value = reduceTimelineUiState(
            previous = effective.value,
            candidate = candidate,
            refreshJustCompleted = refreshJustCompleted,
        )
    }
    return effective.value
}
