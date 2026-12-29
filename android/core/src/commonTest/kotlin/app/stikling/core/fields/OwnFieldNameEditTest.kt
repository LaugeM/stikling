package app.stikling.core.fields

import app.stikling.core.edits.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** Synthetic examples of the SheetEdit overload in OwnFieldService, including stripped deletes. */
class OwnFieldNameEditTest {
    private val id = "ad000000-0000-4000-8000-000000000001"
    private val other = "ad000000-0000-4000-8000-000000000002"
    private val ctx = WriteContext(MainSpaces.collection, Instant.parse("2026-03-01T10:00:00Z"), TimeZone.UTC, null) { error("must retain id") }
    private fun row(name: String, key: String = id, extra: String = "") = RawRecord.read(ctx.space, "ownFields",
        """{"id":"$key","name":"$name","kind":"Choice","choices":["one"],"future":{"flag":7}$extra}""")
    private val opened = row("Cutting")
    private fun writes(typed: String, vararg fields: RawRecord, a: EditAnswers = EditAnswers(), role: CollectionRole = CollectionRole.Editor) =
        OwnFieldNameEdit.writes(opened, fields.toList(), typed, a, ctx, role, false)
    private fun question(vararg fields: RawRecord) = assertFailsWith<AskFirst> { writes("Mine", *fields) }.question
    private fun saved(initial: RawRecord, change: RecordWrite) = when (change) {
        is RecordWrite.New -> change.record
        is RecordWrite.Edit -> initial.editToSave(change.edits)
    }

    @Test fun renameKeepsNewerChoicesAndUnknownFields() {
        val live = row("Cutting", extra = ""","Choices":["new"],"future2":{"count":3}""")
        val out = saved(live, writes(" Mine ",live).single())
        assertEquals("Mine", out.data.webField("name")?.jsonPrimitive?.content)
        assertEquals(live.data.webField("choices"), out.data.webField("choices"))
        assertEquals(live.data["future2"], out.data["future2"])
        assertTrue(writes("Mine",out).isEmpty()) // retry without writing a timestamp
    }

    @Test fun newerNameNeedsAnExplicitFreshDecision() {
        val live=row("Newest")
        val conflict = (question(live) as EditQuestion.Newer).conflicts.single()
        assertEquals("name", conflict.unit.name)
        assertTrue(writes("Mine",live,a=EditAnswers().pick(conflict,EditChoice.Newer)).isEmpty())
        val pick=EditAnswers().pick(conflict,EditChoice.Mine)
        assertEquals("Mine",saved(live,writes("Mine",live,a=pick).single()).data["name"]?.jsonPrimitive?.content)
        assertFailsWith<AskFirst> { writes("Mine",row("Even later"),a=pick) }
    }

    @Test fun deletedDoesNotReturnWithoutPermissionAndExplicitRestoreKeepsTheWholeRow() {
        val gone=RawRecord.read(ctx.space,"ownFields","""{"id":"$id","deletedAt":"2026-02-13T10:00:00Z"}""")
        assertEquals(EditQuestion.Deleted,question(gone)); assertEquals(EditQuestion.Deleted,question())
        val out=(writes("Mine",gone,a=EditAnswers(bringBack=true)).single() as RecordWrite.New).record
        assertEquals(id,out.key.id); assertFalse(out.isDeleted()); assertEquals(opened.data["future"],out.data["future"])
        assertEquals(opened.data["choices"],out.data["choices"]); assertEquals("Mine",out.data["name"]?.jsonPrimitive?.content)
    }

    @Test fun cannotReuseSomeoneElsesNameIncludingWhenRestoringOrReadOnly() {
        val occupied=row("MINE",other)
        assertFailsWith<OwnFieldNameEdit.NameInUse> { writes("Mine",occupied,a=EditAnswers(bringBack=true)) }
        for (role in listOf(CollectionRole.Helper,CollectionRole.Viewer)) assertFailsWith<IllegalArgumentException> { writes("Mine",opened,role=role) }
    }

    @Test fun legacyNullDoesNotOccupyTheLiteralTextNameInEitherLanguage() {
        val old = RawRecord.read(ctx.space, "ownFields", """{"id":"$other","name":null}""")
        val named = row("null", other)
        for (danish in listOf(false, true)) {
            val result = OwnFieldNameEdit.writes(opened,listOf(opened,old),"null",EditAnswers(),ctx,CollectionRole.Editor,danish)
            assertEquals("null",saved(opened,result.single()).data["name"]?.jsonPrimitive?.content)
            assertFailsWith<OwnFieldNameEdit.NameInUse> {
                OwnFieldNameEdit.writes(opened,listOf(opened,named),"null",EditAnswers(),ctx,CollectionRole.Editor,danish)
            }
        }
    }
}
