package app.stikling.core.today

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.goldenVectors
import app.stikling.core.model.ProblemSign
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class ProblemEditsGoldenVectorsTest {
    private val zone = UtcOffset(hours = 1).asTimeZone()
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.contentOrNull
    private fun JsonObject.day(key: String) = text(key)?.let(LocalDate::parse)
    private fun JsonObject.texts(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun problemsAndUpdatesAreCorrectedAndRemovedAsOnTheWeb() {
        val cases = wireJson.parseToJsonElement(goldenVectors("problem-edits")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 40)
        for (case in cases.map { it.jsonObject }) {
            val name = case.text("name")!!
            val input = case.getValue("input").jsonObject
            val stored = input.getValue("stored").jsonObject.flatMap { (kind, rows) ->
                rows.jsonArray.map { RawRecord.read(space, kind, it.toString()) }
            }.associateBy { it.key }
            val history = stored.values.filter { it.key.kind == "timeline" }
            val ids = input.texts("newIds").iterator()
            val context = WriteContext(space, Instant.parse(input.text("now")!!), zone, input.text("personId")) { ids.next() }
            val opened = RawRecord.read(space, "problems", input.getValue("openedProblem").toString())
            val was = RawRecord.read(space, "problemUpdates", input.getValue("openedUpdate").toString())
            val form = input.getValue("form").jsonObject.let {
                UpdateForm(it.day("occurredOn")!!, it.text("trend"), it.texts("did"), it.text("note"), it.day("lookAgainOn"))
            }
            val problemForm = input.getValue("problemForm").jsonObject.let {
                ProblemForm(it.day("startedOn")!!, it.texts("signs"), it.text("note"), it.day("lookAgainOn"))
            }
            fun save(answers: EditAnswers): List<RecordWrite> {
                if (input.text("action") == "removeProblem")
                    return ProblemUpdateWrites.removeProblem(stored.getValue(opened.key), stored.values.filter { it.key.kind == "problemUpdates" },
                        context, CollectionRole.Editor, history)
                if (input.text("action") == "remove")
                    return ProblemUpdateWrites.remove(stored.getValue(was.key), stored[opened.key], context, CollectionRole.Editor, history)
                val problem = EditBase.of(stored[opened.key], opened, answers, context)
                if (input.text("action") == "editProblem")
                    return ProblemUpdateWrites.editProblem(problem, context, CollectionRole.Editor, ProblemUpdateWrites.problemForm(opened.data),
                        problemForm, answers, history)
                if (input.text("action") == "add")
                    return ProblemUpdateWrites.add(problem, context, CollectionRole.Editor, form, input.texts("photos"), history)
                return ProblemUpdateWrites.edit(problem, EditBase.of(stored[was.key], was, answers, context), context, CollectionRole.Editor,
                    ProblemUpdateWrites.form(was.data), form, answers, history)
            }
            val answers = EditAnswers(bringBack = input.getValue("bringBack").jsonPrimitive.boolean)
            if (answers.bringBack) assertFailsWith<AskFirst>(name) { save(EditAnswers()) }
            val expected = case.getValue("expected").jsonObject
            when (expected.text("result")) {
                "asked" -> assertFailsWith<AskFirst>(name) { save(answers) }
                "refused" -> assertFailsWith<IllegalArgumentException>(name) { save(answers) }
                else -> {
                    val after = mutableMapOf<RecordKey, RawRecord>()
                    for (write in save(answers)) when (write) {
                        is RecordWrite.New -> after[write.record.key] = write.record
                        is RecordWrite.Edit -> after[write.key] = (after[write.key] ?: stored.getValue(write.key)).editToSave(write.edits)
                    }
                    val want = expected.getValue("written").jsonArray.associate {
                        val row = it.jsonObject
                        val record = row.getValue("record").jsonObject
                        (row.text("kind")!! to record.text("id")!!) to record
                    }
                    assertEquals(want, after.values.associate { (it.key.kind to it.key.id) to it.data }, name)
                }
            }
        }
    }

    @Test
    fun aTrendFromANewerVersionStaysAndSaysSomething() {
        val form = UpdateForm(LocalDate(2026, 12, 1), "MuchBetter", listOf("Prayed", "MovedIt"), null, LocalDate(2026, 12, 6))
        assertEquals(emptyList(), ProblemUpdateWrites.errors(form, LocalDate(2026, 11, 1), 0, LocalDate(2026, 12, 18)))
        assertEquals(listOf("Prayed", "WateredLess"), ProblemUpdateWrites.names(form.did, listOf(UpdateAction.WateredLess)))
        assertEquals(3, ProblemUpdateWrites.lookAgainChoice(form))
    }

    @Test
    fun aSignFromANewerVersionStaysAndIsEnough() {
        val form = ProblemForm(LocalDate(2026, 12, 1), listOf("FutureSign"), null, LocalDate(2026, 12, 9))
        assertEquals(emptyList(), ProblemUpdateWrites.errors(form, null, LocalDate(2026, 12, 18)))
        assertEquals(listOf("FutureSign", "YellowLeaves", "Spots"),
            ProblemUpdateWrites.signNames(form.signs, listOf(ProblemSign.Spots, ProblemSign.YellowLeaves)))
        assertEquals(7, ProblemUpdateWrites.lookAgainChoice(form.startedOn, form.lookAgainOn))
        assertEquals(0, ProblemUpdateWrites.lookAgainChoice(form.startedOn, null))
    }

    @Test
    fun removingAnImportedKnownSignDoesNotKeepItAsAFutureSign() {
        val stored = listOf("3", " BrownTips ", "FutureSign")
        assertEquals(listOf("FutureSign", "BrownTips"), ProblemUpdateWrites.signNames(stored, listOf(ProblemSign.BrownTips)))
    }

    @Test
    fun aProblemThatWasNotChangedIsNotWritten() {
        val row = RawRecord.read(space, "problems", """{"id":"abcdef00-1234-4567-89ab-000000000022","startedOn":"2026-12-01","signs":["Spots"],"updatedAt":"2026-12-01T09:00:00+00:00"}""")
        val context = WriteContext(space, Instant.parse("2026-12-18T08:00:00Z"), zone, null) { error("Nothing new is made.") }
        val form = ProblemUpdateWrites.problemForm(row.data)
        assertEquals(emptyList(), ProblemUpdateWrites.editProblem(
            EditBase.of(row, row, EditAnswers(), context), context, CollectionRole.Editor, form, form, EditAnswers(), emptyList()))
    }

    @Test
    fun onlyAnEditorRemovesAProblem() {
        val row = RawRecord.read(space, "problems", """{"id":"abcdef00-1234-4567-89ab-000000000022","updatedAt":"2026-12-01T09:00:00+00:00"}""")
        val context = WriteContext(space, Instant.parse("2026-12-18T08:00:00Z"), zone, null) { error("Nothing new is made.") }
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper))
            assertFailsWith<IllegalArgumentException> { ProblemUpdateWrites.removeProblem(row, emptyList(), context, role, emptyList()) }
    }

    @Test
    fun onlyAnEditorRemovesAnUpdate() {
        val row = RawRecord.read(space, "problemUpdates", """{"id":"abcdef00-1234-4567-89ab-000000000023","updatedAt":"2026-12-01T09:00:00+00:00"}""")
        val context = WriteContext(space, Instant.parse("2026-12-18T08:00:00Z"), zone, null) { error("Nothing new is made.") }
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper))
            assertFailsWith<IllegalArgumentException> { ProblemUpdateWrites.remove(row, null, context, role, emptyList()) }
    }
}
