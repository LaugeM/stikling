package app.stikling.core.plantform

import app.stikling.core.goldenVectors
import app.stikling.core.model.GrowLight
import app.stikling.core.model.Place
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.wireJson
import app.stikling.core.today.Places
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Instant

class PlantActionWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val statics = setOf("startsInQuarantine", "cameInside", "offersTransition")

    private fun JsonObject.str(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.obj(name: String) = getValue(name).jsonObject
    private fun JsonObject.list(name: String) = getValue(name).jsonArray.map { it.jsonObject }
    private fun JsonObject.day(name: String) = str(name)?.let(LocalDate::parse)
    private fun JsonObject.int(name: String) = (this[name] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.bool(name: String) = (this[name] as? JsonPrimitive)?.booleanOrNull ?: false
    private fun JsonObject.strings(name: String) = getValue(name).jsonArray.map { it.jsonPrimitive.content }
    private fun instant(data: JsonObject, key: String) = data.str(key)?.let(Instant::parse)

    @Test
    fun everyActionMatchesTheWebService() {
        val cases = wireJson.parseToJsonElement(goldenVectors("plant-actions")).jsonObject.list("cases")
        assertTrue(cases.size >= 40)
        val shared = cases.first().obj("input")
        val places = Places(shared.list("places").map {
            Place(it.str("id")!!, it.str("name")!!, it.str("roomId"),
                outdoors = it.bool("outdoors"), deletedAt = instant(it, "deletedAt"))
        })
        val lights = shared.list("lights").map {
            GrowLight(it.str("id")!!, it.str("name")!!, it.str("placeId"), deletedAt = instant(it, "deletedAt"))
        }
        val lookups = PlantLookups(places, lights)
        val newIds = shared.strings("newIds")
        val now = Instant.parse(shared.str("now")!!)
        val zone = UtcOffset.parse(shared.str("zone")!!).asTimeZone()
        val personId = shared.str("personId")

        for (case in cases.drop(1)) {
            val label = case.str("name")!!
            val input = case.obj("input")
            val expected = case.obj("expected")
            val action = input.str("action")!!

            if (action in statics) {
                val answer = when (action) {
                    "startsInQuarantine" ->
                        PlantActionWrites.startsInQuarantine(input.str("origin")!!, input.bool("settingOn"))
                    "cameInside" -> PlantActionWrites.cameInside(input.str("from"), input.str("to"), places)
                    else -> PlantActionWrites.offersTransition(input.str("before")!!, input.str("after")!!)
                }
                assertEquals(expected.getValue("result").jsonPrimitive.boolean, answer, label)
                continue
            }

            val role = CollectionRole.valueOf(input.str("role")!!)
            val refused = expected.str("refused")
            val ids = newIds.iterator()
            val ctx = WriteContext(space, now, zone, personId) {
                if (refused != null) fail("A refused write must not take an id: $label")
                ids.next()
            }
            // Core reads a missing field as its default, so the stored record is completed before the edits
            val rows = input.list("plants").map { row ->
                RawRecord.read(space, RecordKinds.plants.name, JsonObject(PlantRow.defaults + row).toString())
            }

            fun perform(): List<RecordWrite> = when (action) {
                "move" -> PlantActionWrites.move(rows, input.str("placeId"), lookups, role, ctx)
                "setQuarantine" -> PlantActionWrites.setQuarantine(rows[0], input.day("since"), input.int("days"),
                    PlantLookups(), role, ctx)
                "startTransition" -> PlantActionWrites.startTransition(rows[0], input.day("since")!!,
                    input.str("to")!!, input.int("checkWeeks"), PlantLookups(), role, ctx)
                "setTransitionStep" -> PlantActionWrites.setTransitionStep(rows[0], input.str("step")!!,
                    input.day("on"), PlantLookups(), role, ctx)
                "stopTransition" -> PlantActionWrites.stopTransition(rows[0], PlantLookups(), role, ctx)
                "setDormant" -> PlantActionWrites.setDormant(rows[0], input.day("since"), PlantLookups(), role, ctx)
                "setVerdict" -> PlantActionWrites.setVerdict(rows[0], input.str("verdict"), input.str("reason"),
                    input.int("rating"), PlantLookups(), role, ctx)
                "setAttention" -> PlantActionWrites.setAttention(rows[0], input.str("reason"), input.str("from"),
                    role, ctx)
                "setFavourite" -> PlantActionWrites.setFavourite(rows[0], input.bool("favourite"), role, ctx)
                "setHiddenFromPublicPage" ->
                    PlantActionWrites.setHiddenFromPublicPage(rows[0], input.bool("hidden"), role, ctx)
                "setNameNote" -> PlantActionWrites.setNameNote(rows[0], input.str("note")!!, role, ctx)
                "addTags" -> PlantActionWrites.addTags(rows, input.strings("tags"), role, ctx)
                "renameTag" -> PlantActionWrites.renameTag(rows, input.str("from")!!, input.str("to")!!, role, ctx)
                "setSpare" -> PlantActionWrites.setSpare(rows, input.str("mark"), role, ctx)
                "setRaised" -> PlantActionWrites.setRaised(rows, input.str("raised"), role, ctx)
                "someDied" -> PlantActionWrites.someDied(rows[0], input.int("count")!!, input.day("date")!!, role, ctx)
                "gaveSomeAway" -> PlantActionWrites.gaveSomeAway(rows[0], input.int("count")!!, input.str("to"),
                    input.day("date")!!, role, ctx)
                else -> fail("Unknown action: $label")
            }

            if (refused != null) {
                assertEquals(refused, assertFailsWith<IllegalArgumentException>(label) { perform() }.message, label)
                continue
            }

            val writes = perform()
            val stored = rows.associateBy { it.key }
            val records = writes.map { write ->
                when (write) {
                    is RecordWrite.New -> write.record
                    is RecordWrite.Edit -> stored.getValue(write.key).edit(write.edits)
                }
            }
            for (kind in listOf("plants", "timeline")) {
                val actual = records.filter { it.key.kind == kind }.map { it.data }
                assertEquals(expected.list(kind), actual, "$label: $kind")
            }
            // A new history entry also has its fields in the web's order
            val entries = records.filter { it.key.kind == RecordKinds.timeline.name }.map { it.data }
            assertEquals(expected.list("timeline").map { it.keys.toList() },
                entries.map { it.keys.toList() }, label)
            // The count the service returns is the number of plants it saved
            val result = expected["result"]
            if (result != null && result != JsonNull) {
                val saved = writes.count { it is RecordWrite.Edit && it.key.kind == RecordKinds.plants.name }
                assertEquals(result.jsonPrimitive.int, saved, label)
            }
        }
    }
}
