package app.stikling.core.moving

import app.stikling.core.care.SubjectType
import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.*
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class MovingHousePageTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic moving home")
    private val editor = CollectionRole.Editor
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private fun context(theSpace: RecordSpace = space): WriteContext {
        var next = 800
        return WriteContext(theSpace, Instant.parse("2026-11-01T23:30:00Z"), TimeZone.of("+01:00"), null) { id(next++) }
    }
    private fun r(kind: String, n: Int, vararg fields: Pair<String, JsonElement>) =
        RawRecord.read(space, kind, JsonObject(mapOf("id" to JsonPrimitive(id(n))) + fields).toString())
    private fun room(n: Int, name: String, left: Boolean = false): RawRecord =
        r("places", n, "name" to JsonPrimitive(name), "leftOn" to if (left) JsonPrimitive("2026-10-01") else JsonNull)
    private fun subject(kind: String, n: Int, at: Int, vararg fields: Pair<String, JsonElement>) =
        r(kind, n, "nickname" to JsonPrimitive("Item " + n), "placeId" to JsonPrimitive(id(at)), *fields)
    private fun loader(vararg rows: RawRecord) =
        MovingHousePageLoader { _, kind -> rows.filter { it.key.kind == kind } }
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content

    @Test fun bothMovingPagesMatchTheActualCSharpReadsInBothLanguages() = runTest {
        val vectors = wireJson.parseToJsonElement(goldenVectors("moving-house-pages")).jsonObject.getValue("cases").jsonArray
        assertEquals(20, vectors.size)
        for (case in vectors.map { it.jsonObject }) {
            val x = case.getValue("input").jsonObject
            val calls = mutableListOf<String>()
            val reader = MovingHousePageLoader { here, kind ->
                assertEquals(space, here)
                calls += kind
                x.getValue(if (kind == "places") "rooms" else kind).jsonArray.map { RawRecord.read(here, kind, it.toString()) }
            }
            if (case.getValue("expected").jsonObject["refused"]?.jsonPrimitive?.boolean == true) {
                assertFailsWith<IllegalArgumentException>(case.s("name")) { reader.load(context(), editor, x.s("culture")) }
                continue
            }
            val page = reader.load(context(), editor, x.s("culture"))
            assertEquals(listOf("places", "plants", "propagations"), calls)
            val actual = buildJsonObject {
                put("current", buildJsonArray {
                    page.rooms.forEach { add(buildJsonObject {
                        put("id", it.id); put("name", it.name); put("plants", it.plants)
                        put("propagations", it.propagations); put("move", it.default.name)
                    }) }
                })
                put("groups", buildJsonArray {
                    page.waiting.forEach { group -> add(buildJsonObject {
                        put("id", group.id); put("name", group.name)
                        put("rows", buildJsonArray { group.subjects.forEach { s -> add(buildJsonObject {
                            put("kind", s.key.type.name); put("id", s.key.id); put("name", s.name); put("spot", s.spot)
                        }) } })
                    }) }
                })
            }
            assertEquals(case.getValue("expected"), actual, case.s("name"))
        }
    }

    @Test fun dateAndNamesMustBeValidForEveryRoomAndOnlyThoseRooms() = runTest {
        val c = context()
        val src = arrayOf(room(1,"A"), room(2,"B"), room(3,"C"), room(4,"D"),
            subject("plants",11,1), subject("plants",12,2), subject("plants",13,3))
        val page = loader(*src).load(c, editor, "da")
        val initial = MovingDayForm.start(page)
        assertEquals(LocalDate.parse("2026-11-02"), initial.day)
        val a = page.rooms[0]; val b = page.rooms[1]; val d = page.rooms[3]
        assertEquals(listOf(RoomMove.GoesTo, RoomMove.CameAlong, RoomMove.PlaceLater), a.choices)
        assertEquals(listOf(RoomMove.CameAlong, RoomMove.LeftBehind), d.choices)
        assertTrue(initial.ready(page)); assertFalse(initial.ready(page, busy=true))
        assertFalse(initial.copy(day = LocalDate.parse("2026-11-03")).ready(page))
        assertFailsWith<IllegalArgumentException> { initial.choose(d, RoomMove.GoesTo) }
        val typed = initial.choose(a, RoomMove.GoesTo).type(a.id, "  Ål  /")
            .choose(b, RoomMove.GoesTo).type(b.id, "Aal")
        assertEquals(listOf("Ål"), typed.namesMade(d.id, "da"))
        assertEquals(listOf("Aal"), typed.namesMade(a.id, "da"))
        assertTrue(MovingDayForm.chipSelected(" ÅL /", "Ål"))
        assertEquals("Ål", MovingDayForm.summaryTarget(typed.answers.first()))
        assertTrue(typed.choose(a,RoomMove.PlaceLater).choose(a,RoomMove.GoesTo).ready(page))
        assertFalse(typed.type(a.id, "room/spot").ready(page)); assertFalse(typed.type(a.id, " / ").named())
        assertFalse(initial.copy(answers = initial.answers + initial.answers.first()).ready(page))
        assertFalse(initial.copy(answers = initial.answers.drop(1)).ready(page))
        val changed = loader(*src, subject("plants",15,4)).load(c, editor, "da")
        assertFalse(initial.ready(changed)) // LeftBehind no longer offered for the newly occupied D.
    }

    @Test fun onlyEditorsReadAndAllThreeKindsBelongToTheSameCollection() = runTest {
        var reads = 0
        val l = MovingHousePageLoader {_, _ -> reads++; emptyList()}
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertFailsWith<IllegalArgumentException> { l.load(context(), role, "en") }
        }
        assertFailsWith<IllegalArgumentException> { l.load(context(RecordSpace(RecordOwner.Person,"other")), editor, "en") }
        assertEquals(0, reads)
        val other = RecordSpace(RecordOwner.Collection, "another")
        assertFailsWith<IllegalArgumentException> { loader(room(1,"Room")).load(context(other), editor, "da") }
        val home = l.load(context(), editor, "en")
        assertEquals(PlacementView.AllPlaced, home.placementView)
        assertFalse(MovingDayForm.start(home).ready(home))
        assertFailsWith<IllegalArgumentException> { MovingPageWrites.place(context(other), editor, home, AfterMoveForm(space)) }
        assertFailsWith<IllegalArgumentException> { MovingPageWrites.move(context(), CollectionRole.Helper, home, MovingDayForm.start(home)) }
    }

    @Test fun placementPicksSurviveSyncBySubjectAndNeverOverwriteAnotherDevicesPlacement() = runTest {
        val c = context()
        val old = room(1,"Old",true); val dest = room(2,"New"); val other = room(3,"Spare")
        val plant = subject("plants",9,1,"pricePaid" to JsonPrimitive("2.50"))
        val prop = subject("propagations",9,1)
        val onlyOld = loader(old, plant, prop).load(c, editor, "en")
        assertEquals(PlacementView.NeedsCurrentRoom, onlyOld.placementView)
        val base = loader(old, dest, other, plant, prop).load(c, editor, "en")
        val from = base.waiting.single()
        assertEquals(2, from.subjects.size); assertEquals(PlacementView.PickRooms, base.placementView)
        val both = AfterMoveForm(space).pickAll(base, old.key.id, dest.key.id.uppercase())
        assertEquals(2, both.picks.size); assertFalse(both.ready(base, busy=true))
        assertEquals(both, both.pickAll(base, old.key.id, ""))
        assertEquals(1, both.pick(base, from.subjects.first().key, "").picks.size)
        assertFailsWith<IllegalArgumentException> { both.pick(base, from.subjects.first().key, old.key.id) }
        val changed = loader(dest, other, old, subject("plants",9,3), prop).load(c, editor, "en")
        val remaining = both.onReload(changed)
        assertEquals(setOf(MoveSubjectKey(SubjectType.Propagation,id(9))), remaining.picks.keys)
        val writes = MovingPageWrites.place(c, editor, changed, both)
        assertEquals(1, writes.count)
        assertTrue(writes.writes.none { it is RecordWrite.Edit && it.key.kind == "plants" })
        val gone = loader(old, other, plant, prop).load(c, editor, "en")
        assertFalse(both.ready(gone))
        assertFailsWith<IllegalArgumentException> { MovingPageWrites.place(c,editor,gone,both) }
        val allDone = loader(dest,subject("plants",9,2),subject("propagations",9,2)).load(c, editor, "en")
        assertEquals(PlacedSubjects(0,emptyList()), MovingPageWrites.place(c,editor,allDone,both))
    }

    @Test fun moveUsesTheExistingWritePlanAndPreservesWireValues() = runTest {
        val c = context()
        val old = room(1,"Room")
        val plant = subject("plants",9,1, "PlaceId" to JsonPrimitive(id(1).uppercase()),
            "pricePaid" to JsonPrimitive("2.50"), "extra" to JsonPrimitive("keep"))
        val page = loader(old,plant).load(c, editor, "en")
        val form = MovingDayForm.start(page).choose(page.rooms.single(),RoomMove.GoesTo).type(id(1),"New")
        val result = MovingPageWrites.move(c,editor,page,form)
        assertEquals(HouseholdMove(context(),editor).move(form.day,form.answers,listOf(old),listOf(plant),emptyList()),result)
        assertEquals(1,result.newRooms); assertEquals(1,result.moved)
        val changed = plant.edit(result.writes.filterIsInstance<RecordWrite.Edit>().single { it.key == plant.key }.edits)
        assertEquals(JsonPrimitive("2.50"),changed.data["pricePaid"]); assertEquals("keep",changed.data.s("extra"))
        assertFalse("placeId" in changed.data) // edited in the surviving spelling, not a second alias
        assertEquals(id(800),changed.data.s("PlaceId")); assertEquals(id(1),plant.data.s("placeId"))
    }

    @Test fun roundedStoredPricesAreReadAndNeverRewrittenDuringEitherMove() = runTest {
        val token = "2.50000000000000000000000000000001"
        for (price in listOf(Json.parseToJsonElement(token), JsonPrimitive(token))) {
            for (alreadyLeft in listOf(false, true)) {
                val c = context()
                val old = room(1,"Old",alreadyLeft)
                val new = room(2,"New")
                val plant = subject("plants",9,1,"PricePaid" to price)
                val page = loader(old,new,plant).load(c,editor,"da")
                val writes = if (alreadyLeft) {
                    assertEquals(1,page.waiting.single().subjects.size)
                    MovingPageWrites.place(c,editor,page,AfterMoveForm(space).pickAll(page,id(1),id(2))).also {
                        assertEquals(1,it.count)
                    }.writes
                } else {
                    val source = page.rooms.single { it.id == id(1) }
                    assertEquals(1,source.plants)
                    val form = MovingDayForm.start(page).choose(source,RoomMove.GoesTo).type(source.id,"New")
                        .choose(page.rooms.single { it.id == id(2) },RoomMove.CameAlong)
                    MovingPageWrites.move(c,editor,page,form).also { assertEquals(1,it.moved) }.writes
                }
                val after = plant.edit(writes.filterIsInstance<RecordWrite.Edit>().single { it.key == plant.key }.edits)
                assertEquals(id(2),after.data.s("placeId"))
                assertEquals(price,after.data["PricePaid"])
            }
        }
        for (invalid in listOf(JsonPrimitive("bad"),JsonPrimitive("79228162514264337593543950336"),JsonPrimitive(true))) {
            assertFailsWith<IllegalArgumentException> {
                loader(room(1,"Old",true),room(2,"New"),subject("plants",9,1,"pricePaid" to invalid)).load(context(),editor,"da")
            }
        }
    }

    @Test fun unicodeExtensionKeysDoNotOverrideKnownFieldsOrDisappearWhenMoving() = runTest {
        for (alreadyLeft in listOf(false,true)) {
            val c = context()
            val old = room(1,"Old",alreadyLeft)
            val new = room(2,"New")
            val extension = "ſtatus"
            val plant = subject("plants",9,1,"status" to JsonPrimitive(0),extension to JsonPrimitive(1))
            val page = loader(old,new,plant).load(c,editor,"en")
            val writes = if (alreadyLeft) {
                assertEquals(1,page.waiting.flatMap { it.subjects }.size)
                MovingPageWrites.place(c,editor,page,AfterMoveForm(space).pickAll(page,id(1),id(2))).also {
                    assertEquals(1,it.count)
                }.writes
            } else {
                val source = page.rooms.single { it.id == id(1) }
                val form = MovingDayForm.start(page).choose(source,RoomMove.GoesTo).type(source.id,"New")
                    .choose(page.rooms.single { it.id == id(2) },RoomMove.CameAlong)
                MovingPageWrites.move(c,editor,page,form).also { assertEquals(1,it.moved) }.writes
            }
            val after = plant.edit(writes.filterIsInstance<RecordWrite.Edit>().single { it.key == plant.key }.edits)
            assertEquals(id(2),after.data.s("placeId"))
            assertEquals(JsonPrimitive(1),after.data[extension])
            assertEquals(JsonPrimitive(0),after.data["status"])
        }
        val real = subject("plants",9,1,"status" to JsonPrimitive(0),"Status" to JsonPrimitive(1))
        assertTrue(loader(room(1,"Old",true),room(2,"New"),real).load(context(),editor,"en").waiting.isEmpty())
    }

    @Test fun malformedWireFailsWithoutApplyingAnythingAndAmbiguousIdsNeverWrite() = runTest {
        val c = context()
        val old = room(1,"Before",true); val current = room(2,"Now")
        val bad = subject("plants",4,1,"livesElsewhere" to JsonNull)
        assertFailsWith<IllegalArgumentException> { loader(old,current,bad).load(c,editor,"da") }
        val corrupt = subject("plants",6,2,"pricePaid" to JsonPrimitive("not a decimal"))
        assertFailsWith<IllegalArgumentException> { loader(old,current,subject("plants",4,1),corrupt).load(c,editor,"da") }
        val flag = r("places",3,"outdoors" to JsonPrimitive("false"))
        assertFailsWith<IllegalArgumentException> { loader(flag).load(c,editor,"da") }
        val alias = subject("plants",4,1,"ID" to JsonPrimitive(id(5)))
        val p = loader(old,current,alias).load(c,editor,"da")
        assertEquals(id(5),p.waiting.single().subjects.single().key.id)
        assertFailsWith<IllegalArgumentException> {
            MovingPageWrites.place(c,editor,p,AfterMoveForm(space).pickAll(p,id(1),id(2)))
        }
    }
}
