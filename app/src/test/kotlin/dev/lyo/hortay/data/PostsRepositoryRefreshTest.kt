package dev.lyo.hortay.data

import dev.lyo.hortay.data.posts.TELEGRAM_MAX_ALBUM_SIZE
import dev.lyo.hortay.testutil.PostsRepositoryTestHarness
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PostsRepositoryRefreshTest {

    @Test
    fun `refresh issues zero GetChat fan-out calls`() = runTest {
        val harness = PostsRepositoryTestHarness(this)
        repeat(3) { i ->
            val chat = harness.fakeChannel(
                id = -1000L - i,
                lastMessage = harness.fakeChannelMessage(-1000L - i, 100L + i),
            )
            harness.td.emitUpdate(TdApi.UpdateNewChat(chat))
        }
        harness.advanceUntilIdle()

        harness.td.onAny("LoadChats") { TdApi.Error(404, "no more") }
        harness.td.onAny("GetChats") {
            TdApi.Chats(3, longArrayOf(-1000L, -1001L, -1002L))
        }

        harness.repo.refresh()
        harness.advanceUntilIdle()

        assertEquals(0, harness.td.rpcCount("GetChat"),
            "refresh must not fan out GetChat per chat — the chat registry is fed by UpdateNewChat")
    }

    @Test
    fun `refresh issues zero GetChatHistory calls when no lastMessage is an album member`() = runTest {
        val harness = PostsRepositoryTestHarness(this)
        repeat(3) { i ->
            val chat = harness.fakeChannel(
                id = -2000L - i,
                lastMessage = harness.fakeChannelMessage(-2000L - i, 200L + i, mediaAlbumId = 0L),
            )
            harness.td.emitUpdate(TdApi.UpdateNewChat(chat))
        }
        harness.advanceUntilIdle()
        harness.td.onAny("LoadChats") { TdApi.Error(404, "no more") }
        harness.td.onAny("GetChats") { TdApi.Chats(3, longArrayOf(-2000L, -2001L, -2002L)) }

        harness.repo.refresh()
        harness.advanceUntilIdle()

        assertEquals(0, harness.td.rpcCount("GetChatHistory"),
            "no album lastMessages → no album coalesce → zero GetChatHistory calls")
    }

    @Test
    fun `refresh on persistent LoadChats error does not mark initial sync done`() = runTest {
        // Offline pull-to-refresh: every LoadChats fails with a non-404 error.
        // drainChatList must exhaust its bounded retries and rethrow the last
        // error, so runTriggerInitialSync neither flips _initialSyncDone nor
        // stamps lastRefreshAtMs. The prior shape swallowed each failure and
        // returned normally, so success was recorded — the `.onFailure` surface
        // was dead code and refreshIfStale then skipped retries for 60 s.
        val harness = PostsRepositoryTestHarness(this)
        harness.td.onAny("LoadChats") { TdApi.Error(500, "network down") }

        harness.repo.refresh()
        harness.advanceUntilIdle()

        assertFalse(harness.repo.initialSyncDone.value,
            "a persistent LoadChats failure must NOT mark initial sync done")
    }

    @Test
    fun `refresh treats a LoadChats send timeout as terminal`() = runTest {
        // A timeout already burned TdClient's 60 s ceiling; retrying it ten times under
        // refreshMutex held pull-to-refresh (and logout cleanup) for ~10 minutes.
        val harness = PostsRepositoryTestHarness(this)
        harness.td.onAny("LoadChats") { TdApi.Error(TdClient.SEND_TIMEOUT_CODE, "SEND_TIMEOUT LoadChats") }

        harness.repo.refresh()
        harness.advanceUntilIdle()

        assertEquals(1, harness.td.rpcCount("LoadChats"), "no retry after a send timeout")
        assertFalse(harness.repo.initialSyncDone.value)
    }

    @Test
    fun `refresh retries a transient LoadChats error then completes on 404`() = runTest {
        // A transient blip on the first LoadChats must not abort the drain: the
        // bounded loop pauses [DRAIN_RETRY_DELAY_MS] and retries, and a
        // subsequent 404 completes the drain normally (initial sync marked done).
        val harness = PostsRepositoryTestHarness(this)
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        harness.td.onAny("LoadChats") {
            if (calls.getAndIncrement() == 0) TdApi.Error(500, "blip") else TdApi.Error(404, "no more")
        }

        harness.repo.refresh()
        harness.advanceUntilIdle()

        assertTrue(harness.repo.initialSyncDone.value,
            "a transient error followed by 404 must still complete the drain")
    }

    @Test
    fun `refresh keeps draining past ten short pages until the 404`() = runTest {
        // LoadChats may load fewer chats than the hint per call, so a large account can
        // need many successful pages. The drain must continue until TDLib's 404, not
        // stop after a fixed handful of pages.
        val harness = PostsRepositoryTestHarness(this)
        val mainCalls = java.util.concurrent.atomic.AtomicInteger(0)
        harness.td.onAny("LoadChats") { fn ->
            val req = fn as TdApi.LoadChats
            if (req.chatList is TdApi.ChatListMain && mainCalls.incrementAndGet() <= 25) TdApi.Ok()
            else TdApi.Error(404, "no more")
        }

        harness.repo.refresh()
        harness.advanceUntilIdle()

        assertEquals(26, mainCalls.get(), "25 successful Main pages, then the terminating 404")
        assertTrue(harness.repo.initialSyncDone.value)
    }

    @Test
    fun `refresh drains both ChatListMain and ChatListArchive`() = runTest {
        // Post-2026-05 update-pipeline rework: archived channels reach the
        // Archive tab via the same UpdateChatAddedToList listener that feeds
        // Main, but TDLib only emits those updates for lists it has been
        // asked to LoadChats. So the cold-start drain MUST cover both
        // lists — otherwise first-auth users with archived channels see an
        // empty Archive tab until they manually re-trigger sync.
        val harness = PostsRepositoryTestHarness(this)
        val seenLists = mutableListOf<String>()
        harness.td.onAny("LoadChats") { fn ->
            val req = fn as TdApi.LoadChats
            seenLists.add(req.chatList::class.simpleName ?: "?")
            TdApi.Error(404, "no more")
        }

        harness.repo.refresh()
        harness.advanceUntilIdle()

        assertTrue(seenLists.any { it == "ChatListMain" },
            "refresh must drain ChatListMain; seen=$seenLists")
        assertTrue(seenLists.any { it == "ChatListArchive" },
            "refresh must drain ChatListArchive; seen=$seenLists")
    }

    @Test
    fun `refresh ingests lastMessage from the chat registry for every channel chat`() = runTest {
        val harness = PostsRepositoryTestHarness(this)
        val ids = listOf(-3000L, -3001L, -3002L)
        ids.forEachIndexed { i, id ->
            val chat = harness.fakeChannel(
                id = id,
                lastMessage = harness.fakeChannelMessage(id, 300L + i, date = 1_700_000_000 + i),
            )
            harness.td.emitUpdate(TdApi.UpdateNewChat(chat))
        }
        harness.advanceUntilIdle()
        harness.td.onAny("LoadChats") { TdApi.Error(404, "no more") }
        harness.td.onAny("GetChats") { TdApi.Chats(ids.size, ids.toLongArray()) }

        harness.repo.refresh()
        harness.advanceUntilIdle()

        val postIds = harness.repo.posts.value.map { it.id }.toSet()
        assertEquals(setOf(300L, 301L, 302L), postIds,
            "every channel with a non-null lastMessage must contribute one post")
    }

    @Test
    fun `refresh brings every channel into the feed regardless of read state`() = runTest {
        // Cold-start harvest is *complete*: every channel chat with a non-null
        // lastMessage contributes a post, including caught-up chats
        // (`unreadCount == 0`). The previous version skipped caught-up to keep
        // ancient lastMessages out of the OldestUnreadFirst landing pick —
        // that protection moved upstack into [buildTimelineUiState]'s recency
        // floor, which keeps dormant unread out of the landing without
        // emptying the feed of read context. The Newest mode in particular
        // DEPENDS on this completeness: a freshly-read channel's lastMessage
        // is part of "what's recent" for the user, not noise.
        val harness = PostsRepositoryTestHarness(this)
        val caughtUp = harness.fakeChannel(
            id = -7000L,
            lastMessage = harness.fakeChannelMessage(-7000L, 700L),
            unreadCount = 0,
        )
        val active = harness.fakeChannel(
            id = -7001L,
            lastMessage = harness.fakeChannelMessage(-7001L, 701L),
            unreadCount = 3,
        )
        harness.td.emitUpdate(TdApi.UpdateNewChat(caughtUp))
        harness.td.emitUpdate(TdApi.UpdateNewChat(active))
        harness.advanceUntilIdle()
        harness.td.onAny("LoadChats") { TdApi.Error(404, "no more") }
        harness.td.onAny("GetChats") { TdApi.Chats(2, longArrayOf(-7000L, -7001L)) }

        harness.repo.refresh()
        harness.advanceUntilIdle()

        val postIds = harness.repo.posts.value.map { it.id }.toSet()
        assertEquals(setOf(700L, 701L), postIds,
            "both caught-up and active channels contribute their lastMessage")
    }

    @Test
    fun `UpdateNewChat seeds cursor zero for a never-read channel with unread posts`() = runTest {
        // Never-read channels that actually carry incoming unread
        // (`unreadCount > 0`, `lastReadInboxMessageId == 0`) MUST land in
        // the cursor map at the zero sentinel — otherwise [isUnreadIn]
        // falls into the `cursors[chatId] == null → read` branch and
        // every post silently loses the unread strip.
        val harness = PostsRepositoryTestHarness(this)
        val neverRead = harness.fakeChannel(
            id = -8000L,
            lastMessage = harness.fakeChannelMessage(-8000L, 800L),
            unreadCount = 5,
            lastReadInboxMessageId = 0L,
        )
        harness.td.emitUpdate(TdApi.UpdateNewChat(neverRead))
        harness.advanceUntilIdle()

        val cursors = harness.repo.chatReadCursors.value
        assertTrue(-8000L in cursors,
            "never-read channel with unread MUST be in the cursor map")
        assertEquals(0L, cursors[-8000L])
    }

    @Test
    fun `UpdateNewChat skips seeding for outgoing-only admin channels`() = runTest {
        // Admin / outgoing-only channels report `unreadCount == 0` and
        // `lastReadInboxMessageId == 0` — TDLib invariant: outgoing posts
        // don't bump the inbox cursor (tdlib/td#1419). Seeding cursor=0
        // would mark every own broadcast as unread, and the recency-floor
        // boundary picker would then land the user on a fresh self-
        // authored post. The right answer is to leave the slot empty so
        // [isUnreadIn] falls through to "read" — matching the user's
        // mental model ("I wrote that, of course I've seen it"). A real
        // UpdateChatReadInbox arriving later (e.g. someone else's read
        // ack on a discussion-mirror) still seeds normally via the
        // dedicated listener.
        val harness = PostsRepositoryTestHarness(this)
        val adminOwn = harness.fakeChannel(
            id = -8002L,
            lastMessage = harness.fakeChannelMessage(-8002L, 820L),
            unreadCount = 0,
            lastReadInboxMessageId = 0L,
        )
        harness.td.emitUpdate(TdApi.UpdateNewChat(adminOwn))
        harness.advanceUntilIdle()

        assertTrue(-8002L !in harness.repo.chatReadCursors.value,
            "outgoing-only admin channel must NOT seed a cursor (0/0 is ambiguous)")
    }

    @Test
    fun `UpdateNewChat does not roll cursor backwards`() = runTest {
        // Monotonic clamp: a stale UpdateNewChat arriving after a fresh
        // UpdateChatReadInbox (or a higher prior seed) must NOT downgrade
        // the cursor, else already-read posts re-appear as unread.
        val harness = PostsRepositoryTestHarness(this)
        val freshlyRead = harness.fakeChannel(
            id = -8001L,
            lastMessage = harness.fakeChannelMessage(-8001L, 810L),
            unreadCount = 0,
            lastReadInboxMessageId = 810L,
        )
        val staleResend = harness.fakeChannel(
            id = -8001L,
            lastMessage = harness.fakeChannelMessage(-8001L, 810L),
            unreadCount = 5,
            lastReadInboxMessageId = 800L, // older than the previous seed
        )
        harness.td.emitUpdate(TdApi.UpdateNewChat(freshlyRead))
        harness.td.emitUpdate(TdApi.UpdateNewChat(staleResend))
        harness.advanceUntilIdle()

        assertEquals(810L, harness.repo.chatReadCursors.value[-8001L],
            "monotonic clamp must preserve the higher cursor")
    }

    @Test
    fun `refresh skips chats whose lastMessage is null and does not crash`() = runTest {
        val harness = PostsRepositoryTestHarness(this)
        val emptyChannel = harness.fakeChannel(id = -4000L, lastMessage = null)
        val activeChannel = harness.fakeChannel(
            id = -4001L,
            lastMessage = harness.fakeChannelMessage(-4001L, 400L),
        )
        harness.td.emitUpdate(TdApi.UpdateNewChat(emptyChannel))
        harness.td.emitUpdate(TdApi.UpdateNewChat(activeChannel))
        harness.advanceUntilIdle()
        harness.td.onAny("LoadChats") { TdApi.Error(404, "no more") }
        harness.td.onAny("GetChats") { TdApi.Chats(2, longArrayOf(-4000L, -4001L)) }

        harness.repo.refresh()
        harness.advanceUntilIdle()

        assertEquals(1, harness.repo.posts.value.size,
            "only the channel with a lastMessage contributes")
        assertEquals(400L, harness.repo.posts.value[0].id)
    }

    @Test
    fun `late UpdateNewChat after triggerInitialSync still ingests`() = runTest {
        // Under the event-driven ingest design, refresh() is a fire-and-forget
        // trigger that drives LoadChats — TDLib then emits UpdateNewChat /
        // UpdateChatLastMessage at its own pace and our listeners catch them.
        // A chat whose UpdateNewChat arrives AFTER refresh() returns (e.g. on
        // slow first-auth networks) must still land in `_posts`; the
        // downstream subscribedPosts filter handles membership.
        val harness = PostsRepositoryTestHarness(this)
        harness.td.onAny("LoadChats") { TdApi.Error(404, "no more") }

        harness.repo.refresh()
        harness.advanceUntilIdle()

        val lateMsg = harness.fakeChannelMessage(-5000L, 500L)
        val chat = harness.fakeChannel(id = -5000L, lastMessage = lateMsg)
        harness.td.emitUpdate(TdApi.UpdateNewChat(chat))
        harness.advanceUntilIdle()

        assertEquals(1, harness.repo.posts.value.size)
        assertEquals(500L, harness.repo.posts.value[0].id)
    }

    @Test
    fun `UpdateChatLastMessage racing UpdateNewChat is buffered and flushed`() = runTest {
        // Race window: UpdateChatLastMessage arrives BEFORE the matching
        // UpdateNewChat registered the chat. The previous shape dropped the
        // payload outright; the post-rework buffer captures it in
        // [pendingLastMessages] and [handleNewChat] flushes the buffered
        // message through ingest as soon as the chat lands.
        val harness = PostsRepositoryTestHarness(this)
        val chatId = -9001L
        val racingMsg = harness.fakeChannelMessage(chatId, 901L)

        // Step A: UpdateChatLastMessage with NO prior UpdateNewChat —
        // chat-registry miss. The old design would have dropped this; the new
        // one buffers it.
        harness.td.emitUpdate(TdApi.UpdateChatLastMessage(chatId, racingMsg, emptyArray()))
        harness.advanceUntilIdle()
        assertEquals(0, harness.repo.posts.value.size,
            "buffered payload must not surface until UpdateNewChat registers the chat")

        // Step B: UpdateNewChat lands. handleNewChat must see the buffered
        // payload via `pendingLastMessages.remove(chat.id)` and ingest it.
        // chat.lastMessage = null here to prove the buffer wins.
        val chat = harness.fakeChannel(id = chatId, lastMessage = null)
        harness.td.emitUpdate(TdApi.UpdateNewChat(chat))
        harness.advanceUntilIdle()

        assertEquals(1, harness.repo.posts.value.size,
            "buffered UpdateChatLastMessage must flush on UpdateNewChat seed")
        assertEquals(901L, harness.repo.posts.value[0].id)
    }

    @Test
    fun `chat positions in UpdateNewChat hydrate _mainChatIds`() = runTest {
        // hydrateChatListMembership reads `chat.positions` as a warm-cache
        // shortcut so [ingest]'s subscription filter can activate sooner —
        // without relying on the UpdateChatAddedToList listener for chats
        // whose positions array is already filled in the cache read.
        val harness = PostsRepositoryTestHarness(this)
        val chatId = -10_001L
        val chat = harness.fakeChannel(
            id = chatId,
            lastMessage = harness.fakeChannelMessage(chatId, 1001L),
        ).apply {
            positions = arrayOf(TdApi.ChatPosition(TdApi.ChatListMain(), 100L, false, null))
        }
        harness.td.emitUpdate(TdApi.UpdateNewChat(chat))
        harness.advanceUntilIdle()

        // archivedChatIds is exposed, _mainChatIds is private; subscribedPosts
        // is the observable that combines both. After UpdateNewChat with a
        // Main position, the post must be in subscribedPosts.
        assertEquals(1, harness.repo.subscribedPosts.value.size,
            "chat with ChatListMain in positions hydrates the main-list filter")
    }

    @Test
    fun `cold-start album ingest recovers siblings via the local index, never networked GetChatHistory`() = runTest {
        // FLOOD_WAIT inviolant (ARCHITECTURE.md → "PostsRepository cold-start contract"
        // + "Cold-start album rehydration"): during the cold-start drain, ingesting album
        // lastMessages must NOT fan out networked GetChatHistory surround fetches — that's
        // the per-channel GetChatHistory × N storm that earns an account-global FLOOD_WAIT.
        // Sibling recovery instead addresses the id-stride candidates through the
        // per-message local index (GetMessageLocally, the onlyLocal path). Exactly one
        // stride window per album lastMessage; zero probes for solo posts.
        val harness = PostsRepositoryTestHarness(this)
        // Register responders FIRST: under the event-driven design, ingest fires at
        // UpdateNewChat time, not at refresh time, so mock setup must precede emission.
        // _initialSyncDone is still false at emit time → coalesce takes the onlyLocal path.
        harness.td.onAny("LoadChats") { TdApi.Error(404, "no more") }
        // Siblings aren't in the local DB in this harness — 404 keeps the album degraded,
        // which is fine: the test asserts the RPC budget, not the coalesced membership.
        harness.td.onAny("GetMessageLocally") { TdApi.Error(404, "not found locally") }

        // Realistic channel client-side id (serverId << 20) so the full ±(MAX-1) stride
        // window is positive — a tiny anchor would clip every "below" candidate at the
        // `id > 0` guard and under-count the probes.
        val albumAnchorId = 600L shl 20
        val albumChat = harness.fakeChannel(
            id = -6000L,
            lastMessage = harness.fakeChannelMessage(-6000L, albumAnchorId, mediaAlbumId = 999L),
        )
        val soloA = harness.fakeChannel(
            id = -6001L,
            lastMessage = harness.fakeChannelMessage(-6001L, 601L, mediaAlbumId = 0L),
        )
        val soloB = harness.fakeChannel(
            id = -6002L,
            lastMessage = harness.fakeChannelMessage(-6002L, 602L, mediaAlbumId = 0L),
        )
        listOf(albumChat, soloA, soloB).forEach { harness.td.emitUpdate(TdApi.UpdateNewChat(it)) }
        harness.repo.refresh()
        harness.advanceUntilIdle()

        assertEquals(0, harness.td.rpcCount("GetChatHistory"),
            "cold-start album ingest must never issue a networked GetChatHistory (FLOOD_WAIT inviolant)")
        assertEquals(2 * (TELEGRAM_MAX_ALBUM_SIZE - 1), harness.td.rpcCount("GetMessageLocally"),
            "the one album lastMessage probes exactly one id-stride window locally; solo posts probe nothing")
    }

    @Test
    fun `subscribedChatIds covers channels without a post but never private chats or groups`() = runTest {
        // "Hide all" in the Channels tab hides this scope; a private chat or group in the
        // main list used to be written into the hidden-channels list.
        val harness = PostsRepositoryTestHarness(this)
        val channelWithoutPost = harness.fakeChannel(id = -7001L, mainListOrder = 10L)
        val group = harness.fakeChannel(id = -7002L, mainListOrder = 9L).apply {
            type = TdApi.ChatTypeSupergroup(2L, false)
        }
        val privateChat = harness.fakeChannel(id = 7003L, mainListOrder = 8L).apply {
            type = TdApi.ChatTypePrivate(7003L)
        }
        listOf(channelWithoutPost, group, privateChat).forEach { harness.td.emitUpdate(TdApi.UpdateNewChat(it)) }
        harness.advanceUntilIdle()

        assertEquals(setOf(-7001L), harness.repo.subscribedChatIds())
    }

    /**
     * After the initial sync (bypass off) a channel whose post is in the slice but whose
     * chat-list entry never arrived through UpdateChatAddedToList. [anchorChatId] keeps the
     * main list non-empty so the subscription gate is live.
     */
    private suspend fun syncedHarnessWithStrayChannel(
        scope: kotlinx.coroutines.test.TestScope,
        chatId: Long,
    ): PostsRepositoryTestHarness {
        val harness = PostsRepositoryTestHarness(scope)
        harness.td.onAny("LoadChats") { TdApi.Error(404, "no more") }
        val anchorChatId = -1_000_000_009_999L
        harness.td.emitUpdate(TdApi.UpdateNewChat(harness.fakeChannel(id = anchorChatId, mainListOrder = 5L)))
        harness.repo.refresh()
        harness.advanceUntilIdle()
        harness.td.emitUpdate(
            TdApi.UpdateNewChat(harness.fakeChannel(id = chatId, lastMessage = harness.fakeChannelMessage(chatId, 77L))),
        )
        harness.advanceUntilIdle()
        assertEquals(1, harness.repo.posts.value.size)
        assertEquals(0, harness.repo.subscribedPosts.value.size,
            "precondition: a channel in no chat list and no member set stays out of the feed")
        return harness
    }

    @Test
    fun `a Main position from UpdateChatPosition admits the channel and order zero removes it`() = runTest {
        val chatId = -1_000_000_004_242L
        val harness = syncedHarnessWithStrayChannel(this, chatId)

        harness.td.emitUpdate(TdApi.UpdateChatPosition(chatId, TdApi.ChatPosition(TdApi.ChatListMain(), 50L, false, null)))
        harness.advanceUntilIdle()
        assertEquals(listOf(77L), harness.repo.subscribedPosts.value.map { it.id })
        assertTrue(chatId in harness.repo.mainChatIds.value)

        harness.td.emitUpdate(TdApi.UpdateChatPosition(chatId, TdApi.ChatPosition(TdApi.ChatListMain(), 0L, false, null)))
        harness.advanceUntilIdle()
        assertFalse(chatId in harness.repo.mainChatIds.value)
        assertEquals(0, harness.repo.subscribedPosts.value.size)
    }

    @Test
    fun `positions carried by UpdateChatLastMessage file the channel under Archive`() = runTest {
        val chatId = -1_000_000_004_243L
        val harness = syncedHarnessWithStrayChannel(this, chatId)

        harness.td.emitUpdate(
            TdApi.UpdateChatLastMessage(
                chatId,
                harness.fakeChannelMessage(chatId, 78L),
                arrayOf(TdApi.ChatPosition(TdApi.ChatListArchive(), 60L, false, null)),
            ),
        )
        harness.advanceUntilIdle()
        assertTrue(chatId in harness.repo.archivedChatIds.value)
        assertFalse(chatId in harness.repo.mainChatIds.value)
        assertEquals(setOf(77L, 78L), harness.repo.subscribedPosts.value.map { it.id }.toSet())
    }

    @Test
    fun `a member channel missing from the chat lists still reaches the feed`() = runTest {
        val supergroupId = 4_244L
        val chatId = -1_000_000_000_000L - supergroupId
        val harness = syncedHarnessWithStrayChannel(this, chatId)

        harness.td.emitUpdate(
            TdApi.UpdateSupergroup(
                TdApi.Supergroup().apply {
                    id = supergroupId
                    isChannel = true
                    status = TdApi.ChatMemberStatusMember()
                },
            ),
        )
        harness.advanceUntilIdle()
        assertEquals(listOf(77L), harness.repo.subscribedPosts.value.map { it.id })
        assertTrue(chatId in harness.repo.subscribedChatIds())
    }

    @Test
    fun `clear does not wait behind a chat-list drain parked in the flood gate`() = runTest {
        // A LoadChats that never answers stands in for one sleeping in TdClient's FLOOD_WAIT
        // gate. Logout's clear() must abort the drain instead of queueing behind
        // refreshMutex, and the refresh caller must return normally — not be cancelled,
        // which would kill AppGraph's auth-edge collector — without marking sync done.
        val harness = PostsRepositoryTestHarness(this)
        harness.td.onAnySuspending("LoadChats") { awaitCancellation() }

        val refreshing = launch { harness.repo.refresh() }
        runCurrent()
        assertEquals(1, harness.td.rpcCount("LoadChats"))

        val clearing = launch { harness.repo.clear() }
        runCurrent()
        assertTrue(clearing.isCompleted, "clear() must not wait for the drain")
        harness.advanceUntilIdle()
        assertTrue(refreshing.isCompleted)
        assertFalse(refreshing.isCancelled, "the refresh caller itself must not be cancelled")
        assertFalse(harness.repo.initialSyncDone.value)
    }

    @Test
    fun `a refresh queued behind the parked drain does not start a drain clear can't reach`() = runTest {
        // A foreground refresh holds refreshMutex with its drain parked in the gate; a
        // pull-to-refresh queues behind it; then logout. The mutex is fair, so the queued
        // refresh takes the lock before clear(); it must stand down instead of parking a
        // second, uncancelled drain in front of the logout cleanup.
        val harness = PostsRepositoryTestHarness(this)
        harness.td.onAnySuspending("LoadChats") { awaitCancellation() }

        val first = launch { harness.repo.refresh() }
        runCurrent()
        val queued = launch { harness.repo.refresh() }
        runCurrent()
        assertEquals(1, harness.td.rpcCount("LoadChats"))

        val clearing = launch { harness.repo.clear() }
        runCurrent()
        assertTrue(clearing.isCompleted, "clear() must not wait behind the queued refresh's drain")
        harness.advanceUntilIdle()
        assertEquals(1, harness.td.rpcCount("LoadChats"), "the queued refresh started no drain")
        assertTrue(first.isCompleted && queued.isCompleted)
        assertFalse(harness.repo.initialSyncDone.value)
    }
}
