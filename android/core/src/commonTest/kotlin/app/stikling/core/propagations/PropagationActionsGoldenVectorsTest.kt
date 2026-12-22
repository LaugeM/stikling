package app.stikling.core.propagations

import app.stikling.core.goldenVectors
import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.Places
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

private val space = RecordSpace(RecordOwner.Collection, "synthetic-collection")

private fun cases(file: String) =
    wireJson.parseToJsonElement(goldenVectors(file)).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
        .also { assertTrue(it.isNotEmpty()) }

private fun JsonObject.obj(key: String) = getValue(key).jsonObject
private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
private fun JsonObject.maybe(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

private fun contextOf(input: JsonObject, ids: List<String> = emptyList()): WriteContext {
    val next = ids.iterator()
    return WriteContext(space, Instant.parse(input.str("now")), UtcOffset(hours = 1).asTimeZone(), input.maybe("person")) {
        next.next()
    }
}

class PropagationCareGoldenVectorsTest {
    @Test
    fun theSheetLogsAndRemovesCareAsTheWebDoes() {
        for (case in cases("propagation-care-writes")) {
            val name = case.str("name")
            val input = case.obj("input")
            val expected = case.obj("expected")
            val context = contextOf(input, input.getValue("ids").jsonArray.map { it.jsonPrimitive.content })
            val role = enumValueOf<CollectionRole>(input.str("role"))
            val entry = (input["entry"] as? JsonObject)?.let {
                RawRecord.read(space, "propagationCareLogs", it.toString())
            }
            val writes = try {
                if (input.getValue("delete").jsonPrimitive.boolean) {
                    PropagationCareWrites.delete(entry!!, role, context)
                } else {
                    listOf(
                        PropagationCareWrites.log(
                            RawRecord.read(space, "propagations", input.getValue("batch").toString()),
                            enumValueOf<PropagationCareKind>(input.str("kind")), LocalDate.parse(input.str("day")),
                            input.maybe("moisture")?.toInt(),
                            (input["feed"] as? JsonObject)?.let { RawRecord.read(space, "feeds", it.toString()) },
                            input.getValue("products").jsonArray.map { RawRecord.read(space, "products", it.toString()) },
                            role, context,
                        ),
                    )
                }
            } catch (e: IllegalArgumentException) {
                assertTrue(expected.getValue("rejected").jsonPrimitive.boolean, "$name: ${e.message}")
                continue
            }
            assertFalse(expected.getValue("rejected").jsonPrimitive.boolean, name)
            val written = writes.map {
                when (it) {
                    is RecordWrite.New -> it.record.data
                    is RecordWrite.Edit -> entry!!.edit(it.edits).data
                }
            }
            val wanted = expected.getValue("propagationCareLogs").jsonArray.map { it.jsonObject }
            assertEquals(wanted, written, name)
            if (writes.firstOrNull() is RecordWrite.New) {
                wanted.zip(written).forEach { (w, r) -> assertEquals(w.toString(), r.toString(), "$name: wire order") }
            }
        }
    }

    @Test
    fun aDateRowSavesOrClearsTheDateAsTheWebDoes() {
        for (case in cases("propagation-date-writes")) {
            val name = case.str("name")
            val input = case.obj("input")
            val expected = case.obj("expected")
            val record = RawRecord.read(space, "propagations", input.getValue("record").toString())
            val writes = try {
                PropagationWrites.saveDate(
                    record, enumValueOf<PropagationDate>(input.str("field")), input.maybe("day")?.let(LocalDate::parse),
                    enumValueOf<CollectionRole>(input.str("role")), contextOf(input),
                )
            } catch (e: IllegalArgumentException) {
                assertTrue(expected.getValue("rejected").jsonPrimitive.boolean, "$name: ${e.message}")
                continue
            }
            assertFalse(expected.getValue("rejected").jsonPrimitive.boolean, name)
            val after = record.edit((writes.single() as RecordWrite.Edit).edits).data
            val wanted = expected.getValue("propagations").jsonArray.single().jsonObject
            // The web writes every field of the model. The app only changes the ones named, so compare those.
            for (key in listOf("firstRootOn", "firstLeafOn", "firstGerminatedOn", "stage", "updatedAt", "futureField")) {
                assertEquals(wanted[key].orNull(), after[key].orNull(), "$name: $key")
            }
            assertEquals(record.data.keys, after.keys, "$name: no other field is added")
        }
    }

    private fun JsonElement?.orNull(): JsonElement = this ?: JsonNull
}

class PotUpSheetGoldenVectorsTest {
    @Test
    fun theSheetStartsAndOffersWhatTheWebDoes() {
        val places = Places(
            listOf(
                Place("abcdef00-1234-4567-89ab-000000000070", "Kitchen"),
                Place("abcdef00-1234-4567-89ab-000000000071", "Window", "abcdef00-1234-4567-89ab-000000000070"),
            ),
        )
        for (case in cases("pot-up-sheet")) {
            val name = case.str("name")
            val input = case.obj("input")
            val expected = case.obj("expected")
            when (input.str("action")) {
                "start", "pickPot" -> {
                    val fields = input.obj("batch")
                    val batch = checkNotNull(RecordReader(TimeZone.UTC).decode<Propagation>(fields))
                    val start = PotUpSheetRules.start(batch, fields, places)
                    if (input.str("action") == "start") {
                        assertEquals(expected.maybe("nickname"), start.nickname, name)
                        assertEquals(expected.str("medium"), start.medium.name, name)
                        assertEquals(expected.maybe("soilMixId"), start.soilMixId, name)
                        assertEquals(expected.maybe("soilBatchId"), start.soilBatchId, name)
                        assertEquals(expected.maybe("location"), start.place, name)
                    } else {
                        val picked = input.maybe("chosen")
                        var medium = picked?.let { enumValueOf<GrowingMedium>(it) } ?: start.medium
                        val chosen = start.mediumChosen || picked != null
                        val after = input.getValue("pots").jsonArray.map {
                            medium = PotUpSheetRules.mediumAfterPicking(it.jsonPrimitive.content == "self", medium, chosen)
                            medium.name
                        }
                        assertEquals(expected.getValue("mediums").jsonArray.map { it.jsonPrimitive.content }, after, name)
                    }
                }
                "batches" -> {
                    val batches = input.getValue("batches").jsonArray.map { RawRecord.read(space, "soilBatches", it.toString()) }
                    val mixings = input.getValue("mixings").jsonArray.map { RawRecord.read(space, "batchMixings", it.toString()) }
                    val mix = input.str("mixId")
                    val choices = PotUpSheetRules.soilBatches(mix, input.maybe("current"), batches, mixings, TimeZone.UTC)
                    val wanted = expected.getValue("choices").jsonArray.map { it.jsonObject }
                    assertEquals(wanted.map { it.str("id") }, choices.map { it.id }, name)
                    assertEquals(wanted.map { it.str("litres").toDouble() }, choices.map { it.litres }, name)
                    assertEquals(wanted.map { it.str("usedUp").toBoolean() }, choices.map { it.usedUp }, name)
                    assertEquals(expected.maybe("newest"), PotUpSheetRules.newestBatch(mix, batches, mixings, TimeZone.UTC), name)
                }
                "kinds" -> assertEquals(
                    expected.getValue("kinds").jsonArray.map { it.jsonPrimitive.content },
                    PropagationCareWrites.kindsFor(enumValueOf<GrowingMedium>(input.str("medium"))).map { it.name },
                    name,
                )
                else -> fail("Unknown case: $name")
            }
        }
    }
}
