package app.stikling.core.backup

import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class ArchivePhotoListTest {
    private fun store(vararg extra: String): TodayStore {
        val rows = extra.mapIndexed { index, fields ->
            """{"id":"a1000000-0000-4000-8000-00000000000$index",$fields}"""
        }
        return TodayStore(Json.parseToJsonElement("""{"photos":[${rows.joinToString(",")}]}""").jsonObject)
    }
    private val photos = ArchivePhotoList(TimeZone.UTC)

    @Test fun emptyAndOnlyRemovedAreEmptyButTheLastWebSpellingCanBringAPhotoBack() = runTest {
        val empty = store()
        assertEquals(0, photos.count(empty, empty.space))
        val gone = store(""""DeLeTeDaT":"2024-03-01T00:00:00Z"""")
        assertEquals(0, photos.count(gone, gone.space))
        val live = store(""""deletedAt":"2024-03-01T00:00:00Z","DeletedAt":null""")
        assertEquals(1, photos.count(live, live.space))
    }
    @Test fun aValidExactSyncTombstoneWinsOverALaterNullSpellingOnlyForTheSameId() = runTest {
        val records = store(
            """"updatedAt":"2026-01-03T00:00:00Z","deletedAt":"2026-01-02T00:00:00Z","DeletedAt":null""",
            """"updatedAt":"2026-01-03T00:00:00Z"""",
            """"UpdatedAt":"2026-01-03T00:00:00Z","deletedAt":"2026-01-02T00:00:00Z","DeletedAt":null""",
            """"updatedAt":"2026-01-03T00:00:00Z","deletedAt":"2026-01-02T00:00:00Z","DeletedAt":null,"Id":"a1000000-0000-4000-8000-000000000099"""",
        )
        assertEquals(3, photos.count(records, records.space))
        val mismatchedId = Json.parseToJsonElement(
            """{"id":"a1000000-0000-4000-8000-000000000000","updatedAt":"2026-01-03T00:00:00Z","deletedAt":"2026-01-02T00:00:00Z","Id":"a1000000-0000-4000-8000-000000000099","DeletedAt":null}""",
        ).jsonObject
        assertTrue(photos.isLive(mismatchedId))
    }

    @Test fun dimensionsMustBeNumbersNotNumericText() = runTest {
        val good = store(""""width":12,"height":18,"frame":{"x":0.5,"y":0.5,"zoom":1}""")
        assertEquals(1, photos.count(good, good.space))
        for (bad in listOf(
            """"width":"12"""", """"height":"18"""",
            """"frame":{"x":"0.5","y":0.5,"zoom":1}""",
            """"frame":{"x":0.5,"y":"0.5","zoom":1}""",
            """"frame":{"x":0.5,"y":0.5,"zoom":"1"}""",
        )) {
            val data = store(""""description":"Other valid photo"""", bad)
            assertFails { photos.count(data, data.space) }
        }
    }

    @Test fun knownAndFutureNumericSubjectsAreReadableButMalformedKnownFieldsBlockTheWholeList() = runTest {
        // SubjectType uses JsonStringEnumConverter with its numeric form enabled;
        // the enum value does not need a name to survive a photo list read.
        val supported = store(""""subjectType":1""", """"subjectType":91""", """"subjectType":"91"""", """"subjectType":"plaNT"""")
        assertEquals(4, photos.count(supported, supported.space))
        for (bad in listOf(""""subjectType":"not-a-subject"""", """"width":"oops"""",
            """"frame":{"zOoM":false}""", """"receivedHistoryId":"broken"""")) {
            val data = store(""""description":"First"""", bad)
            assertFails { photos.count(data, data.space) }
        }
    }
    @Test fun aBadDateAfterAValidPhotoIsAnErrorNotACloudOrEmptyState() = runTest {
        val broken = store(""""description":"First"""", """"TakenAt":"not a date"""")
        assertFails { photos.count(broken, broken.space) }
    }
}
