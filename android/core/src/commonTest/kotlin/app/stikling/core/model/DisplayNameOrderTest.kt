package app.stikling.core.model

import app.stikling.core.today.sortName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DisplayNameOrderTest {
    @Test
    fun todayAndOtherListsFollowCurrentCultureIgnoreCase() {
        val names = listOf("Aal", "aAl", "Z", "œ", "oe", "ß", "ss", "a-b", "a b", "ab")
        fun check(language: String, expected: List<String>) {
            assertEquals(expected, names.sortedWith(displayNameOrder(language)), language)
            assertEquals(expected, names.sortedBy { it.sortName(language) }, language)
        }
        check("en-US", listOf("a b", "a-b", "Aal", "aAl", "ab", "oe", "œ", "ss", "ß", "Z"))
        check("da-DK", listOf("a b", "a-b", "aAl", "ab", "oe", "œ", "ss", "ß", "Z", "Aal"))
    }

    @Test
    fun accentsBreakTiesAfterPunctuationAndLetters() {
        val order = displayNameOrder(danish = false)
        assertTrue(order.compare("á b", "a-b") < 0)
        assertTrue(order.compare("a-b", "ab") < 0)
        assertTrue(order.compare("æ", "ae") > 0)
        assertTrue(order.compare("Äeble", "Æble") < 0)
        assertTrue(order.compare("œ", "oe") > 0)
        assertTrue(order.compare("ß", "ss") > 0)
        assertEquals(0, order.compare("ß", "ẞ"))
    }

    @Test
    fun danishDoubleARespectsCaseAndCombiningRings() {
        val order = displayNameOrder(danish = true)
        assertEquals(0, order.compare("aA\u030a", "aÅ"))
        assertTrue(order.compare("aAl", "Ål") < 0)
        assertTrue(order.compare("Aal", "Z") > 0)
    }
}
