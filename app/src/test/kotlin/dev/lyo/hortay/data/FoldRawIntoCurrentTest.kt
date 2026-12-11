package dev.lyo.hortay.data

import dev.lyo.hortay.data.posts.foldRawIntoCurrent
import dev.lyo.hortay.data.posts.newlyAddedMemberIds
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Locks the album-aware merge contract used by full-feed refresh, channel deep
 * load, and pagination. The two failure modes these tests cover are the cause
 * of the "5-photo album becomes 1-photo card after restart" bug:
 *
 *  1. A refresh's GetChatHistory window can clip an album down to fewer
 *     members than we already have merged. The naive merge dropped the merged
 *     anchor and let mergeAlbumMembers re-collapse the partial batch into a
 *     single-member card; a later snapshot save then persisted only one id and
 *     subsequent cold starts couldn't re-discover the lost siblings.
 *
 *  2. Pagination ("loadOlder", "loadChannelHistory") used to dedupe by
 *     (chatId, id) on the existing entry only — but a merged anchor's `id` is
 *     just the oldest member, so the other 4 members of a 5-photo album would
 *     slip past the dedup and PostFilterStrategy would re-merge anchor + 4
 *     fragments into a 9-item double-rendered card.
 */
class FoldRawIntoCurrentTest {

    @Test
    fun `partial raw batch preserves an already-merged album`() {
        val chatId = -1001L
        val albumId = 42L
        val merged = mergedAlbum(chatId, albumId, ids = listOf(10L, 11L, 12L, 13L, 14L))

        // Simulate a refresh that returns only 1 of the 5 album members
        // (older siblings clipped past GetChatHistory(30)'s window edge,
        // AlbumCoalescer.coalesce' surround fetch came up short).
        val partialRaw = listOf(rawAlbumMember(chatId, albumId, id = 14L))

        val result = foldRawIntoCurrent(persistentListOf(merged), partialRaw)

        assertEquals(1, result.size)
        val survivor = result.single()
        assertEquals(merged.id, survivor.id)
        val items = (survivor.content as PostContent.PhotoAlbum).items
        assertEquals(5, items.size, "merged 5-photo album must not downgrade to 1 photo")
        assertEquals(listOf(10L, 11L, 12L, 13L, 14L), survivor.albumMessageIds)
    }

    @Test
    fun `complete raw batch replaces the merged anchor without duplicating items`() {
        val chatId = -1001L
        val albumId = 42L
        val merged = mergedAlbum(chatId, albumId, ids = listOf(10L, 11L, 12L, 13L, 14L))

        // Refresh sees the whole album. We must drop the existing merged anchor
        // AND avoid stacking it on top of the raw siblings — otherwise the
        // PostFilterStrategy.mergeAlbumMembers flatMap would return 5 (anchor
        // items) + 5 (raw, each PhotoAlbum-with-1-item) = 10 items.
        val raw = (10L..14L).map { rawAlbumMember(chatId, albumId, id = it) }

        val result = foldRawIntoCurrent(persistentListOf(merged), raw)

        assertEquals(1, result.size)
        val items = (result.single().content as PostContent.PhotoAlbum).items
        assertEquals(5, items.size, "complete raw batch must not duplicate items")
    }

    @Test
    fun `pagination append does not stack album members on top of merged anchor`() {
        // Reproduces the loadOlder / loadChannelHistory bug: current has the
        // merged 5-photo anchor; raw has all 5 members again (TDLib often
        // re-includes the anchor in a paginated response); the seen-set used to
        // only carry the anchor id, letting M2..M5 through and producing a
        // 5+4=9-item double-rendered card.
        val chatId = -1001L
        val albumId = 42L
        val merged = mergedAlbum(chatId, albumId, ids = listOf(10L, 11L, 12L, 13L, 14L))
        val raw = (10L..14L).map { rawAlbumMember(chatId, albumId, id = it) }

        val result = foldRawIntoCurrent(persistentListOf(merged), raw)

        val items = (result.single().content as PostContent.PhotoAlbum).items
        assertEquals(5, items.size, "must not re-stack raw album members onto the merged anchor")
    }

    @Test
    fun `non-album standalone post replaces an older copy in current`() {
        // Sanity: non-album posts go through the same fold, and a fresh raw
        // copy should still take precedence over a stale `current` entry.
        val chatId = -1001L
        val stale = textPost(chatId, id = 99L, views = 10)
        val fresh = textPost(chatId, id = 99L, views = 999)

        val result = foldRawIntoCurrent(persistentListOf(stale), listOf(fresh))

        assertEquals(1, result.size)
        assertEquals(999, result.single().views)
    }

    @Test
    fun `stale history page does not roll back a live edit but keeps its fresher counters`() {
        // The page was mapped before UpdateMessageEdited / UpdateMessageContent landed and
        // published after: old text, older editDate, yet newer views.
        val chatId = -1001L
        val edited = textPost(chatId, id = 99L, views = 10)
            .copy(content = PostContent.Text(FormattedText.plain("edited")), editDate = 2_000L)
        val stalePage = textPost(chatId, id = 99L, views = 500)
            .copy(content = PostContent.Text(FormattedText.plain("original")), editDate = 1_000L)

        val result = foldRawIntoCurrent(persistentListOf(edited), listOf(stalePage))

        val post = result.single()
        assertEquals(PostContent.Text(FormattedText.plain("edited")), post.content)
        assertEquals(2_000L, post.editDate)
        assertEquals(500, post.views, "counters still flow from the fresher page")
    }

    @Test
    fun `never-edited stale page does not roll back a live edit`() {
        val chatId = -1001L
        val edited = textPost(chatId, id = 99L, views = 0)
            .copy(content = PostContent.Text(FormattedText.plain("edited")), editDate = 2_000L)
        val stalePage = textPost(chatId, id = 99L, views = 0)

        val result = foldRawIntoCurrent(persistentListOf(edited), listOf(stalePage))

        assertEquals(PostContent.Text(FormattedText.plain("edited")), result.single().content)
    }

    @Test
    fun `newer edit in raw replaces the feed copy`() {
        val chatId = -1001L
        val old = textPost(chatId, id = 99L, views = 0)
            .copy(content = PostContent.Text(FormattedText.plain("first edit")), editDate = 1_000L)
        val fresh = textPost(chatId, id = 99L, views = 0)
            .copy(content = PostContent.Text(FormattedText.plain("second edit")), editDate = 2_000L)

        val result = foldRawIntoCurrent(persistentListOf(old), listOf(fresh))

        val post = result.single()
        assertEquals(PostContent.Text(FormattedText.plain("second edit")), post.content)
        assertEquals(2_000L, post.editDate)
    }

    @Test
    fun `album members are not judged by editDate`() {
        // A merged card's editDate is not comparable with a raw member's; the complete
        // raw batch must still replace the card without stacking items.
        val chatId = -1001L
        val albumId = 42L
        val merged = mergedAlbum(chatId, albumId, ids = listOf(10L, 11L, 12L)).copy(editDate = 5_000L)
        val raw = (10L..12L).map { rawAlbumMember(chatId, albumId, id = it) }

        val result = foldRawIntoCurrent(persistentListOf(merged), raw)

        assertEquals(3, (result.single().content as PostContent.PhotoAlbum).items.size)
    }

    @Test
    fun `new album not previously merged passes through normally`() {
        // No `current` entry → no knownAlbumSize → not flagged as partial.
        // Standard PostFilterStrategy merge takes over.
        val chatId = -1001L
        val albumId = 7L
        val raw = (1L..3L).map { rawAlbumMember(chatId, albumId, id = it) }

        val result = foldRawIntoCurrent(persistentListOf(), raw)

        assertEquals(1, result.size)
        val merged = result.single()
        val items = (merged.content as PostContent.PhotoAlbum).items
        assertEquals(3, items.size)
        assertEquals(listOf(1L, 2L, 3L), merged.albumMessageIds)
    }

    @Test
    fun `unrelated current entries are preserved across the fold`() {
        val chatId = -1001L
        val unrelated = textPost(chatId, id = 50L, views = 5)
        val albumId = 42L
        val merged = mergedAlbum(chatId, albumId, ids = listOf(10L, 11L, 12L))
        val current = persistentListOf(unrelated, merged)
        val partialRaw = listOf(rawAlbumMember(chatId, albumId, id = 12L))

        val result = foldRawIntoCurrent(current, partialRaw)

        assertTrue(result.any { it.id == 50L }, "unrelated post must survive the fold")
        val mergedSurvivor = result.firstOrNull { it.id == merged.id }
        assertNotNull(mergedSurvivor)
        val items = (mergedSurvivor!!.content as PostContent.PhotoAlbum).items
        assertEquals(3, items.size)
    }

    @Test
    fun `snapshot restore with a merged live card does not duplicate album items`() {
        // mergeSnapshotIntoFeed folds the LIVE feed in as raw: raw holds an already
        // merged card, current holds the snapshot's unmerged per-message members.
        // Keying fresh ids on the anchor alone kept M2..M5 and produced 5 + 4 = 9 items.
        val chatId = -1001L
        val albumId = 42L
        val ids = listOf(10L, 11L, 12L, 13L, 14L)
        val snapshotMembers = ids.map { rawAlbumMember(chatId, albumId, id = it) }.toPersistentList()
        val liveMerged = mergedAlbum(chatId, albumId, ids = ids)

        val result = foldRawIntoCurrent(current = snapshotMembers, raw = listOf(liveMerged))

        assertEquals(1, result.size)
        val card = result.single()
        val items = (card.content as PostContent.PhotoAlbum).items
        assertEquals(5, items.size, "merged live card + snapshot members must stay 5 photos")
        assertEquals(ids.map { it.toInt() }, items.map { (it as AlbumItem.Photo).media.fileId })
        assertEquals(ids, card.albumMessageIds)
    }

    @Test
    fun `snapshot restore over a merged snapshot card keeps the complete live card`() {
        // A merged raw card counts as albumMessageIds.size members for the partial
        // guard, so a complete live card is not mistaken for a 1-member fragment.
        val chatId = -1001L
        val albumId = 42L
        val ids = listOf(10L, 11L, 12L, 13L, 14L)
        val snapshotMerged = mergedAlbum(chatId, albumId, ids = ids).copy(views = 1)
        val liveMerged = mergedAlbum(chatId, albumId, ids = ids).copy(views = 500)

        val result = foldRawIntoCurrent(persistentListOf(snapshotMerged), listOf(liveMerged))

        val card = result.single()
        assertEquals(500, card.views, "the fresher live card must win")
        assertEquals(5, (card.content as PostContent.PhotoAlbum).items.size)
    }

    @Test
    fun `snapshot restore completes a degraded live stub from snapshot members`() {
        // Cold start: the live feed holds only chat.lastMessage (one album member,
        // albumMessageIds empty); the snapshot carries every member.
        val chatId = -1001L
        val albumId = 42L
        val ids = listOf(10L, 11L, 12L, 13L, 14L)
        val snapshotMembers = ids.map { rawAlbumMember(chatId, albumId, id = it) }.toPersistentList()
        val liveStub = rawAlbumMember(chatId, albumId, id = 14L)

        val result = foldRawIntoCurrent(current = snapshotMembers, raw = listOf(liveStub))

        assertEquals(1, result.size)
        val card = result.single()
        assertEquals(5, (card.content as PostContent.PhotoAlbum).items.size)
        assertEquals(ids, card.albumMessageIds)
    }

    @Test
    fun `snapshot restore completes a degraded live stub carrying its own id`() {
        val chatId = -1001L
        val albumId = 42L
        val ids = listOf(10L, 11L, 12L, 13L, 14L)
        val snapshotMembers = ids.map { rawAlbumMember(chatId, albumId, id = it) }.toPersistentList()
        val liveStub = rawAlbumMember(chatId, albumId, id = 10L).copy(albumMessageIds = listOf(10L))

        val result = foldRawIntoCurrent(current = snapshotMembers, raw = listOf(liveStub))

        val card = result.single()
        assertEquals(5, (card.content as PostContent.PhotoAlbum).items.size)
        assertEquals(ids, card.albumMessageIds)
    }

    @Test
    fun `newly added member ids expand a new album card`() {
        val chatId = -1001L
        val before = persistentListOf(textPost(chatId, id = 5L, views = 0))
        val raw = (10L..12L).map { rawAlbumMember(chatId, 42L, id = it) }

        val after = foldRawIntoCurrent(before, raw)

        assertEquals(setOf(10L, 11L, 12L), newlyAddedMemberIds(before, after, chatId))
    }

    @Test
    fun `newly added member ids cover siblings a degraded card gains`() {
        val chatId = -1001L
        val albumId = 42L
        val stub = rawAlbumMember(chatId, albumId, id = 10L)
        val before = persistentListOf(stub)
        val raw = (10L..14L).map { rawAlbumMember(chatId, albumId, id = it) }

        val after = foldRawIntoCurrent(before, raw)

        assertEquals(setOf(11L, 12L, 13L, 14L), newlyAddedMemberIds(before, after, chatId))
    }

    @Test
    fun `newly added member ids ignore re-ingested posts and other chats`() {
        val chatId = -1001L
        val merged = mergedAlbum(chatId, 42L, ids = listOf(10L, 11L, 12L))
        val other = textPost(-2002L, id = 99L, views = 0)
        val before = persistentListOf(merged)
        val after = foldRawIntoCurrent(before, (10L..12L).map { rawAlbumMember(chatId, 42L, id = it) }) + other

        assertEquals(emptySet<Long>(), newlyAddedMemberIds(before, after, chatId))
    }

    private fun mergedAlbum(chatId: Long, albumId: Long, ids: List<Long>): TimelinePost {
        val items = ids.map { id -> AlbumItem.Photo(TdMedia(fileId = id.toInt(), width = 1, height = 1)) }
        return basePost(
            id = ids.first(),
            chatId = chatId,
            mediaAlbumId = albumId,
            content = PostContent.PhotoAlbum(items = items, caption = FormattedText.Empty),
            albumMessageIds = ids,
        )
    }

    private fun rawAlbumMember(chatId: Long, albumId: Long, id: Long): TimelinePost = basePost(
        id = id,
        chatId = chatId,
        mediaAlbumId = albumId,
        content = PostContent.PhotoAlbum(
            items = listOf(AlbumItem.Photo(TdMedia(fileId = id.toInt(), width = 1, height = 1))),
            caption = FormattedText.Empty,
        ),
        albumMessageIds = emptyList(),
    )

    private fun textPost(chatId: Long, id: Long, views: Int): TimelinePost = basePost(
        id = id,
        chatId = chatId,
        mediaAlbumId = 0L,
        content = PostContent.Text(FormattedText.plain("post-$id")),
        albumMessageIds = emptyList(),
        views = views,
    )

    private fun basePost(
        id: Long,
        chatId: Long,
        mediaAlbumId: Long,
        content: PostContent,
        albumMessageIds: List<Long>,
        views: Int = 0,
    ): TimelinePost = TimelinePost(
        id = id,
        chatId = chatId,
        mediaAlbumId = mediaAlbumId,
        senderName = "Channel",
        senderHandle = null,
        avatarThumb = null,
        avatarFileId = null,
        content = content,
        views = views,
        // Seed dates so PostFilterStrategy's stable sort doesn't reorder
        // album members across runs — the lowest id wins as the anchor.
        date = id,
        editDate = 0L,
        forwardOrigin = null,
        authorSignature = null,
        reply = null,
        reactions = Reactions(0, emptyList()),
        commentCount = null,
        albumMessageIds = albumMessageIds,
        parentId = null,
    )
}
