package app.stikling.core.propagations

import kotlin.test.Test
import kotlin.test.assertEquals

class PotChoiceTest {
    private fun pot(id: String, name: String?, topCm: Double?) = PotChoice(id, name, "Inner", null, null, topCm, false)

    @Test
    fun theSmallestPotIsFirstAndThoseWithoutASizeLast() {
        val pots = listOf(pot("1", "Loose", null), pot("2", "Clear", 13.0), pot("3", null, 8.5), pot("4", "black", 13.0))
        assertEquals(listOf("3", "4", "2", "1"), pots.sortedWith(PotChoice.bySize).map { it.id })
    }
}
