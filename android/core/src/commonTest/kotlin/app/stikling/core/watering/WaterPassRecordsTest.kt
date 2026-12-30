package app.stikling.core.watering

import app.stikling.core.settings.WaterCheck
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** The same recipe the page uses: load a local collection, show the selected rooms and apply only the tap's writes. */
class WaterPassRecordsTest {
    private val zone = TimeZone.UTC
    private var now = Instant.parse("2026-02-01T10:00:00Z")
    private val clock = object : Clock { override fun now() = now }
    private val space = MainSpaces.collection
    private fun id(n: Int) = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private val rows = mutableMapOf<RecordKey, RawRecord>()
    private val store = object : RecordStore by TodayStore(JsonObject(emptyMap())) {
        override suspend fun list(space: RecordSpace, kind: String) = rows.values.filter { it.key.space == space && it.key.kind == kind }
        override suspend fun find(key: RecordKey) = rows[key]
    }
    private fun put(kind: String, n: Int, fields: String = "") {
        val raw = RawRecord.read(space, kind, """{"id":"${id(n)}"$fields}""")
        rows[raw.key] = raw
    }
    private fun plant(n: Int = 1, extra: String = "") = put("plants", n, ""","nickname":"P$n","placeId":"${id(50)}"$extra""")
    private fun feed(n: Int) = put("feeds", n, ""","name":"F$n","products":[{"name":"Bottle","amount":2}]""")
    private fun cutting(n: Int, medium: String) = put("propagations", n,
        ""","nickname":"C$n","placeId":"${id(50)}","medium":"$medium","startedOn":"2026-01-01"""".trimEnd() )
    private fun engine(role: CollectionRole = CollectionRole.Editor): WaterPassRecords {
        val personId = id(100).takeUnless { role == CollectionRole.Editor }
        val person = personId?.let { RecordSpace(RecordOwner.Person, it) } ?: MainSpaces.person
        return WaterPassRecords(store, space, person, personId, role, ReadRecords(), "en", clock) { zone }
    }
    private fun visit(b: WaterBook) = WaterVisit(b.day.toString(), "rooms/test", WaterStage.List, listOf(id(50)))
    private fun WaterBook.card(v: WaterVisit, n: Int, batch: Boolean = false): WaterCard {
        val group = groups(v).single()
        return if (batch) WaterCard(cutting = group.cuttings.single { it.propagation.id == id(n) })
            else WaterCard(row = group.rows.single { it.plant.id == id(n) })
    }
    private fun commit(writes: List<RecordWrite>) {
        for (write in writes) when (write) {
            is RecordWrite.New -> rows[write.record.key] = write.record
            is RecordWrite.Edit -> rows[write.key] = checkNotNull(rows[write.key]).editToSave(write.edits)
        }
    }
    private fun live(kind: String) = rows.values.filter { it.key.kind == kind && !it.isDeleted() }

    @Test fun roomPassLogsExactlyThePickedFeedUndoesThePairAndIgnoresASecondTapOrGonePlant() = runTest {
        put("places", 50, ""","name":"Kitchen""""); plant(extra = ""","wateringFeedId":"${id(5)}""""); feed(5); feed(6)
        val r = engine()
        var b = r.read(); val v = visit(b).copy(choices = WaterPassChoice(overrides = mapOf(id(1) to id(6))))
        val shown = b.card(v, 1)
        val first = r.plan(b, shown, v, WaterTap.Water)
        assertTrue(first.second); assertEquals(2, first.first.size); commit(first.first)
        assertEquals("F6", live("careLogs").single { it.data.webField("kind") == JsonPrimitive("Fertilised") }.data.webField("feedName")?.jsonPrimitive?.content)
        assertEquals(emptyList<RecordWrite>() to false, r.plan(b, shown, v, WaterTap.Water))
        b = r.after(b, first.first)
        val undo = r.plan(b, b.card(v, 1), v, WaterTap.Undo)
        assertEquals(2, undo.first.size); commit(undo.first); assertTrue(live("careLogs").isEmpty())
        b = r.read()
        plant(extra = ""","deletedAt":"2026-02-01T09:00:00Z"""")
        assertEquals(emptyList<RecordWrite>() to false, r.plan(b, b.card(v, 1), v, WaterTap.Water))
    }

    @Test fun dampDefersOnlyForAnEditorAndADryReadingEndsTheWaitWithoutWatering() = runTest {
        put("places", 50, ""","name":"Kitchen""""); plant()
        val r = engine(); var b = r.read(); val v = visit(b)
        val helper = engine(CollectionRole.Helper)
        assertEquals(emptyList<RecordWrite>() to true, helper.plan(b, b.card(v,1), v, WaterTap.Damp))
        commit(r.plan(b,b.card(v,1),v, WaterTap.Damp).first)
        b = r.read(); assertTrue(checkNotNull(b.card(v,1).row).stillDamp)
        commit(r.plan(b,b.card(v,1),v, WaterTap.Reading(1)).first)
        b = r.read(); assertFalse(checkNotNull(b.card(v,1).row).stillDamp)
        assertEquals(PassAnswer(true, 1), b.card(v,1).answer(v.touched(b.card(v,1), dry = false, editor = true), WaterCheck.Soil, true))
        assertEquals(PassAnswer(false, null), b.card(v,1).answer(v.touched(b.card(v,1), dry = false, editor = false), WaterCheck.Soil, false))
        assertNull(b.card(v,1).done)
        assertFails { engine(CollectionRole.Viewer).read() }
    }

    @Test fun eligibleCuttingsUseTheirOwnCareLogAndCorrectOnlyTheirReading() = runTest {
        put("places", 50, ""","name":"Kitchen""""); cutting(2,"OrchidBark"); cutting(3,"Water")
        val r = engine(); var b = r.read(); val v = visit(b)
        assertEquals(listOf(id(2)), b.groups(v).single().cuttings.map { it.propagation.id })
        commit(r.plan(b,b.card(v,2,true),v, WaterTap.Reading(7)).first)
        val log = live("propagationCareLogs").single()
        rows[log.key] = RawRecord.read(space,log.key.kind, JsonObject(log.data + ("future" to JsonPrimitive("keep"))).toString())
        b = r.read(); val helper = engine(CollectionRole.Helper)
        assertFails { helper.plan(b,b.card(v,2,true),v,WaterTap.Reading(2)) }
        commit(r.plan(b,b.card(v,2,true),v, WaterTap.Reading(2)).first)
        assertEquals(JsonPrimitive("keep"), live("propagationCareLogs").single().data.webField("future"))
        b = r.read(); commit(helper.plan(b,b.card(v,2,true),v,WaterTap.Water).first)
        b = r.read(); assertNotNull(b.card(v,2,true).done)
        commit(helper.plan(b,b.card(v,2,true),v,WaterTap.Undo).first)
        assertEquals(1, live("propagationCareLogs").size); assertTrue(live("careLogs").isEmpty())
    }

    @Test fun movingTheSpotCannotWaterTheOldRoomsRow() = runTest {
        put("places", 50, ""","name":"Kitchen""""); put("places", 51, ""","name":"Hall"""")
        put("places", 52, ""","name":"Shelf","roomId":"${id(50)}"""")
        put("plants", 1, ""","nickname":"P","placeId":"${id(52)}"""")
        val r = engine(); val b = r.read(); val v = visit(b)
        put("places", 52, ""","name":"Shelf","roomId":"${id(51)}"""")
        assertEquals(emptyList<RecordWrite>() to false, r.plan(b,b.card(v,1),v, WaterTap.Water))
        val moved = r.read()
        assertEquals(listOf(id(51)), v.forPage(moved.day,v.visit,moved.rooms).rooms)
    }

    @Test fun restartedPassRetainsSelectionAndSoilAnswersButANewDayDropsThem() = runTest {
        put("places", 50, ""","name":"Kitchen""""); plant()
        val r = engine(); val b = r.read()
        val v = visit(b).copy(choices = WaterPassChoice(mapOf("plant:${id(1)}" to true)), stage = WaterStage.Summary)
        val restored = Json.decodeFromString<WaterVisit>(Json.encodeToString(v)).forPage(b.day,v.visit,b.rooms)
        assertEquals(v,restored)
        // Reopening the start sheet after a cold launch keeps what was typed, not yesterday's answers.
        val picked = restored.copy(which = "room", room = id(50), one = true, localCheck = "Soil")
        val reopened = picked.forPage(b.day, "start/another-launch", b.rooms)
        assertEquals(WaterStage.Start, reopened.stage)
        assertTrue(reopened.one); assertEquals("room", reopened.which); assertEquals(id(50), reopened.room)
        assertEquals("Soil", reopened.localCheck); assertEquals(picked.choices, reopened.choices)
        // A feed belongs to the round it was picked for
        val fed = picked.copy(choices = picked.choices.copy(roundFeed = id(60), overrides = mapOf(id(1) to id(61))))
        assertEquals(fed.choices, fed.forPage(b.day, fed.visit, b.rooms).choices)
        assertEquals(picked.choices, fed.forPage(b.day, "start/later", b.rooms).choices)
        assertTrue(checkNotNull(b.card(restored,1).answer(restored,WaterCheck.Soil,true)).dry)
        now = Instant.parse("2026-02-02T10:00:00Z")
        assertEquals(emptyList<RecordWrite>() to false, r.plan(b,b.card(v,1),v,WaterTap.Water))
        val next = restored.forPage(LocalDate(2026,2,2),v.visit,b.rooms)
        assertEquals(WaterStage.List,next.stage); assertTrue(next.choices.dryByTouch.isEmpty())
    }
}
