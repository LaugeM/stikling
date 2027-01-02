package app.stikling.core.plants

import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storedRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the profile says about water, humid air, the season and the rest, read from the plant as it is stored. */
class ProfileCareFactsTest {
    private val id = "00000000-0000-4000-8000-000000000002"
    private suspend fun read(fields: String, role: CollectionRole = CollectionRole.Viewer, language: String = "en"): ProfileCareFacts {
        val empty = TodayStore(JsonObject(emptyMap()))
        val store = object : RecordStore by empty {
            override suspend fun list(space: RecordSpace, kind: String) =
                if (kind == "plants") listOf(storedRecord(space, kind, """{"id":"$id","nickname":"Fern"$fields}""", false))
                else emptyList()
            override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
                list(space, kind).filter { it.key.id in ids }
        }
        return PlantReader(store, empty.space, TimeZone.UTC)
            .page(id, language, null, role, LocalDate(2026, 12, 31))!!.profileCare
    }

    @Test fun onlyWhatIsSetIsShownAndNothingSetLeavesTheRowsOut() = runTest {
        assertEquals(ProfileCareFacts(null, null, null, null), read(""))
        assertEquals(false, read("").any)
        val set = read(""","likesWater":"EvenlyMoist","likesHumidity":"High","growingSeason":"Winter","restHow":"Drier"""")
        assertEquals(ProfileCareFacts(2, 2, 1, 1), set)
        assertEquals(true, set.any)
    }

    @Test fun theRestIsOnlySaidWhenTheSeasonRests() = runTest {
        assertEquals(1, read(""","growingSeason":"Summer","restHow":"Drier"""").restSaid)
        assertEquals(1, read(""","growingSeason":"Winter","restHow":"Drier"""").restSaid)
        assertEquals(null, read(""","growingSeason":"NoRest","restHow":"Drier"""").restSaid)
        assertEquals(1, read(""","restHow":"Drier"""").rest)
        assertEquals(null, read(""","restHow":"Drier"""").restSaid)
    }

    @Test fun aNumberFromANewerVersionIsKeptSoItCanBeShown() = runTest {
        assertEquals(ProfileCareFacts(91, null, null, null), read(""","likesWater":91""""))
        assertEquals(ProfileCareFacts(null, -1, null, null), read(""","likesHumidity":-1""""))
    }
}
