package dev.lyo.hortay.data.stories

import dev.lyo.hortay.data.TdMedia
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class StoryPicturesTest {

    /** A greyscale "photograph": a few smooth blobs and gradients over [w] × [h], from [seed]. */
    private fun photo(seed: Int, w: Int = 160, h: Int = 120): Array<DoubleArray> {
        val r = Random(seed)
        val waves = List(6) { DoubleArray(5) { r.nextDouble() } }
        return Array(h) { y ->
            DoubleArray(w) { x ->
                var v = 128.0
                for (k in waves) {
                    val fx = 0.5 + k[0] * 3.5
                    val fy = 0.5 + k[1] * 3.5
                    v += 30 * k[2] * sin(2 * PI * (fx * x / w + fy * y / h + k[3])) + 10 * (k[4] - 0.5)
                }
                v.coerceIn(0.0, 255.0)
            }
        }
    }

    /** Area-averaged scale to [dw] × [dh] — what a filtered bitmap scale does. */
    private fun scale(img: Array<DoubleArray>, dw: Int, dh: Int): Array<DoubleArray> {
        val h = img.size
        val w = img[0].size
        return Array(dh) { ty ->
            DoubleArray(dw) { tx ->
                val x0 = tx * w / dw
                val x1 = maxOf(x0 + 1, (tx + 1) * w / dw)
                val y0 = ty * h / dh
                val y1 = maxOf(y0 + 1, (ty + 1) * h / dh)
                var sum = 0.0
                for (y in y0 until y1) for (x in x0 until x1) sum += img[y][x]
                sum / ((x1 - x0) * (y1 - y0))
            }
        }
    }

    private fun hashOf(img: Array<DoubleArray>): Long {
        // The minithumb TDLib ships is ~40 px wide; hash it the way MinithumbPictureHasher does.
        val thumb = scale(img, 40, 30)
        val grid = scale(thumb, DHASH_WIDTH, DHASH_HEIGHT)
        return requireNotNull(dHash(IntArray(DHASH_WIDTH * DHASH_HEIGHT) { grid[it / DHASH_WIDTH][it % DHASH_WIDTH].roundToInt() }))
    }

    private fun noisy(img: Array<DoubleArray>, seed: Int, amp: Double): Array<DoubleArray> {
        val r = Random(seed)
        return Array(img.size) { y -> DoubleArray(img[0].size) { x -> (img[y][x] + (r.nextDouble() * 2 - 1) * amp).coerceIn(0.0, 255.0) } }
    }

    /** JPEG-ish re-encode: 8 × 8 block quantisation plus noise. */
    private fun recompressed(img: Array<DoubleArray>): Array<DoubleArray> {
        val q = Array(img.size) { y -> DoubleArray(img[0].size) { x -> (img[y][x] / 12).roundToInt() * 12.0 } }
        return noisy(q, seed = 7, amp = 6.0)
    }

    private fun cropped(img: Array<DoubleArray>, fraction: Double): Array<DoubleArray> {
        val h = img.size
        val w = img[0].size
        val dx = (w * fraction).toInt()
        val dy = (h * fraction).toInt()
        return Array(h - 2 * dy) { y -> DoubleArray(w - 2 * dx) { x -> img[y + dy][x + dx] } }
    }

    private fun watermarked(img: Array<DoubleArray>): Array<DoubleArray> {
        val h = img.size
        val w = img[0].size
        return Array(h) { y ->
            DoubleArray(w) { x -> if (x > w * 0.8 && y > h * 0.88) 255.0 else img[y][x] }
        }
    }

    private fun distance(a: Long, b: Long) = java.lang.Long.bitCount(a xor b)

    @Test
    fun `copies of one photograph fall within the duplicate threshold`() {
        for (seed in 1..20) {
            val original = photo(seed)
            val base = hashOf(original)
            val copies = mapOf(
                "identical" to original,
                "recompressed" to recompressed(original),
                "resized" to scale(original, 80, 60),
                "cropped" to cropped(original, 0.03),
                "watermarked" to watermarked(original),
            )
            for ((name, copy) in copies) {
                val d = distance(base, hashOf(copy))
                assertTrue(d <= STORY_PICTURE_DUPLICATE_HAMMING, "seed $seed $name: $d bits")
            }
        }
    }

    @Test
    fun `different photographs stay apart`() {
        val hashes = (1..40).map { hashOf(photo(it * 101)) }
        for (i in hashes.indices) for (j in i + 1 until hashes.size) {
            val d = distance(hashes[i], hashes[j])
            assertTrue(d > STORY_PICTURE_DUPLICATE_HAMMING, "photos $i / $j: $d bits")
        }
    }

    private fun media(id: Int, w: Int = 800, h: Int = 600) = TdMedia(fileId = id, width = w, height = h)

    @Test
    fun `duplicates fold into the first slot and keep the largest copy`() {
        val a = photo(1)
        val b = photo(2)
        val hashes = mapOf(
            1 to hashOf(a),
            2 to hashOf(recompressed(a)),
            3 to hashOf(b),
            4 to hashOf(cropped(a, 0.03)),
            5 to hashOf(watermarked(b)),
        )
        val list = listOf(media(1, 640, 480), media(2, 1280, 960), media(3), media(4, 320, 240), media(5, 400, 300))
        val out = distinctStoryPictures(list) { hashes[it.fileId] }
        assertEquals(listOf(2, 3), out.map { it.fileId })
    }

    @Test
    fun `pictures without a hash fold only by identity`() {
        val list = listOf(media(1), media(2), media(1))
        assertEquals(listOf(1, 2), distinctStoryPictures(list) { null }.map { it.fileId })
    }
}
