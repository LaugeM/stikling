package app.stikling.plants

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.EditQuestion
import app.stikling.core.model.PlantStatus
import app.stikling.core.sync.CollectionRole
import app.stikling.edits.SheetCopy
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** An entry that another device deleted while its sheet was open, with the deletion as a sync leaves it. */
class BroughtBackEntryTest {
    @get:Rule val files = TemporaryFolder()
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

    private suspend fun page(copy: SheetCopy? = null, sheet: String? = null) = PlantPageSession(
        store, clock, TimeZone.UTC, "en", id(1), ActiveRecords(), isCurrent = { true }, saved = {}, question = question,
        sheetCopy = copy, restoredSheet = sheet,
    ).also { it.load() }

    private suspend fun only(kind: String) = store.list(MainSpaces.collection, kind).single().data
    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

    private suspend fun bringsBack(entryId: String, deleted: Map<String, String>, save: suspend PlantPageSession.() -> Boolean) {
        val copy = SheetCopy(files.root)
        page(copy).correcting(entryId)
        store.deletedElsewhere(deleted, by = id(98), at = TodayRecords.now + 1.minutes)
        val page = page(SheetCopy(files.root, copy.token), "correct:$entryId")
        assertEquals(entryId, page.state.correcting?.entry?.id)
        assertTrue(page.state.page!!.diary.none { day -> day.entries.any { it.id == entryId } })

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

    @Test
    fun aDeletedPlantIsOnlyShownUntilTheDepartureIsConfirmed() = runBlocking {
        note()
        val copy = SheetCopy(files.root)
        val before = page(copy)
        before.leaving(true)
        val form = before.state.departure!!.to(PlantStatus.GivenAway).write("leftTo", "A neighbour")
        store.put("plants", """{"id":"${id(1)}","nickname":"New name",$dates}""")
        before.load()
        store.deletedElsewhere(mapOf("plants" to id(1)), by = id(98), at = TodayRecords.now + 1.minutes)

        assertEquals(PlantPagePhase.Gone, page(SheetCopy(files.root, copy.token)).state.phase)
        val restored = page(SheetCopy(files.root, copy.token), "gone")
        assertEquals(PlantPagePhase.Ready, restored.state.phase)
        assertFalse(restored.leave(form))
        assertEquals(EditQuestion.Deleted, question.question)
        assertNotNull(only("plants").text("deletedAt"))
        question.bringBack()
        assertTrue(restored.leave(form))
        val plant = only("plants")
        assertEquals(listOf("New name", "GivenAway", "A neighbour", null),
            listOf("nickname", "status", "leftTo", "deletedAt").map { plant.text(it) })
    }

    @Test
    fun aNewerWriteAfterReopeningStillNeedsAnAnswer() = runBlocking {
        note()
        val copy = SheetCopy(files.root)
        page(copy).correcting(id(40))
        val original = only("timeline").toString()
        store.deletedElsewhere(mapOf("timeline" to id(40)), by = id(98), at = TodayRecords.now + 1.minutes)
        val restored = page(SheetCopy(files.root, copy.token), "correct:${id(40)}")
        suspend fun save() = restored.correctNote(id(40), was = NoteShown("New leaf")) { _, on -> "Two leaves" to on }
        assertFalse(save())
        assertEquals(EditQuestion.Deleted, question.question)
        question.bringBack()
        store.put("timeline", original.replace("New leaf", "Three leaves"))
        assertFalse(save())
        assertTrue(question.question is EditQuestion.Newer)
        assertEquals("Three leaves", only("timeline").text("text"))
    }

    @Test
    fun theCopyBelongsToOnePersonCollectionRoleAndSheet() = runBlocking {
        note()
        val copy = SheetCopy(files.root)
        val opened = page().also { it.correcting(id(40)) }.state.correcting!!.opened
        val owner = ActiveRecords(Login(id(97)), id(97), id(2), CollectionRole.Editor)
        val row = RawRecord.read(owner.space, "timeline", opened.row.json)
        copy.keep(owner, id(1), opened.copy(row = row))
        suspend fun read(active: ActiveRecords, plant: String = id(1), entry: String = id(40)) =
            SheetCopy(files.root, copy.token).read(active, plant, entry, setOf("timeline"))
        assertNotNull(read(owner.copy(login = Login(id(97)))))
        assertNull(read(owner.copy(personId = id(98))))
        assertNull(read(owner.copy(collectionId = id(3))))
        assertNull(read(owner.copy(role = CollectionRole.Helper)))
        assertNull(read(owner.copy(role = CollectionRole.Viewer)))
        assertNull(read(owner, plant = id(4)))
        assertNull(read(owner, entry = id(41)))
        copy.clear()
        assertNull(read(owner))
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
