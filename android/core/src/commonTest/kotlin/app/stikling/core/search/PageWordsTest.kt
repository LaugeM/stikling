package app.stikling.core.search

import kotlin.test.Test
import kotlin.test.assertEquals

class PageWordsTest {
    private val titles = listOf("Settings", "Theme examples", "Help")
    private val words = listOf(
        "settings, preferences, options, configuration, setup, language, theme, indstillinger, opsætning, sprog, tema, udseende",
        "colours, farver",
        "help, questions, answers, faq, support, guide, hjælp, spørgsmål, svar",
    )

    @Test fun eitherLanguageFindsAPageWhenTheTitleDoesNotMatch() {
        assertEquals(listOf(0), matchPages("spro", titles) { words[it] })
        assertEquals(listOf(0), matchPages("preferences", titles) { words[it] })
        assertEquals(listOf(2), matchPages("sporg", titles) { words[it] })
    }

    @Test fun titleBeforeKeywordAndEveryPrefixMustMatchTheSamePage() {
        assertEquals(listOf(1, 0), matchPages("theme", titles) { words[it] })
        assertEquals(listOf(0), matchPages("set spro", titles) { words[it] })
        assertEquals(emptyList(), matchPages("spro help", titles) { words[it] })
        assertEquals(emptyList(), matchPages("uage", titles) { words[it] })
    }
}
