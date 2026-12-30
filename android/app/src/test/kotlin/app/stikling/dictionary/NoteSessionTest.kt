package app.stikling.dictionary

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.dictionary.NoteName
import app.stikling.core.dictionary.OpenedNote
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.names.NoteLevel
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteSessionTest {
    private val store = MemoryRecordStore()
    private var current = true
    private var sent = 0
    private var time = Instant.parse("2026-12-21T12:00:00Z")
    private val clock = object : Clock { override fun now() = time }
    private val name = NoteName(NoteLevel.Genus, "monstera")

    private fun session(role: CollectionRole = CollectionRole.Editor) = NoteSession(
        store, ActiveRecords(login = Login("synthetic"), role = role), { current }, { sent++ }, clock, TimeZone.UTC)

    private fun read() = runBlocking { session().read(name) }
    private fun save(opened: OpenedNote, text: String, answers: EditAnswers = EditAnswers(), role: CollectionRole = CollectionRole.Editor) =
        runBlocking { session(role).save(opened, text, answers) }
    private fun row() = runBlocking { store.list(MainSpaces.collection, "nameNotes") }.single().data
    private fun text(field: String = "text") = row()[field]?.jsonPrimitive?.contentOrNull

    private fun put(text: String, minute: Int, more: String = "", deleted: String = "null") = runBlocking {
        val at = "2026-12-21T12:${minute.toString().padStart(2, '0')}:00.0000000+00:00"
        store.saveLocal(listOf(RawRecord.read(MainSpaces.collection, "nameNotes",
            """{"id":"${name.id}","level":"Genus","key":"monstera","text":"$text","createdAt":"$at","updatedAt":"$at","deletedAt":$deleted$more}""")))
    }

    @Test
    fun aNoteIsWrittenChangedAndRemoved() {
        assertEquals("", read().text)
        save(read(), "  likes it tight \n")
        assertEquals("likes it tight", read().text)
        assertEquals("Genus", text("level"))
        time += 1.minutes
        save(read(), "likes it dry")
        assertEquals("likes it dry", read().text)
        time += 1.minutes
        save(read(), " ")
        assertEquals("", read().text)
        assertNotEquals(JsonNull, row()["deletedAt"])
        assertEquals(3, sent)
    }

    @Test
    fun aFieldFromANewerVersionSurvivesEveryWrite() {
        put("old", 0, ""","colour":"green"""")
        time += 5.minutes
        save(read(), "new")
        assertEquals("green", text("colour"))
        time += 1.minutes
        save(read(), "")
        assertEquals("green", text("colour"))
    }

    @Test
    fun aNoteChangedElsewhereIsAskedAboutAndNothingIsWritten() {
        put("old", 0)
        val opened = read()
        put("theirs", 2)
        time += 5.minutes
        val asked = assertThrows(AskFirst::class.java) { save(opened, "mine") }
        assertEquals("theirs", read().text)
        assertEquals(0, sent)
        val conflict = (asked.question as EditQuestion.Newer).conflicts.single()
        save(opened, "mine", EditAnswers().pick(conflict, EditChoice.Mine))
        assertEquals("mine", read().text)
    }

    @Test
    fun aNoteLeftAsItWasKeepsWhatWasWrittenElsewhere() {
        put("old", 0)
        val opened = read()
        put("theirs", 2)
        save(opened, "old")
        assertEquals("theirs", read().text)
    }

    @Test
    fun aNoteWrittenElsewhereWhileAFirstOneIsTypedIsAskedAbout() {
        val opened = read()
        put("theirs", 2)
        assertThrows(AskFirst::class.java) { save(opened, "mine") }
        assertEquals("theirs", read().text)
    }

    @Test
    fun aNoteRemovedElsewhereOnlyComesBackWhenThePersonSaysSo() {
        put("old", 0)
        val opened = read()
        put("old", 2, deleted = "\"2026-12-21T12:02:00.0000000+00:00\"")
        time += 5.minutes
        val asked = assertThrows(AskFirst::class.java) { save(opened, "mine") }
        assertEquals(EditQuestion.Deleted, asked.question)
        assertEquals("", read().text)
        save(opened, "mine", EditAnswers(bringBack = true))
        assertEquals("mine", read().text)
    }

    @Test
    fun aRemovedNoteThatLostItsFieldsIsWrittenAgain() {
        val at = "2026-12-21T12:00:00.0000000+00:00"
        runBlocking {
            store.saveLocal(listOf(RawRecord.read(MainSpaces.collection, "nameNotes",
                """{"id":"${name.id}","createdAt":"$at","updatedAt":"$at","deletedAt":"$at"}""")))
        }
        time += 5.minutes
        save(read(), "mine")
        assertEquals("mine", read().text)
        assertEquals("monstera", text("key"))
        // As on the web, a level that is missing means the genus and stays that way
        assertEquals(null, text("level"))
    }

    @Test
    fun onlyAnEditorOfTheOpenCollectionCanSave() {
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper))
            assertThrows(IllegalStateException::class.java) { save(read(), "mine", role = role) }
        current = false
        assertThrows(IllegalStateException::class.java) { save(read(), "mine") }
        assertTrue(runBlocking { store.list(MainSpaces.collection, "nameNotes") }.isEmpty())
    }

    @Test
    fun aDraftStopsAtTheLongestNoteWithoutHalfAnEmoji() {
        val draft = NoteDraft.of(read())
        assertFalse(draft.changed)
        assertEquals(2000, draft.typed("a".repeat(2500)).text.length)
        assertEquals("a".repeat(1999), draft.typed("a".repeat(1999) + "🌱").text)
        // What is put in the middle is shortened, and the words after it stay
        val full = draft.copy(text = "a".repeat(1000) + "b".repeat(998))
        assertEquals("a".repeat(1000) + "xy" + "b".repeat(998), full.typed("a".repeat(1000) + "xyz" + "b".repeat(998)).text)
        assertEquals("a".repeat(1000) + "x" + "b".repeat(998), full.typed("a".repeat(1000) + "x🌱" + "b".repeat(998)).text)
        // Put in place of picked words, it takes their room
        assertEquals("a".repeat(900) + "x".repeat(102) + "b".repeat(998), full.typed("a".repeat(900) + "x".repeat(200) + "b".repeat(998)).text)
        // Emoji that begin or end alike are not cut in two
        val plants = draft.copy(text = "🌱".repeat(999))
        assertEquals("🌱".repeat(500) + "🌲" + "🌱".repeat(499), plants.typed("🌱".repeat(500) + "🌲🌳" + "🌱".repeat(499)).text)
        // One that is stored longer than that can be shortened, and isn't cut by itself
        val long = draft.copy(text = "a".repeat(2300))
        assertEquals(2299, long.typed("a".repeat(2299)).text.length)
        assertEquals(long, long.typed("a".repeat(2301)))
    }
}
