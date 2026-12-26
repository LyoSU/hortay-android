package dev.lyo.hortay.data

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NetworkPushGateTest {

    private val wifi = NetworkSnapshot(handle = 1L, type = HortayNetworkType.Wifi)
    private val gate = NetworkPushGate()

    @Test
    fun `the first state is pushed, a repeat of it is not`() {
        assertTrue(gate.needsPush(wifi, resumed = false, nowMs = 0L))
        gate.onPushed(wifi)
        assertFalse(gate.needsPush(wifi.copy(), resumed = false, nowMs = 1L))
    }

    @Test
    fun `another network of the same type, another type and no network are changes`() {
        gate.onPushed(wifi)
        assertTrue(gate.needsPush(wifi.copy(handle = 2L), resumed = false, nowMs = 1L))
        assertTrue(gate.needsPush(wifi.copy(type = HortayNetworkType.Mobile), resumed = false, nowMs = 1L))
        assertTrue(gate.needsPush(NetworkSnapshot.NONE, resumed = false, nowMs = 1L))
    }

    @Test
    fun `a short trip to another app keeps the connections, a long one refreshes them once`() {
        gate.onPushed(wifi)
        gate.onBackground(nowMs = 1_000L)
        assertFalse(gate.needsPush(wifi, resumed = true, nowMs = 1_000L + NetworkPushGate.STALE_AFTER_MS - 1))
        assertTrue(gate.needsPush(wifi, resumed = true, nowMs = 1_000L + NetworkPushGate.STALE_AFTER_MS))
        gate.onPushed(wifi)
        assertFalse(gate.needsPush(wifi, resumed = true, nowMs = 1_000_000L))
    }

    @Test
    fun `a new client is told the unchanged network again`() {
        gate.onPushed(wifi)
        gate.reset()
        assertTrue(gate.needsPush(wifi, resumed = false, nowMs = 1L))
    }
}
