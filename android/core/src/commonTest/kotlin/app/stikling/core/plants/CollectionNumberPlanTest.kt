package app.stikling.core.plants

import app.stikling.core.edits.numberEdits
import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class CollectionNumberPlanTest {
    private val space = RecordSpace(RecordOwner.Collection, "number-test")
    private val ctx = WriteContext(space, Instant.parse("2026-03-01T10:00:00Z"), TimeZone.UTC, null) { error("No new ids") }

    @Test fun orderedPreviewsMatchTheCSharpGoldenVectors() {
        for (case in Json.parseToJsonElement(goldenVectors("collection-number-plan")).jsonObject.getValue("cases").jsonArray) {
            val input = case.jsonObject.getValue("input").jsonObject
            fun rows(kind: String) = input.getValue(kind).jsonArray.map { RawRecord.read(space, kind, it.toString()) }
            val plan = collectionNumberPlan(space, rows("plants"), rows("propagations"), input.getValue("language").jsonPrimitive.content, ctx.zone)
            val want = case.jsonObject.getValue("expected").jsonObject
            fun check(kind: String, lines: List<CollectionNumberLine>) = assertEquals(want.getValue(kind), buildJsonArray {
                for (line in lines) add(buildJsonObject { put("id", line.key.id); put("name", line.name); put("code", line.code) })
            }, case.jsonObject["name"].toString())
            check("plants", plan.plants)
            check("propagations", plan.cuttings)
        }
    }

    private fun row(n: Int, extra: String, kind: String = "plants"): RawRecord {
        val id = "550e8400-e29b-41d4-a716-" + n.toString().padStart(12, '0')
        return RawRecord.read(space, kind, """{"id":"$id",$extra}""")
    }

    @Test fun allKindsReserveNumbersAndAliasesAndUnknownDataSurvive() {
        val first = row(1, """"collectionNumber":"111","CollectionNumber":" # ","future":{"precise":"7.50"},"updatedAt":"2026-03-02T00:00:00Z"""")
        val kept = row(2, """"collectionNumber":" #9A """")
        val held = row(3, """"collectionNumber":"#10"""", "propagations")
        val p = collectionNumberPlan(space, listOf(first, kept), listOf(held), "da", ctx.zone)
        val byKey = listOf(first, kept, held).associateBy { it.key }
        assertEquals(listOf("11"), p.plants.map { it.code })
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) assertFails { p.numberEdits(byKey, role, ctx) }
        val w = p.numberEdits(byKey, CollectionRole.Editor, ctx).single()
        val changed = first.editToSave(w.edits)
        assertEquals(JsonPrimitive("11"), changed.data.webField("collectionNumber"))
        assertEquals(first.data["future"], changed.data["future"])
        // editToSave retains one spelling; ordinary data fields need not retain the canonical casing.
        assertEquals(1, changed.data.keys.count { it in setOf("collectionNumber", "CollectionNumber") })
        assertTrue(Instant.parse(changed.data.webField("updatedAt")!!.jsonPrimitive.content) > Instant.parse("2026-03-02T00:00:00Z"))
    }

    @Test fun largeFamiliesPassZAndConflictingWireIdentityFailsClosed() {
        val parent = row(1, """"collectionNumber":"31b"""")
        val kids = (2..29).map { row(it, """"parentPlantId":"${parent.key.id}"""", "propagations") }
        val plan = collectionNumberPlan(space, listOf(parent), kids, "en", ctx.zone)
        assertEquals("31b-ab", plan.cuttings.last().code)
        assertEquals(28, plan.cuttings.map { it.code }.distinct().size)
        // A malformed legacy parent such as "##31b" must not create "#31b-a", an alias of someone else's 31b-a.
        assertFailsWith<NumberRangeFull> { collectionNumberPlan(space,
            listOf(row(1, """"collectionNumber":"##31b""""), row(2, """"collectionNumber":"31b-a"""")), kids, "en", ctx.zone) }
        val ambiguous = row(3, """"ID":"${parent.key.id}"""")
        assertFails { collectionNumberPlan(space, listOf(ambiguous), kids, "en", ctx.zone) }
        assertFails { collectionNumberPlan(space, listOf(row(1, """"CollectionNumber":123""")), kids, "en", ctx.zone) }
    }
}
