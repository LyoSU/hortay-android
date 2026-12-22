package dev.lyo.hortay.ui.main

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChannelPushRequestsTest {
    private val requests = ChannelPushRequests()

    @Test
    fun `only the latest tapped channel lands`() {
        assertTrue(requests.request(A, null, HOME, null))
        assertTrue(requests.request(B, null, HOME, null))
        assertNull(requests.landing(A, HOME))
        assertNotNull(requests.landing(B, HOME))
    }

    @Test
    fun `tapping back to a channel still loading makes it the latest again`() {
        assertTrue(requests.request(A, 1L, HOME, null))
        assertTrue(requests.request(B, null, HOME, null))
        assertFalse(requests.request(A, 7L, HOME, null))
        assertEquals(7L, requests.landing(A, HOME)?.scrollTo)
        assertNull(requests.landing(B, HOME))
    }

    @Test
    fun `a push stands down when the reader went elsewhere`() {
        requests.request(A, null, HOME, null)
        assertNull(requests.landing(A, "comments"))
    }

    @Test
    fun `a repeated tap keeps the first tap's follow-up`() {
        val followUp = {}
        requests.request(A, null, HOME, followUp)
        requests.request(A, null, HOME, null)
        assertSame(followUp, requests.landing(A, HOME)?.onPushed)
    }

    @Test
    fun `a finished channel starts a new prefetch on the next tap`() {
        requests.request(A, null, HOME, null)
        requests.finish(A)
        assertNull(requests.landing(A, HOME))
        assertTrue(requests.request(A, null, HOME, null))
    }

    private companion object {
        const val A = 1L
        const val B = 2L
        const val HOME = "home"
    }
}
