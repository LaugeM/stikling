package app.stikling.core.care

import app.stikling.core.goldenVectors
import app.stikling.core.model.CareInterval
import app.stikling.core.model.CareScope
import app.stikling.core.model.IntervalUnit
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.model.careIntervalFields
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.string
import app.stikling.core.sync.wireJson
import app.stikling.core.today.CareIntervals
import app.stikling.core.today.IntervalGroup
import app.stikling.core.today.Places
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Instant

class CareIntervalWritesGoldenVectorsTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic-care-intervals")
    private val zone = UtcOffset(hours = 1).asTimeZone()

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.optText(key: String) = this[key]?.jsonPrimitive?.takeIf { it.isString }?.content
    private fun JsonObject.strings(key: String) = this[key]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }

    private fun readInput(obj: JsonObject) = CareIntervalInput(
        kind = CareKind.valueOf(obj.optText("kind") ?: "Fertilised"),
        ownKindId = obj.optText("ownKindId"),
        feedId = obj.optText("feedId"),
        every = obj["every"]?.jsonPrimitive?.intOrNull ?: 2,
        unit = IntervalUnit.valueOf(obj.optText("unit") ?: "Weeks"),
        fromMonth = obj["fromMonth"]?.jsonPrimitive?.intOrNull,
        toMonth = obj["toMonth"]?.jsonPrimitive?.intOrNull,
        scope = CareScope.valueOf(obj.optText("scope") ?: "Everywhere"),
        onlySemiHydro = obj["onlySemiHydro"]?.jsonPrimitive?.booleanOrNull ?: false,
        placeId = obj.optText("placeId"),
        tag = obj.optText("tag"),
        plantIds = obj["plantIds"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content },
        notes = obj.optText("notes"),
    )

    /**
     * A record that keeps its own spelling is the same when both read as the same interval, with the
     * same stamps and unknown fields.
     */
    private fun JsonObject.asRead(): List<Any?> {
        val named = careIntervalFields(this)
        val interval = RecordReader(zone).decode<CareInterval>(JsonObject(named - "deletedAt"))
        return listOf(interval, named["deletedAt"]?.takeUnless { it is JsonNull }, named["futureInfo"])
    }

    private fun readStored(obj: JsonObject): List<RawRecord> = obj.flatMap { (kind, rows) ->
        rows.jsonArray.map { RawRecord.read(space, kind, it.toString()) }
    }

    @Test
    fun allCareIntervalVectorsMatchCore() {
        val cases = wireJson.parseToJsonElement(goldenVectors("care-interval-writes"))
            .jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 50)

        for (element in cases) {
            val case = element.jsonObject
            val name = case.text("name")
            val input = case.getValue("input").jsonObject
            val action = input.text("action")
            val expected = case.getValue("expected")

            if (action == "firstDue") {
                val reader = RecordReader(zone)
                val interval = checkNotNull(reader.decode<CareInterval>(input.getValue("interval").jsonObject))
                val plants = input.getValue("plants").jsonArray.map { checkNotNull(reader.decode<Plant>(it.jsonObject)) }
                val logs = input.getValue("careLogs").jsonArray.map { checkNotNull(reader.decode<CareLog>(it.jsonObject)) }
                val result = CareIntervals.firstDue(interval, plants, Places(emptyList()), logs, zone)
                if (expected is JsonNull) {
                    assertEquals(null, result, name)
                } else {
                    val want = expected.jsonObject
                    assertEquals(
                        LocalDate.parse(want.text("earliest")) to LocalDate.parse(want.text("latest")),
                        result,
                        name,
                    )
                }
                continue
            }

            val role = CollectionRole.valueOf(input.text("role"))
            val now = Instant.parse(input.text("now"))
            val personId = input.optText("personId")
            val newIds = input.strings("newIds")
            var idIndex = 0
            val context = WriteContext(space, now, zone, personId?.uppercase()) { newIds[idIndex++].uppercase() }
            val expect = expected.jsonObject
            val accepted = expect.getValue("accepted").jsonPrimitive.boolean

            when (action) {
                "create", "edit", "delete" -> {
                    val ownKinds = input["ownCareKinds"]?.jsonArray.orEmpty()
                        .map { RawRecord.read(space, "ownCareKinds", it.toString()) }
                    val source = input["source"]?.takeUnless { it is JsonNull }
                        ?.let { RawRecord.read(space, "careIntervals", it.toString()) }
                    val draft = input["draft"]?.takeUnless { it is JsonNull }?.jsonObject?.let(::readInput)

                    fun run(): List<RecordWrite> = when (action) {
                        "create" -> listOf(CareIntervalWrites.create(draft!!, context, role, ownKinds))
                        "edit" -> listOf(CareIntervalWrites.edit(source!!, draft!!, context, role, ownKinds))
                        "delete" -> CareIntervalWrites.delete(source!!, context, role)
                        else -> error(action)
                    }

                    if (!accepted) {
                        assertFailsWith<IllegalArgumentException>(name) { run() }
                        assertEquals(0, idIndex, name)
                    } else {
                        val writes = run()
                        val want = expect.getValue("writes").jsonArray
                        assertEquals(want.size, writes.size, name)
                        writes.forEachIndexed { index, write ->
                            val row = want[index].jsonObject
                            val expectedRecord = row.getValue("record").jsonObject
                            val actual = when (write) {
                                is RecordWrite.New -> write.record
                                is RecordWrite.Edit -> {
                                    assertEquals(source!!.key, write.key, name)
                                    source.edit(write.edits)
                                }
                            }
                            assertEquals(space, actual.key.space, name)
                            assertEquals(row.text("kind"), actual.key.kind, name)
                            if (input["anyCase"]?.jsonPrimitive?.booleanOrNull == true) {
                                assertEquals(expectedRecord.asRead(), actual.data.asRead(), name)
                            } else {
                                assertEquals(expectedRecord, actual.data, name)
                            }
                            if (write is RecordWrite.New) {
                                assertEquals(expectedRecord.keys.toList(), actual.data.keys.toList(), name)
                            }
                        }
                    }
                }

                "log" -> {
                    val stored = readStored(input.getValue("stored").jsonObject)
                    val groupObj = input.getValue("group").jsonObject
                    val kind = CareKind.valueOf(groupObj.text("kind"))
                    val ownKindId = groupObj.optText("ownKindId")
                    val feedId = groupObj.optText("feedId")
                    val plantIds = input.strings("plantIds")
                    if (!accepted) {
                        assertFailsWith<IllegalArgumentException>(name) {
                            CareIntervalLogWrites.log(kind, ownKindId, feedId, plantIds, stored, context, role)
                        }
                    } else {
                        val result = CareIntervalLogWrites.log(kind, ownKindId, feedId, plantIds, stored, context, role)
                        assertEquals(expect.strings("entryIds"), result.entryIds, name)
                        val want = expect.getValue("writes").jsonArray
                        assertEquals(want.size, result.writes.size, name)
                        result.writes.forEachIndexed { index, write ->
                            val row = want[index].jsonObject
                            val actual = (write as RecordWrite.New).record
                            assertEquals(row.text("kind"), actual.key.kind, name)
                            assertEquals(row.getValue("record").toString(), actual.data.toString(), name)
                        }
                    }
                }

                "undo" -> {
                    val stored = readStored(input.getValue("stored").jsonObject)
                    val entryIds = input.strings("entryIds")
                    if (!accepted) {
                        assertFailsWith<IllegalArgumentException>(name) {
                            CareIntervalLogWrites.undo(entryIds, stored, context, role)
                        }
                    } else {
                        val writes = CareIntervalLogWrites.undo(entryIds, stored, context, role)
                        val want = expect.getValue("writes").jsonArray
                        assertEquals(want.size, writes.size, name)
                        writes.forEachIndexed { index, write ->
                            val edit = write as RecordWrite.Edit
                            val actual = stored.single { it.key == edit.key }.edit(edit.edits)
                            val row = want[index].jsonObject
                            assertEquals(row.text("kind"), actual.key.kind, name)
                            assertEquals(row.getValue("record").toString(), actual.data.toString(), name)
                        }
                    }
                }

                else -> error("Unknown action: $action")
            }
        }
    }

    @Test
    fun validateCatchesFeedOnNonFeedingIntervalDirectly() {
        val problems = CareIntervalWrites.validate(
            CareIntervalInput(kind = CareKind.Pruned, feedId = "abcdef00-1234-4567-89ab-000000000020"),
        )
        assertEquals(listOf(CareIntervalProblem.FeedOnly), problems)
    }

    @Test
    fun recordsFromAnotherCollectionAreRefused() {
        val other = RecordSpace(RecordOwner.Collection, "other-collection")
        val existing = RawRecord.read(
            other,
            "careIntervals",
            """{"id":"abcdef00-1234-4567-89ab-000000000060","kind":"Fertilised","every":2,"unit":"Weeks","scope":"Everywhere","startsOn":"2026-12-01"}""",
        )
        val context = WriteContext(space, Instant.parse("2026-12-18T07:15:42Z"), zone, null) {
            "abcdef00-1234-4567-89ab-000000000110"
        }
        assertFailsWith<IllegalArgumentException> {
            CareIntervalWrites.edit(existing, CareIntervalInput(), context, CollectionRole.Editor)
        }
        assertFailsWith<IllegalArgumentException> {
            CareIntervalWrites.delete(existing, context, CollectionRole.Editor)
        }
        assertFailsWith<IllegalArgumentException> {
            CareIntervalLogWrites.log(
                CareKind.Fertilised, null, null,
                listOf("abcdef00-1234-4567-89ab-000000000001"), listOf(existing), context, CollectionRole.Editor,
            )
        }
    }
}
