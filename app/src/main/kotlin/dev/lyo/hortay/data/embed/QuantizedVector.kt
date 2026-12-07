package dev.lyo.hortay.data.embed

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A post vector at 8 bits a component: `q = round(x / max|x| × 127)`, one float32 [absMax] per
 * vector, so `x ≈ q × absMax / 127`. How [EmbeddingCache] keeps vectors in memory and
 * [EmbeddingVectorFile] on disk — a quarter of float32 (768 B instead of 3 KB for a 768-dim
 * model).
 *
 * Measured on 1 492 EmbeddingGemma vectors of a real feed (583 940 cross-chat pairs within
 * 12 h): at the model's 0.86 candidate threshold the nominated pair set is the float32 one at
 * Jaccard 0.99, with the same recall and precision against the labelled pairs (float16: 1.00).
 * Cheaper encodings changed what the model nominates and were rejected: Matryoshka truncation to
 * 256 / 128 dimensions Jaccard 0.81 / 0.72, sign bits (binary) 0.65.
 *
 * The cache hands out [toFloatArray] copies, so consumers keep working on `FloatArray`. [dot]
 * and [cosine] work on the integers directly, for a caller that keeps the vectors quantised.
 */
internal class QuantizedVector(val values: ByteArray, val absMax: Float) {

    val dimension: Int get() = values.size

    /** The dequantised vector; a component at ±[absMax] comes back exactly. */
    fun toFloatArray(): FloatArray {
        val out = FloatArray(values.size)
        for (i in values.indices) out[i] = values[i] * absMax / LEVELS
        return out
    }

    /** Dot product of the dequantised vectors (their cosine when both were unit); 0 for mismatched sizes. */
    fun dot(other: QuantizedVector): Float {
        if (other.values.size != values.size) return 0f
        return intDot(values, other.values) * (absMax / LEVELS) * (other.absMax / LEVELS)
    }

    /** Cosine of the dequantised vectors (the scales cancel out); 0 for mismatched or zero vectors. */
    fun cosine(other: QuantizedVector): Float {
        val a = values
        val b = other.values
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0
        var na = 0
        var nb = 0
        for (i in a.indices) {
            val x = a[i].toInt()
            val y = b[i].toInt()
            dot += x * y
            na += x * x
            nb += y * y
        }
        if (na == 0 || nb == 0) return 0f
        return (dot / sqrt(na.toDouble() * nb.toDouble())).toFloat()
    }

    companion object {
        private const val LEVELS = 127f

        /** [v] quantised; a vector with a non-finite or zero component maximum becomes all zeros. */
        fun of(v: FloatArray): QuantizedVector {
            var max = 0f
            for (x in v) max = maxOf(max, abs(x))
            val q = ByteArray(v.size)
            if (max == 0f || !max.isFinite()) return QuantizedVector(q, 0f)
            val k = LEVELS / max
            for (i in v.indices) q[i] = (v[i] * k).roundToInt().coerceIn(-LEVELS.toInt(), LEVELS.toInt()).toByte()
            return QuantizedVector(q, max)
        }

        // 768 × 127² ≈ 12.4 M: no Int overflow below ~130 000 dimensions.
        private fun intDot(a: ByteArray, b: ByteArray): Int {
            var sum = 0
            for (i in a.indices) sum += a[i] * b[i]
            return sum
        }
    }
}
