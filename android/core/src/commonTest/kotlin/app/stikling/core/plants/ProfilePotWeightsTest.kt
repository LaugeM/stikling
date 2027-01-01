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

/** Synthetic stored rows through the real profile reader, not through an editing or sharing route. */
class ProfilePotWeightsTest {
    private fun id(n: Int) = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private val whenWeighed = ""","weighedOn":"2026-10-10" """
    private fun log(n: Int, plant: Int, day: Int, kind: String = "Repotted", extra: String = "") =
        """{"id":"${id(n)}","plantId":"${id(plant)}","kind":"$kind","occurredOn":"2026-10-$day"$extra}"""

    private suspend fun read(fields: String, logs: List<String> = emptyList(),
        role: CollectionRole = CollectionRole.Viewer, language: String = "en"): ProfilePotWeights? {
        val empty = TodayStore(JsonObject(emptyMap()))
        val store = object : RecordStore by empty {
            override suspend fun list(space: RecordSpace, kind: String) = (when (kind) {
                "plants" -> listOf("""{"id":"${id(1)}","nickname":"Fern"$fields}""",
                    """{"id":"${id(2)}","nickname":"Mint"}""")
                "careLogs" -> logs
                else -> emptyList()
            }).map { storedRecord(space, kind, it, false) }
            override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
                list(space, kind).filter { it.key.id in ids }
        }
        return PlantReader(store, empty.space, TimeZone.UTC)
            .page(id(1), language, null, role, LocalDate(2026, 12, 31))!!.potWeights
    }

    @Test fun bothSingleWeightsAndTheUnsetStateAreDistinct() = runTest {
        assertNull(read(""))
        assertEquals(ProfilePotWeights(840, null, false), read(""","DryWeightGrams":840"""))
        assertEquals(ProfilePotWeights(null, 1320, false), read(""","WateredWeightGrams":1320"""))
        assertEquals(ProfilePotWeights(840, 1320, false),
            read(""","dryWeightGrams":500,"DryWeightGrams":840,"wateredWeightGrams":1320"""))
    }

    @Test fun onlyALaterLiveRepotOfThisPlantCounts() = runTest {
        val fields = ""","dryWeightGrams":840""" + whenWeighed
        val ignored = listOf(log(10, 1, 10), log(11, 2, 15), log(12, 1, 15, "Watered"),
            log(13, 1, 15, extra = ""","deletedAt":"2026-10-16T00:00:00Z" """))
        assertEquals(ProfilePotWeights(840, null, false), read(fields, ignored))
        for (role in CollectionRole.entries) for (language in listOf("da", "en"))
            assertEquals(ProfilePotWeights(840, null, true), read(fields, ignored + log(14, 1, 11), role, language))
    }

    @Test fun withoutAWeighingDateAnExistingWeightDoesNotWarn() = runTest {
        assertEquals(ProfilePotWeights(null, 240, false), read(""","wateredWeightGrams":240""", listOf(log(10,1,18))))
    }
}
