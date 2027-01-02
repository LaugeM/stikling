package app.stikling.pots

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditQuestion
import app.stikling.core.pots.LibraryKind
import app.stikling.core.pots.LibraryMaterial
import app.stikling.core.pots.LibraryPot
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private val space = MainSpaces.collection

private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

private fun record(kind: String, json: String) = RawRecord.read(space, kind, json)

private fun pot(n: Int, json: String) = record("pots", """{"id":"${id(n)}",$json}""")

private fun photo(n: Int, json: String) = record("photos", """{"id":"${id(n)}",$json}""")

/** Counts the writes, and can fail them. */
private class GatedStore(private val inner: MemoryRecordStore) : RecordStore by inner {
    val saves = AtomicInteger()
    var fails = false
    var failsAfterSave = false

    override suspend fun saveLocal(records: List<RawRecord>) {
        saves.incrementAndGet()
        if (fails) error("The database failed")
        inner.saveLocal(records)
        if (failsAfterSave) error("The database failed after saving")
    }
}

class PotsSessionTest {
    private val memory = MemoryRecordStore()
    private val store = GatedStore(memory)
    private var current = true
    private var sent = 0

    private fun session(role: CollectionRole = CollectionRole.Editor, login: Login? = null) =
        PotsSession(
            store,
            ActiveRecords(login = login, role = role),
            Clock.System,
            TimeZone.UTC,
            isCurrent = { current },
            saved = { sent++ },
        )

    private fun pots(): List<JsonObject> = runBlocking { memory.list(space, "pots") }.map { it.data }
    private fun photos(): List<JsonObject> = runBlocking { memory.list(space, "photos") }.map { it.data }
    private fun shopping(): List<JsonObject> = runBlocking { memory.list(space, "shoppingItems") }.map { it.data }

    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    @Test
    fun aNewPotIsSavedWithWhatWasTyped() {
        runBlocking {
            val newPot = LibraryPot(
                kind = LibraryKind.Inner,
                name = "Clear nursery pot",
                material = LibraryMaterial.Plastic,
                topCm = "13",
                owned = 5,
            )
            session().save(id(1), newPot, null, emptySet())
        }

        val saved = pots().single()
        assertEquals(id(1), saved.text("id"))
        assertEquals("Clear nursery pot", saved.text("name"))
        assertEquals("Inner", saved.text("group"))
        assertEquals("Plastic", saved.text("material"))
        assertEquals("13", saved.text("topCm"))
        assertEquals("5", saved.text("owned"))
        assertNotEquals(null, saved.text("createdAt"))
        assertNotEquals(null, saved.text("updatedAt"))
        assertEquals(1, sent)
    }

    @Test
    fun retryingAnIdenticalPotDoesNotQueueTheSameCreationAgain() = runBlocking {
        val newPot = LibraryPot(name = "Box", owned = 2)
        session().save(id(1), newPot, null, emptySet())
        val first = memory.list(space, "pots").single()
        val pending = memory.pending(space, setOf("pots"), 10, null)
        assertEquals(1, pending.size)
        session().save(id(1), newPot, null, emptySet())
        assertEquals(first, memory.list(space, "pots").single())
        assertEquals(pending, memory.pending(space, setOf("pots"), 10, null))
        memory.markSent(pending)
        session().save(id(1), newPot, null, emptySet())
        assertTrue(memory.pending(space, setOf("pots"), 10, null).isEmpty())
        assertEquals(1, store.saves.get())
        assertEquals(1, sent)
    }

    @Test
    fun aRetryOfAStoredNewPotEditsIt() {
        val newPot = LibraryPot(name = "Box", topCm = "13")
        store.failsAfterSave = true
        val first = runCatching { runBlocking { session().save(id(1), newPot, null, emptySet()) } }
        assertTrue(first.isFailure)
        assertEquals(1, pots().size)

        store.failsAfterSave = false
        runBlocking { session().save(id(1), newPot.copy(notes = "Retry"), null, emptySet()) }

        assertEquals(1, pots().size)
        assertEquals("Retry", pots().single().text("notes"))
    }

    @Test
    fun aThirdTryAfterTwoThatWereStoredButReportedAsFailedSavesToo() {
        val form = session()
        val newPot = LibraryPot(name = "Box", topCm = "13")
        store.failsAfterSave = true
        for (pot in listOf(newPot, newPot.copy(notes = "Second"))) {
            assertTrue(runCatching { runBlocking { form.save(id(1), pot, null, emptySet()) } }.isFailure)
        }

        store.failsAfterSave = false
        runBlocking { form.save(id(1), newPot.copy(notes = "Third"), null, emptySet()) }

        assertEquals("Third", pots().single().text("notes"))
    }

    @Test
    fun editingAPotKeepsTheBytesOfAPhotoThatBecameReceivedSinceOpening() = runBlocking {
        val original = pot(1, """"name":"Synthetic jar","coverPhotoId":"${id(9)}"""")
        val before = photo(9, """"subjectType":"Pot","subjectId":"${id(1)}","future":3""")
        memory.saveLocal(listOf(original, before))
        val form = session()
        val draft = LibraryPot.from(original.data).copy(notes = "New synthetic note")
        // The removal checkbox referred to an ordinary photo; a pull changes it before the write.
        val received = photo(9, """"subjectType":"Pot","subjectId":"${id(1)}","receivedHistoryId":"${id(35)}","future":3""")
        memory.saveLocal(listOf(received))
        assertTrue(form.save(id(1), draft, original, setOf(id(9))).isEmpty())
        assertEquals(received, memory.find(received.key))
        assertEquals(id(9), pots().single().text("coverPhotoId"))
        assertEquals("New synthetic note", pots().single().text("notes"))
        assertTrue(runCatching { form.removePhoto(id(1), id(9)) }.isFailure)
        assertEquals(received, memory.find(received.key))
    }

    @Test
    fun aRemovalOnlyDeletesCurrentPotPhotosAndKeepsUnknownFields() = runBlocking {
        val original = pot(1, """"name":"Jar","coverPhotoId":"${id(9)}","future":42""")
        memory.saveLocal(listOf(
            original,
            photo(9, """"subjectType":"Pot","subjectId":"${id(1)}","extra":3"""),
            photo(10, """"subjectType":"Pot","subjectId":"${id(2)}""""),
            photo(11, """"subjectType":"Plant","subjectId":"${id(1)}""""),
        ))
        val form = session()
        val removed = form.save(id(1), LibraryPot.from(original.data), original, setOf(id(9), id(10), id(11)))
        assertEquals(listOf(id(9)), removed)
        assertNull(pots().single().text("coverPhotoId"))
        assertEquals("42", pots().single().text("future"))
        val deleted = photos().single { it.text("deletedAt") != null }
        assertEquals(id(9), deleted.text("id"))
        assertEquals("3", deleted.text("extra"))
        assertEquals(deleted.text("updatedAt"), deleted.text("deletedAt"))
        assertTrue(runCatching { form.cover(id(1), id(10)) }.isFailure)
        assertTrue(runCatching { form.removePhoto(id(1), id(11)) }.isFailure)
    }

    @Test
    fun anEditKeepsAnUnknownFieldAndTheCover() {
        runBlocking {
            memory.saveLocal(listOf(
                pot(1, """"name":"Old name","topCm":"13","coverPhotoId":"${id(9)}","futureField":"stays""""),
                photo(9, """"subjectType":"Pot","subjectId":"${id(1)}","takenAt":"2024-01-01T00:00:00Z""""),
            ))
        }
        val original = runBlocking { memory.list(space, "pots") }.single()
        val edited = LibraryPot.from(original.data).copy(name = "New name")
        runBlocking { session().save(id(1), edited, original, emptySet()) }

        val saved = pots().single()
        assertEquals("New name", saved.text("name"))
        assertEquals("stays", saved.text("futureField"))
        assertEquals(id(9), saved.text("coverPhotoId"))
        assertEquals(1, sent)
    }

    @Test
    fun anEditBuildsOnAChangeFromAnotherDevice() {
        runBlocking {
            memory.saveLocal(listOf(
                pot(1, """"name":"Old name","notes":"Original","topCm":"13","owned":3"""),
            ))
        }
        val original = runBlocking { memory.list(space, "pots") }.single()
        // Another device adds a field and changes the notes while the form is open
        runBlocking {
            memory.saveLocal(listOf(
                pot(1, """"name":"Old name","notes":"From elsewhere","topCm":"13","owned":3,"futureField":"from elsewhere","updatedAt":"2026-01-01T00:00:00Z""""),
            ))
        }
        // The form changes the count; both changes from the other device stay
        val edited = LibraryPot.from(original.data).copy(owned = 5)
        runBlocking { session().save(id(1), edited, original, emptySet()) }

        val saved = pots().single()
        assertEquals("5", saved.text("owned"))
        assertEquals("From elsewhere", saved.text("notes"))
        assertEquals("from elsewhere", saved.text("futureField"))
        assertEquals(1, sent)
    }

    @Test
    fun aPotDeletedElsewhereStaysDeleted() {
        runBlocking {
            memory.saveLocal(listOf(
                pot(1, """"name":"Box","topCm":"13","owned":3"""),
            ))
        }
        val original = runBlocking { memory.list(space, "pots") }.single()
        // Another device deletes the pot while the form is open
        runBlocking {
            memory.saveLocal(listOf(
                pot(1, """"deletedAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z""""),
            ))
        }
        val edited = LibraryPot.from(original.data).copy(owned = 5)
        val before = pots()
        val asked = assertThrows(AskFirst::class.java) {
            runBlocking { session().save(id(1), edited, original, emptySet()) }
        }
        assertEquals(EditQuestion.Deleted, asked.question)
        assertEquals(before, pots())
        assertEquals(0, sent)
    }

    @Test
    fun aFieldChangedHereAndElsewhereIsAskedAbout() {
        runBlocking { memory.saveLocal(listOf(pot(1, """"name":"Box","topCm":"13","owned":3"""))) }
        val original = runBlocking { memory.list(space, "pots") }.single()
        runBlocking {
            memory.saveLocal(listOf(pot(1, """"name":"Box","topCm":"13","owned":4,"updatedAt":"2026-01-01T00:00:00Z"""")))
        }
        val before = pots()

        val asked = assertThrows(AskFirst::class.java) {
            runBlocking { session().save(id(1), LibraryPot.from(original.data).copy(owned = 5), original, emptySet()) }
        }

        assertEquals(listOf("owned"), (asked.question as EditQuestion.Newer).conflicts.map { it.unit.name })
        assertEquals(before, pots())
        assertEquals(0, sent)
    }

    @Test
    fun deleteTakesThePotsPhotosWithIt() {
        runBlocking {
            memory.saveLocal(listOf(
                pot(1, """"name":"Box","topCm":"13""""),
                photo(9, """"subjectType":"Pot","subjectId":"${id(1)}","takenAt":"2024-01-01T00:00:00Z""""),
                photo(10, """"subjectType":"Pot","subjectId":"${id(1)}","takenAt":"2024-06-01T00:00:00Z""""),
            ))
        }
        val photoIds = runBlocking { session().remove(id(1)) }

        assertEquals(listOf(id(9), id(10)), photoIds.sorted())
        val savedPot = pots().single { it.text("id") == id(1) }
        assertNotEquals(null, savedPot.text("deletedAt"))
        for (photoId in listOf(id(9), id(10))) {
            val savedPhoto = photos().single { it.text("id") == photoId }
            assertNotEquals(null, savedPhoto.text("deletedAt"))
        }
        assertEquals(1, sent)
    }

    @Test
    fun theShoppingListIsNotDoubled() {
        runBlocking {
            memory.saveLocal(listOf(
                pot(1, """"name":"Box","topCm":"13""""),
            ))
        }
        runBlocking {
            session().addToShopping(id(1)) { "Box" }
            session().addToShopping(id(1)) { "Box" }
        }

        assertEquals(1, shopping().size)
    }

    @Test
    fun aViewerAndAHelperCannotWrite() {
        runBlocking {
            memory.saveLocal(listOf(
                pot(1, """"name":"Box","topCm":"13""""),
            ))
        }
        val original = runBlocking { memory.list(space, "pots") }.single()
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            val refused = runCatching {
                runBlocking {
                    session(role = role, login = Login("synthetic"))
                        .save(id(1), LibraryPot.from(original.data), original, emptySet())
                }
            }
            assertTrue("Expected a refusal for $role", refused.isFailure)
        }
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
    }

    @Test
    fun nothingIsSavedAfterAChangeOfCollection() {
        runBlocking {
            memory.saveLocal(listOf(
                pot(1, """"name":"Box","topCm":"13""""),
            ))
        }
        val original = runBlocking { memory.list(space, "pots") }.single()
        current = false
        val refused = runCatching {
            runBlocking {
                session().save(id(1), LibraryPot.from(original.data).copy(name = "New"), original, emptySet())
            }
        }

        assertTrue(refused.isFailure)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
        assertEquals("Box", pots().single().text("name"))
    }
}
