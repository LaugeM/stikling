package app.stikling.propagations

import app.stikling.core.propagations.PotChoice
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The pots in the pot up sheet are in the order the web's picker lists them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB")
class PotsBySizeTest {
    private fun pot(id: String, name: String?, topCm: Double?) = PotChoice(id, name, "Inner", null, null, topCm, false)

    private fun order(vararg pots: PotChoice) =
        potsBySize(pots.toList(), false, RuntimeEnvironment.getApplication().resources).map { it.first.id }

    @Test
    fun theSmallestPotIsFirstAndThoseWithoutASizeLast() {
        assertEquals(listOf("3", "2", "1"), order(pot("1", "Loose", null), pot("2", "Clear", 13.0), pot("3", "Tall", 8.5)))
    }

    @Test
    fun aPotWithNoNameIsPlacedByTheWordsShownForIt() {
        // Shown as a nursery pot, so it goes between the two names
        assertEquals(listOf("black", "none", "tall"), order(pot("tall", "Tall", 13.0), pot("none", null, 13.0), pot("black", "black", 13.0)))
    }

    @Test
    @Config(qualifiers = "da-rDK")
    fun danishNamesFollowTheDanishAlphabet() {
        assertEquals(listOf("z", "ae", "oe", "aa"), order(pot("aa", "Åben", 13.0), pot("oe", "Ø", 13.0), pot("ae", "Æble", 13.0), pot("z", "Zink", 13.0)))
    }
}
