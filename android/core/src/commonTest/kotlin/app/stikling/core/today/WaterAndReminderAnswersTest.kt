package app.stikling.core.today

import app.stikling.core.care.plusDays
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

/** Drive the same local planner invoked by the buttons, then reload Today from the changed raw records. */
class WaterAndReminderAnswersTest {
    private val space = MainSpaces.collection
    private val person = MainSpaces.person
    private val day = LocalDate.parse("2026-11-01")
    private val now = Instant.parse("2026-11-01T12:00:00Z")
    private fun id(n: Int) = "20000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private var next = 99
    private val ctx = WriteContext(space, now, TimeZone.UTC, id(91)) { id(++next) }
    private val db = Rows()

    private inner class Rows : RecordStore by TodayStore(JsonObject(emptyMap())) {
        val records = mutableMapOf<RecordKey, RawRecord>()
        fun put(kind: String, n: Int, fields: String) {
            val row = RawRecord.read(space, kind, """{"id":"${id(n)}",$fields}""")
            records[row.key] = row
        }
        override suspend fun list(space: RecordSpace, kind: String) =
            records.values.filter { it.key.space == space && it.key.kind == kind }
        override suspend fun find(key: RecordKey) = records[key]
        override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
            list(space, kind).filter { it.key.id in ids }
        fun apply(writes: List<RecordWrite>) {
            for (write in writes) when (write) {
                is RecordWrite.New -> records[write.record.key] = write.record
                is RecordWrite.Edit -> records[write.key] = records.getValue(write.key).editToSave(write.edits)
            }
        }
    }

    private suspend fun act(action: BoardAction, role: CollectionRole = CollectionRole.Editor): Int {
        val result = planTodayButton(db, person, day, action, role, ctx)
        db.apply(result)
        return result.size
    }
    private suspend fun data() = TodayLoader(db, person).load(space, day, TimeZone.UTC)
    private suspend fun targets(): TodayButtonTargets {
        val data = data()
        return TodayButtonTargets.of(data, TodaySections.forDay(data, day, TimeZone.UTC, now).shown())
    }

    private fun twoWateringPlants() {
        val settings = RawRecord.read(person, "settings", """{"id":"$SETTINGS_ID","wateringReminder":true}""")
        db.records[settings.key] = settings
        for (i in 1..2) {
            db.put("plants", i, """"nickname":"Fern $i"""")
            for (week in 1..9) db.put("careLogs", i * 10 + week,
                """"plantId":"${id(i)}","kind":"Watered","occurredOn":"${day.plusDays(i - 1 - 7 * week)}"""")
        }
    }

    private suspend fun click(action: BoardAction.AnswerWater, role: CollectionRole = CollectionRole.Editor): WaterTicket {
        val writes = planTodayButton(db, person, day, action, role, ctx)
        db.apply(writes)
        return action.receipt(day, writes)
    }

    @Test fun helperCanLogOnceButViewerCannotAndUndoNeverTouchesAnAdjacentWatering() = runTest {
        twoWateringPlants()
        val tap = BoardAction.AnswerWater(targets().water.getValue(id(1)), true)
        assertFailsWith<IllegalArgumentException> { click(tap, CollectionRole.Viewer) }
        val ticket = click(tap, CollectionRole.Helper)
        assertEquals(1, ticket.logs.size)
        assertFailsWith<BoardChanged> { click(tap, CollectionRole.Helper) }
        val mine = RecordKey(space, "careLogs", ticket.logs.keys.single())
        assertEquals(JsonPrimitive(id(91)), db.records.getValue(mine).data["createdBy"])
        db.put("careLogs", 84, """"plantId":"${id(1)}","kind":"Fertilised","occurredOn":"$day","createdAt":"2026-11-01T12:00:00Z","future":9""")
        assertEquals(1, act(BoardAction.UndoAnswer(ticket), CollectionRole.Helper))
        assertTrue(db.records.getValue(mine).isDeleted())
        assertFalse(db.records.getValue(RecordKey(space,"careLogs",id(84))).isDeleted())
        assertFailsWith<BoardChanged> { act(BoardAction.UndoAnswer(ticket)) }
    }

    @Test fun datesAndNewerReadingsBlockAStaleUndoAndKeepTheWait() = runTest {
        twoWateringPlants()
        val tap = BoardAction.AnswerWater(targets().water.getValue(id(1)), false, 5)
        assertFailsWith<IllegalArgumentException> { click(tap, CollectionRole.Helper) }
        val ticket = click(tap)
        val meter = RecordKey(space, "careLogs", ticket.logs.keys.single())
        assertEquals(JsonPrimitive(5), db.records.getValue(meter).data["moisture"])
        val key = checkNotNull(ticket.waitKey)
        val until = checkNotNull(ticket.waitUntil)
        assertEquals(until, data().putOffs.endedOn(key))
        suspend fun receiptStillShown() = data().let { ticket.stillApplies(it.careLogs.associateBy { log -> log.id },it.putOffs) }
        assertTrue(receiptStillShown())
        val row = db.records.getValue(meter)
        db.records[meter] = row.edit(row.data.setEdits("updatedAt", JsonPrimitive("2026-11-01T13:00:00Z")))
        assertFalse(receiptStillShown())
        assertFailsWith<BoardChanged> { act(BoardAction.UndoAnswer(ticket)) }
        assertEquals(until, data().putOffs.endedOn(key))
        assertFalse(db.records.getValue(meter).isDeleted())
        db.records[meter] = row
        assertEquals(2, act(BoardAction.UndoAnswer(ticket)))
        assertTrue(db.records.getValue(meter).isDeleted())
        assertEquals(day, data().putOffs.endedOn(key))
    }

    @Test fun reservoirReadingStaysAfterUndoAndANewDeferralIsNotCancelled() = runTest {
        twoWateringPlants()
        db.put("plants", 1, """"nickname":"Reservoir","waterInOuterPot":true""")
        val cmd = BoardAction.AnswerWater(targets().water.getValue(id(1)), false, 50)
        val ticket = click(cmd)
        assertTrue(ticket.logs.isEmpty())
        val reservoir = db.list(space, "careLogs").single { it.data.webField("reservoirLevel") == JsonPrimitive(50) }
        val key = RecordKey(space,"putOffs",PutOffs.id(checkNotNull(ticket.waitKey)))
        val atFirst = db.records.getValue(key)
        db.records[key] = atFirst.edit(atFirst.data.setEdits("until", JsonPrimitive(day.plusDays(8).toString())))
        assertFailsWith<BoardChanged> { act(BoardAction.UndoAnswer(ticket)) }
        assertEquals(JsonPrimitive(day.plusDays(8).toString()), db.records.getValue(key).data["until"])
        db.records[key] = atFirst
        assertEquals(1, act(BoardAction.UndoAnswer(ticket)))
        assertEquals(reservoir.json, db.records.getValue(reservoir.key).json)
    }

    @Test fun aChangedFlagIsNotClearedByAnOldButtonAndReadersCannotAnswer() = runTest {
        fun flag(why: String) = db.put("plants", 1, """"nickname":"Fern","attention":{"reason":"$why","since":"2026-10-28"},"unknown":42""")
        flag("Leaves")
        val first = targets().completions.getValue("attention:${id(1)}").single()
        assertEquals(ReminderChoice.ClearPlant, first.choice)
        assertFailsWith<IllegalArgumentException> { act(BoardAction.Complete(first), CollectionRole.Viewer) }
        flag("Stem")
        assertFailsWith<BoardChanged> { act(BoardAction.Complete(first)) }
        val current = targets().completions.getValue("attention:${id(1)}").single()
        assertTrue(act(BoardAction.Complete(current)) > 0)
        val row = db.records.getValue(RecordKey(space,"plants",id(1)))
        assertEquals(JsonPrimitive(42),row.data["unknown"])
        assertTrue(targets().completions["attention:${id(1)}"].isNullOrEmpty())
        assertFailsWith<BoardChanged> { act(BoardAction.Complete(current)) }
    }
    @Test fun ordinaryDelayReceiptsCannotUndoANewerSameDaySameExpiryAnswer() = runTest {
        twoWateringPlants()
        // Device A postpones a plant with a four-day interval by one day.
        for (week in 1..9) db.put("careLogs", 10 + week,
            """"plantId":"${id(1)}","kind":"Watered","occurredOn":"${day.plusDays(-4 * week)}"""")
        val item = "water:${id(1)}"
        val delay = BoardAction.Delay(item, targets().later.getValue(item), 1)
        val written = planTodayButton(db, person, day, delay, CollectionRole.Editor, ctx)
        val a = checkNotNull(delay.waterDelayReceipt(written))
        db.apply(written)
        assertTrue(data().putOffs.hasWaterReceipt(a.key, a.until, a.stamp))
        assertEquals(1, act(a)) // B lifts A's postponement.
        val wet = click(BoardAction.AnswerWater(targets().water.getValue(id(1)), false))
        assertEquals(a.until, wet.waitUntil)
        assertEquals(a.key, wet.waitKey)
        assertNotEquals(a.stamp, wet.waitStamp)
        assertFalse(data().putOffs.hasWaterReceipt(a.key, a.until, a.stamp))
        val stored = db.records.getValue(RecordKey(space, "putOffs", PutOffs.id(a.key))).json
        assertFailsWith<BoardChanged> { act(a) }
        assertEquals(stored, db.records.getValue(RecordKey(space, "putOffs", PutOffs.id(a.key))).json)
        assertEquals(1, act(BoardAction.UndoAnswer(wet)))

        // Alternatively B postpones it again to exactly A's old expiry, but in a new revision.
        val replacement = planTodayButton(db, person, day, delay, CollectionRole.Editor, ctx)
        val b = checkNotNull(delay.waterDelayReceipt(replacement))
        db.apply(replacement)
        assertEquals(a.until, b.until)
        assertNotEquals(a.stamp, b.stamp)
        assertFailsWith<BoardChanged> { act(a) }
        assertTrue(data().putOffs.hasWaterReceipt(b.key, b.until, b.stamp))
        assertEquals(1, act(b))
    }

}
