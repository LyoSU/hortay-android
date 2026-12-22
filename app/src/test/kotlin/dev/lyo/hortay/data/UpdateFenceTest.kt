package dev.lyo.hortay.data

import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UpdateFenceTest {

    private val post = TdApi.UpdateNewMessage()
    private val auth = TdApi.UpdateAuthorizationState()

    @Test
    fun `a signed-out client's updates are dropped, its authorization states are not`() {
        val fence = UpdateFence()
        assertTrue(fence.admits(post, 1))

        fence.close(1)

        assertFalse(fence.admits(post, 1))
        assertTrue(fence.admits(auth, 1), "the sign-out itself is reported through these")
    }

    @Test
    fun `the next client is not affected`() {
        val fence = UpdateFence()
        fence.close(1)
        assertTrue(fence.admits(post, 2))
        assertFalse(fence.isClosed(2))
    }
}
