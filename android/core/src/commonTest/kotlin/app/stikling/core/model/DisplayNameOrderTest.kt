package app.stikling.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DisplayNameOrderTest {
    @Test
    fun accentsBreakTiesAfterPunctuationAndLetters() {
        val order = displayNameOrder(danish = false)
        assertTrue(order.compare("á b", "a-b") < 0)
        assertTrue(order.compare("a-b", "ab") < 0)
        assertTrue(order.compare("æ", "ae") > 0)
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
