package app.stikling.core.promises

import app.stikling.core.goldenVectors
import app.stikling.core.model.PromiseState
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.settingDefaults
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class PromiseWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val person = "abcdef00-1234-4567-89ab-000000000007"
    private val target = "abcdef00-1234-4567-89ab-000000000021"
    private val promiseId = "abcdef00-1234-4567-89ab-000000000101"

    @Test
    fun theActionsWriteTheSameRecordsAsTheService() {
        val cases = wireJson.parseToJsonElement(goldenVectors("promise-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 45)
        for (c in cases.map { it.jsonObject }) {
            val name = c.getValue("name").jsonPrimitive.content
            val input = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            val given = requireNotNull(input.text("person"))
            val personal = RecordSpace(RecordOwner.Person, given)
            val stored = input.getValue("stored").jsonObject
            val draft = input.getValue("draft").jsonObject
            val action = input.text("action")
            val ids = buildList {
                if (action == "create") add(requireNotNull(draft.text("id")))
                addAll(input.getValue("ids").jsonArray.map { it.jsonPrimitive.content })
            }
            var serial = 0
            val ctx = WriteContext(space, Instant.parse(requireNotNull(input.text("now"))),
                UtcOffset.parse(requireNotNull(input.text("offset"))).asTimeZone(), given) { ids[serial++] }
            val role = enumValueOf<CollectionRole>(requireNotNull(input.text("role")))
            fun rows(kind: String) = stored.getValue(kind).jsonArray.map { RawRecord.read(space, kind, it.toString()) }
            val promises = rows("promises")
            val subjects = listOf("plants", "propagations", "seedLots", "pollen").flatMap(::rows)
            val pref = stored["settings"]?.takeIf { it != JsonNull }?.let { RawRecord.read(personal, "settings", it.toString()) }
            val actions = PromiseWrites(ctx, role, PromiseRecords(promises, subjects, pref))
            fun run(): List<RecordWrite> = when (action) {
                "create" -> actions.create(JsonObject(draft.filterKeys { it !in setOf("id", "createdAt", "updatedAt", "deletedAt") }))
                "edit" -> actions.edit(draft)
                "setState" -> actions.setState(draft, enumValueOf<PromiseState>(requireNotNull(input.text("state"))))
                "handOver" -> actions.handOver(draft, input.getValue("sold").jsonPrimitive.boolean).let {
                    assertEquals(expected["partial"]?.jsonPrimitive?.boolean ?: false, it.subjectFailed, name)
                    it.writes
                }
                "delete" -> actions.delete(requireNotNull(draft.text("id")))
                else -> error(name)
            }
            if (expected.getValue("refused").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(name) { run() }
                continue
            }
            val current = (promises + subjects + listOfNotNull(pref)).associateBy { it.key }.toMutableMap()
            val writes = run()
            val captured = mutableMapOf<String, MutableList<JsonObject>>()
            for ((i, write) in writes.withIndex()) {
                val row = when (write) {
                    is RecordWrite.New -> write.record
                    is RecordWrite.Edit -> current.getValue(write.key).edit(write.edits)
                }
                if (i == 0) assertEquals("promises", row.key.kind, name)
                assertEquals(if (row.key.kind == "settings") personal else space, row.key.space, name)
                val entries = captured.getOrPut(row.key.kind) { mutableListOf() }
                val next = expected.getValue(row.key.kind).jsonArray[entries.size].jsonObject
                if (write is RecordWrite.New && row.key.kind == "settings") {
                    // The web saves every field, the app only the one it turns on.
                    assertEquals(listOf("id", "promisesOnToday", "createdAt", "updatedAt"), row.data.keys.toList(), name)
                    assertEquals(next, JsonObject(settingDefaults + row.data + ("deletedAt" to JsonNull)), name)
                } else assertEquals(next, row.data, "$name: " + row.key.kind)
                if (write is RecordWrite.New && row.key.kind != "settings") assertEquals(next.keys.toList(), row.data.keys.toList(), "$name: field order")
                entries.add(row.data)
                current[row.key] = row
            }
            for (kind in listOf("promises", "settings", "plants", "propagations", "timeline"))
                assertEquals(expected.getValue(kind).jsonArray.size, captured[kind]?.size ?: 0, "$name: $kind")
            assertEquals(ids.size, serial, name)
        }
    }

    private fun record(kind: String, data: String, scope: RecordSpace = space) = RawRecord.read(scope, kind, data)
    private fun context() = WriteContext(space, Instant.parse("2026-12-18T07:15:42Z"), TimeZone.UTC, person) { promiseId }
    private fun form() = buildJsonObject {
        put("of", "SeedLot"); put("subjectId", target); put("to", "Rae"); put("madeOn", "2026-12-18")
        put("state", "Reserved"); put("count", 3)
    }

    @Test
    fun editingACompletelyAbsentPromiseCannotCreateIt() {
        val lot = record("seedLots", """{"id":"$target","amount":8}""")
        val actions = PromiseWrites(context(), CollectionRole.Editor, PromiseRecords(emptyList(), listOf(lot)))
        val draft = JsonObject(form() + ("id" to JsonPrimitive(promiseId)))
        assertFailsWith<IllegalArgumentException> { actions.edit(draft) }
    }

    @Test
    fun aRestoredPromiseIsStampedPastADeletionFromAClockThatIsAhead() {
        val gone = "2026-12-18T07:18:00Z"
        val lot = record("seedLots", """{"id":"$target","amount":8}""")
        val old = record("promises", """{"id":"$promiseId","updatedAt":"$gone","deletedAt":"$gone"}""")
        val draft = JsonObject(form() + mapOf("id" to JsonPrimitive(promiseId), "updatedAt" to JsonPrimitive("2026-12-17T07:00:00Z")))
        val write = PromiseWrites(context(), CollectionRole.Editor, PromiseRecords(listOf(old), listOf(lot))).edit(draft).first()
        val row = old.edit((write as RecordWrite.Edit).edits).data
        assertEquals(JsonNull, row["deletedAt"])
        assertTrue(Instant.parse(row.getValue("updatedAt").jsonPrimitive.content) > Instant.parse(gone))
    }

    @Test
    fun roundingRetainsDecimalDigitsOnBothSidesOfHalfASeed() {
        for ((amount, fits) in listOf("2.4999999999999999999999999" to false, "2.5" to false,
            "2.5000000000000000000000001" to true, "3.5" to true)) {
            val lot = record("seedLots", """{"id":"$target","amount":$amount}""")
            val action = PromiseWrites(context(), CollectionRole.Editor, PromiseRecords(emptyList(), listOf(lot)))
            if (fits) assertEquals(2, action.create(form()).size) else assertFailsWith<IllegalArgumentException> { action.create(form()) }
        }
    }

    @Test
    fun anUnreadableRecordCannotSilentlyChangeTheAvailableQuantity() {
        val lot = record("seedLots", """{"id":"$target","amount":3}""")
        val malformed = record("promises", """{"id":"abcdef00-1234-4567-89ab-000000000102","of":"SeedLot","subjectId":"$target","count":{}}""")
        val action = PromiseWrites(context(), CollectionRole.Editor, PromiseRecords(listOf(malformed), listOf(lot)))
        assertFailsWith<IllegalArgumentException> { action.create(form()) }
    }

    @Test
    fun personalSettingsCannotBeEditedInAnotherPersonsSpace() {
        val bad = record("settings", """{"id":"$SETTINGS_ID"}""", RecordSpace(RecordOwner.Person, "other"))
        assertFailsWith<IllegalArgumentException> {
            PromiseWrites(context(), CollectionRole.Editor, PromiseRecords(emptyList(), emptyList(), bad))
        }
    }
}
