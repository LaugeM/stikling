package app.stikling.core.plantform

import app.stikling.core.goldenVectors
import app.stikling.core.model.GrowLight
import app.stikling.core.model.Place
import app.stikling.core.storage.*
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class FullPlantFormWritesTest {
    private val space = RecordSpace(app.stikling.core.storage.RecordOwner.Collection, "synthetic")
    private val plantId = "abcdef00-1234-4567-89ab-000000000080"

    private fun JsonObject.str(name: String) = (getValue(name) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.obj(name: String) = getValue(name).jsonObject
    private fun JsonObject.list(name: String) = getValue(name).jsonArray.map { it.jsonObject }
    private fun record(data: JsonObject) = RawRecord.read(space, RecordKinds.plants.name, data.toString())

    @Test
    fun everyFieldAndEveryHistoryLineMatchesTheWebService() {
        val cases = wireJson.parseToJsonElement(goldenVectors("full-plant-form")).jsonObject.list("cases")
        assertTrue(cases.size >= 160)
        val shared = cases.first().obj("input")
        fun names(key: String): (String) -> String? = shared.obj(key).let { names -> { names[it]?.jsonPrimitive?.content } }
        fun instant(data: JsonObject, key: String) = data.str(key)?.let(Instant::parse)
        val places = Places(shared.list("places").map {
            Place(it.str("id")!!, it.str("name")!!, it.str("roomId"), deletedAt = instant(it, "deletedAt"))
        })
        val lights = shared.list("lights").map {
            GrowLight(it.str("id")!!, it.str("name")!!, it.str("placeId"), deletedAt = instant(it, "deletedAt"))
        }
        val selfWatering = shared.getValue("selfWatering").jsonArray.map { it.jsonPrimitive.content }
        val lookups = PlantLookups(places, lights, names("potNames"), names("mixNames"), names("feedNames")) { it in selfWatering }

        for (case in cases.drop(1)) {
            val label = case.str("name")!!
            val input = case.obj("input")
            val expected = case.obj("expected")
            val action = input.str("action")!!
            val ids = shared.getValue("timelineIds").jsonArray.map { it.jsonPrimitive.content }
            val newIds = (if (action == "create") listOf(shared.str("id")!!) + ids else ids).iterator()
            val ctx = WriteContext(space, Instant.parse(shared.str("now")!!), UtcOffset(hours = 1).asTimeZone(),
                shared.str("createdBy")) { newIds.next() }
            val role = CollectionRole.valueOf(input.str("role")!!)
            val before = (input["before"] as? JsonObject)?.let(::record)
            val fields = input.obj("fields")
            val others = input.list("others").map(::record)
            val photos = input.list("photos").map {
                val at = it.str("takenAt")!!
                PlantLogPhoto(it.str("id")!!, PlantLogMoment(Instant.parse(at), UtcOffset.parse(at.takeLast(6))))
            }
            fun perform() = when (action) {
                "create" -> FullPlantFormWrites.create(JsonObject(fields + ("future" to input.getValue("future"))), photos, role, ctx)
                "edit" -> FullPlantFormWrites.edit(before!!, fields, lookups, role, ctx)
                "status" -> FullPlantFormWrites.setStatus(before!!, fields, others, role, ctx)
                else -> fail("Unknown action: $label")
            }
            val refused = expected.str("refused")
            if (refused != null) {
                assertEquals(refused, assertFailsWith<IllegalArgumentException>(label) { perform() }.message, label)
                continue
            }
            val stored = (others + listOfNotNull(before)).associateBy { it.key }
            val records = perform().map { write ->
                when (write) {
                    is RecordWrite.New -> write.record
                    is RecordWrite.Edit -> stored.getValue(write.key).edit(write.edits)
                }
            }
            for (kind in listOf("plants", "timeline")) {
                val actual = records.filter { it.key.kind == kind }.map { it.data }
                val rows = expected.list(kind)
                assertEquals(rows, actual, "$label: $kind")
                // A new record also has its fields in the web's order
                if (action == "create" || kind == "timeline")
                    assertEquals(rows.map { it.keys.toList() }, actual.map { it.keys.toList() }, label)
            }
        }
    }

    private fun context(owner: app.stikling.core.storage.RecordOwner = app.stikling.core.storage.RecordOwner.Collection, allocate: Boolean = true): WriteContext {
        var next = 90
        return WriteContext(RecordSpace(owner, "synthetic"), Instant.parse("2026-12-18T07:15:42Z"), UtcOffset.ZERO.asTimeZone(), null) {
            if (!allocate) fail("A refused write must not take an id.")
            "abcdef00-1234-4567-89ab-0000000000${next++}"
        }
    }

    private fun stored(extra: String = "") = record(wireJson.parseToJsonElement(
        """{"id":"$plantId","nickname":"Paper plant","createdAt":"2026-11-01T12:00:00+00:00","updatedAt":"2026-11-01T12:00:00+00:00"$extra}""",
    ).jsonObject)

    private fun change(vararg fields: Pair<String, String>) =
        JsonObject(fields.associate { (key, json) -> key to wireJson.parseToJsonElement(json) })

    private fun edited(before: RawRecord, writes: List<RecordWrite>) =
        before.edit(writes.filterIsInstance<RecordWrite.Edit>().single { it.key == before.key }.edits).data

    private fun refusal(action: () -> Unit) = assertFailsWith<IllegalArgumentException> { action() }.message

    @Test
    fun onlyTheCollectionPartitionAndAnEditorMayWrite() {
        val name = change("nickname" to "\"Test\"")
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val ctx = context(allocate = false)
            assertEquals("role", refusal { FullPlantFormWrites.create(name, emptyList(), role, ctx) })
            assertEquals("role", refusal { FullPlantFormWrites.edit(stored(), name, PlantLookups(), role, ctx) })
            assertEquals("role", refusal { FullPlantFormWrites.setStatus(stored(), change("status" to "\"Died\""), emptyList(), role, ctx) })
        }
        val person = context(app.stikling.core.storage.RecordOwner.Person, allocate = false)
        assertEquals("role", refusal { FullPlantFormWrites.create(name, emptyList(), CollectionRole.Editor, person) })
        assertEquals("role", refusal { FullPlantFormWrites.edit(stored(), name, PlantLookups(), CollectionRole.Editor, person) })
    }

    @Test
    fun aChangeThatCoreCouldNotReadIsRefused() {
        val wrong = listOf(
            "nickname" to "4", "placeId" to "\"west\"", "placeId" to "\"ABCDEF00-1234-4567-89AB-000000000002\"",
            "dormantSince" to "\"2026-2-1\"", "dormantSince" to "\"2026-02-30\"", "acquiredOn" to "\"June\"",
            "acquiredOn" to "\"2026-13\"", "favourite" to "\"true\"", "favourite" to "null", "count" to "1.5", "count" to "\"2\"",
            "pricePaid" to "\"3\"", "status" to "\"Lost\"", "status" to "null", "medium" to "\"leca\"", "light" to "\"Dim\"",
            "verdict" to "\"Maybe\"", "tags" to "null", "tags" to "[1]", "arrivalProblems" to "[\"Cold\"]",
            "notLogged" to "[{\"from\":\"2026-01-01\"}]", "ownFields" to "{\"abcdef00-1234-4567-89ab-000000000030\":\"\"}",
            "ownFields" to "{\"colour\":\"red\"}", "goodMonths" to "{\"Pruning\":[\"May\"]}", "attention" to "{\"reason\":\"Look\"}",
            "attentionLater" to "{\"flagSince\":\"2026-12-01\"}",
        )
        for (field in wrong) {
            val ctx = context(allocate = false)
            assertEquals("format", refusal { FullPlantFormWrites.edit(stored(), change(field), PlantLookups(), CollectionRole.Editor, ctx) }, field.toString())
            assertEquals("format", refusal { FullPlantFormWrites.create(change(field), emptyList(), CollectionRole.Editor, ctx) }, field.toString())
        }
    }

    @Test
    fun aChangeCannotSetTheIdTheTimestampsOrAFieldThisVersionDoesNotKnow() {
        val ctx = context(allocate = false)
        for (key in listOf("id", "createdAt", "updatedAt", "deletedAt")) {
            val field = change(key to "null")
            assertEquals("field", refusal { FullPlantFormWrites.create(field, emptyList(), CollectionRole.Editor, ctx) })
            assertEquals("field", refusal { FullPlantFormWrites.edit(stored(), field, PlantLookups(), CollectionRole.Editor, ctx) })
        }
        assertEquals("field", refusal {
            FullPlantFormWrites.edit(stored(), change("future" to "1"), PlantLookups(), CollectionRole.Editor, ctx)
        })
        assertEquals("field", refusal {
            FullPlantFormWrites.setStatus(stored(), change("nickname" to "\"No\""), emptyList(), CollectionRole.Editor, ctx)
        })
    }

    @Test
    fun anOlderSparseRecordOnlyGetsTheFieldsThatChange() {
        val before = stored()
        val writes = FullPlantFormWrites.edit(before, change("notes" to "\"New\""), PlantLookups(), CollectionRole.Editor,
            context(allocate = false))
        assertEquals(before.data.keys + "notes", edited(before, writes).keys)
        assertEquals(1, writes.size)
    }

    @Test
    fun valuesThisVersionDoesNotKnowStayUntilTheRuleForTheFieldClearsThem() {
        val unknown = ""","status":"Died","leftBecause":"Melted","nameQualifier":"Hybrid","verdict":"Later","raisedAs":"Grafted",
            "waterType":"Pond","future":{"a":1},"attention":{"reason":"Look","since":"2026-12-01","next":2}"""
        val before = stored(unknown)
        val data = edited(before, FullPlantFormWrites.edit(before, change("notes" to "\"x\""), PlantLookups(),
            CollectionRole.Editor, context(allocate = false)))
        for (key in listOf("leftBecause", "nameQualifier", "verdict", "raisedAs", "waterType", "future"))
            assertEquals(before.data[key], data[key], key)
        // The flag belongs to a plant in the collection, so the web clears it for this one too
        assertEquals(JsonNull, data["attention"])

        val back = edited(before, FullPlantFormWrites.setStatus(before, change("status" to "\"Active\""), emptyList(),
            CollectionRole.Editor, context()))
        assertEquals(JsonNull, back["leftBecause"])
        assertEquals(before.data["future"], back["future"])
    }

    @Test
    fun aRecordCoreCouldNotLoadIsLeftAlone() {
        for (extra in listOf(""","status":"Lent"""", ""","medium":"Air"""", ""","light":"Dim"""")) {
            val ctx = context(allocate = false)
            assertEquals("record", refusal {
                FullPlantFormWrites.edit(stored(extra), change("notes" to "\"x\""), PlantLookups(), CollectionRole.Editor, ctx)
            }, extra)
        }
        // One plant in the pot that cannot be read refuses the whole change, so nothing is half done
        val other = record(wireJson.parseToJsonElement(
            """{"id":"abcdef00-1234-4567-89ab-000000000061","nickname":"In","pottedWithPlantId":"$plantId","medium":"Air"}""").jsonObject)
        assertEquals("record", refusal {
            FullPlantFormWrites.setStatus(stored(), change("status" to "\"Died\""), listOf(other), CollectionRole.Editor, context())
        })
    }
}
