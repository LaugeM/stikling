package app.stikling.core.shelves

import app.stikling.core.care.SubjectType
import app.stikling.core.goldenVectors
import app.stikling.core.model.StocktakeAnswer
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.string
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class ShelfWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "sample")
    private val id = "abcdef00-1234-4567-89ab-000000000101"
    private val linked = "abcdef00-1234-4567-89ab-000000000102"
    private val editor = CollectionRole.Editor

    @Test
    fun leafShelfAndStocktakeActionsMatchTheRecordsCoreWrote() {
        val cases = wireJson.parseToJsonElement(goldenVectors("shelf-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 83)
        for (c in cases.map { it.jsonObject }) {
            val name = c.getValue("name").string!!
            val input = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            fun text(key: String) = requireNotNull(input[key].string)
            fun list(key: String) = input.getValue(key).jsonArray.map { it.string!! }
            fun rows(key: String) = input.getValue(key).jsonArray.map { RawRecord.read(space, key, it.toString()) }
            var allocs = 0
            val ctx = WriteContext(space, Instant.parse(text("now")), TimeZone.UTC, text("person")) { list("ids")[allocs++] }
            val role = CollectionRole.valueOf(text("role"))
            val leaves = LeafWrites(ctx, role)
            val shelf = ShelfWrites(ctx, role)
            val types = SubjectType.valueOf(text("type"))
            val rating = Variegation.valueOf(text("rating"))
            val day = LocalDate.parse(text("day")); val note = input["note"].string
            val plant = text("subject"); val photo = text("photo")
            val leaf = rows("leaves").singleOrNull { it.key.id == text("leafId") }
            fun run(): List<RecordWrite> = when (text("action")) {
                "leafAdd" -> leaves.add(types, plant, rating, day, note, list("captureIds"))
                "leafEdit" -> leaves.editLeaf(requireNotNull(leaf), rows("timeline"), day, rating, note)
                "leafRemove" -> leaves.removeLeaf(leaf, rows("timeline"))
                "mark" -> listOf(shelf.mark(rows("photos").singleOrNull { it.key.id == photo },
                    rows(if (types == SubjectType.Propagation) "propagations" else "plants").singleOrNull { it.key.id == plant },
                    types, text("x").toDouble(), text("y").toDouble()))
                "unmark" -> shelf.removeMark(rows("photoMarks").singleOrNull { it.key.id == text("markId") })
                "unmarkPhoto" -> shelf.removeMarksOfPhoto(photo, rows("photoMarks"))
                "stockRecord" -> listOf(shelf.record(plant, StocktakeAnswer.valueOf(text("answer")), rows("stocktakeEntries")))
                "stockClear" -> shelf.clearToday(plant, rows("stocktakeEntries"))
                else -> error("Unknown action")
            }
            if (expected.getValue("rejected").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(name) { run() }
                assertEquals(0, allocs, name)
                continue
            }
            val writes = run()
            val old = listOf("leaves", "timeline", "photoMarks", "stocktakeEntries").flatMap(::rows).associateBy { it.key }
            val want = expected.getValue("writes").jsonArray
            assertEquals(want.size, writes.size, name)
            assertEquals(writes.count { it is RecordWrite.New }, allocs, name)
            for ((i, w) in writes.withIndex()) {
                val row = when(w) {
                    is RecordWrite.New -> w.record
                    is RecordWrite.Edit -> old.getValue(w.key).edit(w.edits)
                }
                val target = want[i].jsonObject
                assertEquals(space, row.key.space, name)
                assertEquals(target.getValue("kind").string, row.key.kind, name)
                val wantedRow = target.getValue("record").jsonObject
                assertEquals(wantedRow, row.data, name)
                if (w is RecordWrite.New) assertEquals(wantedRow.keys.toList(), row.data.keys.toList(), name)
            }
        }
    }

    private fun record(kind: String, key: String, body: String, s: RecordSpace = space): RawRecord =
        RawRecord.read(s, kind, """{"id":"$key",$body}""")

    @Test
    fun malformedReferencesAndForeignCollectionsAreRejectedBeforeReturningAnyWrites() {
        val ctx = WriteContext(space, Instant.parse("2026-11-01T22:30:00Z"), TimeZone.UTC, null) { error("No new id") }
        val shelf = ShelfWrites(ctx, editor); val leaves = LeafWrites(ctx, editor)
        val good = record("photoMarks", id, """"photoId":"$linked","x":"0.5000"""")
        val bad = record("photoMarks", linked, """"photoId":{}""")
        assertFailsWith<IllegalArgumentException> { shelf.removeMarksOfPhoto(linked, listOf(good,bad)) }
        assertFailsWith<IllegalArgumentException> { shelf.removeMark(record("photoMarks", id, """"x":[]""")) }
        val other = RecordSpace(RecordOwner.Collection, "different")
        assertFailsWith<IllegalArgumentException> { shelf.clearToday(id, listOf(record("stocktakeEntries", linked, """"plantId":"$id"""", other))) }
        assertFailsWith<IllegalArgumentException> { shelf.record(id, StocktakeAnswer.Here, listOf(record("stocktakeEntries", id, """"on":"tomorrow""""))) }
        val leaf = record("leaves", id, """"subjectId":"$id","timelineEntryId":"$linked"""")
        assertFailsWith<IllegalArgumentException> {
            leaves.removeLeaf(leaf, listOf(record("timeline", linked, """"subjectId":"$id","photoIds":42""")))
        }
        assertFailsWith<IllegalArgumentException> {
            leaves.add(SubjectType.Plant, id, Variegation.Low, LocalDate(2025,1,1), "", listOf("bad"))
        }
        assertFailsWith<IllegalArgumentException> {
            leaves.removeLeaf(leaf, listOf(record("timeline", linked, """"subjectId":"$id"""", other)))
        }
    }

    @Test
    fun localMidnightUsesTheNewDayAndTheWebClockKeepsOneHundredNanosecondTicks() {
        val ctx = WriteContext(space, Instant.parse("2026-11-01T23:30:00.123456789Z"),
            UtcOffset(hours = 2).asTimeZone(), null) { error("Must update today's existing entry") }
        val row = record("stocktakeEntries", linked,
            """"PLANTID":"${id.uppercase()}","on":"2026-11-02","answer":"Here","updatedAt":"2026-11-01T22:30:00+02:00"""")
        val w = assertIs<RecordWrite.Edit>(ShelfWrites(ctx, editor).record(id, StocktakeAnswer.NotFound, listOf(row)))
        val saved = row.edit(w.edits).data
        assertEquals("2026-11-01T23:30:00.1234567+00:00", saved.getValue("updatedAt").string)
        assertEquals("NotFound", saved.getValue("answer").string)
        assertEquals(id.uppercase(), saved.getValue("PLANTID").string)
    }
}
