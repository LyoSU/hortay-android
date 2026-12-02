package dev.lyo.hortay.data.proxy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Locks the rotation policy for the failover watchdog: pick the first untried proxy in pool
 * order, and only signal [FailoverAction.RetryCycle] (never a silent direct fallback) once every
 * proxy has failed this cycle.
 */
class ProxyFailoverTest {

    @Test
    fun `picks first untried proxy in order`() {
        val action = decideFailover(orderedProxyIds = listOf(1, 2, 3), failedIds = setOf(1))
        assertEquals(FailoverAction.SwitchTo(2), action)
    }

    @Test
    fun `skips already-failed proxies`() {
        val action = decideFailover(orderedProxyIds = listOf(1, 2, 3), failedIds = setOf(1, 2))
        assertEquals(FailoverAction.SwitchTo(3), action)
    }

    @Test
    fun `exhausted pool retries the cycle rather than going direct`() {
        val action = decideFailover(orderedProxyIds = listOf(1, 2, 3), failedIds = setOf(1, 2, 3))
        assertEquals(FailoverAction.RetryCycle, action)
    }

    @Test
    fun `empty pool retries the cycle`() {
        assertEquals(FailoverAction.RetryCycle, decideFailover(emptyList(), emptySet()))
    }

    @Test
    fun `first run with nothing failed picks the head of the pool`() {
        assertEquals(FailoverAction.SwitchTo(7), decideFailover(listOf(7, 8), emptySet()))
    }

    @Test
    fun `a stalled web-carrying proxy prefers the next one that still carries web traffic`() {
        // 1 = SOCKS5 (stalled), 2 = MTProto, 3 = HTTP CONNECT.
        val action = decideFailover(listOf(1, 2, 3), setOf(1), webCapableIds = setOf(1, 3), webExpected = true)
        assertEquals(FailoverAction.SwitchTo(3), action)
    }

    @Test
    fun `only non-web proxies left - switch but hold web traffic, never go direct`() {
        val action = decideFailover(listOf(1, 2), setOf(1), webCapableIds = setOf(1), webExpected = true)
        assertEquals(FailoverAction.SwitchTo(2, holdWebTraffic = true), action)
    }

    @Test
    fun `without web traffic on the pool the rotation stays in plain pool order`() {
        val action = decideFailover(listOf(1, 2, 3), setOf(1), webCapableIds = setOf(3), webExpected = false)
        assertEquals(FailoverAction.SwitchTo(2), action)
    }

    @Test
    fun `an exhausted pool still retries the cycle when web traffic is expected`() {
        val action = decideFailover(listOf(1, 2), setOf(1, 2), webCapableIds = setOf(1), webExpected = true)
        assertEquals(FailoverAction.RetryCycle, action)
    }
}
