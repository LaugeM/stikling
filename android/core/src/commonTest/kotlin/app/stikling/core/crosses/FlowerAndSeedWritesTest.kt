package app.stikling.core.crosses

import app.stikling.core.flowering.FlowerStage
import app.stikling.core.flowering.FloweringWrites
import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.string
import app.stikling.core.sync.wireJson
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
import kotlin.time.Instant

class FlowerAndSeedWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val ctx = WriteContext(space, Instant.parse("2026-12-18T07:15:42Z"), UtcOffset(hours = 1).asTimeZone(), null) {
        "abcdef00-1234-4567-89ab-000000000801"
    }

    @Test
    fun casesMatchTheRecordsWrittenByTheServices() {
        val cases = wireJson.parseToJsonElement(goldenVectors("flower-and-seed-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 74)
        for (case in cases.map { it.jsonObject }) {
            val name = case["name"].string!!
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            val kind = input["kind"].string!!
            val fields = input.getValue("fields").jsonObject
            val role = enumValueOf<CollectionRole>(input["role"].string!!)
            fun raw(key: String, kind: String) = (input[key] as? JsonObject)?.let { RawRecord.read(space, kind, it.toString()) }
            val row = raw("row", kind)
            val linked = raw("linked", "timeline")
            val plant = raw("plant", "plants")
            val ids = input.getValue("ids").jsonArray.toList()
            var index = 0
            val context = ctx.copy(now = Instant.parse(input["now"].string!!), createdBy = input["person"].string) {
                ids[index++].string!!
            }
            fun run(): List<RecordWrite> {
                val action = input["action"].string
                if (action == "lotFromCross") {
                    val cross = requireNotNull(raw("cross", "crosses"))
                    val form = CrossWrites.lotFromCross(cross, listOfNotNull(row), listOfNotNull(plant))
                    return listOf(CrossWrites.saveLotFromCross(form, fields, context, role))
                }
                if (kind != "floweringMarks") {
                    val type = SeedRecordKind.entries.first { it.wire == kind }
                    return if (action == "delete") CrossWrites.delete(type, row, context, role)
                    else listOf(CrossWrites.save(type, row, fields, context, role))
                }
                val f = FloweringWrites(context, role)
                val stage = enumValueOf<FlowerStage>(fields["stage"].string ?: "Buds")
                return when (action) {
                    "mark" -> f.mark(plant!!, stage, LocalDate.parse(fields["day"].string!!))
                    "still" -> listOf(f.still(plant!!, stage))
                    "past" -> f.addPast(plant!!, fields["buds"].string, fields["flower"].string!!, fields["until"].string)
                    "remove" -> f.remove(row!!, listOfNotNull(linked))
                    else -> error("Unknown vector action: " + action)
                }
            }
            val byKey = listOfNotNull(row, linked, plant).associateBy { it.key }
            val results = if (expected.getValue("refused").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(name) { run() }; emptyList()
            } else run()
            val wanted = expected.getValue("writes").jsonArray
            assertEquals(wanted.size, results.size, name)
            results.forEachIndexed { i, write ->
                val data = when (write) {
                    is RecordWrite.New -> write.record
                    is RecordWrite.Edit -> byKey.getValue(write.key).edit(write.edits)
                }
                val reference = wanted[i].jsonObject
                assertEquals(reference["kind"].string, data.key.kind, name)
                assertEquals(space, data.key.space, name)
                val saved = reference.getValue("record").jsonObject
                assertEquals(saved, data.data, name)
                if (write is RecordWrite.New) assertEquals(saved.keys.toList(), data.data.keys.toList(), name)
            }
            assertEquals(ids.size, index, name)
        }
    }

    @Test
    fun distinctCrossesRemainDistinctAcrossIndependentSnapshots() {
        fun id(suffix: String): String {
            val cross = RawRecord.read(space, "crosses", """{"id":"abcdef00-1234-4567-89ab-000000000$suffix"}""")
            return CrossWrites.lotFromCross(cross, emptyList(), emptyList()).id
        }
        assertEquals(id("805"), id("805"))
        assertTrue(id("805") != id("806"))
    }

    @Test
    fun aRestoredLotIsStampedPastADeletionFromAClockThatIsAhead() {
        val cross = RawRecord.read(space, "crosses", """{"id":"abcdef00-1234-4567-89ab-000000000805"}""")
        val gone = "2026-12-18T07:18:00Z"
        val id = CrossWrites.lotFromCross(cross, emptyList(), emptyList()).id
        val lot = RawRecord.read(space, "seedLots", """{"id":"$id","updatedAt":"$gone","deletedAt":"$gone"}""")
        val form = CrossWrites.lotFromCross(cross, listOf(lot), emptyList())
        val write = CrossWrites.saveLotFromCross(form, buildJsonObject {}, ctx, CollectionRole.Editor) as RecordWrite.Edit
        val row = lot.edit(write.edits).data
        assertEquals(JsonNull, row["deletedAt"])
        assertTrue(Instant.parse(row["updatedAt"].string!!) > Instant.parse(gone))
    }

    @Test
    fun aNanosecondClockChoosesUtcRatherThanTheOldOffset() {
        val row = RawRecord.read(space, "pollen",
            """{"id":"abcdef00-1234-4567-89ab-000000000800","fromName":"X","updatedAt":"2026-12-17T10:00:00+03:00"}""")
        val write = CrossWrites.save(SeedRecordKind.Pollen, row, buildJsonObject {}, ctx.copy(
            now = Instant.parse("2026-12-18T07:15:42.123456789Z")), CollectionRole.Editor) as RecordWrite.Edit
        // .NET's RoundNow is this same clock rounded down to its representable tick.
        val cases = wireJson.parseToJsonElement(goldenVectors("flower-and-seed-writes")).jsonObject.getValue("cases").jsonArray
        val example = cases.single { it.jsonObject["name"].string == "pollen: Edit only the note" }.jsonObject
        val written = example.getValue("expected").jsonObject.getValue("writes").jsonArray.single().jsonObject
        assertEquals(written.getValue("record").jsonObject["updatedAt"], row.edit(write.edits).data["updatedAt"])
    }

    @Test
    fun anEditCannotTargetADifferentCollectionOrKind() {
        val other = RecordSpace(RecordOwner.Collection, "other")
        val data = """{"id":"abcdef00-1234-4567-89ab-000000000800","fromName":"X"}"""
        for (row in listOf(RawRecord.read(other, "pollen", data), RawRecord.read(space, "crosses", data))) {
            assertFailsWith<IllegalArgumentException> { CrossWrites.save(SeedRecordKind.Pollen, row, buildJsonObject {}, ctx, CollectionRole.Editor) }
        }
    }

    @Test
    fun aMalformedLinkedIdIsNotSilentlySkipped() {
        val row = RawRecord.read(space, "floweringMarks", """{"id":"abcdef00-1234-4567-89ab-000000000800","timelineEntryId":42}""")
        assertFailsWith<IllegalArgumentException> { FloweringWrites(ctx, CollectionRole.Editor).remove(row, emptyList()) }
    }

    @Test
    fun aFormCannotSupplyItsOwnIdentityOrOverwriteAnExtension() {
        for (field in listOf("id", "future", "deletedAt")) {
            assertFailsWith<IllegalArgumentException> {
                CrossWrites.save(SeedRecordKind.Lot, null, buildJsonObject { put("genus", "Hoya"); put(field, "x") }, ctx, CollectionRole.Editor)
            }
        }
    }
}
