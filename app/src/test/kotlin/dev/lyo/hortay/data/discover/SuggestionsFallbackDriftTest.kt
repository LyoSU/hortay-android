package dev.lyo.hortay.data.discover

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Keeps [ChannelSuggestionsRepository.FALLBACK] in step with the repo-root
 * `suggestions.json` it mirrors: the bundled copy is what a first-run guest sees offline,
 * so a channel added, moved or retired in the remote list must be changed there too.
 */
class SuggestionsFallbackDriftTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private fun repoCatalogFile(): File {
        File("../suggestions.json").takeIf { it.isFile }?.let { return it }
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, "suggestions.json")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        fail<Unit>(
            "suggestions.json not found from ${System.getProperty("user.dir")} or its parents; " +
                "the drift check needs the repo-root catalog",
        )
        error("unreachable")
    }

    private val remote: SuggestionCatalog by lazy {
        json.decodeFromString<SuggestionCatalog>(repoCatalogFile().readText())
    }

    private val fallback = ChannelSuggestionsRepository.FALLBACK

    @Test
    fun `fallback categories match suggestions json`() {
        assertEquals(remote.defaultLocale, fallback.defaultLocale)
        assertEquals(remote.categories, fallback.categories)
    }

    @Test
    fun `fallback channels match suggestions json`() {
        assertEquals(remote.channels, fallback.channels)
    }

    @Test
    fun `fallback resolves like suggestions json for en and uk`() {
        for (locale in listOf("en", "uk")) {
            assertEquals(
                remote.resolve(locale, appVersionCode = Int.MAX_VALUE),
                fallback.resolve(locale, appVersionCode = Int.MAX_VALUE),
                "resolved sections differ for $locale",
            )
        }
    }
}
