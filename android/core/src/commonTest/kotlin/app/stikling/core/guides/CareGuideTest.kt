package app.stikling.core.guides

import app.stikling.core.model.GrowingMedium
import kotlin.test.Test
import kotlin.test.assertEquals

class CareGuideTest {
    @Test
    fun theCuttingStartsInItsOwnMediumAndOtherGuidesDoNotBorrowIt() {
        for (medium in GrowingMedium.entries + listOf(null)) {
            val expected = when (medium) {
                GrowingMedium.Water -> "water"
                GrowingMedium.Soil, GrowingMedium.Perlite -> "mix"
                GrowingMedium.Sphagnum -> "sphagnum"
                else -> null
            }
            assertEquals(expected, CareGuide.Cutting.startMethod(medium))
            for (guide in listOf(CareGuide.CheckingForPests, CareGuide.SemiHydro, CareGuide.Mixing)) {
                assertEquals(null, guide.startMethod(medium))
            }
        }
    }

    @Test
    fun wickWateringDistinguishesSoilFromLecaAndPon() {
        for (medium in GrowingMedium.entries + listOf(null)) {
            val expected = when (medium) {
                GrowingMedium.Soil -> "soil"
                GrowingMedium.Leca, GrowingMedium.Pon -> "semi-hydro"
                else -> null
            }
            assertEquals(expected, CareGuide.Wick.startMethod(medium))
        }
    }
}
