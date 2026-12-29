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
import app.stikling.core.storage.RecordKey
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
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
        files.root.resolve(copy.token).writeText("broken source")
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
    fun aReopenedDepartureCanBeConfirmedWhenTheFirstSaveFinishesReadingBack() = runBlocking {
        note()
        val copy = SheetCopy(files.root)
        val before = page(copy)
        before.leaving(true)
        val form = before.state.departure!!.to(PlantStatus.GivenAway).write("leftTo", "A neighbour")
        store.deletedElsewhere(mapOf("plants" to id(1)), by = id(98), at = TodayRecords.now + 1.minutes)

        // Hold the read-back AFTER the first save has found the tombstone. No timers or thread race.
        val readingBack = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val slow = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T {
                if (question.question == EditQuestion.Deleted && !resume.isCompleted) {
                    readingBack.complete(Unit)
                    resume.await()
                }
                return store.withPullLock(block)
            }
        }
        var notifications = 0
        val restored = PlantPageSession(slow, clock, TimeZone.UTC, "en", id(1), ActiveRecords(),
            isCurrent = { true }, saved = { notifications++ }, question = question,
            sheetCopy = SheetCopy(files.root, copy.token), restoredSheet = "gone")
        restored.load()
        val firstSave = async { restored.leave(form) }
        try {
            withTimeout(10_000) { readingBack.await() }
            assertEquals(EditQuestion.Deleted, question.question)
            assertTrue(restored.state.busy) // The visible button is deliberately disabled in this state.
            question.bringBack()
            assertFalse(restored.leave(form)) // Calling the action too soon must not start a parallel write.
            assertNotNull(only("plants").text("deletedAt"))
            assertNull(only("plants").text("leftTo"))
        } finally {
            resume.complete(Unit)
        }
        assertFalse(firstSave.await())
        assertFalse(restored.state.busy)
        assertEquals(EditQuestion.Deleted, question.question)
        assertEquals(0, notifications)

        question.bringBack()
        assertTrue(restored.leave(form))
        val plant = only("plants")
        assertEquals(listOf("Fern", "GivenAway", "A neighbour", null),
            listOf("nickname", "status", "leftTo", "deletedAt").map { plant.text(it) })
        assertEquals(1, notifications)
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

    @Test
    fun editingWaitsForTheSourceAndItsPrivateCopy() = runBlocking {
        note()
        val waiting = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val delayed = object : RecordStore by store {
            override suspend fun find(key: RecordKey): RawRecord? {
                if (key.kind == "timeline") {
                    waiting.complete(Unit)
                    proceed.await()
                }
                return store.find(key)
            }
        }
        val copy = SheetCopy(files.root)
        val session = PlantPageSession(delayed, clock, TimeZone.UTC, "en", id(1), ActiveRecords(),
            isCurrent = { true }, saved = {}, sheetCopy = copy)
        val opening = launch { session.correcting(id(40)) }
        withTimeout(10_000) { waiting.await() }
        assertNull(session.state.correcting)
        proceed.complete(Unit)
        opening.join()
        assertEquals(id(40), session.state.correcting?.entry?.id)
        assertNotNull(copy.read(ActiveRecords(), id(1), id(40), setOf("timeline")))
    }

    @Test
    fun closingDuringARefreshClearsTheEntryAndItsPrivateCopy() = runBlocking {
        note()
        val waiting = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val delayed = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T {
                waiting.complete(Unit)
                proceed.await()
                return store.withPullLock(block)
            }
        }
        val copy = SheetCopy(files.root)
        val session = PlantPageSession(delayed, clock, TimeZone.UTC, "en", id(1), ActiveRecords(),
            isCurrent = { true }, saved = {}, sheetCopy = copy, restoredSheet = "correct:${id(40)}")
        val refresh = launch { session.load() }
        withTimeout(10_000) { waiting.await() }
        val close = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { session.correcting(null) }
        proceed.complete(Unit)
        refresh.join()
        close.join()
        assertNull(session.state.correcting)
        assertNull(copy.read(ActiveRecords(), id(1), id(40), setOf("timeline")))
    }

    @Test
    fun largeCorrectionsKeepTheExactSnapshotIfEitherFileIsLost() = runBlocking {
        val copy = SheetCopy(files.root)
        val original = "ø".repeat(300_000)
        val typed = original + "!"
        val before = copy.saveText("shown", original)!!
        val changes = copy.saveText("changes", typed)!!
        assertTrue((before.length + changes.length) * 2 < 1024)
        files.root.resolve("${copy.token}.changes").delete()
        files.root.resolve("${copy.token}.shown").writeText("wrong version")
        val reopened = SheetCopy(files.root, copy.token)
        assertEquals(typed, reopened.readText("changes", changes))
        assertEquals(original, reopened.readText("shown", before))
        reopened.saveText("changes", typed + "?")
        assertNull(reopened.readText("changes", changes))
        reopened.clear()
        assertTrue(files.root.listFiles()!!.isEmpty())
    }

    @Test
    fun aHelperCannotConfirmCareAfterSyncCorrectedItsCreator() = runBlocking {
        val owner = ActiveRecords(Login(id(97)), id(97), id(2), CollectionRole.Helper)
        fun log(by: String) = RawRecord.read(owner.space, "careLogs",
            """{"id":"${id(30)}","createdBy":"$by","deletedAt":"2026-12-11T12:00:00Z",$dates}""")
        store.saveLocal(listOf(
            RawRecord.read(owner.space, "plants", """{"id":"${id(1)}","nickname":"Fern",$dates}"""),
            RawRecord.read(owner.space, "careLogs", """{"id":"${id(30)}","plantId":"${id(1)}","kind":"Watered",
                "occurredOn":"${day(-2)}","createdBy":"${id(97)}",$dates}"""),
        ))
        val page = PlantPageSession(store, clock, TimeZone.UTC, "en", id(1), owner, isCurrent = { true },
            saved = { fail("Unexpected write") }, question = question)
        page.correcting(id(30))
        suspend fun save() = page.correctCare(id(30)) { CareForm.of(it).copy(notes = "Rain").entry(day(0)) }
        store.saveLocal(listOf(log(id(97))))
        assertFalse(save())
        assertEquals(EditQuestion.Deleted, question.question)
        question.bringBack()
        store.saveLocal(listOf(log(id(98))))
        assertFalse(save())
        assertEquals(SaveProblem.Refused, page.state.problem)
        assertEquals(log(id(98)).json, store.list(owner.space, "careLogs").single().json)
    }

    @Test
    fun aMeasurementDeletedJustBeforeItsNoteStillComesBackAfterRestart() = runBlocking {
        note()
        store.put("measurements", """{"id":"${id(41)}","entryId":"${id(40)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Height",
            "value":12,"measuredAt":"2026-12-10T12:00:00Z",$dates}""")
        val copy = SheetCopy(files.root)
        val session = page(copy)
        session.correcting(id(40))
        val at = TodayRecords.now + 1.minutes
        store.deletedElsewhere(mapOf("measurements" to id(41)), by = id(98), at = at)
        session.load()
        store.deletedElsewhere(mapOf("timeline" to id(40)), by = id(98), at = at)
        val restored = page(SheetCopy(files.root, copy.token), "correct:${id(40)}")
        suspend fun save() = restored.correctNote(id(40), was = NoteShown("New leaf")) { _, on -> "Two leaves" to on }
        assertFalse(save())
        assertEquals(EditQuestion.Deleted, question.question)
        question.bringBack()
        assertTrue(save())
        assertNoteIsBack()
        assertEquals("12", only("measurements").text("value"))
    }

    @Test
    fun openingADepartureDuringRefreshKeepsTheNewestPlant() = runBlocking {
        note()
        val waiting = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        var pause = false
        val delayed = object : RecordStore by store {
            override suspend fun find(key: RecordKey): RawRecord? {
                if (pause && key.kind == "plants") {
                    waiting.complete(Unit)
                    proceed.await()
                }
                return store.find(key)
            }
        }
        val copy = SheetCopy(files.root)
        val session = PlantPageSession(delayed, clock, TimeZone.UTC, "en", id(1), ActiveRecords(),
            isCurrent = { true }, saved = {}, sheetCopy = copy)
        session.load()
        store.put("plants", """{"id":"${id(1)}","nickname":"New name",$dates}""")
        pause = true
        val loading = launch { session.load() }
        withTimeout(10_000) { waiting.await() }
        val opening = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { session.leaving(true) }
        proceed.complete(Unit)
        loading.join()
        opening.join()
        assertEquals("New name", copy.read(ActiveRecords(), id(1), id(1), setOf("plants"))!!.row.data.text("nickname"))
    }

    @Test
    fun aFullDiskDoesNotPreventTheDepartureFromFollowingSync() = runBlocking {
        note()
        val session = page(SheetCopy(files.newFile()))
        session.leaving(true)
        store.put("plants", """{"id":"${id(1)}","nickname":"New name",$dates}""")
        session.load()
        assertEquals("New name", session.state.page!!.row.plant.nickname)
    }

    @Test
    fun aRenamedKindKeepsItsCurrentNameInARecoveredCorrection() = runBlocking {
        note()
        store.put("ownCareKinds", """{"id":"${id(60)}","name":"Showered",$dates}""")
        store.put("careLogs", """{"id":"${id(30)}","plantId":"${id(1)}","kind":"Rotated","occurredOn":"${day(-2)}",
            "ownKindId":"${id(60)}","ownKindName":"Misted",$dates}""")
        val copy = SheetCopy(files.root)
        page(copy).correcting(id(30))
        store.deletedElsewhere(mapOf("careLogs" to id(30)), by = id(98), at = TodayRecords.now + 1.minutes)
        val recovered = page(SheetCopy(files.root, copy.token), "correct:${id(30)}")
        assertEquals("Showered", (recovered.state.correcting!!.entry as app.stikling.core.plants.DiaryCare).currentName)
    }

    @Test
    fun fullDeletionKeepsNewerCareFields() = restoreCare(false)

    @Test
    fun fullDeletionAsksBeforeReplacingNewerCareNotes() = restoreCare(true)

    private fun restoreCare(conflict: Boolean) = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern",$dates}""")
        val log = """{"id":"${id(30)}","plantId":"${id(1)}","kind":"Watered","occurredOn":"${day(-2)}","notes":"Old",$dates}"""
        store.put("careLogs", log)
        val page = page()
        page.correcting(id(30))
        val newer = log.replace(day(-2).toString(), day(-1).toString()).replace("Old", if (conflict) "New" else "Old")
        store.put("careLogs", newer.dropLast(1) + ""","deletedAt":"2026-12-11T12:00:00Z"}""")
        suspend fun save() = page.correctCare(id(30), was = { CareForm.of(it).copy(notes = "Old").entry(day(0)) }) {
            CareForm.of(it).copy(notes = "Mine").entry(day(0))
        }
        assertFalse(save())
        assertEquals(EditQuestion.Deleted, question.question)
        question.bringBack()
        if (conflict) {
            assertFalse(save())
            assertTrue(question.question is EditQuestion.Newer)
            assertEquals("New", only("careLogs").text("notes"))
        } else {
            assertTrue(save())
            assertEquals(day(-1).toString(), only("careLogs").text("occurredOn"))
            assertEquals("Mine", only("careLogs").text("notes"))
        }
    }

    @Test
    fun fullDeletionKeepsTheNewerNoteDay() = runBlocking {
        note()
        val page = page()
        page.correcting(id(40))
        val newer = only("timeline").toString().replace("2026-12-10", "2026-12-09")
        store.put("timeline", newer.dropLast(1) + ""","deletedAt":"2026-12-11T12:00:00Z"}""")
        suspend fun save() = page.correctNote(id(40), was = NoteShown("New leaf")) { _, on -> "Two leaves" to on }
        assertFalse(save())
        question.bringBack()
        assertTrue(save())
        assertTrue(only("timeline").text("occurredAt")!!.startsWith("2026-12-09"))
    }

    private suspend fun note() {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern",$dates}""")
        store.put("timeline", """{"id":"${id(40)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Note","text":"New leaf",
            "occurredAt":"2026-12-10T12:00:00Z","createdBy":"${id(97)}","future":7,$dates}""")
    }

    private suspend fun assertNoteIsBack() {
        val note = only("timeline")
        assertEquals(listOf("Two leaves", id(1), "Plant", "Note", "7", id(98), null),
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
        assertEquals(listOf("Weak", id(1), "Fertilised", day(-2).toString(), "Mix", "7", id(98), null),
            listOf("notes", "plantId", "kind", "occurredOn", "feedName", "future", "createdBy", "deletedAt").map { log.text(it) })
    }
}
