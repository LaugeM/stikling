package app.stikling.core.guides

import app.stikling.core.dictionary.RegionBook
import app.stikling.core.names.PlantDictionary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

class PlantGroupGuideTest {
    private val regions = RegionBook.read("""{"genera":[
        {"name":"Botana","family":"Araceae","species":{"one":"AAA","blank":""}},
        {"name":"Hoya","family":"Apocynaceae"},
        {"name":"Oldone","now":"Hoya"},
        {"name":"Moved","family":"Uncovered"},
        {"name":"Uncovered","family":"Other"}
    ]}""")
    private val moved = PlantDictionary.read("""{"genera":[{"name":"Moved","synonyms":{"old":"Botana one"}}]}""")

    @Test fun allNineOpenTheBundledWebGuideIds() {
        val samples = listOf(
            Triple("Any", "ARACEAE", "aroids"), Triple("Begonia", null, "begonias"),
            Triple("Any", "Bromeliaceae", "bromeliads"), Triple("Haworthiopsis", null, "cacti-and-succulents"),
            Triple("Cephalotus", null, "carnivorous-plants"), Triple("Adiantum", null, "ferns"),
            Triple("Hoya", "Apocynaceae", "hoyas"), Triple("Any", "Orchidaceae", "orchids"),
            Triple("Calathea", null, "prayer-plants"),
        )
        assertEquals(PlantGroupGuide.entries.size, samples.size)
        for ((genus, family, id) in samples) assertEquals(id, PlantGroupGuide.forName(genus, family)?.id)
    }

    @Test fun familyIsCheckedBeforeGenus() {
        assertEquals("prayer-plants", PlantGroupGuide.forName("Hoya", "marantaceae")?.id)
        assertEquals("ferns", PlantGroupGuide.forName("Begonia", "Pteridaceae")?.id)
    }

    @Test fun otherGeneraInTheHoyaFamilyAndNearMatchesAreNotGuessed() {
        for (genus in listOf("Another", "Hoyaa", "Hoy", "", null)) assertNull(PlantGroupGuide.forName(genus, "Apocynaceae"))
        assertNull(PlantGroupGuide.forName("Monstera", null))
        assertNull(PlantGroupGuide.forName("Orchids", "Orchidaceae?"))
    }

    @Test fun matchUsesTheSameTrimAndOrdinalCaseRuleAsTheWeb() {
        assertEquals("hoyas", PlantGroupGuide.forName("\u0085hOYa\u00a0", null)?.id)
        assertEquals("aroids", PlantGroupGuide.forName(null, "\u0009 aRaCeAe ")?.id)
        assertNull(PlantGroupGuide.forName("D\u0131onaea", null))
        assertNull(PlantGroupGuide.forName("\u017ftromanthe", null))
        assertNull(PlantGroupGuide.forName("\u001cHoya", null))
    }

    @Test fun aPlantUsesItsKnownFamilyEvenWhenItsSpeciesIsAbsent() = runTest {
        assertEquals("aroids", regions.plantGuideMatch("Botana", "not in book", null) { moved }.guide?.id)
    }

    @Test fun aPlantUsesTheAcceptedGenusForAnOldName() = runTest {
        assertEquals("hoyas", regions.plantGuideMatch("Oldone", null, null) { error("unneeded names read") }.guide?.id)
    }

    @Test fun aSpeciesThatMovedGenusUsesTheNewFamily() = runTest {
        val match = regions.plantGuideMatch("Moved", "old", null) { moved }
        assertEquals("aroids", match.guide?.id)
        assertEquals("Botana", match.origin?.genus)
        assertEquals(listOf("AAA"), match.origin?.areas)
        assertNull(regions.plantGuideMatch("Moved", "old", "Sp") { error("uncertain species was used") }.guide)
    }

    @Test fun unknownAndEmptyNamesShowNothingButAMatchedRawGenusStillWorks() = runTest {
        for (g in listOf("Uncovered", "NoSuchGenus", null, " ")) assertNull(regions.plantGuideMatch(g, null, null) { error("unneeded names read") }.guide)
        val rawOnly = RegionBook.Empty.plantGuideMatch("Begonia", null, null) { error("unneeded names read") }
        assertNull(rawOnly.origin)
        assertEquals("begonias", rawOnly.guide?.id)
    }

    @Test fun aKnownSpeciesWithNoAreaCodesDoesNotTryAnUnrelatedSynonym() = runTest {
        assertEquals("aroids", regions.plantGuideMatch("Botana", "blank", null) { error("unneeded names read") }.guide?.id)
    }
}
