package app.stikling.core.leaves

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.shelves.LeafWrites
import app.stikling.core.shelves.Variegation
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.string
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class LeafEditsTest {
    private val space = RecordSpace(RecordOwner.Collection, "sample")
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private val now = Instant.parse("2026-11-01T12:00:00Z")
    private var next = 700
    private fun context() = WriteContext(space, now, TimeZone.UTC, null) { id(next++) }
    private fun edits(role: CollectionRole = CollectionRole.Editor) = LeafEdits(context(), role)
    private fun row(kind: String, body: String) = RawRecord.read(space, kind, body)

    private fun leaf(rating: String = "High", note: String? = null, updated: String = "2026-10-01T10:00:00Z", deleted: Boolean = false) = row("leaves",
        """{"id":"${id(1)}","subjectType":"Propagation","subjectId":"${id(2)}","on":"2026-10-01","rating":"$rating","note":${note?.let { "\"$it\"" }},
        "timelineEntryId":"${id(3)}","createdAt":"2026-10-01T10:00:00Z","updatedAt":"$updated","deletedAt":${if (deleted) "\"$updated\"" else "null"},"later":{"kept":true}}""")

    private fun line(deleted: Boolean = false) = row("timeline",
        """{"id":"${id(3)}","subjectType":"Propagation","subjectId":"${id(2)}","kind":"Change","event":"NewLeaf","photoIds":["${id(4)}"],
        "occurredAt":"2026-10-01T10:00:00Z","createdAt":"2026-10-01T10:00:00Z","updatedAt":"2026-10-01T10:00:00Z","deletedAt":${if (deleted) "\"2026-10-02T10:00:00Z\"" else "null"}}""")

    private fun List<RecordWrite>.on(vararg rows: RawRecord): Map<String, JsonObject> = associate { write ->
        when (write) {
            is RecordWrite.New -> write.record.key.kind to write.record.data
            is RecordWrite.Edit -> write.key.kind to rows.single { it.key == write.key }.edit(write.edits).data
        }
    }

    @Test
    fun aNewLeafKeepsItsPhotosOnItsOwnLineAndTheNewestBecomesTheCover() {
        val plant = row("plants", """{"id":"${id(2)}","createdAt":"2026-01-01T10:00:00Z","updatedAt":"2026-01-01T10:00:00Z","later":1}""")
        val photos = listOf(StoredPhoto(id(4), 800, 600, null, null, Instant.parse("2026-10-30T10:00:00Z")),
            StoredPhoto(id(5), 800, 600, null, null, Instant.parse("2026-10-31T10:00:00Z")))
        val writes = edits().add(plant, LeafForm("2026-10-31", Variegation.Low, " cream edge "), photos)
        assertEquals(listOf("photos", "photos", "plants", "timeline", "leaves"),
            writes.map { if (it is RecordWrite.New) it.record.key.kind else (it as RecordWrite.Edit).key.kind })
        val saved = writes.on(plant)
        assertEquals(id(5), saved.getValue("plants").getValue("coverPhotoId").string)
        assertEquals(listOf(id(4), id(5)), saved.getValue("timeline").getValue("photoIds").jsonArray.map { it.string })
        assertEquals(saved.getValue("timeline").getValue("id"), saved.getValue("leaves").getValue("timelineEntryId"))
        assertEquals("cream edge", saved.getValue("leaves").getValue("note").string)
    }

    @Test
    fun nothingIsLoggedOnADeletedSubjectOrByAHelper() {
        val gone = row("plants", """{"id":"${id(2)}","updatedAt":"2026-01-01T10:00:00Z","deletedAt":"2026-01-01T10:00:00Z"}""")
        val live = row("propagations", """{"id":"${id(2)}","updatedAt":"2026-01-01T10:00:00Z"}""")
        val form = LeafForm("2026-10-31", Variegation.Low)
        assertFailsWith<IllegalArgumentException> { edits().add(gone, form, emptyList()) }
        assertFailsWith<IllegalArgumentException> { edits(CollectionRole.Helper).add(live, form, emptyList()) }
        assertFailsWith<IllegalArgumentException> { edits().add(live, form.copy(rating = null), emptyList()) }
        assertFailsWith<IllegalArgumentException> { edits().add(live, form.copy(on = "2026-11-02"), emptyList()) }
    }

    @Test
    fun aLeafWithEmptySlotsInItsLinkedPhotoListCanBeCorrected() {
        val originally = line()
        val photos = """[null,"${id(4)}",null]"""
        for (stored in listOf(photos, "null", "[null]")) {
            val history = row("timeline", originally.json.replace("""["${id(4)}"]""", stored))
            val leaf = leaf()
            val mine = LeafForm.of(leaf).copy(note = "A new edge")
            val result = edits().edit(leaf, leaf, mine, listOf(history), EditAnswers()).on(leaf, history)
            assertEquals("A new edge", result.getValue("leaves").getValue("note").string)
            assertEquals(stored, result.getValue("timeline").getValue("photoIds").toString())
            assertEquals(
                stored != photos,
                LeafWrites(context(), CollectionRole.Editor)
                    .removeLeaf(leaf, listOf(history)).on(leaf, history).getValue("timeline").getValue("deletedAt") != JsonNull,
            )
        }
        val invalid = row("timeline", originally.json.replace("""["${id(4)}"]""", """[null,"not-a-guid"]"""))
        assertFailsWith<IllegalArgumentException> { LeafWrites(context(), CollectionRole.Editor).removeLeaf(leaf(), listOf(invalid)) }
    }

    @Test
    fun aCorrectionKeepsWhatAnotherDeviceChangedAndAsksAboutTheSameField() {
        val opened = leaf()
        val stored = leaf(rating = "Medium", updated = "2026-10-05T10:00:00Z")
        val saved = edits().edit(stored, opened, LeafForm("2026-10-01", Variegation.High, "typed"), listOf(line()), EditAnswers()).on(stored, line())
        assertEquals("Medium", saved.getValue("leaves").getValue("rating").string)
        assertEquals("typed", saved.getValue("leaves").getValue("note").string)
        assertEquals(true, saved.getValue("leaves").getValue("later").jsonObject.getValue("kept").jsonPrimitive.boolean)
        assertTrue(saved.getValue("timeline").getValue("text").string!!.startsWith("New leaf: Medium"))

        val mine = LeafForm("2026-10-01", Variegation.Low)
        val question = assertIs<EditQuestion.Newer>(assertFailsWith<AskFirst> { edits().edit(stored, opened, mine, listOf(line()), EditAnswers()) }.question)
        assertEquals(listOf("rating"), question.conflicts.single().fields)
        val answers = EditAnswers().pick(question.conflicts.single(), EditChoice.Mine)
        assertEquals("Low", edits().edit(stored, opened, mine, listOf(line()), answers).on(stored, line()).getValue("leaves").getValue("rating").string)
    }

    @Test
    fun aDeletedLeafComesBackWithANewLineOnlyWhenItsOwnIsGone() {
        val opened = leaf()
        val stripped = row("leaves", """{"id":"${id(1)}","createdAt":"2026-10-01T10:00:00Z","updatedAt":"2026-10-05T10:00:00Z","deletedAt":"2026-10-05T10:00:00Z"}""")
        val form = LeafForm("2026-10-02", Variegation.High, "typed")
        assertEquals(EditQuestion.Deleted, assertFailsWith<AskFirst> { edits().edit(stripped, opened, form, listOf(line()), EditAnswers()) }.question)

        val back = EditAnswers(bringBack = true)
        val withNewLine = edits().edit(stripped, opened, form, listOf(line(deleted = true)), back).on(stripped, line())
        val leaf = withNewLine.getValue("leaves")
        assertEquals(id(2), leaf.getValue("subjectId").string)
        assertEquals(JsonNull, leaf.getValue("deletedAt"))
        assertEquals("2026-10-02", leaf.getValue("on").string)
        assertEquals(withNewLine.getValue("timeline").getValue("id"), leaf.getValue("timelineEntryId"))
        assertEquals("Propagation", withNewLine.getValue("timeline").getValue("subjectType").string)

        val onItsOwn = edits().edit(stripped, opened, form, listOf(line()), back).on(stripped, line())
        assertEquals(id(3), onItsOwn.getValue("leaves").getValue("timelineEntryId").string)
        assertEquals(id(3), onItsOwn.getValue("timeline").getValue("id").string)
        assertEquals(1, onItsOwn.getValue("timeline").getValue("photoIds").jsonArray.size)
    }
}
