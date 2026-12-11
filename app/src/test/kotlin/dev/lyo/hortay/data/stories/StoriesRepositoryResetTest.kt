package dev.lyo.hortay.data.stories

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Locks the session boundary of [StoriesRepository.digest]: a digest computed for one account
 * must not be replayed to the next one after a reset, even when nobody collected the digest
 * at reset time (the sharing had stopped).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StoriesRepositoryResetTest {

    @Test
    fun `a reset while nobody collects drops the previous account's digest`() = runTest {
        val repo = StoriesRepository(
            pool = flowOf(emptyList()),
            excludedBookmarkKeys = flowOf(emptySet()),
            prefs = flowOf(StoriesPrefs()),
            storyBreak = flowOf(null),
            markReadInChat = { _, _ -> },
            scope = backgroundScope,
            engine = StoryEngine(),
            clock = { 1_800_000_000_000L },
        )

        val reader = launch { repo.digest.first { it != null } }
        advanceTimeBy(STORIES_DEBOUNCE_MS + 1)
        runCurrent()
        reader.join()
        assertNotNull(repo.digest.value)

        // The reader leaves (Settings, then sign out): the sharing stops after its timeout.
        advanceTimeBy(60_000)
        runCurrent()

        repo.reset()

        assertNull(repo.digest.value, "the next account must not get the previous digest first")
    }

    @Test
    fun `passes stop after the last collector leaves and resume for a new one`() = runTest {
        val repo = StoriesRepository(
            pool = flowOf(emptyList()),
            excludedBookmarkKeys = flowOf(emptySet()),
            prefs = flowOf(StoriesPrefs()),
            storyBreak = flowOf(null),
            markReadInChat = { _, _ -> },
            scope = backgroundScope,
            engine = StoryEngine(),
            clock = { 1_800_000_000_000L },
        )
        runCurrent()
        advanceTimeBy(60_000)
        assertNull(repo.digest.value, "no collector, no pass")

        val reader = launch { repo.digest.first { it != null } }
        advanceTimeBy(STORIES_DEBOUNCE_MS + 1)
        runCurrent()
        reader.join()
        assertNotNull(repo.digest.value)
    }
}
