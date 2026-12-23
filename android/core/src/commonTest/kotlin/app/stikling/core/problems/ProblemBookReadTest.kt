package app.stikling.core.problems

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class ProblemBookReadTest {
    @Test
    fun aProblemRemovedBetweenReadsDoesNotBreakTheOpenBook() = runTest {
        val fixture = TodayStore(Json.parseToJsonElement("""
            {"problems":[{"id":"abcdef00-1234-4567-89ab-000000000001","note":"Saved earlier"}]}
        """).jsonObject)
        val store = object : RecordStore by fixture {
            var problemReads = 0

            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                if (kind == "problems" && ++problemReads > 1) return emptyList()
                fixture.reads.remove(kind)
                return fixture.list(space, kind)
            }
        }
        val reader = ProblemReader(store, fixture.space, fixture.person, TimeZone.UTC)
        val day = LocalDate(2026, 12, 21)

        assertEquals("Saved earlier", reader.load(day, "da").problems.single().note)
        assertEquals(emptyList(), reader.load(day, "da").problems)
    }

    @Test
    fun theBookKeepsTheLastSpellingOfAnImportedNoteAndUpdate() = runTest {
        val data = Json.parseToJsonElement("""
            {"problems":[{"id":"abcdef00-1234-4567-89ab-000000000001","note":"Earlier","Note":"Checked again"}],
             "problemUpdates":[{"id":"abcdef00-1234-4567-89ab-000000000002",
               "problemId":"abcdef00-1234-4567-89ab-000000000001","NOTE":"No new spots","DID":["MovedIt"]}]}
        """).jsonObject
        val fixture = TodayStore(data)
        val store = object : RecordStore by fixture {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                // Both Today and the detail view read these same rows.
                fixture.reads.remove(kind)
                return fixture.list(space, kind)
            }
        }
        val book = ProblemReader(store, fixture.space, fixture.person, TimeZone.UTC)
            .load(LocalDate(2026, 12, 21), "da")
        val problem = book.problems.single()
        assertEquals("Checked again", problem.note)
        assertEquals("No new spots", problem.updates.single().note)
        assertEquals(listOf("MovedIt"), problem.updates.single().did)
    }
}
