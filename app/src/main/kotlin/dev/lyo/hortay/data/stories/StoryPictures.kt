package dev.lyo.hortay.data.stories

import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.hasSpoiler
import dev.lyo.hortay.data.isSecret
import dev.lyo.hortay.ui.timeline.feedRowMedia
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

/**
 * Two pictures whose [dHash]es differ in at most this many of 64 bits are one picture for the
 * story screen's photo strip. Looser than the clustering evidence
 * ([dev.lyo.hortay.ui.timeline.STORY_PICTURE_MAX_HAMMING], 6), which must never glue two
 * stories together: here a miss only hides a near-twin from a gallery whose posts already
 * share the story. On synthetic photographs hashed through a 40 px minithumb
 * (`StoryPicturesTest`) a re-encoded, rescaled or corner-watermarked copy lands 0–2 bits from
 * its original and a copy cropped by 3 % a side 0–10; two unrelated photographs average 32
 * bits, none closer than 14. A heavier crop (5 % a side: 5–15 bits) falls outside — dHash
 * reads the frame's layout, and past that the picture is a different frame.
 */
internal const val STORY_PICTURE_DUPLICATE_HAMMING = 10

/**
 * Every picture [p] shows that the story screen may put on its strip, in post order: each
 * member of a photo / video album, else the single picture [feedRowMedia] gives (a video's
 * poster, a GIF, a round video's frame, a link preview's image). Spoiler and self-destructing
 * media are left out — their preview is never drawn.
 */
internal fun storyPicturesOf(p: TimelinePost): List<TdMedia> = when (val c = p.publishedContent) {
    is PostContent.PhotoAlbum -> c.items.filterNot { it.hasSpoiler || it.isSecret }.map { it.media }
    else -> feedRowMedia(c)?.takeUnless { it.hidden }?.let { listOf(it.media) }.orEmpty()
}

/**
 * [media] with each picture once, in first-seen order (the first reporter's slot). Two items
 * are one picture when they are the same file ([TdMedia.equals]: file id / URL) or their
 * [hashOf] hashes are within [STORY_PICTURE_DUPLICATE_HAMMING] bits of any copy already in
 * the slot. A slot shows its copy with the most pixels, so a channel's full-size original
 * beats an earlier re-post's shrunken one. A picture without a hash (no minithumb, a guest
 * picture not on disk yet) only folds by identity.
 */
internal fun distinctStoryPictures(media: List<TdMedia>, hashOf: (TdMedia) -> Long?): List<TdMedia> {
    class Slot(var best: TdMedia, val members: MutableList<TdMedia>, val hashes: MutableList<Long>)
    val slots = ArrayList<Slot>()
    for (m in media) {
        val hash = hashOf(m)
        val slot = slots.firstOrNull { s ->
            m in s.members ||
                hash != null && s.hashes.any { java.lang.Long.bitCount(it xor hash) <= STORY_PICTURE_DUPLICATE_HAMMING }
        }
        if (slot == null) {
            slots += Slot(m, mutableListOf(m), listOfNotNull(hash).toMutableList())
        } else {
            slot.members += m
            hash?.let { slot.hashes += it }
            if (m.width.toLong() * m.height > slot.best.width.toLong() * slot.best.height) slot.best = m
        }
    }
    return slots.map { it.best }
}

/**
 * The story screen's photo strip for a story's [posts] (oldest first): [storyPicturesOf]
 * every post, then [distinctStoryPictures], so a photograph several channels posted —
 * re-compressed, resized, cropped a little or watermarked — shows once.
 *
 * Offline only, like the rest of the digest: hashes come from the TDLib minithumbnail
 * ([hasher]) or, for guest-mode URL pictures, from a copy already in the image loader's disk
 * cache ([urlHasher]); nothing is downloaded. Both hashers cache, so a pass re-hashes only new
 * pictures; their keys carry a `pic:` prefix that keeps them apart from the per-post keys the
 * same hashers hold for same-picture evidence.
 *
 * Runs inside the digest pass ([StoryEngine.compute]) — off the main thread, one pass at a time.
 */
internal class StoryPictureDeduper(
    private val hasher: PictureHasher,
    private val urlHasher: CachedFilePictureHasher?,
) {
    fun pictures(posts: List<TimelinePost>): ImmutableList<TdMedia> =
        distinctStoryPictures(posts.flatMap(::storyPicturesOf), ::hash).toImmutableList()

    /**
     * Whether [a] and [b] show the same pictures in the same order — each pair the same file
     * or within [STORY_PICTURE_DUPLICATE_HAMMING] bits — for [storySameChatCopies]. Two posts
     * without a picture match; a picture against none, or a picture without a hash against a
     * different file, doesn't.
     */
    fun samePictures(a: TimelinePost, b: TimelinePost): Boolean {
        val pa = storyPicturesOf(a)
        val pb = storyPicturesOf(b)
        if (pa.size != pb.size) return false
        return pa.indices.all { i ->
            pa[i] == pb[i] || run {
                val ha = hash(pa[i])
                val hb = hash(pb[i])
                ha != null && hb != null && java.lang.Long.bitCount(ha xor hb) <= STORY_PICTURE_DUPLICATE_HAMMING
            }
        }
    }

    private fun hash(m: TdMedia): Long? {
        val bytes = m.minithumbBytes
        val url = m.remoteUrl
        return when {
            bytes != null -> hasher.hash("pic:" + (m.fileId ?: url ?: bytes.contentHashCode()), bytes)
            urlHasher != null && !url.isNullOrBlank() -> urlHasher.hash("pic:$url", url)
            else -> null
        }
    }
}
