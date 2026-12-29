package app.stikling.crosses

import app.stikling.core.crosses.BreedingPages
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class BreedingOriginTest {
    @Test fun allTenEntriesUseTheirExistingPathAndNewFormsKeepTheNewRoute() {
        for ((key, path) in mapOf(
            "crosses" to "crosses", "cross" to "crosses/example", "crossEdit" to "crosses/example/edit",
            "pair" to "crosses/example/pair", "compare" to "crosses/example/compare", "lots" to "seedlots",
            "lot" to "seedlots/example", "lotEdit" to "seedlots/example/edit",
            "pollen" to "pollen", "pollenEdit" to "pollen/example/edit",
        )) assertEquals(path, breedingLocalPath(key, "example"))
        assertEquals("crosses/new", breedingLocalPath("crossEdit", null))
        assertEquals("seedlots/new", breedingLocalPath("lotEdit", null))
        assertEquals("pollen/new", breedingLocalPath("pollenEdit", null))
    }

    @Test fun twoWaysToAPageShowDifferentParentsWithoutChangingItsRoute() {
        val trail = BreedingOrigin()
        trail.note("seedlots/new?cross=123&another=true", "North × South")
        val fromCross = trail.pending
        assertEquals("North × South", trail.takeTitle(breedingLocalPath("lotEdit", null), fromCross))
        assertEquals("", trail.takeTitle("seedlots", fromCross))
        trail.settled(fromCross)
        assertNull(trail.pending)
        trail.note("/seedlots/new", "Frøpartier")
        val fromList = trail.pending
        trail.settled(fromCross)
        assertSame(fromList, trail.pending)
        assertEquals("Frøpartier", trail.takeTitle("seedlots/new", fromList))
    }

    @Test fun movingBetweenTabsUsesTheirTitlesAndOtherFeaturesGetNoStaleTitle() {
        val trail = BreedingOrigin()
        trail.note("pollen", "Krydsdagbog")
        assertEquals("Krydsdagbog", trail.takeTitle("pollen", trail.pending))
        trail.note("seedlots", "Pollen")
        assertEquals("Pollen", trail.takeTitle("seedlots", trail.pending))
        trail.note("plants/a", "Frøpartier")
        assertNull(trail.pending)
    }

    private val pod = "a7110000-0000-4000-8000-000000000001"
    private val donor = "a7110000-0000-4000-8000-000000000002"
    private val missing = "a7110000-0000-4000-8000-000000000003"

    private fun pages(language: String, role: CollectionRole = CollectionRole.Editor): BreedingPages {
        val records = listOf(pod to "Begonia", donor to "Hoya").map { (id, name) ->
            RawRecord.read(MainSpaces.collection, "plants",
                buildJsonObject { put("id", id); put("nickname", name) }.toString())
        }
        return BreedingPages(MainSpaces.collection, records, TimeZone.UTC, language, role)
    }

    @Test fun directPlantEntrancesShowTheActualPlantNameWithNoHostWrapper() {
        for ((language, generic) in listOf("en" to "Plant", "da" to "Plante")) {
            val p = pages(language)
            assertEquals("Begonia", breedingPreferredParent(null, "pollenEdit", null, pod, null, p, generic))
            assertEquals("Begonia", breedingPreferredParent(null, "crossEdit", null, pod.uppercase(), null, p, generic))
            assertEquals("Hoya", breedingPreferredParent(null, "crossEdit", null, null, donor, p, generic))
        }
    }

    @Test fun loadingOrMissingPlantStillShowsPlantAndKnownParentWins() {
        val p = pages("da")
        assertEquals("Plante", breedingPreferredParent(null, "pollenEdit", null, pod, null, null, "Plante"))
        assertEquals("Plante", breedingPreferredParent(null, "crossEdit", null, missing, null, p, "Plante"))
        assertEquals("Hoya", breedingPreferredParent(null, "crossEdit", null, missing, donor, p, "Plante"))
        assertEquals("Krydsdagbog", breedingPreferredParent("Krydsdagbog", "pollenEdit", null, pod, null, p, "Plante"))
        assertEquals("Pollen", breedingPreferredParent("Pollen", "crossEdit", null, pod, null, p, "Plante"))
    }

    @Test fun familyReturnNamesTheFocusedFamilyAndNotItsPreviousFamilyInBothLanguagesForReaders() {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer, CollectionRole.Editor)) {
            for ((language, generic) in listOf("en" to "Family", "da" to "Familie")) {
                val p = pages(language, role)
                val format: (String) -> String = if (language == "da") { name -> "Familien til $name" }
                    else { name -> "$name's family" }
                // Related-family routes preserve an older display name; it is not the return destination from a cross.
                val family = "family:$donor?Begonia%20%7C%20South"
                val stack = mutableListOf("plant:$pod", "family:$pod", family, "breeding:crosses/a")
                assertEquals(format("Hoya"), breedingRecordParentTitle(stack[stack.lastIndex - 1], p,
                    if (language == "da") "Plante" else "Plant", generic, format))
                stack.removeAt(stack.lastIndex)
                assertEquals(family, stack.last())
                assertEquals(generic, breedingRecordParentTitle(family, null, "Plant", generic, format))
                assertEquals("Begonia", breedingRecordParentTitle("plant:$pod", p, "Plant", generic, format))
                assertNull(breedingRecordParentTitle("breeding:crosses", p, "Plant", generic, format))
            }
        }
    }

    @Test fun ordinaryListEntriesAndEditsKeepTheirPreviousFallback() {
        val p = pages("en")
        assertNull(breedingPreferredParent(null, "pollenEdit", null, null, null, p, "Plant"))
        assertNull(breedingPreferredParent(null, "crossEdit", null, null, null, p, "Plant"))
        assertNull(breedingPreferredParent(null, "crossEdit", "existing", pod, donor, p, "Plant"))
        assertNull(breedingPreferredParent(null, "pollenEdit", "existing", pod, null, p, "Plant"))
        assertNull(breedingPreferredParent(null, "crosses", null, pod, donor, p, "Plant"))
    }
}
