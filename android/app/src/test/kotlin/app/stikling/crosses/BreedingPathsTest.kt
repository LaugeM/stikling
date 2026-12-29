package app.stikling.crosses

import org.junit.Assert.*
import org.junit.Test

class BreedingPathsTest {
    @Test fun resolvesEachOfTheTenPagesAndAllThreeIndexes() {
        val pages = mapOf("crosses" to "crosses", "crosses/a" to "cross", "crosses/a/edit" to "crossEdit",
            "crosses/a/pair" to "pair", "crosses/a/compare?ids=b,c" to "compare", "seedlots" to "lots",
            "seedlots/l" to "lot", "seedlots/l/edit" to "lotEdit", "pollen" to "pollen", "pollen/p/edit" to "pollenEdit")
        for ((path, kind) in pages) {
            assertEquals(path, kind, breedingPagePath(path)?.name)
            assertEquals("breeding:$path", breedingDestination(path) { error("not a form id") })
        }
        assertEquals("b,c", breedingPagePath("/crosses/a/compare?ids=b,c")?.ids)
    }

    @Test fun plantEntryAndTodaysStoredSampleAreNotInterchangeable() {
        assertEquals(BreedingRoute("crossEdit", pod = "pl"), breedingPagePath("crosses/new?pod=pl"))
        assertEquals(BreedingRoute("crossEdit", donor = "pl"), breedingPagePath("crosses/new?pollen=pl"))
        assertEquals(BreedingRoute("pollenEdit", pod = "pl"), breedingPagePath("pollen/new?plant=pl"))
        assertEquals(BreedingRoute("crossEdit", pod = "pl", stored = "sample"),
            breedingPagePath("crosses/new?pod=pl&stored=sample"))
    }

    @Test fun preserveTheLotWhenSowingAndOpenTheRequestedRecordNotTheList() {
        assertEquals(BreedingRoute("lotEdit", cross = "x", another = true), breedingPagePath("seedlots/new?cross=x&another=true"))
        assertEquals("sow:lot|form", breedingDestination("propagations/new?lot=lot") { "form" })
        assertEquals("plant:p", breedingDestination("/plants/p") { error("not a new form") })
        assertEquals("propagation:b", breedingDestination("propagations/b") { error("not a new form") })
        assertEquals("breedingSeller:s", breedingDestination("sellers/s") { error("not a new form") })
    }

    @Test fun aSavedNewCrossReturnsToItsPlantWhileReadingKeepsTheOriginalCrossOnTheStack() {
        val pages = mutableListOf("plant:p", "breeding:crosses/new?pod=p")
        fun follow(href: String) = followBreedingLink(pages.last().removePrefix("breeding:"), href, { "form" },
            { pages.add(it) }, { next -> pages.removeAt(pages.lastIndex); if (next != null) pages.add(next) }, pages.getOrNull(pages.lastIndex - 1))
        follow("crosses/a")
        assertEquals(listOf("plant:p", "breeding:crosses/a"), pages)
        follow("crosses/a")
        assertEquals(2, pages.size)
        follow("seedlots/l")
        assertEquals("breeding:seedlots/l", pages.removeAt(pages.lastIndex))
        assertEquals("breeding:crosses/a", pages.removeAt(pages.lastIndex))
        assertEquals(listOf("plant:p"), pages)
    }

    @Test fun aStaleComparisonReturnsToItsExistingCrossAndTheNextBackReturnsToTheList() {
        val pages = mutableListOf("breeding:crosses", "breeding:crosses/a", "breeding:crosses/a/compare?ids=b,c")
        followBreedingLink(pages.last().removePrefix("breeding:"), "crosses/a", { "form" },
            { pages.add(it) }, { next -> pages.removeAt(pages.lastIndex); if (next != null) pages.add(next) }, pages.getOrNull(pages.lastIndex - 1))
        assertEquals(listOf("breeding:crosses", "breeding:crosses/a"), pages)
        pages.removeAt(pages.lastIndex)
        assertEquals(listOf("breeding:crosses"), pages)
    }

    @Test fun aStaleComparisonWithNoExistingCrossReplacesTheInvalidPage() {
        val pages = mutableListOf("breeding:crosses", "breeding:crosses/a/compare?ids=b,c")
        followBreedingLink(pages.last().removePrefix("breeding:"), "crosses/a", { "form" },
            { pages.add(it) }, { next -> pages.removeAt(pages.lastIndex); if (next != null) pages.add(next) }, pages.getOrNull(pages.lastIndex - 1))
        assertEquals(listOf("breeding:crosses", "breeding:crosses/a"), pages)
        pages.removeAt(pages.lastIndex)
        assertEquals(listOf("breeding:crosses"), pages)
    }

    @Test fun removingARecordAlsoLeavesItsOwnPage() {
        val list = "breeding:seedlots"
        assertEquals(2, pagesOfRemoved(listOf(list, "breeding:seedlots/a", "breeding:seedlots/a/edit"), "seedlots/a/edit"))
        // Opened from a plant, from another record, and straight into the form
        assertEquals(2, pagesOfRemoved(listOf("plant:p", "breeding:crosses/a", "breeding:crosses/a/edit"), "crosses/a/edit"))
        assertEquals(1, pagesOfRemoved(listOf("breeding:crosses/a", "breeding:seedlots/a/edit"), "seedlots/a/edit"))
        assertEquals(1, pagesOfRemoved(listOf("breeding:pollen", "breeding:pollen/a/edit"), "pollen/a/edit"))
    }

    @Test fun unknownAndMalformedDestinationsNeverFallIntoTheBatchRouter() {
        for (bad in listOf("https://example.invalid", "crosses/", "pollen/p/edit/extra", "crosses/../pair",
            "seedlots/new/not-valid", "propagations/new?lot=", "sellers/a|b", "pollen/p/trash", "not-a-page")) {
            assertNull(bad, breedingDestination(bad) { error("not valid") })
        }
    }
}
