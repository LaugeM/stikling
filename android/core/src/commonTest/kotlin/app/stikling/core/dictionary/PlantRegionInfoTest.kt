package app.stikling.core.dictionary

import app.stikling.core.names.PlantDictionary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

/** The fixtures are invented. The same rules and qualified names are used by both app languages. */
class PlantRegionInfoTest {
    private val book = RegionBook.read("""{"genera":[
        {"name":"Birula","family":"Birulaceae","species":{"alba":"DK  NOR","alba var. cinerea":"FRA","drya":""}},
        {"name":"Antiqua","now":"Birula"},{"name":"Lacuna","now":"Absent"},
        {"name":"Nuda","species":{"alba":"NZS"}},{"name":"Birula","family":"Never picked"},
        {"name":"Aliula","family":"Aliulaceae","species":{"nova":"SWE"}}
    ]}""")
    private val names = PlantDictionary.read("""{"genera":[
        {"name":"Birula","synonyms":{"olim":"Aliula nova","gone":"Absent nova","drya":"Aliula nova"}},
        {"name":"Absent","synonyms":{"alba":"Birula alba"}}
    ]}""")

    @Test fun exactSpeciesKeepsItsOwnFamilyAndAreasAndIgnoresLaterDuplicateGenus() {
        assertEquals(PlantRegionInfo("Birulaceae", listOf("DK", "NOR"), true, "Birula"), book.find("BIRULA", "ALBA", null))
        assertEquals(PlantRegionInfo(null, listOf("NZS"), true, "Nuda"), book.find("Nuda", "alba", null))
    }

    @Test fun oldGenusIsFollowedOneStepAndADeadRedirectProducesNothing() {
        assertEquals(book.find("Birula", "alba", null), book.find("Antiqua", "alba", null))
        assertNull(book.find("Lacuna", "alba", null))
    }

    @Test fun unknownGenusNeverUsesAnotherPlantWithTheSameSpeciesOrAnUnrelatedSynonym() = runTest {
        for (genus in listOf(null, " ", "Absent")) assertNull(book.plantOrigin(genus, "alba", null) { error("Unexpected lookup") })
    }

    @Test fun genusAloneOrAmbiguousSpAndUnknownIgnoreAnyHiddenStoredSpecies() = runTest {
        val familyOnly = PlantRegionInfo("Birulaceae", emptyList(), true, "Birula")
        for (species in listOf(null, "", " ")) assertEquals(familyOnly, book.find("Birula", species, null))
        for (qualifier in listOf("Sp", "Unknown"))
            assertEquals(familyOnly, book.plantOrigin("Birula", "alba", qualifier) { error("Unexpected lookup") })
    }

    @Test fun cfAndAffUseTheGivenSpeciesWithoutGuessingFromOtherSpecies() {
        for (qualifier in listOf("Cf", "Aff")) {
            assertEquals(listOf("DK", "NOR"), book.find("Birula", "alba", qualifier)?.areas)
            assertEquals(PlantRegionInfo("Birulaceae", emptyList(), false, "Birula"), book.find("Birula", "missing", qualifier))
        }
    }

    @Test fun varietiesAndSubspeciesPreferTheirOwnEntryThenFallBackToTheSpecies() {
        assertEquals(listOf("FRA"), book.find("Birula", "alba var. cinerea", null)?.areas)
        for (name in listOf("alba var minor", "alba subsp. minor", "alba subsp minor"))
            assertEquals(listOf("DK", "NOR"), book.find("Birula", name, null)?.areas)
        assertEquals(emptyList(), book.find("Birula", "absent var. nova", null)?.areas)
    }

    @Test fun listedSpeciesWithNoCodesDoesNotBorrowANameOrARegion() = runTest {
        assertEquals(PlantRegionInfo("Birulaceae", emptyList(), true, "Birula"),
            book.plantOrigin("Birula", "drya", null) { error("Unexpected lookup") })
    }

    @Test fun unknownSpeciesTriesItsCurrentNameEvenAcrossGenera() = runTest {
        assertEquals(PlantRegionInfo("Aliulaceae", listOf("SWE"), true, "Aliula"), book.plantOrigin("Birula", "olim", null) { names })
    }

    @Test fun unknownSpeciesKeepsOnlyTheOriginalFamilyWhenTheSynonymOrItsGenusIsMissing() = runTest {
        for (name in listOf("unlisted", "gone"))
            assertEquals(PlantRegionInfo("Birulaceae", emptyList(), false, "Birula"), book.plantOrigin("Birula", name, null) { names })
        assertNull(RegionBook.Empty.plantOrigin("Birula", "olim", null) { error("Unexpected lookup") })
    }
}
