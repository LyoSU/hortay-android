package dev.lyo.hortay.ui.stories

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StoryNoveltyTest {

    private val lead = "У Києві вночі пролунали вибухи. Працювала протиповітряна оборона. " +
        "Загинули 4 людини, ще 12 поранені."

    @Test
    fun `sentences split at line breaks and sentence ends, links and hashtag lines dropped`() {
        val text = "Перше речення про подію тут. Друге речення теж довге!\n" +
            "#новини #київ\n" +
            "Детальніше: https://example.com/a\n" +
            "@channel\n" +
            "Третє речення без крапки в кінці"
        assertEquals(
            listOf("Перше речення про подію тут.", "Друге речення теж довге!", "Третє речення без крапки в кінці"),
            storySentences(text),
        )
    }

    @Test
    fun `a sentence repeating the lead in another inflection is not new`() {
        val later = "Вночі у Києві пролунав вибух, працювала оборона."
        assertTrue(storyNovelSentences(later, listOf(lead)).isEmpty())
    }

    @Test
    fun `a new figure makes a sentence new`() {
        val later = "У Києві вночі пролунали вибухи. Кількість загиблих зросла до 5."
        assertEquals(listOf("Кількість загиблих зросла до 5."), storyNovelSentences(later, listOf(lead)))
    }

    @Test
    fun `new words make a sentence new and the post's order is kept`() {
        val later = "Уламки впали на дитячий садок у Дарницькому районі. " +
            "У Києві вночі пролунали вибухи. " +
            "Евакуювали сусідні будинки разом із мешканцями."
        assertEquals(
            listOf(
                "Уламки впали на дитячий садок у Дарницькому районі.",
                "Евакуювали сусідні будинки разом із мешканцями.",
            ),
            storyNovelSentences(later, listOf(lead)),
        )
    }

    @Test
    fun `at most the cap of sentences`() {
        val later = "Перша зовсім нова думка тут. Друга зовсім інша думка тут. " +
            "Третя геть свіжа деталь події. Четверта несподівана подробиця сюжету."
        assertEquals(2, storyNovelSentences(later, emptyList(), maxSentences = 2).size)
    }

    @Test
    fun `added text falls back to the first whole sentence when nothing is new`() {
        val later = "Вночі у Києві пролунав вибух, працювала оборона. Загинули 4 людини."
        assertEquals("Вночі у Києві пролунав вибух, працювала оборона.", storyAddedText(later, listOf(lead)))
    }

    @Test
    fun `added text is null for a post without text`() {
        assertNull(storyAddedText("   \n ", listOf(lead)))
    }

    @Test
    fun `stems keep figures whole and drop short words`() {
        val stems = storyStems("Загинули 4 людини, ще 12,5 тонни")
        assertTrue("4" in stems)
        assertTrue("12.5" in stems)
        assertTrue("загин" in stems)
        assertTrue("ще" !in stems)
    }

    @Test
    fun `a short sentence with a figure is kept, an abbreviation's period is no sentence end`() {
        val later = "Зібрали на дрони для бригади. Ще понад $177 тис. Загалом 5 млн. грн за тиждень від читачів."
        assertEquals(
            listOf("Зібрали на дрони для бригади.", "Ще понад $177 тис.", "Загалом 5 млн. грн за тиждень від читачів."),
            storySentences(later),
        )
        assertEquals(listOf("Ще понад $177 тис."), storyNovelSentences("Ще понад $177 тис.", listOf("Зібрали на дрони для бригади.")))
    }
}
