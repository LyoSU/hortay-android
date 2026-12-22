package dev.lyo.hortay.data

import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf

/**
 * Per-chat read-state cursors. Key = `chatId`, value = `lastReadInboxMessageId`
 * — the highest message id the local user has read in that chat (TDLib mode) or
 * the highest post id they've dwelt on (guest / web mode). A post is **unread**
 * when its `id` is strictly greater than the cursor for its chat.
 *
 * This typealias is the **snapshot** form: data-layer flows
 * ([PostsRepository.chatReadCursors], [WebFeedSource.chatReadCursors]) emit
 * a fresh PersistentMap on each cursor advance, and snapshot-style consumers
 * (TimelineUiState.frozenCursors, ChannelUiState boundary picker, the
 * cold-start "Нові пости" boundary rule) hold a frozen reference latched on discrete
 * events. PersistentMap structural sharing keeps put cost at O(log N) — a
 * full O(N) copy would chew through cold-start when TDLib's first
 * UpdateChatReadInbox burst lands hundreds of entries.
 *
 * The **live** form for UI subscribers (PostCard unread strip, ↓N counter,
 * boundary derivedStateOf) is [dev.lyo.hortay.ui.timeline.CursorHolder] —
 * a process-wide [SnapshotStateMap]-backed holder that lets each consumer
 * register a Compose snapshot dependency on just *its* `chatId` key, so an
 * UpdateChatReadInbox for chat Y can't invalidate PostCard X. The previous
 * `staticCompositionLocalOf<ReadCursors>` provider invalidated its whole
 * subtree on every put because static composition locals don't track
 * per-reader subscriptions and PersistentMap puts swap root identity. See
 * `LocalReadCursors.kt` for the holder API; this snapshot type stays for
 * tests, data-layer signatures, and the explicit-freeze use cases.
 */
typealias ReadCursors = PersistentMap<Long, Long>

val EmptyReadCursors: ReadCursors = persistentMapOf()

/**
 * Per-key variant of [isUnreadIn] for callers that already have the cursor
 * for this post's chat in hand (e.g. PostCard reading
 * `CursorHolder[post.chatId]`). The snapshot variant takes the whole map and
 * does its own `cursors[chatId]` lookup — splitting the lookup out lets the
 * Compose snapshot system register the read on just one key.
 *
 * Same album-aware semantics as [isUnreadIn]: returns true while the cursor
 * sits below the highest album-member id, so an external ack landing
 * mid-album doesn't prematurely flip the card to "read".
 */
fun TimelinePost.isUnreadAt(cursor: Long?): Boolean {
    if (parentId != null) return false
    if (cursor == null) return false
    val highestId = albumMessageIds.maxOrNull() ?: id
    return highestId > cursor
}

/**
 * Returns `true` when [TimelinePost.id] is strictly greater than the cursor for
 * its [TimelinePost.chatId]. Posts in chats without a recorded cursor count as
 * read — the cold-start race where the chat registry hasn't been fed yet would
 * otherwise light every visible card up as "unread" for the first ~500 ms after
 * auth, which reads as a UI bug.
 *
 * Discussion-thread replies (`parentId != null`) are always treated as read
 * because the cursor we track is the channel inbox cursor; thread state has a
 * separate `lastReadMessageId` per thread that the comments overlay does not
 * currently surface. Returning false here keeps the UnreadStrip a feed-only
 * affordance — matching the user's stated mental model of "unread post in the
 * feed", not "unread comment in a thread".
 */
fun TimelinePost.isUnreadIn(cursors: ReadCursors): Boolean {
    if (parentId != null) return false
    val cursor = cursors[chatId] ?: return false
    // For albums, the anchor is the LOWEST member id (PostFilterStrategy
    // sorts ascending and picks `first()`). Comparing only anchor.id flips
    // the card to "read" as soon as the cursor passes the first member,
    // even when later members of the same album are still above the cursor
    // — which happens when external acks (e.g. UpdateChatReadInbox from
    // the official Telegram client) land the cursor mid-album. Use the
    // highest member id so the card stays unread until every member has
    // been acked.
    val highestId = albumMessageIds.maxOrNull() ?: id
    return highestId > cursor
}
