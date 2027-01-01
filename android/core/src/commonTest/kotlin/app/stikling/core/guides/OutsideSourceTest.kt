package app.stikling.core.guides

import app.stikling.core.dictionary.RegionBook
import app.stikling.core.model.Pest
import app.stikling.core.names.PlantDictionary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class OutsideSourceTest {
    @Test fun allPestsIncludingOtherHaveTheirOwnPage() {
        for (pest in Pest.entries) {
            val page = OutsideSource.forPest(pest)
            assertEquals(if (pest == Pest.Other) "HouseplantPests" else pest.name, page.name)
        }
    }

    @Test fun onlyTwoContextualPagesHaveDanishAddresses() {
        assertEquals(setOf(OutsideSource.Scale, OutsideSource.HouseplantPests),
            OutsideSource.entries.filter { it.address("en") != it.address("da") }.toSet())
        for (lang in listOf("en", "da")) {
            val addresses = OutsideSource.entries.map { it.address(lang) }
            assertEquals(addresses.size, addresses.distinct().size)
            assertTrue(addresses.all { it.startsWith("https://") && '?' !in it })
        }
    }

    @Test fun genusSourcesPrecedeTheGroupAndNeverCrossGroups() {
        assertEquals(listOf(OutsideSource.AirPlants, OutsideSource.Bromeliads), forPlant(" tILLandsia ", " Bromeliaceae "))
        assertEquals(listOf(OutsideSource.MothOrchids, OutsideSource.Orchids), forPlant("Phalaenopsis", "Orchidaceae"))
        assertEquals(listOf(OutsideSource.VenusFlytrap, OutsideSource.Carnivorous), forPlant("Dionaea", null))
        assertEquals(listOf(OutsideSource.Bromeliads), forPlant("Dionaea", "Bromeliaceae"))
        assertEquals(listOf(OutsideSource.Bromeliads), forPlant("Guzmania", "Bromeliaceae"))
    }

    @Test fun groupMembershipIsNotTheDictionarysBroaderCollectionGrouping() {
        assertEquals(listOf(OutsideSource.Aroids), forPlant("Monstera", "Araceae"))
        assertEquals(listOf(OutsideSource.Hoyas), forPlant("\u0085hOYa ", "Apocynaceae"))
        assertEquals(listOf(OutsideSource.Ferns), forPlant("Pteris", null))
        assertEquals(listOf(OutsideSource.CactiSucculents), forPlant(null, "Cactaceae"))
        assertEquals(listOf(OutsideSource.PrayerPlants), forPlant("Goeppertia", null))
        for (name in listOf(null, " ", "Hoyaa", "Euphorbia", "https://example.invalid", "Hoya carnosa", "Phalaenopsis", "Tillandsia")) {
            assertTrue(forPlant(name, null).isEmpty(), name)
        }
        assertTrue(forPlant("Ficus", "Moraceae").isEmpty())
    }

    private fun forPlant(genus: String?, family: String?) =
        PlantGroupGuide.forName(genus, family)?.let { OutsideSource.forGroup(genus, it) }.orEmpty()

    private suspend fun RegionBook.plantOutsideSources(
        genus: String?, species: String?, qualifier: String?, dictionary: suspend () -> PlantDictionary,
    ): List<OutsideSource> {
        val match = plantGuideMatch(genus, species, qualifier, dictionary)
        return match.guide?.let { OutsideSource.forGroup(match.origin?.genus ?: genus, it) }.orEmpty()
    }

    private val regions = RegionBook.read("""{"genera":[
        {"name":"Tillandsia","family":"Bromeliaceae","species":{"testa":""}},
        {"name":"Old air","now":"Tillandsia"},
        {"name":"Old orchid","family":"Orchidaceae"},
        {"name":"No target","now":"Missing"}
    ]}""")
    private val names = PlantDictionary.read("""{"genera":[
        {"name":"Old orchid","synonyms":{"moved":"Tillandsia testa","lost":"Missing absent"}},
        {"name":"Old air","synonyms":{"testa":"Old orchid no"}}
    ]}""")
    private val air = listOf(OutsideSource.AirPlants, OutsideSource.Bromeliads)

    @Test fun plantedOldGenusOrKnownVarietyUsesTheRegionsBookOnly() = runTest {
        for (species in listOf(null, "testa", "testa var. narrow")) {
            assertEquals(air, regions.plantOutsideSources("Old air", species, null) { error("Already identified locally") })
        }
        for (qualifier in listOf("Sp", "Unknown")) {
            assertEquals(listOf(OutsideSource.Orchids), regions.plantOutsideSources("Old orchid", "moved", qualifier) { error("Hidden species") })
        }
    }

    @Test fun oldSpeciesCanPointToAnotherGenusButABrokenMoveKeepsTheOriginal() = runTest {
        assertEquals(air, regions.plantOutsideSources("Old orchid", "moved", null) { names })
        assertEquals(listOf(OutsideSource.Orchids), regions.plantOutsideSources("Old orchid", "lost", null) { names })
    }

    @Test fun missingRegionFallsBackToTheRawGenusNotTheNicknameOrAnInventedUrl() = runTest {
        assertEquals(listOf(OutsideSource.Hoyas), RegionBook.Empty.plantOutsideSources("Hoya", null, null) { error("Not needed") })
        for (name in listOf(null, "", "Unknown specimen", "No target")) {
            assertTrue(regions.plantOutsideSources(name, "Dionaea", null) { error("Not needed") }.isEmpty())
        }
    }
}
