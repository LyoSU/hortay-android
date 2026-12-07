package dev.lyo.hortay.data.embed

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.sqrt

class QuantizedVectorTest {

    private fun unitVectors(n: Int, dim: Int, seed: Long = 42): List<FloatArray> {
        val rnd = Random(seed)
        // A shared component makes the cosines spread like a real feed's, not cluster at 0.
        val common = FloatArray(dim) { rnd.nextGaussian().toFloat() }
        return List(n) {
            val mix = rnd.nextFloat()
            SmartSimilarity.unit(FloatArray(dim) { i -> mix * common[i] + rnd.nextGaussian().toFloat() })
        }
    }

    @Test
    fun `round trip keeps every component within half a step`() {
        val v = unitVectors(1, 768).single()
        val q = QuantizedVector.of(v)
        val back = q.toFloatArray()
        val step = q.absMax / 127f
        for (i in v.indices) assertTrue(abs(v[i] - back[i]) <= step / 2 + 1e-7f, "component $i")
        // The largest component comes back exactly.
        val top = v.indices.maxBy { abs(v[it]) }
        assertEquals(v[top], back[top])
    }

    @Test
    fun `zero, empty and non-finite vectors quantise to zeros`() {
        assertArrayEquals(FloatArray(4), QuantizedVector.of(FloatArray(4)).toFloatArray())
        assertEquals(0, QuantizedVector.of(FloatArray(0)).dimension)
        assertArrayEquals(FloatArray(3), QuantizedVector.of(floatArrayOf(1f, Float.NaN, 2f)).toFloatArray())
        assertArrayEquals(FloatArray(2), QuantizedVector.of(floatArrayOf(1f, Float.POSITIVE_INFINITY)).toFloatArray())
        assertEquals(0f, QuantizedVector.of(FloatArray(4)).cosine(QuantizedVector.of(floatArrayOf(1f, 0f, 0f, 0f))))
    }

    @Test
    fun `int8 cosine and dot equal the dequantised float cosine, and stay close to float32`() {
        val vs = unitVectors(300, 768)
        val qs = vs.map { QuantizedVector.of(it) }
        val deq = qs.map { SmartSimilarity.unit(it.toFloatArray()) }
        var worstVsDeq = 0f
        var worstVsFloat = 0f
        for (i in vs.indices) for (j in i + 1 until vs.size) {
            val float = SmartSimilarity.dot(vs[i], vs[j])
            val dequantised = SmartSimilarity.dot(deq[i], deq[j])
            val int8 = qs[i].cosine(qs[j])
            worstVsDeq = maxOf(worstVsDeq, abs(int8 - dequantised), abs(qs[i].dot(qs[j]) - SmartSimilarity.dot(qs[i].toFloatArray(), qs[j].toFloatArray())))
            worstVsFloat = maxOf(worstVsFloat, abs(int8 - float))
        }
        assertTrue(worstVsDeq < 1e-3f, "int8 vs dequantised float: $worstVsDeq")
        assertTrue(worstVsFloat < 5e-3f, "int8 vs float32: $worstVsFloat")
        println("QuantizedVector: worst |int8 − dequantised| = $worstVsDeq, worst |int8 − float32| = $worstVsFloat")
    }

    /**
     * Not a gate: a rough JVM throughput comparison for a 768-dim pair loop (the shape of
     * `StoryClusterer.modelLinks`), printed to the test output.
     */
    @Test
    fun `throughput of float32 dot against int8 dot`() {
        val vs = unitVectors(600, 768, seed = 7)
        val qs = vs.map { QuantizedVector.of(it) }
        fun floatPass(): Float {
            var s = 0f
            for (i in vs.indices) for (j in i + 1 until vs.size) s += SmartSimilarity.dot(vs[i], vs[j])
            return s
        }
        fun int8DotPass(): Float {
            var s = 0f
            for (i in qs.indices) for (j in i + 1 until qs.size) s += qs[i].dot(qs[j])
            return s
        }
        fun int8CosPass(): Float {
            var s = 0f
            for (i in qs.indices) for (j in i + 1 until qs.size) s += qs[i].cosine(qs[j])
            return s
        }
        fun dequantisePass(): Float {
            var s = 0f
            repeat(30) { for (q in qs) s += q.toFloatArray()[0] }
            return s
        }
        val pairs = vs.size * (vs.size - 1) / 2
        fun time(name: String, perOp: Int, block: () -> Float): Double {
            repeat(3) { block() } // warm-up
            var best = Long.MAX_VALUE
            var sink = 0f
            repeat(5) {
                val t0 = System.nanoTime()
                sink += block()
                best = minOf(best, System.nanoTime() - t0)
            }
            val ns = best.toDouble() / perOp
            println("QuantizedVector bench: $name ${"%.1f".format(ns)} ns/op (sink $sink)")
            return ns
        }
        val f = time("float32 dot", pairs) { floatPass() }
        val d = time("int8 dot", pairs) { int8DotPass() }
        val c = time("int8 cosine", pairs) { int8CosPass() }
        time("dequantise 768", qs.size * 30) { dequantisePass() }
        println("QuantizedVector bench: int8 dot / float dot = ${"%.2f".format(d / f)}, int8 cosine / float dot = ${"%.2f".format(c / f)}")
        assertTrue(sqrt(f) > 0)
    }
}
