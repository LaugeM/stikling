package app.stikling.core.plants

import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storedRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject

/** From actual stored plant/care JSON to the profile, including the web reader's field spellings. */
class PlantHarvestTest {
    private fun id(n: Int) = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private val rows = mutableListOf<String>()
    private fun log(n: Int, on: String, fields: String = "", plant: Int = 1, kind: String = "Harvested") {
        rows += """{"id":"${id(n)}","plantId":"${id(plant)}","kind":"$kind","occurredOn":"$on"$fields}"""
    }

    private suspend fun page(plant: Int = 1, role: CollectionRole = CollectionRole.Viewer, respell: Boolean = false): PlantPage {
        val empty = TodayStore(JsonObject(emptyMap()))
        val store = object : RecordStore by empty {
            override suspend fun list(space: RecordSpace, kind: String) = (when (kind) {
                "plants" -> listOf(1,2).map { """{"id":"${id(it)}","nickname":"Basil $it"}""" }
                "careLogs" -> rows
                else -> emptyList()
            }).map { storedRecord(space, kind, it, respell) }
            override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
                list(space, kind).filter { it.key.id in ids }
        }
        return PlantReader(store, empty.space, TimeZone.UTC).page(id(plant), "en", id(99), role, LocalDate(2026,12,31))!!
    }

    @Test fun changingTheLocalDayRecomputesTheCalendarYearNotARollingTwelveMonths() = runTest {
        log(10, "2024-12-31", ""","harvestAmount":100,"harvestUnit":"Pieces" """)
        log(11, "2025-01-01", ""","harvestAmount":1.1,"harvestUnit":"Grams" """)
        log(12, "2025-12-31", ""","harvestAmount":2.2,"harvestUnit":"Grams" """)
        log(13, "2026-01-01", ""","harvestAmount":4,"harvestUnit":"Pieces" """)
        val profile = page()
        val jan = LocalDate(2026,1,1)
        assertEquals(PlantHarvest(jan, 1, "1.1", "0"), profile.harvestOn(LocalDate(2025,5,1)))
        assertEquals(PlantHarvest(jan, 2,"3.3","0"), profile.harvestOn(LocalDate(2025,12,31)))
        assertEquals(PlantHarvest(jan, 1,"0","4"), profile.harvestOn(jan))
        assertEquals(PlantHarvest(jan, 0,"0","0"), profile.harvestOn(LocalDate(2027,1,1)))
    }

    @Test fun sumsTheTwoUnitsSeparatelyAndCountsUnmeasuredHarvestsForEveryRole() = runTest {
        log(10, "2026-02-01", ""","harvestAmount":28.349523125,"harvestUnit":"Grams" """)
        log(11, "2026-02-03", ""","harvestAmount":12,"harvestUnit":"Pieces" """)
        log(12, "2026-03-01")
        log(13, "2026-03-02", ""","harvestAmount":4""") // legacy diary display fallback is NOT a stored unit
        log(14, "2026-03-03", ""","harvestAmount":8,"harvestUnit":"Crates" """)
        log(15, "2026-03-04", ""","harvestAmount":7,"harvestUnit":0""") // nullable web enum reads strings only
        log(16, "2026-03-05", ""","harvestAmount":0.1,"harvestUnit":"0" """) // quoted numeric enum
        val last = LocalDate(2026,3,5)
        for (respelled in listOf(false, true)) for (role in CollectionRole.entries) {
            assertEquals(PlantHarvest(last, 7,"28.449523125","12"), page(role=role,respell=respelled).harvestOn(last))
        }
    }

    @Test fun aDeletedOrDifferentPlantsHarvestNeverCountsAndAnOwnKindDoesNotContribute() = runTest {
        val today = LocalDate(2026,12,31)
        assertNull(page().harvestOn(today))
        log(10, "2026-05-01", ""","harvestUnit":"Grams","harvestAmount":100,"deletedAt":"2026-05-02T00:00:00Z" """)
        log(11, "2026-06-01", ""","harvestUnit":"Pieces","harvestAmount":50""", plant=2)
        log(12, "2026-07-01", ""","harvestAmount":900,"harvestUnit":"Grams" """, kind="Rotated")
        assertNull(page().harvestOn(today))
        log(13, "2026-08-01", ""","ownKindId":"${id(80)}","harvestAmount":77,"harvestUnit":"Grams" """)
        // CareSummary.Latest can label an own kind; Harvests.ThisYear counts only actual harvests.
        assertEquals(PlantHarvest(LocalDate(2026,8,1), 0,"0","0"), page().harvestOn(today))
        assertEquals(PlantHarvest(LocalDate(2026,6,1), 1,"0","50"), page(2).harvestOn(today))
    }

    @Test fun acceptedDecimalInputsAndTotalsAreNeverRoundedThroughDouble() = runTest {
        val today = LocalDate(2026,12,31)
        log(10,"2026-04-04", ""","harvestAmount":9.007199254740992e15,"harvestUnit":"Grams" """)
        log(11,"2026-04-04", ""","harvestAmount":"0.05","harvestUnit":"Grams" """)
        log(12,"2026-04-04", ""","harvestAmount":2,"harvestUnit":"Pieces" """)
        assertEquals(PlantHarvest(LocalDate(2026,4,4), 3,"9007199254740992.05","2"), page().harvestOn(today))
    }
}
