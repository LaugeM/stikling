package app.stikling.core.edits

import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.setEdits
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class FormEditsTest {
    @Serializable
    private data class Form(
        val name: String? = null, val note: String? = null, val every: Int = 1, val unit: String = "Days",
        val from: Int? = null, val to: Int? = null, val tags: List<String> = emptyList(), val own: Map<String, String> = emptyMap(),
    )

    private enum class Wrong { FromAfterTo, NoName }

    private val edits = FormEdits(Form.serializer(), listOf("every", "unit"))
    private val opened = Form(name = "Fern", note = "Old", tags = listOf("a", "b"), own = mapOf("x" to "1", "y" to "2"))

    private fun question(block: () -> Unit) = assertFailsWith<AskFirst> { block() }.question as EditQuestion.Newer
    private fun fits(form: Form) = buildList {
        if (form.from != null && form.to != null && form.from > form.to) add(Wrong.FromAfterTo)
        if (form.name == null) add(Wrong.NoName)
    }

    @Test
    fun theFormIsSavedAsItIsWhenNothingChangedElsewhere() {
        val mine = opened.copy(note = "  Old ")
        assertSame(mine, edits.merge(opened, mine, opened))
    }

    @Test
    fun eachFieldKeepsTheChangeFromTheSideThatMadeIt() {
        val merged = edits.merge(opened, opened.copy(every = 3), opened.copy(note = "Newer", name = null))
        assertEquals(opened.copy(every = 3, note = "Newer", name = null), merged)
    }

    @Test
    fun theSameChangeOnBothSidesIsNoQuestion() {
        val both = opened.copy(note = "Same\nline")
        assertEquals(both, edits.merge(opened, opened.copy(note = "Same\r\nline "), both))
    }

    @Test
    fun aFieldChangedOnBothSidesIsAskedAboutWithNothingPicked() {
        val mine = opened.copy(note = "Mine", every = 3)
        val newer = opened.copy(note = "Newer")
        val asked = question { edits.merge(opened, mine, newer) }.conflicts.single()
        assertEquals(EditUnit(listOf("note")), asked.unit)
        assertEquals(null, asked.choice)
        assertEquals(JsonPrimitive("Mine"), asked.mine["note"])
        assertEquals(JsonPrimitive("Newer"), asked.newer["note"])

        assertEquals("Mine", edits.merge(opened, mine, newer, EditAnswers().pick(asked, EditChoice.Mine)).note)
        val kept = edits.merge(opened, mine, newer, EditAnswers().pick(asked, EditChoice.Newer))
        assertEquals("Newer" to 3, kept.note to kept.every)
    }

    @Test
    fun anAnswerCountsOnlyForTheValuesItWasGivenFor() {
        val mine = opened.copy(note = "Mine")
        val asked = question { edits.merge(opened, mine, opened.copy(note = "Newer")) }.conflicts.single()
        val tookMine = EditAnswers().pick(asked, EditChoice.Mine)
        val tookNewer = EditAnswers().pick(asked, EditChoice.Newer)

        assertEquals(null, question { edits.merge(opened, mine, opened.copy(note = "Newer still"), tookMine) }.conflicts.single().choice)
        assertEquals("Typed on", edits.merge(opened, opened.copy(note = "Typed on"), opened.copy(note = "Newer"), tookMine).note)
        assertEquals(null, question { edits.merge(opened, opened.copy(note = "Typed on"), opened.copy(note = "Newer"), tookNewer) }.conflicts.single().choice)
    }

    @Test
    fun fieldsThatBelongTogetherAreOneQuestion() {
        val asked = question { edits.merge(opened, opened.copy(every = 2), opened.copy(unit = "Weeks")) }.conflicts.single()
        assertEquals(listOf("every", "unit"), asked.unit.fields)
        assertEquals(listOf("every", "unit"), asked.fields)
        val mine = edits.merge(opened, opened.copy(every = 2), opened.copy(unit = "Weeks"), EditAnswers().pick(asked, EditChoice.Mine))
        assertEquals(2 to "Days", mine.every to mine.unit)
    }

    @Test
    fun whatEachSideAddedToOrTookOffAListGoesTogether() {
        val merged = edits.merge(opened, opened.copy(tags = listOf("b", "mine")), opened.copy(tags = listOf("a", "b", "newer")))
        assertEquals(listOf("b", "newer", "mine"), merged.tags)
    }

    @Test
    fun eachEntryOfAFieldWithKeysStandsOnItsOwn() {
        val merged = edits.merge(opened, opened.copy(own = mapOf("y" to "3")), opened.copy(own = mapOf("x" to "1", "y" to "2", "z" to "4")))
        assertEquals(mapOf("y" to "3", "z" to "4"), merged.own)
        val asked = question { edits.merge(opened, opened.copy(own = mapOf("x" to "5")), opened.copy(own = mapOf("x" to "6", "y" to "2"))) }
        assertEquals(EditUnit(listOf("own"), "x"), asked.conflicts.single().unit)
        assertEquals(JsonPrimitive("6"), asked.conflicts.single().newer["own"])
    }

    @Test
    fun aNewerValueThatDoesNotFitIsAskedAboutWithTheReason() {
        val was = opened.copy(from = 1, to = 9)
        val mine = was.copy(from = 6)
        val newer = was.copy(to = 3, note = "Newer")
        val asked = question { edits.merge(was, mine, newer, errors = ::fits) }
        assertEquals(listOf<Enum<*>>(Wrong.FromAfterTo), asked.reasons)
        assertEquals(listOf("to"), asked.conflicts.map { it.unit.name })
        assertFalse(asked.conflicts.single().wasTyped)

        val right = edits.merge(was, mine, newer, EditAnswers().pick(asked.conflicts.single(), EditChoice.Mine), errors = ::fits)
        assertEquals(Triple(6, 9, "Newer"), Triple(right.from, right.to, right.note))
        // Picking the one that doesn't fit asks again, with the answer still up
        val again = question { edits.merge(was, mine, newer, EditAnswers().pick(asked.conflicts.single(), EditChoice.Newer), errors = ::fits) }
        assertEquals(EditChoice.Newer, again.conflicts.single().choice)
    }

    @Test
    fun somethingWrongThatNoNewerValueIsToBlameForIsSaid() {
        val wrong = assertFailsWith<EditsDontFit> { edits.merge(opened, opened.copy(name = null), opened.copy(note = "Newer"), errors = ::fits) }
        assertEquals(listOf<Enum<*>>(Wrong.NoName), wrong.reasons)
    }

    @Test
    fun aNewerListThatDoesNotFitIsAskedAboutLikeAnyOtherField() {
        val was = opened.copy(tags = emptyList())
        val mine = was.copy(name = "Typed")
        val newer = was.copy(tags = listOf("newer"))
        fun wrong(form: Form) = if (form.name == "Typed" && form.tags.isNotEmpty()) listOf(Wrong.NoName) else emptyList()

        val asked = question { edits.merge(was, mine, newer, errors = ::wrong) }.conflicts.single()
        assertEquals("tags", asked.unit.name)
        assertFalse(asked.wasTyped)
        assertEquals(mine, edits.merge(was, mine, newer, EditAnswers().pick(asked, EditChoice.Mine), errors = ::wrong))
    }

    @Test
    fun theSameNumberWrittenInAnotherWayIsNoChange() {
        fun row(text: String) = Json.parseToJsonElement(text).jsonObject
        for ((a, b) in listOf("5" to "5.0", "-0.50" to "-0.5", "100" to "1E+2", "0" to "0.00"))
            assertTrue(same(row("""{"n":$a}"""), row("""{"n":$b}""")), "$a and $b")
        for ((a, b) in listOf("5" to "50", "5" to "-5", "0.5" to "0.05", "1" to "true"))
            assertFalse(same(row("""{"n":$a}"""), row("""{"n":$b}""")), "$a and $b")
    }

    private val id = "00000000-0000-4000-8000-000000000001"
    private val context = WriteContext(MainSpaces.collection, Instant.parse("2026-12-17T10:00:00Z"), TimeZone.UTC, null) { error("No new ids") }
    private fun row(json: String, kind: String = "wishes") = RawRecord.read(MainSpaces.collection, kind, """{"id":"$id",$json}""")
    private val full = row(""""name":"Fern","future":{"kept":true},"createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-02T00:00:00Z","deletedAt":null""")
    private val back = EditAnswers(bringBack = true)
    private fun note(base: EditBase) = listOf(RecordWrite.Edit(base.row.key, base.row.data.setEdits("note", JsonPrimitive("Typed"))))
    private fun saved(writes: List<RecordWrite>): JsonObject = (writes.single() as RecordWrite.New).record.data

    @Test
    fun aLiveRecordIsEditedAsItIs() {
        val base = EditBase.of(full, full, back, context)
        assertSame(full, base.row)
        val writes = note(base)
        assertSame(writes, base.writes(writes, context))
    }

    @Test
    fun aDeletedRecordIsAskedAboutAndComesBackWhole() {
        val gone = row(""""createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-05T00:00:00Z","deletedAt":"2026-12-05T00:00:00Z"""")
        for (stored in listOf(gone, null))
            assertEquals(EditQuestion.Deleted, assertFailsWith<AskFirst> { EditBase.of(stored, full, EditAnswers(), context) }.question)

        val base = EditBase.of(gone, full, back, context)
        val data = saved(base.writes(note(base), context))
        assertEquals(Json.parseToJsonElement("""{"kept":true}""").jsonObject, data["future"])
        assertEquals("Typed", (data["note"] as JsonPrimitive).content)
        assertFalse(data.isGone())
        assertTrue((data["updatedAt"] as JsonPrimitive).content > "2026-12-05")
        assertTrue((saved(base.writes(emptyList(), context))["updatedAt"] as JsonPrimitive).content > "2026-12-05")
    }

    @Test
    fun aRecordOnlyTheServerHasAsDeletedIsAskedAboutToo() {
        for (dates in listOf(""""deletedAt":"2026-12-05T00:00:00Z","DeletedAt":null""", """"DeletedAt":null,"deletedAt":"2026-12-05T00:00:00Z"""")) {
            val gone = row(""""name":"Fern","updatedAt":"2026-12-05T00:00:00Z",$dates""")
            assertEquals(EditQuestion.Deleted, assertFailsWith<AskFirst> { EditBase.of(gone, gone, EditAnswers(), context) }.question)
            val base = EditBase.of(gone, gone, back, context)
            val data = saved(base.writes(note(base), context))
            assertFalse(data.isGone())
            assertEquals("Fern", (data["name"] as JsonPrimitive).content)
        }
    }

    @Test
    fun aDeletionThatSaysWhoAddedItIsStillOnlyADeletion() {
        val opened = row(""""text":"New leaf","createdBy":"$id","updatedAt":"2026-12-02T00:00:00Z"""", "timeline")
        for (by in listOf("\"00000000-0000-4000-8000-000000000002\"", "null")) {
            val gone = row(""""updatedAt":"2026-12-05T00:00:00Z","deletedAt":"2026-12-05T00:00:00Z","createdBy":$by""", "timeline")
            val base = EditBase.of(gone, opened, back, context).row.data
            assertEquals(listOf("New leaf", if (by == "null") id else by.trim('"')), listOf("text", "createdBy").map { (base[it] as JsonPrimitive).content })
        }
    }

    @Test
    fun aRecordDeletedHereComesBackAsItWasWhenItWasDeleted() {
        val gone = row(""""name":"Newer fern","updatedAt":"2026-12-05T00:00:00Z","deletedAt":"2026-12-05T00:00:00Z","extra":1""")
        val base = EditBase.of(gone, full, back, context)
        assertEquals("Newer fern", (base.row.data["name"] as JsonPrimitive).content)
        assertFalse("future" in base.row.data)
    }

    @Test
    fun anOwnKindComesBackWithTheNameItsDeletionKept() {
        val opened = row(""""name":"Misted","countsAs":"Rotated","updatedAt":"2026-12-02T00:00:00Z"""", "ownCareKinds")
        val gone = row(""""name":"Showered","updatedAt":"2026-12-05T00:00:00Z","deletedAt":"2026-12-05T00:00:00Z"""", "ownCareKinds")
        val base = EditBase.of(gone, opened, back, context).row.data
        assertEquals(listOf("Showered", "Rotated"), listOf("name", "countsAs").map { (base[it] as JsonPrimitive).content })
    }

    @Test
    fun oneMergedIntoAnotherCannotComeBack() {
        val gone = row(""""name":"Fern","mergedIntoId":"$id","deletedAt":"2026-12-05T00:00:00Z"""", "sellers")
        val opened = row(""""name":"Fern"""", "sellers")
        assertEquals(EditQuestion.Merged(id), assertFailsWith<AskFirst> { EditBase.of(gone, opened, back, context) }.question)
    }
}
