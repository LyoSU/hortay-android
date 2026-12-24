package dev.lyo.hortay.ui.main

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.mutableFloatStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BarSettleTest {

    /** 16 ms frames on the test's virtual time. */
    private class VirtualFrameClock(private val test: TestScope) : MonotonicFrameClock {
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            delay(FRAME_MS)
            return onFrame(test.testScheduler.currentTime * 1_000_000)
        }
    }

    private fun TestScope.frameScope() = CoroutineScope(backgroundScope.coroutineContext + VirtualFrameClock(this))

    private val linear = tween<Float>(durationMillis = 300, easing = LinearEasing)

    @Test
    fun `reveal slides a hidden bar fully back in`() = runTest {
        val offset = mutableFloatStateOf(-HIDDEN)
        BarSettle(frameScope(), offset, linear).to(0f)
        testScheduler.advanceTimeBy(150)
        assertTrue(offset.floatValue > -HIDDEN && offset.floatValue < 0f)
        testScheduler.advanceTimeBy(400)
        assertEquals(0f, offset.floatValue)
    }

    @Test
    fun `a grab stops the slide where it is`() = runTest {
        val offset = mutableFloatStateOf(-HIDDEN)
        val settle = BarSettle(frameScope(), offset, linear)
        settle.to(0f)
        testScheduler.advanceTimeBy(150)
        settle.cancel()
        val grabbedAt = offset.floatValue
        testScheduler.advanceTimeBy(400)
        assertEquals(grabbedAt, offset.floatValue)
    }

    @Test
    fun `a new target replaces the slide in flight`() = runTest {
        val offset = mutableFloatStateOf(-HIDDEN)
        val settle = BarSettle(frameScope(), offset, linear)
        settle.to(0f)
        testScheduler.advanceTimeBy(150)
        settle.to(-HIDDEN)
        testScheduler.advanceTimeBy(400)
        assertEquals(-HIDDEN, offset.floatValue)
    }

    @Test
    fun `settling where the bar already rests starts nothing`() = runTest {
        val offset = mutableFloatStateOf(0f)
        BarSettle(frameScope(), offset, linear).to(0f)
        offset.floatValue = -HIDDEN
        testScheduler.advanceTimeBy(400)
        assertEquals(-HIDDEN, offset.floatValue)
    }

    private companion object {
        const val HIDDEN = 112f
        const val FRAME_MS = 16L
    }
}
