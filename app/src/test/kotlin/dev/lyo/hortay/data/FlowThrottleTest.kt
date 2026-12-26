package dev.lyo.hortay.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FlowThrottleTest {

    @Test
    fun `the first value is immediate, a burst collapses to its newest, the last one arrives`() = runTest {
        val seen = mutableListOf<Pair<Int, Long>>()
        flow {
            emit(1)
            delay(10)
            emit(2)
            delay(10)
            emit(3)
            delay(1_000)
            emit(4)
        }.throttleLatest(150).collect { seen += it to currentTime }

        assertEquals(listOf(1 to 0L, 3 to 150L, 4 to 1_020L), seen)
    }

    @Test
    fun `a steady burst keeps emitting`() = runTest {
        val values = flow {
            repeat(100) {
                emit(it)
                delay(10)
            }
        }.throttleLatest(150).toList()

        assertEquals(0, values.first())
        assertEquals(99, values.last())
        assertEquals(true, values.size in 6..9)
    }
}
