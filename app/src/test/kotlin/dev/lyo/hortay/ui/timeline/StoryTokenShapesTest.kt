package dev.lyo.hortay.ui.timeline

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Token shapes (figures, capitals, names) and the content test of digests. */
class StoryTokenShapesTest {

    /** A six-letter word unique to [n], so filler posts never share a stem by accident. */
    private fun word(n: Int): String {
        var x = n
        return buildString {
            repeat(6) {
                append('a' + x % 26)
                x /= 26
            }
        }.let { "q$it" }
    }

    /** Unrelated background posts: they give the IDF a realistic base, as a real feed does. */
    private fun filler(count: Int = 30): List<StoryPost> = (0 until count).map { i ->
        StoryPost("f$i", 100L + i, 0L, (0 until 10).joinToString(" ") { j -> word(1000 + i * 10 + j) })
    }

    @Test
    fun `a figure is read with its magnitude in any spelling, a lone digit only before a short word`() {
        assertTrue("#330" in storyLineTokens("Letterboxd куплено за \$330M"))
        assertTrue("#330" in storyLineTokens("Letterboxd купили за \$330 млн"))
        assertTrue("#7" in storyLineTokens("Продажи превысили 7 млн копий"))
        assertFalse("#2" in storyLineTokens("Погибли 2 человека"))
        assertTrue("#4" in storyLineTokens("Сериал вышел в 4K"))
    }

    @Test
    fun `short words in capitals are kept unless the whole line shouts`() {
        val tokens = storyLineTokens("Немецкая разведка BND и АНБ, акции LG выросли")
        assertTrue("bnd" in tokens)
        assertTrue("анб" in tokens)
        assertTrue("lg" in tokens)
        assertFalse("и" in tokens)
        val shouted = storyLineTokens("JUST IN: US TO BUY BITCOIN")
        assertFalse("us" in shouted)
        assertFalse("to" in shouted)
    }

    @Test
    fun `name tokens come from shape, not from a list`() {
        val names = storyNameTokens("В кинотеатрах покажут «Оружейный барон 2», сказал Николас Кейдж")
        assertTrue("оружеи" in names)
        assertTrue("никола" in names)
        assertFalse("киноте" in names)
        assertTrue("iphone" in storyNameTokens("смартфоны получили поддержку iPhone"))
        assertTrue(storyNameTokens("Сегодня вышел патч").isEmpty())
    }

    @Test
    fun `a list of one event's details is no digest, three separate items are`() {
        val patch = StoryPost(
            "patch", 1, 0L,
            "Для Star Wars: Galactic Racer выпустили первое обновление с новым контентом.\n" +
                (1..8).joinToString("\n") { "• ${word(91_000 + it)} ${word(91_100 + it)}" },
        )
        val items = (0 until 3).map { i -> (0 until 7).joinToString(" ") { j -> word(92_000 + i * 10 + j) } }
        val digest = StoryPost(
            "digest", 2, 0L,
            "Главное за день:\n" + items.joinToString("\n") { "• $it" } + "\n" +
                (1..5).joinToString("\n") { "• ${word(93_000 + it)}" },
        )
        // Other channels report each item, so the items' words are rare, not unique.
        val reports = items.mapIndexed { i, text -> StoryPost("r$i", 10L + i, 0L, text) }
        val galactic = StoryPost("g", 20, 0L, "Star Wars Galactic Racer получила обновление и платный набор")
        val g = StoryClusterer().storyGraph(filler() + patch + digest + reports + galactic)
        fun roundup(key: String) = g.roundups[g.posts.indexOfFirst { it.key == key }]
        assertFalse(roundup("patch"))
        assertTrue(roundup("digest"))
    }
}
