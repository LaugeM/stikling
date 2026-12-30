package app.stikling.problems

import app.stikling.core.problems.IngredientRead
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProblemWordsTest {
    private fun shown() = ProblemWords(RuntimeEnvironment.getApplication().resources).let { words ->
        listOf(IngredientRead("Soap 1.5", "2.50", "Grams", "1", "Litres"), IngredientRead("Oil", "0.5", "Millilitres", "1.5", "Litres"))
            .map(words::ingredient)
    }

    // The name is what the person typed, so only the amounts follow the language
    @Test
    @Config(qualifiers = "da-rDK")
    fun aDoseHasACommaInDanish() = assertEquals(listOf("Soap 1.5, 2,5 g/L", "Oil, 0,5 ml pr. 1,5 L"), shown())

    @Test
    @Config(qualifiers = "en-rGB")
    fun aDoseHasAPointInEnglish() = assertEquals(listOf("Soap 1.5, 2.5 g/L", "Oil, 0.5 ml per 1.5 L"), shown())
}
