package app.stikling.core.pots

import app.stikling.core.edits.*
import app.stikling.core.photos.Crop
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class PotPictureEditsTest {
    private val space = RecordSpace(RecordOwner.Collection, "invented")
    private fun id(n: Int) = "ae000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private val ctx = WriteContext(space, Instant.parse("2026-03-01T10:00:00Z"), TimeZone.UTC, null) { error("No new ids") }
    private val pot = RawRecord.read(space, "pots", """{"id":"${id(1)}","name":"Paper pot"}""")
    private fun photo(owner: String = id(1), type: String = "Pot") = RawRecord.read(space, "photos",
        """{"id":"${id(2)}","subjectId":"$owner","subjectType":"$type","description":"outdated","Description":"From elsewhere",
           "Frame":{"x":0.5,"y":0.5,"zoom":1,"future":37},"future":9}""")
    private fun writes(photo: RawRecord, opened: JsonObject, typed: JsonObject, answer: EditAnswers = EditAnswers(),
                       role: CollectionRole = CollectionRole.Editor) =
        PotPictureEdits.plan(pot, photo, id(1), id(2), opened, typed, answer, ctx, role)

    @Test fun aNewerCaptionAsksBeforeWritingAndAChoiceLeavesUnknownFieldsAlone() {
        val row = photo()
        val was = PotPictureEdits.caption("When opened")
        val mine = PotPictureEdits.caption("  A  new caption  ")
        val conflict = assertIs<EditQuestion.Newer>(assertFailsWith<AskFirst> { writes(row, was, mine) }.question).conflicts.single()
        assertTrue(writes(row, was, mine, EditAnswers().pick(conflict, EditChoice.Newer)).isEmpty())
        val edit = assertIs<RecordWrite.Edit>(writes(row, was, mine, EditAnswers().pick(conflict, EditChoice.Mine)).single())
        val result = row.editToSave(edit.edits).data
        assertEquals(JsonPrimitive("A new caption"), result.webField("description"))
        assertEquals(row.data.webField("frame"), result.webField("frame"))
        assertEquals(JsonPrimitive(9), result["future"])
    }

    @Test fun framingPreservesUnknownCoordinatesAndRefusesMovedPicturesAndReadOnlyRoles() {
        val row = photo()
        val opened = PotPictureEdits.frame(null)
        val typed = PotPictureEdits.frame(Crop(.4, .6, 2.0))
        val edit = assertIs<RecordWrite.Edit>(writes(row, opened, typed).single())
        val result = row.editToSave(edit.edits).data
        val frame = result.webField("frame")!!.jsonObject
        assertEquals(JsonPrimitive(37), frame["future"])
        assertEquals(2.0, frame.getValue("zoom").jsonPrimitive.double)
        assertEquals(row.data.webField("description"), result.webField("description"))
        assertFailsWith<PotGoneException> { writes(photo(owner = id(8)), opened, typed) }
        assertFailsWith<PotGoneException> { writes(photo(type = "Wish"), opened, typed) }
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertFailsWith<IllegalArgumentException> { writes(row, opened, typed, role = role) }
        }
    }
}
