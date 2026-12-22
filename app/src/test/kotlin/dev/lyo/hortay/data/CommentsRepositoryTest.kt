package dev.lyo.hortay.data

import dev.lyo.hortay.data.posts.PAGE_REPLY_NETWORK_BUDGET
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommentsRepositoryTest {

    @Test
    fun `error state when no album candidate has canGetMessageThread`() = runTest {
        // Multi-id input (album) — exercises the GetMessageProperties probe loop;
        // standalone single-id posts now skip the probe entirely (B9 optimisation
        // in CommentsRepository.ensureAnchor) so they wouldn't reach this code
        // path. Two MessageProperties responders are queued, both reporting
        // canGetMessageThread=false, so firstOrNull returns null and the flow
        // surfaces Error.
        val td = FakeTdSender().apply {
            onNext { _ -> TdApi.MessageProperties().apply { canGetMessageThread = false } }
            onNext { _ -> TdApi.MessageProperties().apply { canGetMessageThread = false } }
        }
        val repo = CommentsRepository(td, fakeMapper(td), TestScope(StandardTestDispatcher(testScheduler)), FakeStrings)

        val state = repo.observeThread(chatId = 123L, candidateMessageIds = listOf(1L, 2L)).first()

        assertTrue(state is CommentsRepository.ThreadState.Error)
    }

    @Test
    fun `a thread lookup that could not complete surfaces LoadFailed, not disabled comments`() = runTest {
        val td = FakeTdSender().apply {
            onAny("GetMessageThread") { _ -> TdApi.Error(429, "Too Many Requests: retry after 5") }
        }
        val repo = CommentsRepository(td, fakeMapper(td), TestScope(StandardTestDispatcher(testScheduler)), FakeStrings)

        val state = repo.observeThread(chatId = 123L, candidateMessageIds = listOf(1L)).first()

        assertEquals(CommentsRepository.ThreadState.LoadFailed, state)
    }

    @Test
    fun `a LoadFailed stream is evicted and its sharing coroutine does not leak`() = runTest {
        val td = FakeTdSender().apply {
            onAny("GetMessageThread") { _ -> TdApi.Error(429, "Too Many Requests: retry after 5") }
        }
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = CommentsRepository(td, fakeMapper(td), repoScope, FakeStrings)

        assertEquals(CommentsRepository.ThreadState.LoadFailed, repo.observeThread(123L, listOf(1L)).first())
        advanceUntilIdle()
        assertEquals(0, repoScope.coroutineContext[kotlinx.coroutines.Job]!!.children.count(),
            "the failed stream's shareIn coroutine must be cancelled, not left in the scope")

        // Evicted, so a re-open bootstraps afresh instead of replaying the failure.
        assertEquals(CommentsRepository.ThreadState.LoadFailed, repo.observeThread(123L, listOf(1L)).first())
        assertEquals(2, td.rpcCount("GetMessageThread"))
    }

    @Test
    fun `forgetThread drops a cached no-thread answer so the next open asks again`() = runTest {
        val td = FakeTdSender().apply {
            onAny("GetMessageThread") { _ -> TdApi.Error(400, "Message has no thread") }
        }
        val repo = CommentsRepository(td, fakeMapper(td), TestScope(StandardTestDispatcher(testScheduler)), FakeStrings)

        assertTrue(repo.observeThread(123L, listOf(1L)).first() is CommentsRepository.ThreadState.Error)
        repo.forgetThread(123L, listOf(1L))
        assertTrue(repo.observeThread(123L, listOf(1L)).first() is CommentsRepository.ThreadState.Error)

        assertEquals(2, td.rpcCount("GetMessageThread"))
    }

    @Test
    fun `ready state once anchor and history resolve`() = runTest {
        val chatId = 123L
        val anchor = 7L
        val threadChatId = 9999L
        val rootId = 7L

        // Standalone post (single-id input) — ensureAnchor's B9 fast path skips
        // GetMessageProperties and goes directly to GetMessageThread. The responder
        // queue mirrors that order: GetMessageThread → OpenChat ×2 (thread + host) →
        // history pages → CloseChat ×2.
        val td = FakeTdSender().apply {
            // 1. resolve thread directly (no GetMessageProperties for standalone).
            onNext { _ ->
                TdApi.MessageThreadInfo().apply {
                    this.chatId = threadChatId
                    this.messageThreadId = rootId
                }
            }
            // 2-3. OpenChat ×2 — observeThread wraps its work in
            // withOpenChats(threadChatId, chatId), keeping the host channel open so the
            // anchor post's interaction info stays live, so two OpenChats fire before
            // any history fetch.
            onNext { _ -> TdApi.Ok() }
            onNext { _ -> TdApi.Ok() }
            // 4. first thread-history page (one comment + the root mirror, filtered).
            onNext { _ ->
                TdApi.Messages().apply {
                    messages = arrayOf(
                        message(id = rootId, threadChatId, fromUserId = 11L),
                        message(id = 100L, threadChatId, fromUserId = 11L),
                    )
                    totalCount = 2
                }
            }
            // Bootstrap collects ALL pages, emitting Ready once; an empty page ends the
            // loop. Both CloseChats fire from the finally block (NonCancellable).
            onAny("GetMessageThreadHistory") { _ ->
                TdApi.Messages().apply { messages = emptyArray(); totalCount = 0 }
            }
            onAny("CloseChat") { _ -> TdApi.Ok() }
        }
        val repo = CommentsRepository(td, fakeMapper(td), TestScope(StandardTestDispatcher(testScheduler)), FakeStrings)

        val ready = repo.observeThread(chatId, listOf(anchor)).first {
            it is CommentsRepository.ThreadState.Ready
        } as CommentsRepository.ThreadState.Ready

        assertEquals(threadChatId, ready.threadChatId)
        assertEquals(1, ready.rows.size, "rootId mirror must be filtered out")
        assertEquals(100L, ready.rows.single().message.id)
    }

    @Test
    fun `UpdateNewMessage from a foreign thread in the same discussion chat is ignored`() = runTest {
        // Regression: a single discussion supergroup hosts every thread for the
        // channel. UpdateNewMessage carries the SAME chatId for every thread; the
        // discriminator is Message.topicId = MessageTopicThread(messageThreadId).
        // Before the fix, applyUpdate() filtered only by chatId — comments authored
        // on a different post (different messageThreadId, same discussion chat)
        // were spliced into the live list of whichever thread the user was
        // currently viewing.
        val chatId = 123L
        val anchor = 7L
        val threadChatId = 9999L
        val rootId = 7L
        val otherThreadRoot = 42L

        val testScope = TestScope(StandardTestDispatcher(testScheduler))
        val td = FakeTdSender().apply {
            onNext { _ ->
                TdApi.MessageThreadInfo().apply {
                    this.chatId = threadChatId
                    this.messageThreadId = rootId
                }
            }
            onNext { _ -> TdApi.Ok() }
            onNext { _ ->
                TdApi.Messages().apply {
                    messages = arrayOf(
                        message(id = rootId, threadChatId, fromUserId = 11L, topicRoot = rootId),
                    )
                    totalCount = 1
                }
            }
            onAny("CloseChat") { _ -> TdApi.Ok() }
            // Subsequent thread-history pages — progressive emit may keep filling.
            onAny("GetMessageThreadHistory") { _ ->
                TdApi.Messages().apply { messages = emptyArray(); totalCount = 0 }
            }
        }
        val repo = CommentsRepository(td, fakeMapper(td), testScope, FakeStrings)

        val collected = mutableListOf<CommentsRepository.ThreadState>()
        val job = testScope.launch {
            repo.observeThread(chatId, listOf(anchor)).collect { collected += it }
        }
        advanceUntilIdle()

        // Foreign-thread comment in the same discussion chat — must NOT appear.
        td.emitUpdate(
            TdApi.UpdateNewMessage(
                message(id = 200L, threadChatId, fromUserId = 22L, topicRoot = otherThreadRoot),
            ),
        )
        advanceUntilIdle()

        // Our-thread comment — must appear.
        td.emitUpdate(
            TdApi.UpdateNewMessage(
                message(id = 201L, threadChatId, fromUserId = 22L, topicRoot = rootId),
            ),
        )
        advanceUntilIdle()

        val final = collected.last() as CommentsRepository.ThreadState.Ready
        val visibleIds = final.rows.map { it.message.id }.toSet()
        assertFalse(200L in visibleIds, "foreign-thread comment must not be visible")
        assertTrue(201L in visibleIds, "our-thread comment must appear")

        job.cancel()
    }

    @Test
    fun `album posted as a comment collapses into a single PhotoAlbum row`() = runTest {
        // Regression: a user/admin posting an album (N >= 2 photos) in a discussion
        // thread produces N separate TdApi.Messages with the same mediaAlbumId. Before
        // the fix, buildTree mapped each 1:1 → N stacked single-photo bubbles, only
        // one of which carried the caption (Telegram pins it to the canonical
        // member) and only one carried reactions (tdlib/td#2312 — interactionInfo on
        // the first id only). The fix routes mapped posts through
        // PostFilterStrategy.mergeAlbums, identical to the feed path.
        val chatId = 123L
        val anchor = 7L
        val threadChatId = 9999L
        val rootId = 7L
        val albumId = 555L

        val td = FakeTdSender().apply {
            onNext { _ ->
                TdApi.MessageThreadInfo().apply {
                    this.chatId = threadChatId
                    this.messageThreadId = rootId
                }
            }
            // OpenChat ×2 — observeThread keeps both the thread chat and the host
            // channel open via withOpenChats, so two OpenChats fire here.
            onNext { _ -> TdApi.Ok() }
            onNext { _ -> TdApi.Ok() }
            onNext { _ ->
                TdApi.Messages().apply {
                    messages = arrayOf(
                        // Root mirror — text, no album, filtered by id == rootId.
                        message(id = rootId, threadChatId, fromUserId = 11L, topicRoot = rootId),
                        // Three album members posted by user 22 AS COMMENTS — same
                        // mediaAlbumId, consecutive ids, each a MessagePhoto.
                        photoMessage(id = 100L, chatId = threadChatId, fromUserId = 22L,
                            topicRoot = rootId, mediaAlbumId = albumId, caption = "shared moments"),
                        photoMessage(id = 101L, chatId = threadChatId, fromUserId = 22L,
                            topicRoot = rootId, mediaAlbumId = albumId),
                        photoMessage(id = 102L, chatId = threadChatId, fromUserId = 22L,
                            topicRoot = rootId, mediaAlbumId = albumId),
                    )
                    totalCount = 4
                }
            }
            onAny("GetMessageThreadHistory") { _ ->
                TdApi.Messages().apply { messages = emptyArray(); totalCount = 0 }
            }
            onAny("CloseChat") { _ -> TdApi.Ok() }
        }
        val repo = CommentsRepository(td, fakeMapper(td), TestScope(StandardTestDispatcher(testScheduler)), FakeStrings)

        val ready = repo.observeThread(chatId, listOf(anchor)).first {
            it is CommentsRepository.ThreadState.Ready
        } as CommentsRepository.ThreadState.Ready

        assertEquals(1, ready.rows.size, "3 album members must merge into ONE thread row")
        val merged = ready.rows.single().message
        assertEquals(100L, merged.id, "merged anchor must be the lowest-id member")
        assertEquals(listOf(100L, 101L, 102L), merged.albumMessageIds)
        val items = (merged.content as PostContent.PhotoAlbum).items
        assertEquals(3, items.size, "merged card must carry all 3 photo items")
    }

    @Test
    fun `root-album mirror siblings are filtered from the thread`() = runTest {
        // Regression: when the channel post itself is an album, TDLib mirrors it
        // into the linked discussion supergroup as N messages with the same
        // mediaAlbumId, all sharing topicId=MessageTopicThread(rootId). The
        // existing seenIds.add(anchor.rootId) gate filtered exactly ONE of those
        // ids; the other (N-1) siblings leaked into the thread as phantom
        // "comments". Visible on every album post that has comments enabled.
        val chatId = 123L
        val anchor = 7L
        val threadChatId = 9999L
        val rootId = 7L
        val rootAlbumId = 444L

        val td = FakeTdSender().apply {
            onNext { _ ->
                TdApi.MessageThreadInfo().apply {
                    this.chatId = threadChatId
                    this.messageThreadId = rootId
                }
            }
            // OpenChat ×2 — observeThread keeps both the thread chat and the host
            // channel open via withOpenChats, so two OpenChats fire here.
            onNext { _ -> TdApi.Ok() }
            onNext { _ -> TdApi.Ok() }
            onNext { _ ->
                TdApi.Messages().apply {
                    messages = arrayOf(
                        // 5-photo root-album mirror — ids 7..11, same mediaAlbumId,
                        // canonical first (lowest id) == rootId. Per
                        // GetMessageThreadHistory ordering (id-desc), siblings come
                        // first and rootId itself last in the batch.
                        photoMessage(id = 11L, chatId = threadChatId, fromUserId = 0L,
                            topicRoot = rootId, mediaAlbumId = rootAlbumId),
                        photoMessage(id = 10L, chatId = threadChatId, fromUserId = 0L,
                            topicRoot = rootId, mediaAlbumId = rootAlbumId),
                        photoMessage(id = 9L, chatId = threadChatId, fromUserId = 0L,
                            topicRoot = rootId, mediaAlbumId = rootAlbumId),
                        photoMessage(id = 8L, chatId = threadChatId, fromUserId = 0L,
                            topicRoot = rootId, mediaAlbumId = rootAlbumId),
                        photoMessage(id = rootId, chatId = threadChatId, fromUserId = 0L,
                            topicRoot = rootId, mediaAlbumId = rootAlbumId, caption = "channel post"),
                        // One actual user comment.
                        message(id = 200L, chatId = threadChatId, fromUserId = 22L, topicRoot = rootId),
                    )
                    totalCount = 6
                }
            }
            onAny("GetMessageThreadHistory") { _ ->
                TdApi.Messages().apply { messages = emptyArray(); totalCount = 0 }
            }
            onAny("CloseChat") { _ -> TdApi.Ok() }
        }
        val repo = CommentsRepository(td, fakeMapper(td), TestScope(StandardTestDispatcher(testScheduler)), FakeStrings)

        val ready = repo.observeThread(chatId, listOf(anchor)).first {
            it is CommentsRepository.ThreadState.Ready
        } as CommentsRepository.ThreadState.Ready

        val ids = ready.rows.map { it.message.id }
        assertEquals(listOf(200L), ids,
            "thread must contain only the actual comment — root-album mirror members (8,9,10,11) must be filtered")
    }

    @Test
    fun `root-album mirror siblings split across a page boundary are filtered`() = runTest {
        // Regression: history pages walk ids descending and the root mirror is its album's
        // LOWEST id, so when the album straddles a page boundary the higher-id siblings land
        // on an earlier page, before the root mirror reveals the album id. They used to be
        // appended as ordinary comments and stayed in the thread as phantoms.
        val chatId = 123L
        val anchor = 7L
        val threadChatId = 9999L
        val rootId = 7L
        val rootAlbumId = 444L

        fun sibling(id: Long, caption: String = "") = photoMessage(
            id = id, chatId = threadChatId, fromUserId = 0L,
            topicRoot = rootId, mediaAlbumId = rootAlbumId, caption = caption,
        )

        val td = FakeTdSender().apply {
            onNext { _ ->
                TdApi.MessageThreadInfo().apply {
                    this.chatId = threadChatId
                    this.messageThreadId = rootId
                }
            }
            // OpenChat ×2 — thread chat + host channel via withOpenChats.
            onNext { _ -> TdApi.Ok() }
            onNext { _ -> TdApi.Ok() }
            // Pages keyed on fromMessageId; offset 0 is inclusive of fromMessageId, as in TDLib.
            onAny("GetMessageThreadHistory") { q ->
                val from = (q as TdApi.GetMessageThreadHistory).fromMessageId
                TdApi.Messages().apply {
                    messages = when (from) {
                        // Page 1: one real comment, then the two highest album siblings.
                        0L -> arrayOf(
                            message(id = 200L, chatId = threadChatId, fromUserId = 22L, topicRoot = rootId),
                            sibling(11L),
                            sibling(10L),
                        )
                        // Page 2: boundary repeat, the rest of the album, the root mirror last.
                        10L -> arrayOf(sibling(10L), sibling(9L), sibling(8L), sibling(rootId, caption = "channel post"))
                        else -> arrayOf(sibling(rootId, caption = "channel post"))
                    }
                    totalCount = 6
                }
            }
            onAny("CloseChat") { _ -> TdApi.Ok() }
        }
        val repo = CommentsRepository(td, fakeMapper(td), TestScope(StandardTestDispatcher(testScheduler)), FakeStrings)

        val ready = repo.observeThread(chatId, listOf(anchor)).first {
            it is CommentsRepository.ThreadState.Ready
        } as CommentsRepository.ThreadState.Ready

        val ids = ready.rows.map { it.message.id }
        assertEquals(listOf(200L), ids,
            "siblings 10 and 11 from the earlier page must be dropped once the root mirror reveals the album")
    }

    @Test
    fun `reply targeting a mid-album member is reparented to the merged anchor`() = runTest {
        // Telegram-UX reroutes "reply" on any album photo to the canonical (first)
        // member, but Telegram-server still accepts a reply pointing to ANY album
        // sibling id (e.g. via API clients). After merging, the canonical anchor is
        // the lowest-id member; the buildTree parent-lookup must redirect reply ids
        // referencing any album member to that canonical id, otherwise the reply
        // falls out of the tree (parent ∉ mapped → collapsed to depth-0).
        val chatId = 123L
        val anchor = 7L
        val threadChatId = 9999L
        val rootId = 7L
        val albumId = 555L

        val td = FakeTdSender().apply {
            onNext { _ ->
                TdApi.MessageThreadInfo().apply {
                    this.chatId = threadChatId
                    this.messageThreadId = rootId
                }
            }
            // OpenChat ×2 — observeThread keeps both the thread chat and the host
            // channel open via withOpenChats, so two OpenChats fire here.
            onNext { _ -> TdApi.Ok() }
            onNext { _ -> TdApi.Ok() }
            onNext { _ ->
                TdApi.Messages().apply {
                    messages = arrayOf(
                        message(id = rootId, threadChatId, fromUserId = 11L, topicRoot = rootId),
                        photoMessage(id = 100L, chatId = threadChatId, fromUserId = 22L,
                            topicRoot = rootId, mediaAlbumId = albumId),
                        photoMessage(id = 101L, chatId = threadChatId, fromUserId = 22L,
                            topicRoot = rootId, mediaAlbumId = albumId),
                        photoMessage(id = 102L, chatId = threadChatId, fromUserId = 22L,
                            topicRoot = rootId, mediaAlbumId = albumId),
                        // Reply pointing at the MIDDLE album member (101), not the
                        // canonical anchor (100).
                        message(id = 200L, chatId = threadChatId, fromUserId = 33L,
                            topicRoot = rootId, replyToMessageId = 101L),
                    )
                    totalCount = 5
                }
            }
            onAny("GetMessageThreadHistory") { _ ->
                TdApi.Messages().apply { messages = emptyArray(); totalCount = 0 }
            }
            onAny("CloseChat") { _ -> TdApi.Ok() }
        }
        val repo = CommentsRepository(td, fakeMapper(td), TestScope(StandardTestDispatcher(testScheduler)), FakeStrings)

        val ready = repo.observeThread(chatId, listOf(anchor)).first {
            it is CommentsRepository.ThreadState.Ready
        } as CommentsRepository.ThreadState.Ready

        assertEquals(2, ready.rows.size, "merged album + reply = 2 rows")
        val albumRow = ready.rows.first { it.message.id == 100L }
        val replyRow = ready.rows.first { it.message.id == 200L }
        assertEquals(0, albumRow.depth, "merged album sits at depth 0")
        assertEquals(1, replyRow.depth,
            "reply must be reparented to canonical anchor (100), not collapse to depth 0")
    }

    @Test
    fun `an update arriving while the bootstrap history is in flight is not lost`() = runTest {
        val chatId = 123L
        val threadChatId = 9999L
        val rootId = 7L
        val testScope = TestScope(StandardTestDispatcher(testScheduler))
        val historyGate = CompletableDeferred<Unit>()
        var historyCalls = 0
        val td = FakeTdSender().apply {
            onNext { _ ->
                TdApi.MessageThreadInfo().apply {
                    this.chatId = threadChatId
                    this.messageThreadId = rootId
                }
            }
            onAny("OpenChat") { _ -> TdApi.Ok() }
            onAny("CloseChat") { _ -> TdApi.Ok() }
            onAnySuspending("GetMessageThreadHistory") { _ ->
                historyCalls++
                if (historyCalls == 1) {
                    historyGate.await()
                    TdApi.Messages().apply {
                        messages = arrayOf(message(id = 100L, threadChatId, fromUserId = 11L, topicRoot = rootId))
                        totalCount = 1
                    }
                } else {
                    TdApi.Messages().apply { messages = emptyArray(); totalCount = 0 }
                }
            }
        }
        val repo = CommentsRepository(td, fakeMapper(td), testScope, FakeStrings)

        val collected = mutableListOf<CommentsRepository.ThreadState>()
        val job = testScope.launch {
            repo.observeThread(chatId, listOf(rootId)).collect { collected += it }
        }
        advanceUntilIdle()
        assertEquals(1, historyCalls, "bootstrap must be parked on the first history page")

        // A new comment lands while the first history page is still in flight.
        td.emitUpdate(TdApi.UpdateNewMessage(message(id = 201L, threadChatId, fromUserId = 22L, topicRoot = rootId)))
        historyGate.complete(Unit)
        advanceUntilIdle()

        val final = collected.last() as CommentsRepository.ThreadState.Ready
        val visibleIds = final.rows.map { it.message.id }.toSet()
        assertTrue(100L in visibleIds, "bootstrapped comment must appear")
        assertTrue(201L in visibleIds, "comment delivered during the bootstrap window must appear")

        job.cancel()
    }

    @Test
    fun `a failed history bootstrap surfaces LoadFailed instead of an empty thread`() = runTest {
        val chatId = 123L
        val threadChatId = 9999L
        val rootId = 7L
        val testScope = TestScope(StandardTestDispatcher(testScheduler))
        val td = FakeTdSender().apply {
            onNext { _ ->
                TdApi.MessageThreadInfo().apply {
                    this.chatId = threadChatId
                    this.messageThreadId = rootId
                }
            }
            onAny("OpenChat") { _ -> TdApi.Ok() }
            onAny("CloseChat") { _ -> TdApi.Ok() }
            onAny("GetMessageThreadHistory") { _ -> TdApi.Error(500, "INTERNAL") }
        }
        val repo = CommentsRepository(td, fakeMapper(td), testScope, FakeStrings)

        val collected = mutableListOf<CommentsRepository.ThreadState>()
        val job = testScope.launch {
            repo.observeThread(chatId, listOf(rootId)).collect { collected += it }
        }
        advanceUntilIdle()

        assertTrue(collected.none { it is CommentsRepository.ThreadState.Ready }, "no empty Ready on failure")
        assertEquals(CommentsRepository.ThreadState.LoadFailed, collected.last())
        assertTrue(td.rpcCount("GetMessageThreadHistory") > 1, "the page fetch is retried before giving up")

        job.cancel()
    }

    @Test
    fun `a cancelled first caller does not fail a second caller waiting on the same anchor lookup`() = runTest {
        // Regression: the de-duplicated anchor lookup ran in the first caller's coroutine.
        // When that caller (a viewport prefetch) was cancelled, the comments screen waiting
        // on the same lookup got "no answer" and showed Couldn't load / Retry.
        val chatId = 123L
        val threadChatId = 9999L
        val rootId = 7L
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val threadGate = CompletableDeferred<Unit>()
        val td = FakeTdSender().apply {
            onAnySuspending("GetMessageThread") { _ ->
                threadGate.await()
                TdApi.MessageThreadInfo().apply {
                    this.chatId = threadChatId
                    this.messageThreadId = rootId
                }
            }
            onAny("OpenChat") { _ -> TdApi.Ok() }
            onAny("CloseChat") { _ -> TdApi.Ok() }
            onAny("GetMessageThreadHistory") { _ ->
                TdApi.Messages().apply {
                    messages = arrayOf(
                        message(id = 100L, threadChatId, fromUserId = 11L, topicRoot = rootId),
                        message(id = rootId, threadChatId, fromUserId = 11L, topicRoot = rootId),
                    )
                    totalCount = 2
                }
            }
        }
        val repo = CommentsRepository(td, fakeMapper(td), repoScope, FakeStrings)

        val prefetch = repoScope.launch { repo.prefetchThread(chatId, listOf(rootId)) }
        advanceUntilIdle()
        val collected = mutableListOf<CommentsRepository.ThreadState>()
        val job = repoScope.launch {
            repo.observeThread(chatId, listOf(rootId)).collect { collected += it }
        }
        advanceUntilIdle()

        // The first caller goes away while both wait on the same lookup.
        prefetch.cancel()
        advanceUntilIdle()
        threadGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, td.rpcCount("GetMessageThread"), "one lookup shared by both callers")
        assertFalse(collected.any { it == CommentsRepository.ThreadState.LoadFailed }, "nothing failed")
        val ready = collected.last() as CommentsRepository.ThreadState.Ready
        assertEquals(listOf(100L), ready.rows.map { it.message.id })

        job.cancel()
    }

    @Test
    fun `loadOlder fetches one page per request and stops at the start of the thread`() = runTest {
        val chatId = 123L
        val threadChatId = 9999L
        val rootId = 7L
        val repoScope = TestScope(StandardTestDispatcher(testScheduler))
        val td = FakeTdSender().apply {
            onAny("GetMessageThread") { _ ->
                TdApi.MessageThreadInfo().apply {
                    this.chatId = threadChatId
                    this.messageThreadId = rootId
                }
            }
            onAny("OpenChat") { _ -> TdApi.Ok() }
            onAny("CloseChat") { _ -> TdApi.Ok() }
            // Pages keyed on fromMessageId; offset 0 is inclusive of fromMessageId, as in TDLib.
            onAny("GetMessageThreadHistory") { q ->
                val from = (q as TdApi.GetMessageThreadHistory).fromMessageId
                TdApi.Messages().apply {
                    messages = when (from) {
                        0L -> arrayOf(
                            message(id = 304L, threadChatId, fromUserId = 11L, topicRoot = rootId),
                            message(id = 303L, threadChatId, fromUserId = 11L, topicRoot = rootId),
                        )
                        303L -> arrayOf(
                            message(id = 303L, threadChatId, fromUserId = 11L, topicRoot = rootId),
                            message(id = 302L, threadChatId, fromUserId = 11L, topicRoot = rootId),
                        )
                        // The root mirror closes the thread's older end.
                        302L -> arrayOf(
                            message(id = 302L, threadChatId, fromUserId = 11L, topicRoot = rootId),
                            message(id = 301L, threadChatId, fromUserId = 11L, topicRoot = rootId),
                            message(id = rootId, threadChatId, fromUserId = 11L, topicRoot = rootId),
                        )
                        else -> emptyArray()
                    }
                    totalCount = messages.size
                }
            }
        }
        val repo = CommentsRepository(td, fakeMapper(td), repoScope, FakeStrings)
        val collected = mutableListOf<CommentsRepository.ThreadState>()
        // A bootstrap limit of 2 stands in for the production 200-comment cap.
        val job = repoScope.launch {
            repo.observeThread(chatId, listOf(rootId), limit = 2).collect { collected += it }
        }
        advanceUntilIdle()

        fun lastReady() = collected.last() as CommentsRepository.ThreadState.Ready
        assertEquals(setOf(303L, 304L), lastReady().rows.map { it.message.id }.toSet())
        assertEquals(OlderComments.Available, lastReady().older)
        assertEquals(1, td.rpcCount("GetMessageThreadHistory"), "the bootstrap stops at its limit")

        repo.loadOlder(chatId, listOf(rootId))
        advanceUntilIdle()
        assertEquals(setOf(302L, 303L, 304L), lastReady().rows.map { it.message.id }.toSet())
        assertEquals(OlderComments.Available, lastReady().older)
        assertEquals(2, td.rpcCount("GetMessageThreadHistory"), "one request, one page")

        repo.loadOlder(chatId, listOf(rootId))
        advanceUntilIdle()
        assertEquals(setOf(301L, 302L, 303L, 304L), lastReady().rows.map { it.message.id }.toSet())
        assertEquals(OlderComments.None, lastReady().older, "the root mirror marks the start")

        repo.loadOlder(chatId, listOf(rootId))
        advanceUntilIdle()
        assertEquals(3, td.rpcCount("GetMessageThreadHistory"), "nothing to fetch past the start")

        job.cancel()
    }

    @Test
    fun `a null-reactions interaction update keeps the comment's chips and senders`() = runTest {
        val rows = threadAfterUpdate(TdApi.MessageInteractionInfo().apply { viewCount = 3 })
        val reactions = rows.single().message.reactions
        assertEquals(listOf(2), reactions.items.map { it.count })
        assertEquals(
            listOf(SenderRef.User(21L), SenderRef.User(22L)),
            reactions.items.single().recentSenders.map { it.ref },
        )
    }

    @Test
    fun `an interaction update with new reactions replaces the comment's chips`() = runTest {
        val rows = threadAfterUpdate(
            TdApi.MessageInteractionInfo().apply { reactions = heartReactions(count = 3, senders = longArrayOf(23L)) },
        )
        val item = rows.single().message.reactions.items.single()
        assertEquals(3, item.count)
        assertEquals(listOf(SenderRef.User(23L)), item.recentSenders.map { it.ref })
    }

    @Test
    fun `taking off the last reaction clears the comment's chips`() = runTest {
        // TDLib sends no info object at all once a comment has nothing left to show.
        val rows = threadAfterUpdate(null)
        assertTrue(rows.single().message.reactions.items.isEmpty())
    }

    @Test
    fun `replies to missing parents spend a bounded number of network reads, once`() = runTest {
        val threadChatId = 9999L
        val rootId = 7L
        val testScope = TestScope(StandardTestDispatcher(testScheduler))
        var historyCalls = 0
        val td = FakeTdSender().apply {
            onAny("GetMessageThread") { _ ->
                TdApi.MessageThreadInfo().apply {
                    this.chatId = threadChatId
                    this.messageThreadId = rootId
                }
            }
            onAny("OpenChat") { _ -> TdApi.Ok() }
            onAny("CloseChat") { _ -> TdApi.Ok() }
            onAny("GetMessageLocally") { _ -> TdApi.Error(404, "not local") }
            onAny("GetMessage") { _ -> TdApi.Error(404, "gone") }
            onAny("GetMessageThreadHistory") { _ ->
                historyCalls++
                TdApi.Messages().apply {
                    messages = if (historyCalls > 1) emptyArray() else Array(20) { i ->
                        message(300L - i, threadChatId, fromUserId = 11L, topicRoot = rootId, replyToMessageId = 10L + i)
                    }
                    totalCount = messages.size
                }
            }
        }
        val repo = CommentsRepository(td, fakeMapper(td), testScope, FakeStrings)
        val collected = mutableListOf<CommentsRepository.ThreadState>()
        val job = testScope.launch { repo.observeThread(123L, listOf(rootId)).collect { collected += it } }
        advanceUntilIdle()
        val networked = td.rpcCount("GetMessage")
        assertTrue(networked in 1..PAGE_REPLY_NETWORK_BUDGET, "bootstrap spent $networked network reads")
        val local = td.rpcCount("GetMessageLocally")

        td.emitUpdate(
            TdApi.UpdateMessageInteractionInfo(
                threadChatId,
                300L,
                TdApi.MessageInteractionInfo().apply { reactions = heartReactions(count = 1, senders = longArrayOf(21L)) },
            ),
        )
        advanceUntilIdle()

        val rows = (collected.last() as CommentsRepository.ThreadState.Ready).rows
        assertEquals(1, rows.first { it.message.id == 300L }.message.reactions.items.single().count)
        assertEquals(networked, td.rpcCount("GetMessage"), "a reaction must not go back to the network")
        assertTrue(td.rpcCount("GetMessageLocally") - local <= 1, "only the changed comment is mapped again")
        job.cancel()
    }

    @Test
    fun `an edited comment is shown with its new text`() = runTest {
        val threadChatId = 9999L
        val rootId = 7L
        val testScope = TestScope(StandardTestDispatcher(testScheduler))
        var historyCalls = 0
        val td = FakeTdSender().apply {
            onAny("GetMessageThread") { _ ->
                TdApi.MessageThreadInfo().apply {
                    this.chatId = threadChatId
                    this.messageThreadId = rootId
                }
            }
            onAny("OpenChat") { _ -> TdApi.Ok() }
            onAny("CloseChat") { _ -> TdApi.Ok() }
            onAny("GetMessageThreadHistory") { _ ->
                historyCalls++
                TdApi.Messages().apply {
                    messages = if (historyCalls > 1) emptyArray() else {
                        arrayOf(message(100L, threadChatId, fromUserId = 11L, topicRoot = rootId))
                    }
                    totalCount = messages.size
                }
            }
        }
        val repo = CommentsRepository(td, fakeMapper(td), testScope, FakeStrings)
        val collected = mutableListOf<CommentsRepository.ThreadState>()
        val job = testScope.launch { repo.observeThread(123L, listOf(rootId)).collect { collected += it } }
        advanceUntilIdle()

        val newText = TdApi.MessageText(TdApi.FormattedText("edited", emptyArray()), null, null)
        td.emitUpdate(TdApi.UpdateMessageContent(threadChatId, 100L, newText))
        advanceUntilIdle()

        val content = (collected.last() as CommentsRepository.ThreadState.Ready).rows.single().message.content
        assertTrue("edited" in content.toString(), "the cached row must be dropped on an edit: $content")
        job.cancel()
    }

    /**
     * Bootstrap a thread whose one comment (100) carries a ❤ ×2 from users 21 and 22, apply
     * one `UpdateMessageInteractionInfo` for it, and return the rows of the last emission.
     */
    private suspend fun TestScope.threadAfterUpdate(update: TdApi.MessageInteractionInfo?): List<ThreadRow> {
        val chatId = 123L
        val threadChatId = 9999L
        val rootId = 7L
        val testScope = TestScope(StandardTestDispatcher(testScheduler))
        val comment = message(id = 100L, threadChatId, fromUserId = 11L, topicRoot = rootId).apply {
            interactionInfo = TdApi.MessageInteractionInfo().apply {
                reactions = heartReactions(count = 2, senders = longArrayOf(21L, 22L))
            }
        }
        var historyCalls = 0
        val td = FakeTdSender().apply {
            onNext { _ ->
                TdApi.MessageThreadInfo().apply {
                    this.chatId = threadChatId
                    this.messageThreadId = rootId
                }
            }
            onAny("OpenChat") { _ -> TdApi.Ok() }
            onAny("CloseChat") { _ -> TdApi.Ok() }
            onAny("GetMessageThreadHistory") { _ ->
                historyCalls++
                TdApi.Messages().apply {
                    messages = if (historyCalls == 1) arrayOf(comment) else emptyArray()
                    totalCount = messages.size
                }
            }
        }
        val repo = CommentsRepository(td, fakeMapper(td), testScope, FakeStrings)
        val collected = mutableListOf<CommentsRepository.ThreadState>()
        val job = testScope.launch {
            repo.observeThread(chatId, listOf(rootId)).collect { collected += it }
        }
        advanceUntilIdle()
        val readyBefore = collected.count { it is CommentsRepository.ThreadState.Ready }

        td.emitUpdate(TdApi.UpdateMessageInteractionInfo(threadChatId, 100L, update))
        advanceUntilIdle()

        assertEquals(
            readyBefore + 1,
            collected.count { it is CommentsRepository.ThreadState.Ready },
            "one update, one emission",
        )
        job.cancel()
        return (collected.last() as CommentsRepository.ThreadState.Ready).rows
    }

    private fun heartReactions(count: Int, senders: LongArray) = TdApi.MessageReactions().apply {
        reactions = arrayOf(
            TdApi.MessageReaction().apply {
                type = TdApi.ReactionTypeEmoji("❤")
                totalCount = count
                recentSenderIds = senders.map { TdApi.MessageSenderUser(it) }.toTypedArray()
            },
        )
        paidReactors = emptyArray()
    }

    private fun fakeMapper(td: TdSender): MessageMapper = MessageMapper(td, FakeStrings)

    private fun message(
        id: Long,
        chatId: Long,
        fromUserId: Long,
        topicRoot: Long? = null,
        replyToMessageId: Long? = null,
    ): TdApi.Message {
        // Minimal Message — only the fields the mapper + tree builder touch.
        return TdApi.Message().apply {
            this.id = id
            this.chatId = chatId
            this.senderId = TdApi.MessageSenderUser(fromUserId)
            this.date = 1700000000
            this.content = TdApi.MessageText(TdApi.FormattedText("hi", emptyArray()), null, null)
            if (topicRoot != null) this.topicId = TdApi.MessageTopicThread(topicRoot)
            if (replyToMessageId != null) {
                this.replyTo = TdApi.MessageReplyToMessage().apply {
                    this.chatId = chatId
                    this.messageId = replyToMessageId
                }
            }
        }
    }

    private fun photoMessage(
        id: Long,
        chatId: Long,
        fromUserId: Long,
        topicRoot: Long,
        mediaAlbumId: Long,
        caption: String = "",
    ): TdApi.Message = TdApi.Message().apply {
        this.id = id
        this.chatId = chatId
        this.senderId =
            if (fromUserId == 0L) TdApi.MessageSenderChat(chatId)
            else TdApi.MessageSenderUser(fromUserId)
        this.date = 1700000000
        this.mediaAlbumId = mediaAlbumId
        this.content = TdApi.MessagePhoto().apply {
            photo = TdApi.Photo(false, null, emptyArray())
            this.caption = TdApi.FormattedText(caption, emptyArray())
        }
        this.topicId = TdApi.MessageTopicThread(topicRoot)
    }
}
