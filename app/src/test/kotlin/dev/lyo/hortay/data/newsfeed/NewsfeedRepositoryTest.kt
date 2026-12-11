package dev.lyo.hortay.data.newsfeed

import dev.lyo.hortay.data.FakeTdSender
import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.Reactions
import dev.lyo.hortay.data.TimelinePost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NewsfeedRepositoryTest {

    private fun message(chatId: Long, id: Long, albumId: Long = 0L) = TdApi.Message().apply {
        this.chatId = chatId
        this.id = id
        this.mediaAlbumId = albumId
    }

    private fun post(chatId: Long, id: Long, album: List<Long> = emptyList()) = TimelinePost(
        id = id,
        chatId = chatId,
        mediaAlbumId = if (album.isEmpty()) 0L else 7L,
        senderName = "ch",
        senderHandle = null,
        avatarThumb = null,
        avatarFileId = null,
        content = PostContent.Text(FormattedText.plain("body")),
        views = 0,
        date = 0L,
        editDate = 0L,
        forwardOrigin = null,
        authorSignature = null,
        reply = null,
        reactions = Reactions(0, emptyList()),
        commentCount = null,
        albumMessageIds = album,
    )

    private fun single(m: TdApi.Message, rank: Int) = TdApi.NewsfeedItemMessage().apply {
        message = m
        recommendationRank = rank
    }

    private fun album(rank: Int, vararg ms: TdApi.Message) = TdApi.NewsfeedItemMessageAlbum().apply {
        messages = arrayOf(*ms)
        firstRecommendationRank = rank
    }

    /** Answers both newsfeed options; every other request must be stubbed by the test. */
    private fun FakeTdSender.options(available: Boolean, needPremium: Boolean = false) {
        onAny("GetOption") { q ->
            val name = (q as TdApi.GetOption).name
            TdApi.OptionValueBoolean(if (name == NewsfeedRepository.OPTION_AVAILABLE) available else needPremium)
        }
    }

    private fun TestScope.repository(
        td: FakeTdSender,
        premium: Boolean = false,
        seeds: MutableList<Unit> = mutableListOf(),
        map: suspend (List<TdApi.Message>) -> List<TimelinePost> = { ms -> ms.map { post(it.chatId, it.id) } },
    ): NewsfeedRepository {
        val session: CoroutineScope = backgroundScope
        return NewsfeedRepository(
            td = td,
            me = MutableStateFlow(TdApi.User().apply { isPremium = premium }),
            scope = backgroundScope,
            sessionScope = { session },
            mapMessages = map,
            initialSyncDone = MutableStateFlow(true),
            seedChannels = { seeds += Unit },
        )
    }

    @Test
    fun `the gate stays shut while the Premium requirement is still unknown`() = runTest {
        val td = FakeTdSender()
        val premiumAnswer = CompletableDeferred<Unit>()
        td.onAnySuspending("GetOption") { q ->
            if ((q as TdApi.GetOption).name == NewsfeedRepository.OPTION_AVAILABLE) {
                TdApi.OptionValueBoolean(true)
            } else {
                premiumAnswer.await()
                TdApi.OptionValueBoolean(true)
            }
        }
        val seeds = mutableListOf<Unit>()
        val repo = repository(td, premium = false, seeds = seeds)
        runCurrent()

        assertFalse(repo.available.value, "availability alone must not open the gate")
        assertTrue(seeds.isEmpty())

        premiumAnswer.complete(Unit)
        runCurrent()
        assertFalse(repo.available.value)
        assertTrue(seeds.isEmpty())
    }

    @Test
    fun `gate needs the option and Premium when the server asks for it`() {
        assertFalse(newsfeedAvailable(isAvailable = false, needPremium = false, isPremium = true))
        assertFalse(newsfeedAvailable(isAvailable = true, needPremium = true, isPremium = false))
        assertTrue(newsfeedAvailable(isAvailable = true, needPremium = true, isPremium = true))
        assertTrue(newsfeedAvailable(isAvailable = true, needPremium = false, isPremium = false))
    }

    @Test
    fun `availability follows options and Premium`() = runTest {
        val off = FakeTdSender().apply { options(available = false) }
        val offRepo = repository(off, premium = true)
        runCurrent()
        assertFalse(offRepo.available.value)

        val premiumOnly = FakeTdSender().apply { options(available = true, needPremium = true) }
        val nonPremium = repository(premiumOnly, premium = false)
        runCurrent()
        assertFalse(nonPremium.available.value)

        val premiumTd = FakeTdSender().apply { options(available = true, needPremium = true) }
        val premiumRepo = repository(premiumTd, premium = true)
        runCurrent()
        assertTrue(premiumRepo.available.value)

        // A live UpdateOption closes the gate and drops the list back to Idle.
        premiumTd.emitUpdate(TdApi.UpdateOption(NewsfeedRepository.OPTION_AVAILABLE, TdApi.OptionValueBoolean(false)))
        runCurrent()
        assertFalse(premiumRepo.available.value)
        assertEquals(ForYouState.Idle, premiumRepo.forYou.value)
    }

    @Test
    fun `album item becomes one post and the list follows the server rank`() {
        val a = message(1L, 10L)
        val b1 = message(2L, 20L, albumId = 7L)
        val b2 = message(2L, 21L, albumId = 7L)
        val c = message(3L, 30L)
        val items = arrayOf<TdApi.NewsfeedItem>(
            single(a, 1),
            album(2, b1, b2),
            TdApi.NewsfeedItemInterestCategories(),
            single(c, 4),
        )
        assertEquals(listOf(a, b1, b2, c), newsfeedMessages(items))

        // Mapped cards arrive in any order; the album is already merged into one card.
        val mapped = listOf(post(3L, 30L), post(2L, 20L, album = listOf(20L, 21L)), post(1L, 10L))
        val rows = buildForYouItems(items, mapped)

        assertEquals(listOf("post:1/10", "post:2/20", "interests", "post:3/30"), rows.map { it.key })
        assertEquals(listOf(1, 2, 4), rows.filterIsInstance<ForYouItem.Post>().map { it.rank })
    }

    @Test
    fun `not interesting removes the row and puts it back when the server refuses`() = runTest {
        val td = FakeTdSender().apply { options(available = true) }
        td.onAny("GetRecommendedNewsfeed") {
            TdApi.NewsfeedRecommendations(
                1L,
                arrayOf<TdApi.NewsfeedItem>(
                    single(message(1L, 10L), 1),
                    single(message(2L, 20L), 2),
                    single(message(3L, 30L), 3),
                ),
            )
        }
        val gate = CompletableDeferred<Unit>()
        td.onAnySuspending("SetNewsfeedMessageInterest") {
            gate.await()
            TdApi.Error(400, "MESSAGE_ID_INVALID")
        }
        val repo = repository(td)
        runCurrent()
        repo.load(refresh = false)
        runCurrent()
        val loaded = repo.forYou.value as ForYouState.Ready
        assertEquals(listOf("post:1/10", "post:2/20", "post:3/30"), loaded.items.map { it.key })

        repo.setInterest(post(2L, 20L), interesting = false)
        runCurrent()
        assertEquals(
            listOf("post:1/10", "post:3/30"),
            (repo.forYou.value as ForYouState.Ready).items.map { it.key },
        )

        gate.complete(Unit)
        runCurrent()
        assertEquals(
            listOf("post:1/10", "post:2/20", "post:3/30"),
            (repo.forYou.value as ForYouState.Ready).items.map { it.key },
        )

        // A second load(refresh = false) on a Ready list spends nothing.
        repo.load(refresh = false)
        runCurrent()
        assertEquals(1, td.rpcCount("GetRecommendedNewsfeed"))
    }

    @Test
    fun `nothing is sent while the newsfeed is unavailable`() = runTest {
        val td = FakeTdSender().apply { options(available = false) }
        val seeds = mutableListOf<Unit>()
        val repo = repository(td, seeds = seeds)
        runCurrent()

        repo.load(refresh = false)
        repo.load(refresh = true)
        repo.setInterest(post(1L, 10L), interesting = false)
        val found = repo.searchRecommended("news")
        val interests = repo.interestCategories()
        val categoriesSet = repo.setInterestCategories(setOf(1))
        val hidden = repo.setHiddenFromChatLists(1L, hidden = true)
        runCurrent()

        assertTrue(found.isEmpty())
        assertEquals(null, interests)
        assertFalse(categoriesSet)
        assertFalse(hidden)
        assertEquals(ForYouState.Idle, repo.forYou.value)
        assertTrue(seeds.isEmpty(), "the newsfeed-only seed must wait for the gate")
        assertEquals(setOf("GetOption"), td.rpcCounts.keys)
    }
}
