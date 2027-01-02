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
class TodayButtonPlanTest {
    private val space = MainSpaces.collection
    private val person = MainSpaces.person
    private val day = LocalDate.parse("2026-11-01")
    private val now = Instant.parse("2026-11-01T12:00:00Z")
    private fun id(n: Int) = "20000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private val ctx = WriteContext(space, now, TimeZone.UTC, id(91)) { id(95) }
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
    private suspend fun currentUndo(key: String, until: LocalDate): BoardAction.UndoWaterDelay =
        BoardAction.UndoWaterDelay(key, until, checkNotNull(data().putOffs.waterReceiptStamp(key, until)))

    private suspend fun data() = TodayLoader(db, person).load(space, day, TimeZone.UTC)
    private suspend fun targets(): TodayButtonTargets {
        val data = data()
        return TodayButtonTargets.of(data, TodaySections.forDay(data, day, TimeZone.UTC, now).shown())
    }

    @Test fun notThisYearForBringingInHidesTheWholeListUntilTheDayAfterItsWindow() = runTest {
        db.put("places", 7, """"name":"Patio","outdoors":true""")
        db.put("places", 8, """"name":"Hall"""")
        db.put("plants", 1, """"nickname":"Lemon","placeId":"${id(7)}"""")
        val settings = RawRecord.read(person, "settings", """{"id":"${app.stikling.core.model.SETTINGS_ID}","firstFrost":"11-05"}""")
        db.records[settings.key] = settings
        val item = "bringIn:${TodayButtonTargets.SeasonRow}"
        val target = targets().later.getValue(item)
        assertEquals(Skip(SkipKind.Year, FrostDates.bringInKey(LocalDate(2026, 11, 5)), LocalDate(2026, 11, 20)), target.skip)
        val skip = BoardAction.Delay(item, target, days = null)
        assertFailsWith<IllegalArgumentException> { act(skip, CollectionRole.Helper) }
        assertEquals(1, act(skip))
        assertFailsWith<BoardChanged> { act(skip) }
        val held = db.list(space, "putOffs").single()
        assertEquals(PutOffs.id("bring-in:2026"), held.key.id)
        assertEquals(JsonPrimitive("2026-11-20"), held.data.webField("until"))
        assertTrue(targets().later.filterKeys { it.startsWith("bringIn:") }.isEmpty())
    }

    @Test fun notThisWinterHidesTheNoteUntilTheDayAfterTheSeasonAndNotThisYearHidesPutOutUntilItsEnd() = runTest {
        db.put("places", 7, """"name":"Patio","outdoors":true""")
        db.put("places", 8, """"name":"Hall"""")
        db.put("plants", 1, """"nickname":"Fern","placeId":"${id(8)}","likesLight":"DirectSun"""")
        val settings = RawRecord.read(person, "settings",
            """{"id":"${app.stikling.core.model.SETTINGS_ID}","lastFrost":"10-25"}""")
        db.records[settings.key] = settings
        val season = checkNotNull(data().let { TodaySections.forDay(it, day, TimeZone.UTC, now).shown().winterLightSeason })
        val light = targets().later.getValue("winterLight:${TodayButtonTargets.SeasonRow}")
        assertEquals(Skip(SkipKind.Winter, WinterLight.key(season.start), WinterLight.putOffUntil(season)), light.skip)
        assertEquals(1, act(BoardAction.Delay("winterLight:${TodayButtonTargets.SeasonRow}", light, null)))
        assertEquals(JsonPrimitive(WinterLight.putOffUntil(season).toString()), db.list(space, "putOffs").single().data.webField("until"))
        assertTrue(targets().later.filterKeys { it.startsWith("winterLight:") }.isEmpty())

        // The same for the plants to put out again, on a day inside their weeks after the last frost
        db.put("timeline", 21, """"subjectId":"${id(1)}","subjectType":"Plant","kind":"Change","occurredAt":"2026-06-01T12:00:00Z","lines":[{"key":"MovedFromTo","args":[{"text":"Patio"},{"text":"Hall"}]}]""")
        val out = targets().later.getValue("putOut:${TodayButtonTargets.SeasonRow}")
        assertEquals(Skip(SkipKind.Year, "put-out:2026", LocalDate.parse("2026-11-23")), out.skip)
        assertEquals(1, act(BoardAction.Delay("putOut:${TodayButtonTargets.SeasonRow}", out, null)))
        assertEquals(JsonPrimitive("2026-11-23"), db.list(space, "putOffs").last().data.webField("until"))
    }

    @Test fun notThisFloweringHidesOnlyThisPeriodWithoutChangingAMarkCrossOrPollen() = runTest {
        val since = day.plusDays(-5)
        for (n in 1..2) {
            db.put("plants", n, """"nickname":"Flower $n","genus":"Hoya"""")
            db.put("floweringMarks", 10 + n, """"plantId":"${id(n)}","stage":"Buds","on":"$since"""")
        }
        db.put("pollen", 40, """"fromName":"Donor","genus":"Hoya","collectedOn":"$since","future":"keep"""")
        val key = PutOffs.pollen(id(1), since)
        val item = "flowers:${id(1)}"
        val target = targets().later.getValue(item)
        assertEquals(Skip(SkipKind.Flowering, key, LocalDate(2027, 11, 1)), target.skip)
        val skip = BoardAction.Delay(item, target, days = null)
        val original = db.records.toMap()
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertFailsWith<IllegalArgumentException> { act(skip, role) }
            assertEquals(original, db.records)
        }
        assertEquals(1, act(skip))
        assertFailsWith<BoardChanged> { act(skip) }
        val held = db.list(space, "putOffs").single()
        assertEquals(PutOffs.id(key), held.key.id)
        assertEquals(JsonPrimitive("2027-11-01"), held.data.webField("until"))
        assertEquals(original, db.records - held.key)
        assertNull(targets().later[item])
        assertNotNull(targets().later["flowers:${id(2)}"])

        db.put("floweringMarks", 21, """"plantId":"${id(1)}","stage":"InFlower","on":"${day.plusDays(-3)}"""")
        assertNull(targets().later[item])
        db.put("floweringMarks", 22, """"plantId":"${id(1)}","stage":"Done","on":"${day.plusDays(-2)}"""")
        db.put("floweringMarks", 23, """"plantId":"${id(1)}","stage":"Buds","on":"$day"""")
        assertEquals(PutOffs.pollen(id(1), day), targets().later.getValue(item).key)
        assertFailsWith<BoardChanged> { act(skip) }
        assertEquals(listOf(held), db.list(space, "putOffs"))
    }

    @Test fun allEmptiedTouchesOnlyTheShownLogsAndRejectsAnAlreadyChangedGroup() = runTest {
        for (i in 1..2) {
            db.put("plants", i, """"nickname":"Pot $i","outerPotId":"${id(50+i)}"""".trimIndent())
            db.put("careLogs", 10+i, """"plantId":"${id(i)}","kind":"Watered","occurredOn":"$day","createdAt":"2026-11-01T09:00:00Z","future":42""")
        }
        val both = targets().pots
        assertEquals(2, both.size)
        assertFailsWith<IllegalArgumentException> { act(BoardAction.Empty(both), CollectionRole.Helper) }
        assertEquals(1, act(BoardAction.Empty(both.filterKeys { it == id(1) })))
        assertFailsWith<BoardChanged> { act(BoardAction.Empty(both)) }
        val left = targets().pots
        assertEquals(mapOf(id(2) to id(12)), left)
        assertEquals(1, act(BoardAction.Empty(left)))
        assertTrue(targets().pots.isEmpty())
        assertTrue(db.list(space, "careLogs").all { it.data.webField("future") == JsonPrimitive(42) })
    }

    @Test fun helperCanChangeWaterOnceButViewerCannotAndHistoryKeepsItsAuthor() = runTest {
        db.put("propagations", 5, """"nickname":"Glass","startedOn":"2026-10-12","medium":"Water","waterChangeDays":3""")
        val cmd = BoardAction.Changed(id(5), null)
        assertTrue(id(5) in targets().changeWater)
        assertFailsWith<IllegalArgumentException> { act(cmd, CollectionRole.Viewer) }
        assertEquals(1, act(cmd, CollectionRole.Helper))
        assertFailsWith<BoardChanged> { act(cmd, CollectionRole.Helper) }
        assertEquals(emptyMap(), targets().changeWater)
        val log = db.list(space, "propagationCareLogs").single()
        assertEquals(JsonPrimitive("ChangedWater"), log.data.webField("kind"))
        assertEquals(JsonPrimitive(id(91)), log.data.webField("createdBy"))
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

    @Test fun twoPostponementsSurviveFurtherCareAndReloadAndOnlyTheChosenOneIsUndone() = runTest {
        twoWateringPlants()
        db.put("propagations", 5, """"nickname":"Glass","startedOn":"2026-10-12","medium":"Water","waterChangeDays":3""")
        val reminders = targets().later
        val a = "water:${id(1)}"
        val b = "water:${id(2)}"
        val first = reminders.getValue(a)
        val second = reminders.getValue(b)
        assertEquals(1, act(BoardAction.Delay(a, first, 1)))
        assertEquals(1, act(BoardAction.Delay(b, second, 7)))
        assertEquals(1, act(BoardAction.Changed(id(5), null)))
        suspend fun holds() = data().let { it.putOffs.waterEnds(it, day) }
        assertEquals(mapOf(id(1) to (first.key to day.plusDays(1)), id(2) to (second.key to day.plusDays(7))), holds())
        assertEquals(1, act(currentUndo(first.key, day.plusDays(1))))
        assertTrue(a in targets().later); assertFalse(b in targets().later)
        assertEquals(mapOf(id(2) to (second.key to day.plusDays(7))), holds())
        assertEquals(18, db.list(space, "careLogs").size)
    }

    @Test fun anEasyDayHidesRepliesAndRefusesAnAlreadyOpenedUndoWithoutClearingItsExpiry() = runTest {
        twoWateringPlants()
        val row = "water:${id(1)}"
        val target = targets().later.getValue(row)
        val until = day.plusDays(3)
        assertEquals(1, act(BoardAction.Delay(row, target, 3)))
        val undo = currentUndo(target.key, until)
        fun easy(on: Boolean) {
            val value = if (on) """"$day"""" else "null"
            val settings = RawRecord.read(person, "settings", """{"id":"$SETTINGS_ID","wateringReminder":true,"easyDay":$value}""")
            db.records[settings.key] = settings
        }
        suspend fun allowsReplies() = TodaySections.forDay(data(), day, TimeZone.UTC, now).shown().allowsWaterReplies
        easy(true)
        assertFalse(allowsReplies())
        assertFailsWith<BoardChanged> { act(undo) }
        assertEquals(until, data().putOffs.endedOn(target.key))
        easy(false)
        assertTrue(allowsReplies())
        assertEquals(target.key to until, data().let { it.putOffs.waterEnds(it, day) }[id(1)])
        assertEquals(1, act(undo))
        assertEquals(target, targets().later[row])
    }

    @Test fun undoOnlyBringsBackThatPlantAndCannotUndoANewerPostponement() = runTest {
        twoWateringPlants()
        val row = "water:${id(1)}"
        val target = targets().later.getValue(row)
        val until = day.plusDays(3)
        val delay = BoardAction.Delay(row, target, 3)
        assertEquals(1, act(delay))
        val undo = currentUndo(target.key, until)
        assertTrue("water:${id(2)}" in targets().later)
        assertNull(targets().later[row])
        assertEquals(1, act(undo))
        assertEquals(target, targets().later[row])
        assertFailsWith<BoardChanged> { act(undo) }
        assertEquals(1, act(delay.copy(days = 7)))
        assertFailsWith<BoardChanged> { act(undo) }
        assertEquals(day.plusDays(7), data().putOffs.endedOn(target.key))
        assertEquals(18, db.list(space, "careLogs").size)
        val newer = currentUndo(target.key, day.plusDays(7))
        db.put("careLogs", 81, """"plantId":"${id(1)}","kind":"Watered","occurredOn":"$day"""")
        assertFailsWith<BoardChanged> { act(newer) }
    }

    @Test fun oneIntervalCanWaitAndNextOccurrenceOrNewDateCannotBeAnsweredByTheOldButton() = runTest {
        for (n in 1..2) db.put("plants", n, """"nickname":"Paper $n"""")
        db.put("careIntervals", 9, """"startsOn":"2026-10-01","kind":"Fertilised","every":2,"unit":"Days","scope":"Everywhere"""")
        val before = targets().later.filterKeys { it.startsWith("care:") }
        assertEquals(2, before.size)
        val (row, target) = before.entries.first()
        val cmd = BoardAction.Delay(row, target, 3)
        assertFailsWith<IllegalArgumentException> { act(cmd, CollectionRole.Helper) }
        assertFailsWith<BoardChanged> { planTodayButton(db, person, LocalDate.parse("2026-10-31"), cmd, CollectionRole.Editor, ctx) }
        assertEquals(1, act(cmd))
        assertFailsWith<BoardChanged> { act(cmd) }
        assertEquals(before.keys - row, targets().later.keys.filter { it.startsWith("care:") }.toSet())
        assertTrue(db.list(space, "careLogs").isEmpty())
        val record = db.list(space, "putOffs").single()
        assertEquals(PutOffs.id(target.key), record.key.id)
        assertEquals(JsonPrimitive("2026-11-04"), record.data.webField("until"))
    }

    @Test fun usesTheLanguageOfTheBoardWhenTwoRoomsAreEquallyDue() = runTest {
        db.put("places", 7, """"name":"Zebra"""")
        db.put("places", 8, """"name":"Åben"""")
        for (n in 1..2) db.put("plants", n, """"nickname":"Fern $n","placeId":"${id(n + 6)}"""")
        val settings = RawRecord.read(person, "settings",
            """{"id":"${app.stikling.core.model.SETTINGS_ID}","dailyRound":true}""")
        db.records[settings.key] = settings
        val data = data()
        val s = TodaySections.forDay(data, day, TimeZone.UTC, now, language = "da").shown()
        val room = checkNotNull(s.roundSuggestion).room.id
        val row = "round:$room"
        val target = TodayButtonTargets.of(data, s).later.getValue(row)
        assertEquals(1, planTodayButton(db, person, day, BoardAction.Delay(row, target, 1),
            CollectionRole.Editor, ctx, language = "da").size)
    }

    @Test fun lostSelectionChangedInAnotherRoomOrOnAnotherDeviceIsNeverSilentlyOverwritten() = runTest {
        db.put("places", 7, """"name":"North"""")
        fun plant(n: Int, since: String = "") = db.put("plants", n,
            """"nickname":"Paper $n","placeId":"${id(7)}","attention":{"reason":"Rotate","since":"2026-10-01"}$since""")
        plant(1); plant(2)
        db.put("awayStretches", 8, """"from":"2026-10-25","until":"$day","kind":"Away"""")
        val opened = LostWatering.selection(data(), id(7))
        val cmd = BoardAction.Reset(id(7), LostMode.StartOver, null, opened)
        plant(1, ""","wateringSince":"2026-10-31"""")
        assertFailsWith<BoardChanged> { act(cmd) }
        assertNull(db.records[RecordKey(space, "plants", id(2))]!!.data.webField("wateringSince"))
        val reviewed = cmd.copy(opened = LostWatering.selection(data(), id(7)))
        plant(3)
        assertFailsWith<BoardChanged> { act(reviewed) }
        val final = reviewed.copy(opened = LostWatering.selection(data(), id(7)))
        assertEquals(3, act(final))
        assertEquals(0, act(final))
        assertEquals(0, db.list(space, "careLogs").size)
    }

    @Test fun aPlacePageResetsOnlyItsOwnPlantsAndOnAnyDayWithoutAnAwayStretch() = runTest {
        db.put("places", 7, """"name":"North"""")
        db.put("places", 8, """"name":"South"""")
        db.put("plants", 1, """"nickname":"Fern","placeId":"${id(7)}","wateringSince":"2026-10-01"""")
        db.put("plants", 2, """"nickname":"Ivy","placeId":"${id(8)}","wateringSince":"2026-10-01"""")
        val cmd = BoardAction.Reset(id(7), LostMode.StartOver, null, LostWatering.selection(data(), id(7)))
        assertEquals(listOf(id(1)), cmd.opened.map { it.id })
        assertEquals(1, act(cmd))
        assertEquals(JsonPrimitive("$day"), db.records[RecordKey(space, "plants", id(1))]!!.data.webField("wateringSince"))
        assertEquals(JsonPrimitive("2026-10-01"), db.records[RecordKey(space, "plants", id(2))]!!.data.webField("wateringSince"))
        assertEquals(0, act(cmd))
    }
}
