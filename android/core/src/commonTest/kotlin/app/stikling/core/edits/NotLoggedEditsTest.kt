package app.stikling.core.edits

import app.stikling.core.care.NotLoggedStretch
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.*
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class NotLoggedEditsTest {
    private val id = "11111111-1111-1111-1111-111111111111"
    private val a = RecordSpace(RecordOwner.Collection, "alpha")
    private val b = RecordSpace(RecordOwner.Collection, "beta")
    private val key = RecordKey(a, "plants", id)
    private val ctx = WriteContext(a, Instant.parse("2026-12-10T12:00:00Z"), TimeZone.UTC, null) { error("No new records") }
    private fun d(n: Int) = LocalDate(2026, 12, n)
    private fun gap(from: Int, to: Int) = NotLoggedStretch(d(from), d(to))
    private fun raw(vararg gaps: String, extra: String = "") = RawRecord.read(a, "plants",
        """{"id":"$id","nickname":"Fern","futurePlant":{"big":9007199254740993},"NotLogged":[${gaps.joinToString()}]$extra}""")
    private fun entry(from: Int, to: Int, fields: String = "") =
        """{"From":"${d(from)}","TO":"${d(to)}"$fields}"""
    private fun typed(row: RawRecord) = RecordReader(ctx.zone).decode<Plant>(row.data)!!.notLogged
    private var record: RawRecord? = null
    private var writes = 0
    private var space = a
    private var editor = true
    private var beforeCommit: () -> Unit = {}
    private suspend fun apply(was: NotLoggedStretch = gap(1, 5), now: NotLoggedStretch = gap(2, 6)) =
        NotLoggedEdits.change(key, was, now, ctx, { space == a && editor }, { record }) { before, after, guard ->
            beforeCommit()
            guard()
            check(before == record)
            record = after; writes++
        }

    @Test fun profileShowsNewestByEndThenStartAndHandlesNoPeriods() {
        assertNull(newestNotLogged(emptyList()))
        assertEquals(gap(4, 8), newestNotLogged(listOf(gap(4, 8), gap(1, 8), gap(5, 6))))
    }

    @Test fun overlappingAndNewerPeriodsSurviveOneEditIncludingTheirForeignFields() = runTest {
        record = raw(entry(6, 10, ""","own":"later""""), entry(1, 5, ""","nested":{"a":[1,2]}"""), "null", entry(3, 7))
        assertEquals(NotLoggedResult.Saved, apply())
        assertEquals(listOf(gap(2, 6), gap(3, 7), gap(6, 10)), typed(record!!))
        val data = record!!.data
        assertEquals("9007199254740993", data.getValue("futurePlant").jsonObject.getValue("big").toString())
        assertEquals("""{"a":[1,2]}""", data.getValue("notLogged").jsonArray[0].jsonObject["nested"].toString())
        assertEquals(entry(6, 10, ""","own":"later""""), data.getValue("notLogged").jsonArray[2].toString())
        assertEquals(1, writes)
    }

    @Test fun collidingDatePairsKeepDistinctLaterFieldsRatherThanDroppingEither() = runTest {
        record = raw(entry(1, 5, ""","A":1"""), entry(2, 6, ""","B":2"""), entry(1, 5, ""","C":3"""))
        assertEquals(NotLoggedResult.Saved, apply())
        val only = record!!.data.getValue("notLogged").jsonArray.single().jsonObject
        assertEquals(setOf("from", "to", "A", "B", "C"), only.keys)
    }

    @Test fun differentForeignValuesOnCollidingPairsLeaveTheWholeRecordUntouched() = runTest {
        record = raw(entry(1, 5, ""","future":{"a":1}"""), entry(2, 6, ""","future":{"a":2}"""))
        val before = record
        assertEquals(NotLoggedResult.Changed, apply())
        assertEquals(before, record); assertEquals(0, writes)
    }

    @Test fun invalidDatesDoNotChangeAnExistingPeriod() = runTest {
        record = raw(entry(1, 5))
        for (pair in listOf(gap(2, 2), gap(4, 2), gap(4, 11))) {
            assertEquals(NotLoggedResult.Invalid, apply(now = pair))
        }
        assertEquals(NotLoggedResult.Saved, apply(now = gap(2, 10)))
        assertEquals(1, writes)
    }

    @Test fun missingChangedOrDeletedOriginalIsNotRecreated() = runTest {
        val at = "2026-12-05T00:00:00Z"
        for (row in listOf(null, raw(), raw(entry(2, 5)),
            raw(entry(1, 5), extra = ""","deletedAt":"$at""""),
            raw(entry(1, 5), extra = ""","deletedAt":"$at","DeletedAt":null"""),
            raw(entry(1, 5), extra = ""","deletedAt":null,"DeletedAt":"$at""""),
        )) {
            record = row
            assertEquals(NotLoggedResult.Changed, apply())
            assertEquals(row, record)
        }
        assertEquals(0, writes)
    }

    @Test fun aSecondTapOrUnchangedDatesDoNotCreateAnotherWrite() = runTest {
        record = raw(entry(1, 5))
        assertEquals(NotLoggedResult.Unchanged, apply(now = gap(1, 5)))
        assertEquals(NotLoggedResult.Saved, apply())
        assertEquals(NotLoggedResult.Changed, apply())
        assertEquals(1, writes)
    }

    @Test fun switchingToAnotherCollectionWithTheSameIdWhileOpenCannotWrite() = runTest {
        record = raw(entry(1, 5))
        space = b
        assertEquals(NotLoggedResult.Denied, apply())
        space = a; beforeCommit = { space = b }
        assertFailsWith<IllegalStateException> { apply() }
        assertEquals(0, writes)
    }

    @Test fun lostEditPermissionCannotWriteEvenAtCommit() = runTest {
        record = raw(entry(1, 5))
        editor = false
        assertEquals(NotLoggedResult.Denied, apply())
        editor = true; beforeCommit = { editor = false }
        assertFailsWith<IllegalStateException> { apply() }
        assertEquals(0, writes)
    }

    @Test fun concurrentEditAfterPlanIsNotOverwritten() = runTest {
        record = raw(entry(1, 5))
        beforeCommit = { record = raw(entry(1, 5), extra = ""","someoneElse":true""") }
        assertFailsWith<IllegalStateException> { apply() }
        assertEquals(0, writes); assertNotNull(record!!.data["someoneElse"])
    }

    @Test fun mismatchedWebIdentityOrPhysicalSpaceCannotBeEdited() = runTest {
        record = raw(entry(1, 5), extra = ""","Id":"22222222-2222-2222-2222-222222222222"""")
        assertEquals(NotLoggedResult.Changed, apply())
        record = RawRecord.read(b, "plants", raw(entry(1, 5)).json)
        assertEquals(NotLoggedResult.Changed, apply())
        assertEquals(0, writes)
    }
}
