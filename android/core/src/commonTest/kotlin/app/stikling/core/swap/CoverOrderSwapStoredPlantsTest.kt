package app.stikling.core.swap

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CoverOrderSwapStoredPlantsTest {
    @Test fun groupedCuttingsUseTheFirstCoverByActualNameNotByTheLocalizedCuttingOfPrefix() = runTest {
        fun id(n: Int) = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
        for ((language, nick, first) in listOf(Triple("en", "Fern shelf", 2), Triple("da", "Mint", 1))) {
            val list = swapList(
                swapRow("propagations", 1, """"genus":"Hoya","spareCount":1,"coverPhotoId":"${id(11)}""""),
                swapRow("propagations", 2, """"genus":"Hoya","nickname":"$nick","spareCount":1,"coverPhotoId":"${id(12)}""""),
                swapRow("photos", 11, """"subjectType":"Propagation","subjectId":"${id(1)}""""),
                swapRow("photos", 12, """"subjectType":"Propagation","subjectId":"${id(2)}""""),
                language = language,
            )
            val picture = list.pictures("Unnamed", false).single()
            assertEquals("Hoya", picture.name)
            assertEquals(2, picture.count)
            assertEquals(id(10 + first), picture.cover?.id)
            assertEquals(id(first), list.rows.first().id)
        }
    }
}
