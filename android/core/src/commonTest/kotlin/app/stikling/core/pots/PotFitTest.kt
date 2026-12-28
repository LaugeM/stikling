package app.stikling.core.pots

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PotFitTest {
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')

    private fun row(n: Int, kind: LibraryKind = LibraryKind.Outer, top: String? = "15",
                    bottom: String? = null, height: String? = null, rim: String? = null,
                    owned: Int = 1, inUse: Int = 0, gone: Int = 0) = LibraryRow(
        id(n), LibraryPot(kind = kind, topCm = top, bottomCm = bottom, heightCm = height, rimMm = rim, owned = owned),
        "Pot $n", inUse, gone, emptyList(), null, false, 0, 0)

    private fun nursery(top: String, bottom: String? = null, height: String? = null, rim: String? = null) =
        NurserySize(top, bottom, height, rim)

    @Test fun aNurserySizeComesFromAPotOrFromATypedWidth() {
        assertNull(NurserySize.of(LibraryPot(topCm = null)))
        assertEquals(NurserySize("13", "10", "9", "4"),
            NurserySize.of(LibraryPot(topCm = "13", bottomCm = "10", heightCm = "9", rimMm = "4")))
        assertEquals(NurserySize("13", null, null, null), NurserySize.width("13"))
    }

    @Test fun aPotThatFitsGoesInWithTheSpareWidth() {
        val result = PotFits.check(nursery("13"), row(1, top = "15"))
        assertEquals(PotFitKind.GoesIn, result.kind)
        assertEquals("2", result.spareCm)
        assertFalse(result.tight)
        assertTrue(result.openingIsOutside)
        assertFalse(result.bottomTighter)
        assertNull(result.tallerByCm)
        assertEquals(id(1), result.outer.potId)
    }

    @Test fun theSameWidthGoesInWithNothingToSpareAndIsTight() {
        val result = PotFits.check(nursery("13"), row(1, top = "13"))
        assertEquals(PotFitKind.GoesIn, result.kind)
        assertEquals("0", result.spareCm)
        assertTrue(result.tight)
    }

    @Test fun halfACentimetreToSpareIsNotTight() {
        assertFalse(PotFits.check(nursery("12.55"), row(1, top = "13.05")).tight)
        assertTrue(PotFits.check(nursery("12.55"), row(1, top = "13.04")).tight)
    }

    @Test fun theSpareWidthIsExactDecimalArithmetic() {
        assertEquals("0.2", PotFits.check(nursery("0.1"), row(1, top = "0.3")).spareCm)
        assertEquals("0", PotFits.check(nursery("13.0"), row(1, top = "13")).spareCm)
        assertEquals("0.49", PotFits.check(nursery("12.55"), row(1, top = "13.04")).spareCm)
    }

    @Test fun aWidthOverTheOpeningIsTooNarrowWithoutARim() {
        val result = PotFits.check(nursery("13.01"), row(1, top = "13"))
        assertEquals(PotFitKind.TooNarrow, result.kind)
        assertEquals("0", result.spareCm)
        assertFalse(result.tight)
    }

    @Test fun aTypedWidthHasNoRimToHangOn() {
        assertEquals(PotFitKind.TooNarrow, PotFits.check(NurserySize.width("13"), row(1, top = "12")).kind)
    }

    @Test fun aRimOfFourMillimetresHangsOnTheOpening() {
        // Below the rim: 13 - 4/5 = 12.2, through an opening of 12.2 exactly
        val result = PotFits.check(nursery("13", rim = "4"), row(1, top = "12.2"))
        assertEquals(PotFitKind.HangsOnRim, result.kind)
        assertEquals("0", result.spareCm)
        assertTrue(result.tight)
    }

    @Test fun aRimUnderFourMillimetresIsAWallWithNothingToHangFrom() {
        assertEquals(PotFitKind.TooNarrow,
            PotFits.check(nursery("13", rim = "3.9"), row(1, top = "12.2")).kind)
    }

    @Test fun aRimThatStillDoesNotGoThroughTheOpeningIsTooNarrow() {
        assertEquals(PotFitKind.TooNarrow,
            PotFits.check(nursery("13", rim = "4"), row(1, top = "12.1")).kind)
    }

    @Test fun hangingCountsTheSpareBelowTheRim() {
        // Below the rim: 13 - 10/5 = 11, through an opening of 12.5
        val result = PotFits.check(nursery("13", rim = "10"), row(1, top = "12.5"))
        assertEquals(PotFitKind.HangsOnRim, result.kind)
        assertEquals("1.5", result.spareCm)
        assertFalse(result.tight)
    }

    @Test fun fractionalMillimetresAreExact() {
        // 7.5mm of rim takes 1.5cm, so 11.5 goes through an opening of 11.5 exactly
        val result = PotFits.check(nursery("13", rim = "7.5"), row(1, top = "11.5"))
        assertEquals(PotFitKind.HangsOnRim, result.kind)
        assertEquals("0", result.spareCm)
        assertTrue(result.tight)
    }

    @Test fun theOpeningIsTheInsideWidthWhenARimIsFilledIn() {
        // Outside 15, rim 10mm, so the opening is 13
        val result = PotFits.check(nursery("13"), row(1, top = "15", rim = "10"))
        assertEquals(PotFitKind.GoesIn, result.kind)
        assertEquals("0", result.spareCm)
        assertFalse(result.openingIsOutside)
    }

    @Test fun theInsideWidthSubtractsBothWallsExactly() {
        // 13.05 outside, 2.5mm walls, so 12.55 inside
        val result = PotFits.check(nursery("12.55"), row(1, top = "13.05", rim = "2.5"))
        assertEquals(PotFitKind.GoesIn, result.kind)
        assertEquals("0", result.spareCm)
        assertFalse(result.openingIsOutside)
    }

    @Test fun aRimThatLeavesNoOpeningFallsBackToTheOutsideWidth() {
        val result = PotFits.check(nursery("2.5"), row(1, top = "2.5", rim = "15"))
        assertEquals(PotFitKind.GoesIn, result.kind)
        assertTrue(result.openingIsOutside)
        // A wall as wide as the pot leaves nothing either
        assertTrue(PotFits.check(nursery("3"), row(1, top = "3", rim = "15")).openingIsOutside)
    }

    @Test fun aWiderNurseryBottomIsTheTightSpot() {
        // Outer bottom 10 with a 10mm rim, so the floor counts 10 - 2 = 8
        val result = PotFits.check(nursery("13", bottom = "8.1"), row(1, top = "15", bottom = "10", rim = "10"))
        assertEquals(PotFitKind.GoesIn, result.kind)
        assertTrue(result.bottomTighter)
    }

    @Test fun theBottomBoundaryIsExact() {
        assertFalse(PotFits.check(nursery("13", bottom = "8"), row(1, top = "15", bottom = "10", rim = "10")).bottomTighter)
        assertTrue(PotFits.check(nursery("13", bottom = "8.0001"), row(1, top = "15", bottom = "10", rim = "10")).bottomTighter)
    }

    @Test fun anOuterPotWithoutARimCountsItsWholeBottom() {
        assertTrue(PotFits.check(nursery("13", bottom = "10.5"), row(1, top = "15", bottom = "10")).bottomTighter)
        assertFalse(PotFits.check(nursery("13", bottom = "10"), row(1, top = "15", bottom = "10")).bottomTighter)
    }

    @Test fun theBottomOnlyMattersWhenThePotGoesIn() {
        val result = PotFits.check(nursery("13", bottom = "12", rim = "10"), row(1, top = "12.5", bottom = "10"))
        assertEquals(PotFitKind.HangsOnRim, result.kind)
        assertFalse(result.bottomTighter)
    }

    @Test fun noBottomFilledInMeansNoWarning() {
        assertFalse(PotFits.check(nursery("13"), row(1, top = "15", bottom = "10")).bottomTighter)
        assertFalse(PotFits.check(nursery("13", bottom = "12"), row(1, top = "15")).bottomTighter)
    }

    @Test fun aTallerNurseryPotStandsOut() {
        assertEquals("2", PotFits.check(nursery("13", height = "12"), row(1, top = "15", height = "10")).tallerByCm)
    }

    @Test fun theHeightDifferenceOnlyShowsWhenBothAreKnownAndItFits() {
        assertNull(PotFits.check(nursery("13", height = "10"), row(1, top = "15", height = "10")).tallerByCm)
        assertNull(PotFits.check(nursery("13", height = "9"), row(1, top = "15", height = "10")).tallerByCm)
        assertNull(PotFits.check(nursery("13", height = "12"), row(1, top = "15")).tallerByCm)
        assertNull(PotFits.check(nursery("13"), row(1, top = "15", height = "10")).tallerByCm)
        assertNull(PotFits.check(nursery("16", height = "12"), row(1, top = "15", height = "10")).tallerByCm)
    }

    @Test fun theListIsOrderedByHowWellThePotFits() {
        val rows = listOf(
            row(1, top = "20"),                 // goes in, 7 to spare
            row(2, top = "14"),                 // goes in, 1 to spare
            row(3, top = "13.2"),               // goes in, 0.2 to spare
            row(4, top = "13", rim = "4"),      // hangs, inside 12.2 against 11.8 below the rim
            row(5, top = "11"),                 // too narrow
            row(6, top = "11.5"),               // too narrow, but wider
        )
        val result = PotFits.list(nursery("13", rim = "6"), rows)
        assertEquals(listOf(id(3), id(2), id(1), id(4), id(6), id(5)), result.map { it.outer.potId })
        assertEquals(listOf(PotFitKind.GoesIn, PotFitKind.GoesIn, PotFitKind.GoesIn,
            PotFitKind.HangsOnRim, PotFitKind.TooNarrow, PotFitKind.TooNarrow), result.map { it.kind })
    }

    @Test fun theListOnlyCountsFreeOuterPotsWithASize() {
        val rows = listOf(
            row(1, top = "15"),                              // counted
            row(2, top = "15", inUse = 1),                   // none free
            row(3, top = "15", owned = 2, gone = 2),         // none left in the house
            row(4, top = null),                              // no size
            row(5, kind = LibraryKind.Inner, top = "15"),     // not an outer pot
            row(6, kind = LibraryKind.Standalone, top = "15") // not an outer pot
        )
        assertEquals(listOf(id(1)), PotFits.list(nursery("13"), rows).map { it.outer.potId })
        assertEquals(1, PotFits.countWithoutSize(rows))
    }

    @Test fun countWithoutSizeIgnoresPotsThatAreNotFree() {
        val rows = listOf(
            row(1, top = null),
            row(2, top = null, inUse = 1),
            row(3, top = null, kind = LibraryKind.Inner),
            row(4, top = "15")
        )
        assertEquals(1, PotFits.countWithoutSize(rows))
    }
}
