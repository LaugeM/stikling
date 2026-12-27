package app.stikling.plants

import app.stikling.ActiveRecords
import app.stikling.core.edits.EditQuestion
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.NoteShown
import app.stikling.edits.FormQuestion
import app.stikling.edits.deletedElsewhere
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.*
import org.junit.Test

/** An entry that another device deleted while its sheet was open, with the deletion as a sync leaves it. */
class BroughtBackEntryTest {
    private val memory = MemoryRecordStore()
    private var broken = false
    private val store = object : RecordStore by memory {
        override suspend fun saveLocal(records: List<RawRecord>) =
            if (broken) throw IOException("full") else memory.saveLocal(records)
    }
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }
    private val question = FormQuestion()
    private val dates = """"createdAt":"2026-12-10T12:00:00Z","updatedAt":"2026-12-10T12:00:00Z""""

    private suspend fun page() = PlantPageSession(
        store, clock, TimeZone.UTC, "en", id(1), ActiveRecords(), isCurrent = { true }, saved = {}, question = question,
    ).also { it.load() }

    private suspend fun only(kind: String) = store.list(MainSpaces.collection, kind).single().data
    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

    private suspend fun bringsBack(entryId: String, deleted: Map<String, String>, save: suspend PlantPageSession.() -> Boolean) {
        val page = page()
        page.correcting(entryId)
        store.deletedElsewhere(deleted, by = id(98), at = TodayRecords.now + 1.minutes)
        page.load()

        assertFalse(page.save())
        assertEquals(EditQuestion.Deleted, question.question)
        assertNull(page.state.problem)
        question.bringBack()

        // One that fails keeps the entry the sheet shows and the answer
        broken = true
        assertFalse(page.save())
        assertEquals(SaveProblem.Failed, page.state.problem)
        assertEquals(entryId, page.state.correcting?.entry?.id)
        broken = false
        assertTrue(page.save())
    }

    private suspend fun note() {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern",$dates}""")
        store.put("timeline", """{"id":"${id(40)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Note","text":"New leaf",
            "occurredAt":"2026-12-10T12:00:00Z","createdBy":"${id(97)}","future":7,$dates}""")
    }

    private suspend fun assertNoteIsBack() {
        val note = only("timeline")
        assertEquals(listOf("Two leaves", id(1), "Plant", "Note", "7", id(97), null),
            listOf("text", "subjectId", "subjectType", "kind", "future", "createdBy", "deletedAt").map { note.text(it) })
        assertTrue(note.text("occurredAt")!!.startsWith("2026-12-10"))
        assertTrue(Instant.parse(note.text("updatedAt")!!) > TodayRecords.now + 1.minutes)
    }

    @Test
    fun aNoteComesBackWithWhatWasTyped() = runBlocking {
        note()
        bringsBack(id(40), mapOf("timeline" to id(40))) {
            correctNote(id(40), was = NoteShown("New leaf")) { _, on -> "Two leaves" to on }
        }
        assertNoteIsBack()
    }

    @Test
    fun aNoteComesBackWithItsMeasurement() = runBlocking {
        note()
        store.put("measurements", """{"id":"${id(41)}","entryId":"${id(40)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Height",
            "value":12,"measuredAt":"2026-12-10T12:00:00Z",$dates}""")
        bringsBack(id(40), mapOf("timeline" to id(40), "measurements" to id(41))) {
            correctNote(id(40), was = NoteShown("New leaf")) { _, on -> "Two leaves" to on }
        }
        assertNoteIsBack()
        val height = only("measurements")
        assertEquals(listOf("Height", "12", id(40), null), listOf("kind", "value", "entryId", "deletedAt").map { height.text(it) })
    }

    @Test
    fun careComesBackWithWhatWasTyped() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern",$dates}""")
        store.put("careLogs", """{"id":"${id(30)}","plantId":"${id(1)}","kind":"Fertilised","occurredOn":"${day(-2)}","feedName":"Mix",
            "waterLitres":1,"createdBy":"${id(97)}","future":7,$dates}""")
        bringsBack(id(30), mapOf("careLogs" to id(30))) {
            correctCare(id(30), was = { CareForm.of(it).entry(day(0)) }) { CareForm.of(it).copy(notes = "Weak").entry(day(0)) }
        }
        val log = only("careLogs")
        assertEquals(listOf("Weak", id(1), "Fertilised", day(-2).toString(), "Mix", "7", id(97), null),
            listOf("notes", "plantId", "kind", "occurredOn", "feedName", "future", "createdBy", "deletedAt").map { log.text(it) })
    }
}
