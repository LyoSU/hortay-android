package dev.lyo.hortay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FeedOrderPromptPolicyTest {

    @Test
    fun `threshold is the second launch day`() {
        assertEquals(2, FeedOrderPromptPolicy.MIN_LAUNCH_DAYS)
    }

    @Test
    fun `never on the first launch day, even with posts`() {
        assertFalse(FeedOrderPromptPolicy.shouldAsk(chosen = false, hasPosts = true, launchDays = 0))
        assertFalse(FeedOrderPromptPolicy.shouldAsk(chosen = false, hasPosts = true, launchDays = 1))
    }

    @Test
    fun `asked from the second launch day when the feed has posts`() {
        assertTrue(FeedOrderPromptPolicy.shouldAsk(chosen = false, hasPosts = true, launchDays = 2))
        assertTrue(FeedOrderPromptPolicy.shouldAsk(chosen = false, hasPosts = true, launchDays = 30))
    }

    @Test
    fun `never over an empty feed`() {
        assertFalse(FeedOrderPromptPolicy.shouldAsk(chosen = false, hasPosts = false, launchDays = 5))
    }

    @Test
    fun `never once answered, which upgraded installs already are`() {
        assertFalse(FeedOrderPromptPolicy.shouldAsk(chosen = true, hasPosts = true, launchDays = 5))
    }
}
