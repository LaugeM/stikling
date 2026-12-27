package app.stikling.wishes

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.names.PlantDictionary
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.wishes.WishError
import app.stikling.core.wishes.WishFallbacks
import app.stikling.core.wishes.WishForm
import app.stikling.storage.contract.MemoryRecordStore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val formSpace = MainSpaces.collection

private fun formId(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

private fun formRecord(kind: String, json: String) = RawRecord.read(formSpace, kind, json)

private fun formWish(n: Int, json: String) = formRecord("wishes", """{"id":"${formId(n)}",$json}""")

private val formFallbacks = WishFallbacks(unnamed = "Unnamed", unknown = "Unknown")

/** Counts the writes, and can fail them. */
private class FormGatedStore(private val inner: MemoryRecordStore) : RecordStore by inner {
    val saves = AtomicInteger()
    var fails = false

    override suspend fun saveLocal(records: List<RawRecord>) {
        saves.incrementAndGet()
        if (fails) error("The database failed")
        inner.saveLocal(records)
    }
}

class WishFormSessionTest {
    private val memory = MemoryRecordStore()
    private val store = FormGatedStore(memory)
    private var current = true
    private var sent = 0
    private var made = 0
    private val clock = object : Clock {
        override fun now(): Instant = Instant.parse("2026-12-17T12:00:00Z")
    }

    private var dictionaryWaits: CompletableDeferred<Unit>? = null
    private var dropFails = false
    private var dropped = 0

    private fun session(
        subject: WishFormSubject = WishFormSubject(formId(2), isNew = true),
        role: CollectionRole = CollectionRole.Editor,
        login: Login? = null,
        waiting: List<StoredPhoto> = emptyList(),
    ) = WishFormSession(
        store.also { subjectId = subject.id }, clock, TimeZone.UTC, "en", subject,
        ActiveRecords(login = login, role = role),
        isCurrent = { current },
        saved = { sent++ },
        dictionary = { dictionaryWaits?.await(); PlantDictionary.Empty },
        write = { plan ->
            store.withPullLock {
                val records = plan(store, waiting)
                if (records.isNotEmpty()) {
                    check(current)
                    store.saveLocal(records)
                }
            }
        },
        dropPhotos = {
            dropped++
            if (dropFails) error("Dropping the photos failed")
        },
        newId = { formId(9000 + ++made) },
    )

    private fun wishes(): List<JsonObject> = runBlocking { memory.list(formSpace, "wishes") }.map { it.data }
    private fun photos(): List<JsonObject> = runBlocking { memory.list(formSpace, "photos") }.map { it.data }
    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    /** Saves the form with everything in it typed over by [typed], as the screen does. */
    private suspend fun WishFormSession.save(typed: WishForm, removed: List<String>, answers: EditAnswers = EditAnswers()) {
        val start = state.start?.let { WishFormDraft.fromForm(subjectId, state.isNew, it, danish = false) }
        val draft = WishFormDraft.fromForm(subjectId, state.isNew, typed, danish = false, row = state.row)
        save(draft.copy(removedPhotoIds = removed, opened = start?.opened), answers)
    }

    private var subjectId = formId(2)

    @Test
    fun aNewWishIsSavedWithWhatWasTyped() = runBlocking {
        val form = session()
        form.load(formFallbacks)
        assertEquals(WishFormPhase.Ready, form.state.phase)
        assertTrue(form.state.isNew)

        form.save(WishForm(genus = "Monstera", name = "That pink one"), emptyList())

        assertTrue(form.state.saved)
        val saved = wishes().single()
        assertEquals("Monstera", saved.text("genus"))
        assertEquals("That pink one", saved.text("name"))
        assertEquals(1, sent)
    }

    @Test
    fun anEditKeepsFieldsTheAppDoesNotKnow() = runBlocking {
        memory.saveLocal(listOf(
            formWish(1, """"genus":"Monstera","future":"stays","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z""""),
        ))
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)
        assertEquals(WishFormPhase.Ready, form.state.phase)
        assertFalse(form.state.isNew)

        form.save(WishForm(genus = "Hoya"), emptyList())

        assertTrue(form.state.saved)
        val saved = wishes().single()
        assertEquals("Hoya", saved.text("genus"))
        assertEquals("stays", saved.text("future"))
    }

    @Test
    fun aRemovedPhotoIsDeletedOnlyBySave() = runBlocking {
        memory.saveLocal(listOf(
            formWish(1, """"genus":"Monstera","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z""""),
            formRecord("photos", """{"id":"${formId(10)}","SubjectId":"${formId(1).uppercase()}","subjectType":"Wish","takenAt":"2026-01-01T00:00:00Z","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z","deletedAt":null}"""),
        ))
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)

        assertNull(photos().single().text("deletedAt"))

        form.save(WishForm(genus = "Monstera"), listOf(formId(10)))

        assertTrue(form.state.saved)
        assertNotNull(photos().single().text("deletedAt"))
    }

    @Test
    fun aRemovedPhotoThatAnotherDeviceMovedToAPlantIsNotDeleted() = runBlocking {
        memory.saveLocal(listOf(
            formWish(1, """"genus":"Monstera","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z""""),
            formRecord("photos", """{"id":"${formId(10)}","subjectId":"${formId(1)}","subjectType":"Wish","takenAt":"2026-01-01T00:00:00Z","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z","deletedAt":null}"""),
            formRecord("plants", """{"id":"${formId(20)}","nickname":"Fern","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z"}"""),
        ))
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)

        // Another device moved the photo to a plant, and a sync brought the change
        memory.saveLocal(listOf(
            formRecord("photos", """{"id":"${formId(10)}","subjectId":"${formId(20)}","subjectType":"Plant","takenAt":"2026-01-01T00:00:00Z","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-02-01T00:00:00Z","deletedAt":null}"""),
        ))

        form.save(WishForm(genus = "Monstera"), listOf(formId(10)))

        assertTrue(form.state.saved)
        assertNull(photos().single().text("deletedAt"))
        assertEquals(formId(20), photos().single().text("subjectId"))
    }

    @Test
    fun aFailedSaveSavesNothingAndCanBeTriedAgain() = runBlocking {
        val form = session()
        form.load(formFallbacks)
        store.fails = true

        form.save(WishForm(genus = "Monstera"), emptyList())

        assertFalse(form.state.saved)
        assertEquals(WishFormTrouble.NotSaved, form.state.trouble)
        assertTrue(wishes().isEmpty())

        store.fails = false
        form.save(WishForm(genus = "Monstera"), emptyList())

        assertTrue(form.state.saved)
        assertEquals(1, wishes().size)
    }

    @Test
    fun nothingIsSavedWhenTheCollectionWasSwitched() = runBlocking {
        val form = session()
        form.load(formFallbacks)
        current = false

        form.save(WishForm(genus = "Monstera"), emptyList())

        assertFalse(form.state.saved)
        assertTrue(wishes().isEmpty())
        assertEquals(0, sent)
    }

    @Test
    fun aWishDeletedMeanwhileIsNotBroughtBackWithoutAsking() = runBlocking {
        memory.saveLocal(listOf(
            formWish(1, """"genus":"Monstera","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z""""),
        ))
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)

        memory.saveLocal(listOf(
            formWish(1, """"genus":"Monstera","deletedAt":"2026-12-17T11:00:00Z","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-12-17T11:00:00Z""""),
        ))

        form.save(WishForm(genus = "Hoya"), emptyList())

        assertFalse(form.state.saved)
        assertEquals(EditQuestion.Deleted, form.state.question)
        assertNotNull(wishes().single().text("deletedAt"))
    }

    @Test
    fun deleteAlsoDeletesItsPhotos() = runBlocking {
        memory.saveLocal(listOf(
            formWish(1, """"genus":"Monstera","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z""""),
            formRecord("photos", """{"id":"${formId(10)}","subjectId":"${formId(1)}","subjectType":"Wish","takenAt":"2026-01-01T00:00:00Z","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z","deletedAt":null}"""),
        ))
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)

        form.delete()

        assertTrue(form.state.saved)
        assertNotNull(wishes().single().text("deletedAt"))
        assertNotNull(photos().single().text("deletedAt"))
    }

    @Test
    fun aViewerCantSave() = runBlocking {
        val form = session(role = CollectionRole.Viewer, login = Login("synthetic"))
        form.load(formFallbacks)

        form.save(WishForm(genus = "Monstera"), emptyList())

        assertFalse(form.state.saved)
        assertEquals(WishFormTrouble.NotAllowed, form.state.trouble)
        assertTrue(wishes().isEmpty())
        assertEquals(0, sent)
    }

    @Test
    fun aSecondTapWhileTheFirstSaveIsRunningStoresOneWish() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val form = WishFormSession(store, clock, TimeZone.UTC, "en", WishFormSubject(formId(2), isNew = true), ActiveRecords(),
            isCurrent = { current },
            saved = { sent++ },
            write = { plan ->
                gate.await()
                store.withPullLock {
                    val records = plan(store, emptyList())
                    if (records.isNotEmpty()) store.saveLocal(records)
                }
            },
        )
        form.load(formFallbacks)

        val first = launch { form.save(WishFormDraft.fromForm(formId(2), true, WishForm(genus = "Monstera"), danish = false)) }
        while (!form.state.busy) kotlinx.coroutines.yield()
        // The second tap comes while the first save is still running, and does nothing
        val second = launch { form.save(WishFormDraft.fromForm(formId(2), true, WishForm(genus = "Hoya"), danish = false)) }
        kotlinx.coroutines.yield()
        gate.complete(Unit)
        first.join()
        second.join()

        assertTrue(form.state.saved)
        assertEquals(1, wishes().size)
        assertEquals("Monstera", wishes().single().text("genus"))
        assertEquals(1, sent)

        // And a tap once the save is through does nothing either
        form.save(WishFormDraft.fromForm(formId(2), true, WishForm(genus = "Hoya"), danish = false))
        assertEquals(1, wishes().size)
    }

    @Test
    fun aWishThatIsGoneGivesNotFound() = runBlocking {
        val form = session(subject = WishFormSubject(formId(99), isNew = false))
        form.load(formFallbacks)

        assertEquals(WishFormPhase.Gone, form.state.phase)
        assertEquals(WishFormTrouble.Gone, form.state.trouble)
    }

    @Test
    fun aNewWishWithTwoWaitingPhotosIsSavedInOneWriteWithTheSubjectId() = runBlocking {
        val waiting = listOf(
            StoredPhoto(formId(10), 100, 100, null, null, Instant.parse("2026-01-01T00:00:00Z")),
            StoredPhoto(formId(11), 100, 100, null, null, Instant.parse("2026-01-01T00:00:00Z")),
        )
        val form = session(waiting = waiting)
        form.load(formFallbacks)
        assertEquals(WishFormPhase.Ready, form.state.phase)

        val savesBefore = store.saves.get()
        form.save(WishForm(genus = "Monstera"), emptyList())

        assertTrue(form.state.saved)
        assertEquals(savesBefore + 1, store.saves.get())
        val wish = wishes().single()
        assertEquals(formId(2), wish.text("id"))
        val photoRecords = photos()
        assertEquals(2, photoRecords.size)
        for (photo in photoRecords) {
            assertEquals(formId(2), photo.text("subjectId"))
        }
    }

    @Test
    fun aNewWishAlreadyStoredIsEditedAndNotDoubled() = runBlocking {
        memory.saveLocal(listOf(
            formWish(2, """"genus":"Monstera","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z""""),
        ))
        val form = session(subject = WishFormSubject(formId(2), isNew = true))
        form.load(formFallbacks)
        assertEquals(WishFormPhase.Ready, form.state.phase)

        form.save(WishForm(genus = "Hoya"), emptyList())

        assertTrue(form.state.saved)
        assertEquals(1, wishes().size)
        assertEquals("Hoya", wishes().single().text("genus"))
    }

    @Test
    fun aWishDeletedOnAnotherDeviceKeepsTheFormReadyAndSaveAsks() = runBlocking {
        memory.saveLocal(listOf(
            formWish(1, """"genus":"Monstera","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z""""),
        ))
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)
        assertEquals(WishFormPhase.Ready, form.state.phase)

        // Another device deletes the wish; a sync brings the delete
        memory.saveLocal(listOf(
            formWish(1, """"genus":"Monstera","deletedAt":"2026-12-17T11:00:00Z","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-12-17T11:00:00Z""""),
        ))
        form.load(formFallbacks)

        // The form stays Ready: what is typed is still on screen
        assertEquals(WishFormPhase.Ready, form.state.phase)

        form.save(WishForm(genus = "Hoya"), emptyList())

        assertFalse(form.state.saved)
        assertEquals(EditQuestion.Deleted, form.state.question)
        assertEquals(WishFormPhase.Ready, form.state.phase)
    }

    @Test
    fun aWishDeletedOnAnotherDeviceGoesBackToTheListWhenDeleted() = runBlocking {
        stored(1, """"genus":"Monstera"""")
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)
        assertEquals(WishFormPhase.Ready, form.state.phase)

        // Another device deletes the wish; a sync brings the delete
        stored(1, """"genus":"Monstera","deletedAt":"2026-12-17T11:00:00Z"""", "2026-12-17T11:00:00Z")

        form.delete()

        assertTrue(form.state.saved)
        assertNull(form.state.trouble)
        // Nothing was written, so there is nothing to send
        assertEquals(0, sent)
        assertNotNull(wishes().single().text("deletedAt"))
    }

    @Test
    fun deletingAWishAnotherDeviceDeletedStillDeletesTheLivePhotos() = runBlocking {
        stored(1, """"genus":"Monstera"""")
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)
        stored(1, """"genus":"Monstera","deletedAt":"2026-12-17T11:00:00Z"""", "2026-12-17T11:00:00Z")
        memory.saveLocal(listOf(
            formRecord("photos", """{"id":"${formId(10)}","subjectId":"${formId(1)}","subjectType":"Wish","takenAt":"2026-01-01T00:00:00Z","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z","deletedAt":null}"""),
        ))

        form.delete()

        assertTrue(form.state.saved)
        assertNotNull(photos().single().text("deletedAt"))
        assertEquals("2026-12-17T11:00:00Z", wishes().single().text("deletedAt"))
        assertEquals(1, sent)
    }

    @Test
    fun aFailingDropPhotosAfterDeleteStillEndsAsSaved() = runBlocking {
        memory.saveLocal(listOf(
            formWish(1, """"genus":"Monstera","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z""""),
        ))
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)
        dropFails = true

        form.delete()

        assertTrue(form.state.saved)
        assertNotNull(wishes().single().text("deletedAt"))
        assertEquals(1, dropped)
    }

    @Test
    fun anUnchangedPriceIsStoredExactlyAsItWas() = runBlocking {
        memory.saveLocal(listOf(
            formWish(1, """"genus":"Monstera","mostToPay":"12.50","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z""""),
        ))
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)

        // Save with the same price as a JSON number; the stored string stays verbatim
        form.save(WishForm(genus = "Monstera", mostToPay = JsonPrimitive(12.5)), emptyList())

        assertTrue(form.state.saved)
        val saved = wishes().single()
        assertEquals("12.50", saved["mostToPay"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun aClearedPriceTheFormCannotReadIsRemoved() = runBlocking {
        stored(1, """"genus":"Monstera","mostToPay":1e2""")
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)
        assertEquals(WishFormPhase.Ready, form.state.phase)

        // The stored price reads as a decimal but not as the form reads a price
        val start = WishFormDraft.fromForm(formId(1), false, form.state.start!!, danish = false, row = form.state.row)
        assertEquals("1e2", start.priceText)

        form.save(start.copy(priceText = ""))

        assertTrue(form.state.saved)
        assertEquals(JsonNull, wishes().single()["mostToPay"])
    }

    @Test
    fun aPriceTheFormCannotReadIsKeptWhenTheBoxIsLeftAlone() = runBlocking {
        stored(1, """"genus":"Monstera","mostToPay":1e2""")
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)

        val start = WishFormDraft.fromForm(formId(1), false, form.state.start!!, danish = false, row = form.state.row)
        form.save(start)

        assertTrue(form.state.saved)
        assertEquals("1e2", wishes().single()["mostToPay"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun theSuggesterOffersNamesFromTheCollection() = runBlocking {
        memory.saveLocal(listOf(
            formRecord("plants", """{"id":"${formId(1)}","nickname":"Delicious","genus":"Monstera","species":"deliciosa","status":"Active","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z"}"""),
        ))
        val form = session()
        form.load(formFallbacks)

        assertEquals(WishFormPhase.Ready, form.state.phase)
        assertNotNull(form.state.names)
        val suggestions = form.state.names!!.suggest(
            app.stikling.core.names.NameField.Genus, "Monst", null, null)
        assertTrue(suggestions.any { it.genus == "Monstera" })
    }

    private fun stored(n: Int, fields: String, updated: String = "2026-01-01T00:00:00Z") = runBlocking {
        memory.saveLocal(listOf(formWish(n, """$fields,"createdAt":"2026-01-01T00:00:00Z","updatedAt":"$updated"""")))
    }

    @Test
    fun onlyWhatWasChangedHereIsSavedOnTopOfAnotherDevicesChanges() = runBlocking {
        stored(1, """"genus":"Monstera","notes":"Old","foundAt":"The fair","mostToPay":100""")
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)
        stored(1, """"genus":"Monstera","notes":"New elsewhere","foundAt":"The fair","priority":"MustHave","mostToPay":150""", "2026-02-01T00:00:00Z")

        form.save(form.state.start!!.copy(foundAt = "A friend"), emptyList())

        assertTrue(form.state.saved)
        val saved = wishes().single()
        assertEquals("A friend", saved.text("foundAt"))
        assertEquals("New elsewhere", saved.text("notes"))
        assertEquals("MustHave", saved.text("priority"))
        assertEquals("150", saved.text("mostToPay"))
    }

    @Test
    fun whatTwoDevicesMadeOfTheNameTogetherIsCheckedBeforeItIsSaved() = runBlocking {
        stored(1, """"genus":"Monstera","name":"That one"""")
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)
        stored(1, """"genus":null,"name":"That one"""", "2026-02-01T00:00:00Z")

        form.save(form.state.start!!.copy(name = null), emptyList())

        assertFalse(form.state.saved)
        val asked = form.state.question as EditQuestion.Newer
        assertEquals(listOf(WishError.NeedsName), asked.reasons)
        assertEquals("genus", asked.conflicts.single().unit.fields.first())
        assertEquals("That one", wishes().single().text("name"))
        assertEquals(0, sent)
    }

    @Test
    fun aPriceThatCantBeReadIsATryAndTheNameIsCheckedToo() = runBlocking {
        val form = session()
        form.load(formFallbacks)
        val start = WishFormDraft.fromForm(formId(2), true, form.state.start!!, danish = false, row = form.state.row)

        form.save(start.copy(priceText = "a lot"))

        assertEquals(listOf(WishError.NeedsName, WishError.PriceNotNumber), form.state.errors)
        assertEquals(1, form.state.tries)
        assertTrue(wishes().isEmpty())
    }

    @Test
    fun aWishThatIsNotStoredAnyMoreIsNotMadeAgainWithoutAsking() = runBlocking {
        stored(1, """"genus":"Monstera"""")
        val open = session(subject = WishFormSubject(formId(1), isNew = false))
        open.load(formFallbacks)
        val draft = WishFormDraft.fromForm(formId(1), false, open.state.start!!, danish = false, row = open.state.row)
        val other = MemoryRecordStore()
        val form = WishFormSession(other, clock, TimeZone.UTC, "en", WishFormSubject(formId(1), isNew = false), ActiveRecords(),
            isCurrent = { true }, saved = {}, write = { plan -> other.saveLocal(plan(other, emptyList())) })

        form.save(draft.copy(genus = "Hoya"))

        assertEquals(EditQuestion.Deleted, form.state.question)
        assertTrue(other.list(formSpace, "wishes").isEmpty())
    }

    @Test
    fun someoneWhoLostTheRightToChangeItStillGetsTheForm() = runBlocking {
        stored(1, """"genus":"Monstera"""")
        val form = session(WishFormSubject(formId(1), isNew = false), CollectionRole.Helper, Login("synthetic"))
        form.load(formFallbacks)
        assertEquals(WishFormPhase.Ready, form.state.phase)

        form.save(WishForm(genus = "Hoya"), emptyList())
        assertEquals(WishFormTrouble.NotAllowed, form.state.trouble)
        assertEquals("Monstera", wishes().single().text("genus"))
    }

    @Test
    fun namesASyncStoppedAreReadTheNextTimeAndTheFormStays() = runBlocking {
        stored(1, """"genus":"Monstera"""")
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        dictionaryWaits = CompletableDeferred()
        val loading = launch { form.load(formFallbacks) }
        while (form.state.phase != WishFormPhase.Ready) kotlinx.coroutines.yield()
        loading.cancel()
        loading.join()
        assertNull(form.state.names)
        val start = form.state.start

        dictionaryWaits = null
        stored(1, """"genus":"Hoya"""", "2026-02-01T00:00:00Z")
        form.load(formFallbacks)

        assertNotNull(form.state.names)
        assertEquals(start, form.state.start)
    }

    @Test
    fun aFailedDeleteIsNotCalledAFailedSave() = runBlocking {
        stored(1, """"genus":"Monstera"""")
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)
        store.fails = true

        form.delete()

        assertEquals(WishFormTrouble.NotDeleted, form.state.trouble)
        assertNull(wishes().single().text("deletedAt"))
    }

    @Test
    fun aWishDeletedUnderAnotherSpellingIsGone() = runBlocking {
        stored(1, """"genus":"Monstera","DeletedAt":"2026-12-17T11:00:00Z"""")
        val form = session(subject = WishFormSubject(formId(1), isNew = false))

        form.load(formFallbacks)

        assertEquals(WishFormPhase.Gone, form.state.phase)
    }

    @Test
    fun savingAWishDeletedElsewhereUnderAnotherSpellingAsks() = runBlocking {
        stored(1, """"genus":"Monstera"""")
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)
        stored(1, """"genus":"Monstera","DeletedAt":"2026-12-17T11:00:00Z"""", "2026-12-17T11:00:00Z")

        form.save(form.state.start!!.copy(foundAt = "A friend"), emptyList())

        assertFalse(form.state.saved)
        assertEquals(EditQuestion.Deleted, form.state.question)
    }

    @Test
    fun deletingAWishTakesAPhotoWhoseSubjectIsSpelledAnotherWay() = runBlocking {
        stored(1, """"genus":"Monstera"""")
        memory.saveLocal(listOf(
            formRecord("photos", """{"id":"${formId(10)}","SubjectId":"${formId(1).uppercase()}","subjectType":"Wish","takenAt":"2026-01-01T00:00:00Z","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z"}"""),
        ))
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)

        form.delete()

        assertNotNull(photos().single().text("deletedAt"))
    }

    @Test
    fun aFieldChangedHereAndElsewhereIsNotWrittenOver() = runBlocking {
        stored(1, """"genus":"Monstera","notes":"Old"""")
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)
        stored(1, """"genus":"Monstera","notes":"Theirs"""", "2026-12-17T11:00:00Z")

        form.save(WishForm(genus = "Monstera", notes = "Mine"), emptyList())

        assertFalse(form.state.saved)
        assertNull(form.state.trouble)
        assertEquals("Theirs", wishes().single().text("notes"))
        assertEquals(0, sent)
    }

    @Test
    fun theNameOfAWishIsNeverHalfOfEach() = runBlocking {
        stored(1, """"genus":"Hoya","species":"carnosa"""")
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)
        stored(1, """"genus":"Hoya","species":"kerrii"""", "2026-12-17T11:00:00Z")

        form.save(WishForm(genus = "Monstera", species = "carnosa"), emptyList())

        assertFalse(form.state.saved)
        assertEquals("Hoya" to "kerrii", wishes().single().let { it.text("genus") to it.text("species") })
    }

    @Test
    fun aNewWishThatWasSavedAndChangedElsewhereIsNotWrittenOver() = runBlocking {
        val form = session()
        form.load(formFallbacks)
        // An earlier save of this form went through without it hearing so, and then another device changed the wish
        stored(2, """"genus":"Theirs"""", "2026-12-17T11:00:00Z")

        form.save(WishForm(genus = "Mine"), emptyList())

        assertFalse(form.state.saved)
        assertEquals("Theirs", wishes().single().text("genus"))
    }

    @Test
    fun eachAnswerAboutAFieldIsWhatIsStored() = runBlocking {
        for (choice in EditChoice.entries) {
            stored(1, """"genus":"Monstera","notes":"Old"""")
            val form = session(subject = WishFormSubject(formId(1), isNew = false))
            form.load(formFallbacks)
            stored(1, """"genus":"Monstera","notes":"Theirs","foundAt":"A shop"""", "2026-12-17T11:00:00Z")
            val typed = WishForm(genus = "Monstera", notes = "Mine")
            form.save(typed, emptyList())
            val conflict = (form.state.question as EditQuestion.Newer).conflicts.single()
            assertEquals("notes", conflict.unit.name)

            form.save(typed, emptyList(), EditAnswers().pick(conflict, choice))

            assertTrue(form.state.saved)
            val saved = wishes().single()
            assertEquals(if (choice == EditChoice.Mine) "Mine" else "Theirs", saved.text("notes"))
            assertEquals("A shop", saved.text("foundAt"))
        }
    }

    @Test
    fun aDeletedWishComesBackWholeWhenThePersonSaysSo() = runBlocking {
        stored(1, """"genus":"Monstera","future":"stays"""")
        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks)
        // Sync leaves only this of a deleted record
        memory.saveLocal(listOf(formWish(1, """"createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-12-17T11:00:00Z","deletedAt":"2026-12-17T11:00:00Z"""")))

        form.save(WishForm(genus = "Monstera", notes = "Mine"), emptyList(), EditAnswers(bringBack = true))

        assertTrue(form.state.saved)
        val saved = wishes().single()
        assertNull(saved.text("deletedAt"))
        assertEquals(listOf("Monstera", "Mine", "stays"), listOf("genus", "notes", "future").map { saved.text(it) })
        assertTrue(saved.text("updatedAt")!! > "2026-12-17T11:00:00Z")
    }

    @Test
    fun aFormThatCameBackCanStillBringItsWishBack() = runBlocking {
        stored(1, """"genus":"Monstera"""")
        val before = session(subject = WishFormSubject(formId(1), isNew = false))
        before.load(formFallbacks)
        stored(1, """"genus":"Monstera","deletedAt":"2026-12-17T11:00:00Z"""", "2026-12-17T11:00:00Z")

        val form = session(subject = WishFormSubject(formId(1), isNew = false))
        form.load(formFallbacks, before.state.row)

        assertEquals(WishFormPhase.Ready, form.state.phase)
        assertTrue(form.state.gone)
        form.save(WishForm(genus = "Hoya"), emptyList())
        assertEquals(EditQuestion.Deleted, form.state.question)
        form.save(WishForm(genus = "Hoya"), emptyList(), EditAnswers(bringBack = true))
        assertTrue(form.state.saved)
        assertEquals("Hoya", wishes().single().text("genus"))
    }
}
