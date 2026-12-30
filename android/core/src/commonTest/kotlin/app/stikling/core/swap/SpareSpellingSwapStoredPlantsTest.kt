package app.stikling.core.swap

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class SpareSpellingSwapStoredPlantsTest {
    @Test fun caseInsensitiveWebMarksAreOfferedInTheListTextAndPicture() = runTest {
        val plants = arrayOf(
            plant(1, """"genus":"Aloe","spare":"UpForSwap","SPARE":"CuttingsToSpArE""""),
            plant(2, """"genus":"Hoya","Spare":"upforswap""""),
            plant(3, """"genus":"Sold","spare":"upforswap","status":"Sold""""),
        )
        for (language in listOf("da", "en")) {
            val list = swapList(*plants, language = language)
            assertEquals(listOf(Offer.OnRequest to "Aloe", Offer.Plant to "Hoya"), list.rows.map { it.kind to it.display })
            assertEquals(listOf("Aloe", "Hoya"), list.text("-", false, false).map { it.name })
            assertEquals(listOf("Aloe", "Hoya"), list.pictures("-", false).map { it.name })
        }
    }
}
