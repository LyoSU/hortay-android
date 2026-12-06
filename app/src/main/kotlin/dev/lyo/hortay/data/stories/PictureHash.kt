package dev.lyo.hortay.data.stories

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/**
 * Turns a post's first picture into a 64-bit perceptual hash for the digest's same-picture
 * evidence ([dev.lyo.hortay.ui.timeline.StoryClusterer.storyGraph]). An interface so the
 * engine's tests feed hashes directly, without Android bitmaps.
 */
internal fun interface PictureHasher {
    /**
     * The hash of [minithumb] (TDLib's inline JPEG preview, ~40 px) for the post [key], or
     * null when it can't be decoded or carries no picture worth comparing (a flat colour
     * field). Implementations may cache by [key].
     */
    fun hash(key: String, minithumb: ByteArray): Long?
}

/** Width of the greyscale grid [dHash] reads: 9 columns give 8 left/right comparisons. */
internal const val DHASH_WIDTH = 9

/** Height of that grid: 8 rows × 8 comparisons = 64 bits. */
internal const val DHASH_HEIGHT = 8

/**
 * Hashes this close to all-zero or all-one bits come from a flat or nearly flat frame — a
 * blank card, a solid backdrop, a blurred-out minithumb. Every such frame hashes alike, so
 * comparing them would "prove" that any two text cards are the same picture.
 */
private const val DHASH_MIN_BITS = 8

/**
 * Difference hash over a [DHASH_WIDTH] × [DHASH_HEIGHT] greyscale grid ([grey], row-major,
 * values 0–255): bit `row * 8 + x` is set when pixel `x` is brighter than pixel `x + 1`.
 * Survives re-encoding, rescaling and small marks, which is what one channel's copy of
 * another channel's photograph goes through. Null for a grid of the wrong size or a flat
 * frame (fewer than [DHASH_MIN_BITS] bits of either value).
 */
internal fun dHash(grey: IntArray): Long? {
    if (grey.size != DHASH_WIDTH * DHASH_HEIGHT) return null
    var hash = 0L
    var bit = 0
    for (row in 0 until DHASH_HEIGHT) {
        val base = row * DHASH_WIDTH
        for (x in 0 until DHASH_WIDTH - 1) {
            if (grey[base + x] > grey[base + x + 1]) hash = hash or (1L shl bit)
            bit++
        }
    }
    val ones = java.lang.Long.bitCount(hash)
    return if (ones < DHASH_MIN_BITS || ones > 64 - DHASH_MIN_BITS) null else hash
}

/** Rec. 601 luma of an ARGB pixel, 0–255. */
internal fun luma(argb: Int): Int {
    val r = (argb shr 16) and 0xFF
    val g = (argb shr 8) and 0xFF
    val b = argb and 0xFF
    return (r * 299 + g * 587 + b * 114) / 1000
}

/**
 * [PictureHasher] over TDLib minithumbnails: decode with [BitmapFactory], scale to 9 × 8
 * with filtering, greyscale, [dHash]. Decoding a 40 px JPEG costs well under a millisecond;
 * the result is still cached per post key (LRU of [capacity]) together with the byte array's
 * identity, so a pass re-hashes only new posts or posts whose picture changed. A null result
 * is cached too, so an undecodable thumbnail isn't retried on every pass.
 *
 * Called from the digest pass only (one thread at a time — the engine's monitor).
 */
internal class MinithumbPictureHasher(private val capacity: Int = 4096) : PictureHasher {

    private class Entry(val bytesHash: Int, val hash: Long?)

    private val cache = object : LinkedHashMap<String, Entry>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > capacity
    }

    override fun hash(key: String, minithumb: ByteArray): Long? {
        val bytesHash = minithumb.contentHashCode()
        cache[key]?.let { if (it.bytesHash == bytesHash) return it.hash }
        val hash = decode(minithumb)
        cache[key] = Entry(bytesHash, hash)
        return hash
    }

    fun clear() {
        cache.clear()
    }

    private fun decode(bytes: ByteArray): Long? {
        val source = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() ?: return null
        return hashAndRecycle(source)
    }
}

/** [dHash] of [source] scaled to the grid; recycles [source]. Null when it can't be read. */
private fun hashAndRecycle(source: Bitmap): Long? =
    try {
        val scaled = Bitmap.createScaledBitmap(source, DHASH_WIDTH, DHASH_HEIGHT, true)
        try {
            val pixels = IntArray(DHASH_WIDTH * DHASH_HEIGHT)
            scaled.getPixels(pixels, 0, DHASH_WIDTH, 0, 0, DHASH_WIDTH, DHASH_HEIGHT)
            dHash(IntArray(pixels.size) { luma(pixels[it]) })
        } finally {
            if (scaled !== source) scaled.recycle()
        }
    } catch (_: RuntimeException) {
        null
    } finally {
        source.recycle()
    }

/** Decoded side of [CachedFilePictureHasher]'s pictures: big enough for a smooth 9 × 8 scale. */
private const val CACHED_PICTURE_MIN_PX = 32

/**
 * Same-picture evidence for posts without a TDLib minithumb — guest mode's `t.me/s/` posts,
 * whose pictures are plain URLs. [fileFor] maps a picture URL to the copy an image loader
 * already holds on disk (Coil's disk cache), or null; this class never fetches anything, so a
 * picture that was never shown is no evidence and the post falls back to its text.
 *
 * The file is decoded subsampled ([CACHED_PICTURE_MIN_PX]), then hashed like a minithumb. The
 * result is cached per post key together with the URL (LRU of [capacity]); a URL not on disk
 * yet is NOT cached, so the picture counts from the first pass after it was loaded.
 *
 * Called from the digest pass only (one thread at a time — the engine's monitor).
 */
internal class CachedFilePictureHasher(
    private val fileFor: (url: String) -> File?,
    private val capacity: Int = 4096,
) {
    private class Entry(val url: String, val hash: Long?)

    private val cache = object : LinkedHashMap<String, Entry>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > capacity
    }

    fun hash(key: String, url: String): Long? {
        cache[key]?.let { if (it.url == url) return it.hash }
        val file = runCatching { fileFor(url) }.getOrNull()?.takeIf { it.isFile } ?: return null
        val hash = decode(file)
        cache[key] = Entry(url, hash)
        return hash
    }

    fun clear() {
        cache.clear()
    }

    private fun decode(file: File): Long? {
        val path = file.absolutePath
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(path, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= CACHED_PICTURE_MIN_PX &&
            bounds.outHeight / (sample * 2) >= CACHED_PICTURE_MIN_PX
        ) {
            sample *= 2
        }
        val source = runCatching {
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull() ?: return null
        return hashAndRecycle(source)
    }
}
