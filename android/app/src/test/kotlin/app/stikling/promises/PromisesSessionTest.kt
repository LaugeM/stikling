package app.stikling.promises

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.model.PromiseOf
import app.stikling.core.model.PromiseState
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.promises.PromiseCardDraft
import app.stikling.core.promises.PromiseRefused
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.SyncState
import app.stikling.storage.contract.MemoryRecordStore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private val space = MainSpaces.collection
private val personId = "abcdef00-1234-4567-89ab-000000000007"
private val personSpace = RecordSpace(RecordOwner.Person, personId)

private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

/** Counts the writes, and can fail them. */
private class GatedStore(private val inner: MemoryRecordStore) : RecordStore by inner {
    val saves = AtomicInteger()
    var fails = false
    var failsSettings = false

    override suspend fun saveLocal(records: List<RawRecord>) {
        saves.incrementAndGet()
        if (fails || failsSettings && records.any { it.key.kind == "settings" }) error("The database failed")
        inner.saveLocal(records)
    }
}

class PromisesSessionTest {
    private val memory = MemoryRecordStore()
    private val store = GatedStore(memory)
    private var current = true
    private var sent = 0
    private val skipped = mutableListOf<String>()
    private var time = Instant.parse("2026-12-21T12:00:00Z")
    private val clock = object : Clock {
        override fun now() = time
    }

    init {
        // The settings record already has promises on Today, so the first promise writes no settings
        runBlocking {
            // The settings have been read from the server, which a signed-in person's writes to them wait for
            memory.saveSyncState(personSpace, SyncState(1L, ""))
            memory.saveLocal(listOf(RawRecord.read(personSpace, "settings",
                """{"id":"$SETTINGS_ID","promisesOnToday":true,"createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null}""")))
        }
    }

    private fun session(role: CollectionRole = CollectionRole.Editor, login: Login? = null) = PromisesSession(
        store, ActiveRecords(login = login, role = role, personId = personId),
        clock, TimeZone.UTC,
        isCurrent = { current }, saved = { sent++ }, later = {}, skipped = { skipped += it },
    )

    private fun put(kind: String, n: Int, json: String, scope: RecordSpace = space) = runBlocking {
        memory.saveLocal(listOf(RawRecord.read(scope, kind, """{"id":"${id(n)}",$json}""")))
    }

    private fun plant(n: Int, more: String = "") =
        put("plants", n, """"nickname":"P$n","status":"Active","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null$more""")

    private fun propagation(n: Int, remaining: Int, more: String = "") =
        put("propagations", n, """"nickname":"B$n","stage":"Rooted","initialCount":${remaining + 2},"pottedUpCount":0,"failedCount":0,"givenAwayCount":2,"remainingCount":$remaining,"startedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null$more""")

    private fun promise(n: Int, of: String, subject: Int, to: String, state: String = "Reserved",
        count: Int? = null, price: String? = null, more: String = "") =
        put("promises", n, """"of":"$of","subjectId":"${id(subject)}","to":"$to","state":"$state","madeOn":"2026-12-01","count":${count?.toString() ?: "null"},"price":${price ?: "null"},"createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null$more""")

    private fun rows(kind: String): List<JsonObject> = runBlocking { memory.list(space, kind) }.map { it.data }
    private fun live(kind: String) = rows(kind).filter { it.text("deletedAt") == null }
    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    private suspend fun loadCard(of: PromiseOf, subjectId: String, asksCount: Boolean = true) =
        session().load(of, subjectId, asksCount, showWhenEmpty = true)

    @Test
    fun aNewPromiseIsSaved() {
        plant(1)
        val card = runBlocking { loadCard(PromiseOf.Plant, id(1), asksCount = false) }

        runBlocking {
            session().save(card, PromiseCardDraft(to = "Anna", state = PromiseState.Reserved), null)
        }

        val saved = live("promises").single()
        assertEquals("Plant", saved.text("of"))
        assertEquals(id(1), saved.text("subjectId"))
        assertEquals("Anna", saved.text("to"))
        assertEquals("Reserved", saved.text("state"))
        assertEquals(1, sent)
    }

    /** A store with one plant and no settings, and whether they have been read from the server. */
    private fun fresh(read: Boolean = true, settings: String? = null, settingsId: String = SETTINGS_ID) = MemoryRecordStore().also {
        plant(1)
        runBlocking {
            it.saveLocal(memory.list(space, "plants"))
            if (read) it.saveSyncState(personSpace, SyncState(1L, ""))
            if (settings != null) it.saveLocal(listOf(RawRecord.read(personSpace, "settings",
                """{"id":"$settingsId",$settings,"createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null}""")))
        }
    }

    /** A save of the new promise's form, and what follows it. */
    private fun promiseOn(on: RecordStore, id: String? = null, state: PromiseState = PromiseState.Reserved,
        to: String = "Anna", person: String? = personId, recheck: suspend () -> Unit = {}) = runBlocking {
        val follows = mutableListOf<suspend () -> Unit>()
        val session = PromisesSession(on, ActiveRecords(role = CollectionRole.Editor, personId = person),
            clock, TimeZone.UTC, isCurrent = { true }, saved = { sent++ }, later = { follows += it },
            recheck = recheck, skipped = { skipped += it })
        val card = session.load(PromiseOf.Plant, id(1), asksCount = false, showWhenEmpty = true)
        session.save(card, PromiseCardDraft(to = to, state = state), null, id)
        follows.forEach { it() }
    }

    private fun promisesIn(on: MemoryRecordStore) = runBlocking { on.list(space, "promises") }.map { it.data }

    private fun settingsOf(on: MemoryRecordStore) = runBlocking { on.list(personSpace, "settings") }.map { it.data }

    @Test
    fun theFirstPromiseEverAlsoTurnsPromisesOnForToday() {
        val fresh = fresh()

        promiseOn(fresh)

        assertEquals("Anna", runBlocking { fresh.list(space, "promises") }.single().data.text("to"))
        assertEquals("true", settingsOf(fresh).single().text("promisesOnToday"))
        assertTrue(skipped.isEmpty())
    }

    @Test
    fun noSettingsAreMadeBeforeTheyAreReadFromTheServer() {
        val fresh = fresh(read = false)

        promiseOn(fresh)

        assertEquals(1, runBlocking { fresh.list(space, "promises") }.size)
        assertTrue(settingsOf(fresh).isEmpty())
        assertEquals(1, skipped.size)
        assertEquals(1, sent)

        // The next promise tries again. An ask, since the plant is reserved already
        runBlocking { fresh.saveSyncState(personSpace, SyncState(1L, "")) }
        promiseOn(fresh, state = PromiseState.Asked)

        assertEquals("true", settingsOf(fresh).single().text("promisesOnToday"))
    }

    @Test
    fun settingsUnderAnotherIdAreChangedAndNoNewOnesAreMade() {
        val fresh = fresh(settings = """"theme":"Dark"""", settingsId = id(50))

        promiseOn(fresh)

        val settings = settingsOf(fresh).single()
        assertEquals("Dark", settings.text("theme"))
        assertEquals("true", settings.text("promisesOnToday"))
    }

    @Test
    fun aChoiceAlreadyMadeIsLeftAlone() {
        for (chosen in listOf("\"promisesOnToday\":false", "\"PromisesOnToday\":false", "\"promisesOnToday\":true")) {
            val fresh = fresh(settings = chosen)
            val before = settingsOf(fresh)

            promiseOn(fresh)

            assertEquals(chosen, before, settingsOf(fresh))
        }
        assertTrue(skipped.isEmpty())
    }

    @Test
    fun aChoiceTheServerOnlyHasNowIsLeftAlone() {
        val fresh = fresh()

        promiseOn(fresh, recheck = {
            fresh.saveLocal(listOf(RawRecord.read(personSpace, "settings",
                """{"id":"$SETTINGS_ID","promisesOnToday":false,"createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null}""")))
        })

        assertEquals("false", settingsOf(fresh).single().text("promisesOnToday"))
    }

    @Test
    fun noSettingsAreMadeWhenTheServerCantBeAsked() {
        val fresh = fresh()

        promiseOn(fresh, recheck = { error("Offline") })

        assertEquals(1, runBlocking { fresh.list(space, "promises") }.size)
        assertTrue(settingsOf(fresh).isEmpty())
        assertEquals(1, skipped.size)
    }

    @Test
    fun thePromiseCountsAsSavedWhenTheSettingCantBe() {
        val fresh = fresh()

        promiseOn(GatedStore(fresh).apply { failsSettings = true })

        assertEquals(1, runBlocking { fresh.list(space, "promises") }.size)
        assertTrue(settingsOf(fresh).isEmpty())
        assertEquals(1, skipped.size)
        assertEquals(1, sent)
    }

    @Test
    fun aSecondSaveOfTheSameFormMakesNoOtherPromise() {
        val fresh = fresh()

        promiseOn(fresh, id(70))
        promiseOn(fresh, id(70))

        assertEquals(id(70), runBlocking { fresh.list(space, "promises") }.single().key.id)
    }

    @Test
    fun theSameContentSavedAgainCountsAsSavedAndWritesNothing() {
        val fresh = fresh()
        promiseOn(fresh, id(70))
        val before = promisesIn(fresh)
        val sentBefore = sent
        time = Instant.parse("2026-12-22T12:00:00Z")

        promiseOn(fresh, id(70))

        assertEquals(before, promisesIn(fresh))
        assertEquals(sentBefore, sent)
    }

    @Test
    fun whatWasCorrectedBeforeTheSecondSaveIsSavedAsAnEdit() {
        val fresh = fresh()
        promiseOn(fresh, id(70))
        val before = promisesIn(fresh).single()
        time = Instant.parse("2026-12-22T12:00:00Z")

        promiseOn(fresh, id(70), PromiseState.Asked, to = "Ben")

        val saved = promisesIn(fresh).single()
        assertEquals("Ben", saved.text("to"))
        assertEquals("Asked", saved.text("state"))
        assertEquals(before.text("createdAt"), saved.text("createdAt"))
        assertEquals("2026-12-21", saved.text("madeOn"))
        assertTrue(saved.text("updatedAt") != before.text("updatedAt"))
    }

    @Test
    fun aSecondSaveOfAPromiseHandedOverMeanwhileIsRefused() {
        val fresh = fresh()
        promiseOn(fresh, id(70))
        runBlocking {
            val other = PromisesSession(fresh, ActiveRecords(role = CollectionRole.Editor, personId = personId),
                clock, TimeZone.UTC, isCurrent = { true }, saved = {}, later = {})
            val card = other.load(PromiseOf.Plant, id(1), asksCount = false, showWhenEmpty = true)
            other.handOver(card, card.rows.single(), paid = false)
        }
        val before = promisesIn(fresh)

        for (to in listOf("Anna", "Ben")) {
            val refused = runCatching { promiseOn(fresh, id(70), to = to) }.exceptionOrNull()

            assertTrue(to, refused is PromiseRefused.Settled)
        }
        assertEquals(before, promisesIn(fresh))
    }

    @Test
    fun aSecondSaveOnTopOfAChangeFromElsewhereIsRefused() {
        val fresh = fresh()
        promiseOn(fresh, id(70))
        val changed = JsonObject(promisesIn(fresh).single() + mapOf(
            "note" to JsonPrimitive("From another device"),
            "updatedAt" to JsonPrimitive("2026-12-21T13:00:00.0000000+00:00")))
        runBlocking { fresh.saveLocal(listOf(RawRecord.read(space, "promises", changed.toString()))) }

        val refused = runCatching { promiseOn(fresh, id(70), to = "Ben") }.exceptionOrNull()

        assertTrue(refused is PromiseRefused.Stale)
        assertEquals("Anna", promisesIn(fresh).single().text("to"))
    }

    @Test
    fun aSaveDoesNotWaitForTheSettingAndNorDoesTheNextOne() {
        val fresh = fresh()
        val answer = CompletableDeferred<Unit>()

        runBlocking {
            withTimeout(10_000) {
                val session = PromisesSession(fresh, ActiveRecords(role = CollectionRole.Editor, personId = personId),
                    clock, TimeZone.UTC, isCurrent = { true }, saved = { sent++ },
                    later = { work -> launch { work() } }, recheck = { answer.await() })
                val card = session.load(PromiseOf.Plant, id(1), asksCount = false, showWhenEmpty = true)

                session.save(card, PromiseCardDraft(to = "Anna", state = PromiseState.Reserved), null)
                session.save(card, PromiseCardDraft(to = "Ben", state = PromiseState.Asked), null)

                assertEquals(2, fresh.list(space, "promises").size)
                assertTrue(fresh.list(personSpace, "settings").isEmpty())
                answer.complete(Unit)
            }
        }

        assertEquals("true", settingsOf(fresh).single().text("promisesOnToday"))
    }

    @Test
    fun anOldCopyOfTheSettingsIsNotStampedOverNewerOnesOnTheServer() {
        val fresh = fresh(settings = """"theme":"Light"""")

        promiseOn(fresh, recheck = {
            fresh.saveLocal(listOf(RawRecord.read(personSpace, "settings",
                """{"id":"$SETTINGS_ID","theme":"Dark","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-10T00:00:00.0000000+00:00","deletedAt":null}""")))
        })

        val settings = settingsOf(fresh).single()
        assertEquals("Dark", settings.text("theme"))
        assertEquals("true", settings.text("promisesOnToday"))
    }

    @Test
    fun anOldCopyOfTheSettingsIsLeftAsItIsWithoutAConnection() {
        val fresh = fresh(settings = """"theme":"Light"""")
        val before = settingsOf(fresh)

        promiseOn(fresh, recheck = { error("Offline") })

        assertEquals(before, settingsOf(fresh))
        assertEquals(1, promisesIn(fresh).size)
        assertEquals(1, skipped.size)
    }

    @Test
    fun signedOutTheSettingIsWrittenWithoutAskingAServer() {
        val fresh = fresh()

        promiseOn(fresh, person = null, recheck = { error("There is no server") })

        val settings = runBlocking { fresh.list(MainSpaces.person, "settings") }.single().data
        assertEquals("true", settings.text("promisesOnToday"))
        assertTrue(skipped.isEmpty())
    }

    @Test
    fun aSaveThatFailedCanBeTriedAgain() {
        plant(1)
        val card = runBlocking { loadCard(PromiseOf.Plant, id(1), asksCount = false) }
        val draft = PromiseCardDraft(to = "Anna", state = PromiseState.Reserved)
        store.fails = true

        assertTrue(runCatching { runBlocking { session().save(card, draft, null, id(70)) } }.isFailure)
        assertTrue(live("promises").isEmpty())
        assertEquals(0, sent)

        store.fails = false
        runBlocking { session().save(card, draft, null, id(70)) }

        assertEquals("Anna", live("promises").single().text("to"))
        assertEquals(1, sent)
    }

    @Test
    fun anEditKeepsAnUnknownField() {
        plant(1)
        promise(10, "Plant", 1, "Anna", more = ""","future":"stays"""")
        val card = runBlocking { loadCard(PromiseOf.Plant, id(1), asksCount = false) }
        val row = card.rows.single()

        runBlocking {
            session().save(card, PromiseCardDraft(to = "Ben", state = PromiseState.Reserved), row)
        }

        val saved = live("promises").single()
        assertEquals("Ben", saved.text("to"))
        assertEquals("stays", saved.text("future"))
    }

    @Test
    fun anEditIsPutTogetherWithAnotherDevicesChange() {
        plant(1)
        promise(10, "Plant", 1, "Anna")
        val card = runBlocking { loadCard(PromiseOf.Plant, id(1), asksCount = false) }
        val row = card.rows.single()
        // Another device changed the promise while the form was open
        runBlocking {
            memory.saveLocal(listOf(RawRecord.read(space, "promises",
                """{"id":"${id(10)}","of":"Plant","subjectId":"${id(1)}","to":"Anna","state":"Reserved","madeOn":"2026-12-01","count":null,"price":null,"note":"From another device","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-21T11:00:00.0000000+00:00","deletedAt":null}""")))
        }

        runBlocking { session().save(card, PromiseCardDraft(to = "Ben", state = PromiseState.Reserved), row) }

        val saved = live("promises").single()
        assertEquals("Ben", saved.text("to"))
        assertEquals("From another device", saved.text("note"))
        assertEquals(1, sent)
    }

    @Test
    fun aFieldChangedHereAndElsewhereIsAskedAbout() {
        plant(1)
        promise(10, "Plant", 1, "Anna", price = "50")
        val card = runBlocking { loadCard(PromiseOf.Plant, id(1), asksCount = false) }
        val row = card.rows.single()
        promise(10, "Plant", 1, "Carl", price = "60")
        val typed = row.draft().copy(to = "Ben")

        val question = (runCatching { runBlocking { session().save(card, typed, row) } }.exceptionOrNull() as AskFirst).question as EditQuestion.Newer

        assertEquals(listOf("to"), question.conflicts.map { it.unit.name })
        assertEquals("Carl", live("promises").single().text("to"))
        assertEquals(0, store.saves.get())
        runBlocking { session().save(card, typed, row, answers = EditAnswers().pick(question.conflicts.single(), EditChoice.Mine)) }
        val saved = live("promises").single()
        assertEquals(listOf("Ben", "60"), listOf(saved.text("to"), saved.text("price")))
    }

    @Test
    fun anEditOfAPromiseHandedOverMeanwhileIsRefused() {
        plant(1)
        promise(10, "Plant", 1, "Anna")
        val card = runBlocking { loadCard(PromiseOf.Plant, id(1), asksCount = false) }
        promise(10, "Plant", 1, "Anna", state = "HandedOver")

        val refused = runCatching { runBlocking { session().save(card, PromiseCardDraft(to = "Ben"), card.rows.single()) } }

        assertTrue(refused.exceptionOrNull() is PromiseRefused.Settled)
        assertEquals(0, store.saves.get())
    }

    @Test
    fun aPromiseOnlyComesBackWhenThereIsStillEnoughLeft() {
        propagation(1, remaining = 1)
        promise(10, "Propagation", 1, "Anna", count = 1)
        val card = runBlocking { loadCard(PromiseOf.Propagation, id(1)) }
        put("promises", 10, """"updatedAt":"2026-12-21T11:00:00.0000000+00:00","deletedAt":"2026-12-21T11:00:00.0000000+00:00"""")
        promise(11, "Propagation", 1, "Carl", count = 1)

        val refused = runCatching { runBlocking {
            session().save(card, card.rows.single().draft(), card.rows.single(), answers = EditAnswers(bringBack = true))
        } }

        assertTrue(refused.exceptionOrNull() is PromiseRefused.TooMany)
        assertEquals("Carl", live("promises").single().text("to"))
    }

    @Test
    fun handOverOfAPlantChangesThePlantAndItsHistory() {
        plant(1)
        promise(10, "Plant", 1, "Anna")
        val card = runBlocking { loadCard(PromiseOf.Plant, id(1), asksCount = false) }
        val row = card.rows.single()

        val partlySaved = runBlocking { session().handOver(card, row, paid = false) }

        assertEquals(false, partlySaved)
        val promise = live("promises").single()
        assertEquals("HandedOver", promise.text("state"))
        val plant = live("plants").single()
        assertEquals("GivenAway", plant.text("status"))
        assertEquals("Anna", plant.text("leftTo"))
        assertTrue(rows("timeline").any { it.text("subjectId") == id(1) && it.toString().contains("Anna") })
        assertEquals(1, sent)
    }

    @Test
    fun handOverOfSomeCuttingsChangesTheBatchAndItsHistory() {
        propagation(1, remaining = 5)
        promise(10, "Propagation", 1, "Anna", count = 3)
        val card = runBlocking { loadCard(PromiseOf.Propagation, id(1)) }
        val row = card.rows.single()

        val partlySaved = runBlocking { session().handOver(card, row, paid = false) }

        assertEquals(false, partlySaved)
        val promise = live("promises").single()
        assertEquals("HandedOver", promise.text("state"))
        val batch = live("propagations").single()
        assertEquals("5", batch.text("givenAwayCount"))
        assertEquals(1, sent)
        // The history entry was written
        assertTrue(rows("timeline").isNotEmpty())
    }

    @Test
    fun aBatchSoldThroughTheSessionKeepsThePriceInItsHistory() {
        propagation(1, remaining = 5)
        promise(10, "Propagation", 1, "Anna", count = 3, price = "90")
        val card = runBlocking { loadCard(PromiseOf.Propagation, id(1)) }

        val partlySaved = runBlocking { session().handOver(card, card.rows.single(), paid = true) }

        assertEquals(false, partlySaved)
        assertEquals("Sold", live("promises").single().text("state"))
        assertEquals("5", live("propagations").single().text("givenAwayCount"))
        val history = rows("timeline").single()
        assertEquals("Propagation", history.text("subjectType"))
        assertEquals("3", history.text("count"))
        assertEquals("90", history.text("price"))
    }

    @Test
    fun handOverWhereTheSubjectCantBeChangedSavesThePromiseAndSaysSo() {
        // A propagation whose corm size is outside what the handover accepts, so the batch save fails
        put("propagations", 1, """"nickname":"B1","stage":"Rooted","initialCount":5,"pottedUpCount":0,"failedCount":0,"givenAwayCount":0,"remainingCount":5,"startedOn":"2026-12-01","cormSizeMm":300,"createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null""")
        promise(10, "Propagation", 1, "Anna", count = 2)
        val card = runBlocking { loadCard(PromiseOf.Propagation, id(1)) }
        val row = card.rows.single()

        val partlySaved = runBlocking { session().handOver(card, row, paid = false) }

        // The promise is saved as handed over, and the card is told the subject wasn't changed
        assertEquals(true, partlySaved)
        val promise = live("promises").single()
        assertEquals("HandedOver", promise.text("state"))
        assertEquals(1, sent)
    }

    @Test
    fun dropSetsTheStateToDropped() {
        plant(1)
        promise(10, "Plant", 1, "Anna")
        val card = runBlocking { loadCard(PromiseOf.Plant, id(1), asksCount = false) }
        val row = card.rows.single()

        runBlocking { session().drop(card, row) }

        val saved = live("promises").single()
        assertEquals("Dropped", saved.text("state"))
        assertEquals(1, sent)
    }

    @Test
    fun deleteRemovesThePromise() {
        plant(1)
        promise(10, "Plant", 1, "Anna")
        val card = runBlocking { loadCard(PromiseOf.Plant, id(1), asksCount = false) }
        val row = card.rows.single()

        runBlocking { session().remove(card, row, confirmedId = id(10)) }

        assertTrue(live("promises").isEmpty())
        assertEquals(1, sent)
    }

    @Test
    fun aHelperSeesThePromiseAndCantWrite() {
        plant(1)
        promise(10, "Plant", 1, "Anna")
        val card = runBlocking { loadCard(PromiseOf.Plant, id(1), asksCount = false) }
        val row = card.rows.single()
        val helper = session(CollectionRole.Helper, Login("synthetic"))

        val seen = runBlocking { helper.load(PromiseOf.Plant, id(1), asksCount = false, showWhenEmpty = true) }

        assertEquals(false, seen.mayAdd)
        assertTrue(seen.rows.single().run { !canHandOver && !canDrop && !canEdit && !canDelete })
        val writes: List<suspend () -> Unit> = listOf(
            { helper.save(card, PromiseCardDraft(to = "Ben", state = PromiseState.Asked), null) },
            { helper.save(card, PromiseCardDraft(to = "Ben", state = PromiseState.Reserved), row) },
            { helper.handOver(card, row, paid = false) },
            { helper.drop(card, row) },
            { helper.remove(card, row, id(10)) },
        )
        for (write in writes) assertTrue(runCatching { runBlocking { write() } }.isFailure)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
    }

    @Test
    fun aViewerCantWrite() {
        plant(1)
        promise(10, "Plant", 1, "Anna")
        val card = runBlocking { loadCard(PromiseOf.Plant, id(1), asksCount = false) }
        val row = card.rows.single()
        val viewerSession = session(CollectionRole.Viewer, Login("synthetic"))

        assertTrue(runCatching {
            runBlocking { viewerSession.save(card, PromiseCardDraft(to = "Ben", state = PromiseState.Reserved), row) }
        }.isFailure)
        assertTrue(runCatching {
            runBlocking { viewerSession.drop(card, row) }
        }.isFailure)
        assertTrue(runCatching {
            runBlocking { viewerSession.remove(card, row, id(10)) }
        }.isFailure)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
    }

    @Test
    fun nothingIsSavedAfterAChangeOfCollection() {
        plant(1)
        val card = runBlocking { loadCard(PromiseOf.Plant, id(1), asksCount = false) }
        current = false

        val refused = runCatching {
            runBlocking { session().save(card, PromiseCardDraft(to = "Anna", state = PromiseState.Reserved), null) }
        }

        assertTrue(refused.isFailure)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
        assertTrue(live("promises").isEmpty())
    }

    @Test
    fun moreThanWhatIsLeftIsRefusedWithTheNumber() {
        propagation(1, remaining = 3)
        promise(10, "Propagation", 1, "Anna", count = 2)
        val card = runBlocking { loadCard(PromiseOf.Propagation, id(1)) }

        val refused = runCatching {
            runBlocking {
                session().save(card, PromiseCardDraft(to = "Ben", count = 2, state = PromiseState.Reserved), null)
            }
        }

        assertTrue(refused.isFailure)
        val error = refused.exceptionOrNull()
        assertTrue(error is PromiseRefused.TooMany)
        assertEquals(1, (error as PromiseRefused.TooMany).left)
        assertEquals(0, store.saves.get())
    }

    @Test
    fun aPromiseDeletedWhileItsFormWasOpenStaysDeleted() {
        plant(1)
        promise(10, "Plant", 1, "Anna")
        val card = runBlocking { loadCard(PromiseOf.Plant, id(1), asksCount = false) }
        runBlocking {
            memory.saveLocal(listOf(RawRecord.read(space, "promises",
                """{"id":"${id(10)}","updatedAt":"2026-12-21T11:00:00.0000000+00:00","deletedAt":"2026-12-21T11:00:00.0000000+00:00"}""")))
        }
        fun save(answers: EditAnswers) = runCatching { runBlocking {
            session().save(card, PromiseCardDraft(to = "Ben", state = PromiseState.Reserved), card.rows.single(), answers = answers)
        } }

        assertEquals(EditQuestion.Deleted, (save(EditAnswers()).exceptionOrNull() as AskFirst).question)
        assertEquals(emptyList<Any>(), live("promises"))

        save(EditAnswers(bringBack = true)).getOrThrow()
        val back = live("promises").single()
        assertEquals(listOf("Ben", id(1), "2026-12-01"), listOf("to", "subjectId", "madeOn").map { back.text(it) })
    }

    @Test
    fun aNewerNumberThatCantBeReservedIsAskedAboutWithTheReason() {
        propagation(1, remaining = 3)
        promise(10, "Propagation", 1, "Anna", state = "Asked", count = 1)
        val card = runBlocking { loadCard(PromiseOf.Propagation, id(1)) }
        val row = card.rows.single()
        promise(10, "Propagation", 1, "Anna", state = "Asked", count = 5)
        val typed = row.draft().copy(state = PromiseState.Reserved)
        fun save(answers: EditAnswers) = runCatching { runBlocking { session().save(card, typed, row, answers = answers) } }.exceptionOrNull()

        val question = (save(EditAnswers()) as AskFirst).question as EditQuestion.Newer

        assertEquals(listOf("count"), question.conflicts.map { it.unit.name })
        assertEquals(3, (question.reasons.single() as PromiseRefused.TooMany).left)
        // Five can't be reserved, so picking it still says why
        val again = (save(EditAnswers().pick(question.conflicts.single(), EditChoice.Newer)) as AskFirst).question as EditQuestion.Newer
        assertTrue(again.reasons.single() is PromiseRefused.TooMany)
        assertEquals(null, save(EditAnswers().pick(question.conflicts.single(), EditChoice.Mine)))
        assertEquals(listOf("Reserved", "1"), live("promises").single().let { listOf(it.text("state"), it.text("count")) })
    }

    @Test
    fun aStateFromANewerVersionOfTheAppIsLeftAsItIs() {
        plant(1)
        promise(10, "Plant", 1, "Anna", state = "Lent")
        val card = runBlocking { loadCard(PromiseOf.Plant, id(1), asksCount = false) }
        val row = card.rows.single()

        runBlocking { session().save(card, row.draft().copy(to = "Ben"), row) }

        assertEquals(listOf("Ben", "Lent"), live("promises").single().let { listOf(it.text("to"), it.text("state")) })
    }
}
