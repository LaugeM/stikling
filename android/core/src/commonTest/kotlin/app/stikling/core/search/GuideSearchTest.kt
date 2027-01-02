package app.stikling.core.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GuideSearchTest {
    private val guides = listOf(
        GuideHit("taking-a-cutting", "Taking a cutting", "Cut, root and pot up"),
        GuideHit("hoyas", "Hoyas", "Watering by the leaves, peduncles and rooting a cutting"),
        GuideHit("begonias", "Begonias", "Keeping the leaves dry"),
    )

    @Test fun theTypedTextIsFoundInTheNameOrTheLineUnderItInTheOrderOfTheList() {
        assertEquals(listOf("taking-a-cutting", "hoyas"), matchGuides("cutting", guides).map { it.id })
        assertEquals(listOf("hoyas"), matchGuides("peduncles", guides).map { it.id })
        assertEquals(listOf("hoyas", "begonias"), matchGuides("leaves", guides).map { it.id })
    }

    @Test fun caseAndAccentsAndDanishLettersAreFoldedAndNothingTypedFindsNothing() {
        val danish = listOf(GuideHit("aroids", "Aroids", "Klatring, luftrødder og alocasia der hviler"))
        assertEquals(listOf("aroids"), matchGuides("LUFTRODDER", danish).map { it.id })
        assertEquals(listOf("aroids"), matchGuides("alocasía", danish).map { it.id })
        assertEquals(emptyList(), matchGuides("  ", guides).map { it.id })
        assertEquals(emptyList(), matchGuides(null, guides).map { it.id })
        assertTrue(matchGuides("orchids", guides).isEmpty())
    }
}
