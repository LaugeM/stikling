package app.stikling.careintervals

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.care.CareIntervalProblem
import app.stikling.core.care.CareIntervalReader
import app.stikling.core.care.CareKind
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.model.CareScope
import app.stikling.core.model.IntervalUnit
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.AwayUi
import app.stikling.today.BackUi
import app.stikling.today.CareGroupUi
import app.stikling.today.CareItemUi
import app.stikling.today.RowUi
import app.stikling.today.SectionUi
import app.stikling.today.TodayUi
import app.stikling.today.Thumb
import app.stikling.today.ThumbKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Clock
import kotlin.time.Instant

class CareIntervalControllerTest {
    private val space = MainSpaces.collection
    private val zone = UtcOffset(hours = 1).asTimeZone()
    private val fixedNow = Instant.parse("2026-12-18T07:15:42.1234567Z")
    private val clock = object : Clock {
        override fun now() = fixedNow
    }
    private val personId = "abcdef00-1234-4567-89ab-000000000007"
    private val otherPersonId = "abcdef00-1234-4567-89ab-000000000009"
    private val plant1 = "abcdef00-1234-4567-89ab-000000000001"
    private val plant2 = "abcdef00-1234-4567-89ab-000000000002"
    private val feedId = "abcdef00-1234-4567-89ab-000000000020"
    private val intervalId = "abcdef00-1234-4567-89ab-000000000060"
    private val ownWaterId = "abcdef00-1234-4567-89ab-000000000042"

    private fun JsonObject.hasValue(key: String) = this[key].let { it != null && it !is JsonNull }
    private val kotlinx.serialization.json.JsonElement?.string: String?
        get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun idSeq(start: Int = 100): () -> String {
        var next = start
        return { "abcdef00-1234-4567-89ab-${(next++).toString().padStart(12, '0')}" }
    }

    private fun signedIn(role: CollectionRole): ActiveRecords = ActiveRecords(
        login = Login(personId, "col-1"),
        personId = personId,
        collectionId = "col-1",
        role = role,
    )

    private suspend fun RecordStore.put(kind: String, json: String, target: RecordSpace = space) {
        saveLocal(listOf(RawRecord.read(target, kind, json)))
    }

    /** The interval as a form opens it now. */
    private suspend fun opened(store: RecordStore, from: RecordSpace = space): OpenedInterval {
        val data = CareIntervalReader(store, from, zone).load("en")
        return OpenedInterval(data.rawIntervals.getValue(intervalId), CareIntervalDraft.from(data.intervals.single(), data.places))
    }

    @Test
    fun theRestoredNewIntervalDoesNotRecreateEitherItsScheduleOrItsNewRoom() = runBlocking {
        val records = MemoryRecordStore()
        val ids = idSeq(300)
        fun controller() = CareIntervalController({ records }, ActiveRecords(), clock, zone, newId = ids)
        val draft = CareIntervalDraft(scope = CareScope.Room, roomText = "East / Window")
        val ticket = idSeq(500)()
        assertEquals(SaveIntervalResult.Saved, controller().save(null, draft, "en", opening = ticket))
        val places = records.list(space, "places")
        val first = records.list(space, "careIntervals").single()
        assertEquals(ticket, first.key.id)
        assertEquals(2, places.size)
        assertEquals(SaveIntervalResult.Saved, controller().save(null, draft, "en", opening = ticket))
        assertEquals(listOf(first), records.list(space, "careIntervals"))
        assertEquals(places, records.list(space, "places"))
    }

    @Test
    fun onlyWhatWouldBeSavedCountsAsAChange() {
        val draft = CareIntervalDraft(plantIds = listOf("a", "b"))
        val same = listOf(
            draft.copy(plantIds = listOf("b", "a")), draft.copy(fromMonth = 6), draft.copy(typingRoom = true, roomDraft = " "),
            draft.copy(confirmingDelete = true),
        )
        for (other in same) assertFalse(other.differsFrom(draft))
        val year = draft.copy(partOfYear = true)
        val changed = listOf(year, draft.copy(notes = "Half strength"), draft.copy(plantIds = listOf("a")), draft.copy(roomDraft = "Attic"))
        for (other in changed) assertTrue(other.differsFrom(draft))
        assertTrue(year.copy(toMonth = 9).differsFrom(year))
    }

    @Test
    fun createSavesEveryFieldInExactOrderAndCreatesANewRoomAndSpot() = runBlocking {
        val store = MemoryRecordStore()
        store.put("feeds", """{"id":"$feedId","name":"Aroid feed","products":[]}""")
        var syncQueued = 0
        val controller = CareIntervalController(
            openStore = { store },
            active = ActiveRecords(),
            clock = clock,
            zone = zone,
            saved = { syncQueued++ },
            newId = idSeq(100),
        )
        val draft = CareIntervalDraft(
            kind = CareKind.Fertilised,
            feedId = feedId,
            everyText = "3",
            unit = IntervalUnit.Weeks,
            partOfYear = true,
            fromMonth = 4,
            toMonth = 10,
            scope = CareScope.Room,
            roomText = "Living room / Shelf",
            notes = "  Half strength  ",
        )

        val result = controller.save(opened = null, draft = draft, language = "en")

        assertEquals(SaveIntervalResult.Saved, result)
        assertTrue(syncQueued >= 1)
        val places = store.list(space, RecordKinds.places.name)
        assertEquals(2, places.size)
        val spot = places.single { it.data["roomId"].string != null }
        val saved = store.list(space, RecordKinds.careIntervals.name).single()
        val data = saved.data
        assertEquals(
            listOf(
                "kind", "ownKindId", "feedId", "every", "unit", "fromMonth", "toMonth",
                "scope", "onlySemiHydro", "placeId", "tag", "plantIds", "startsOn", "notes",
                "id", "createdAt", "updatedAt", "deletedAt",
            ),
            data.keys.toList(),
        )
        assertEquals("Fertilised", data["kind"].string)
        assertEquals(feedId, data["feedId"].string)
        assertEquals(3, data["every"]?.jsonPrimitive?.int)
        assertEquals("Weeks", data["unit"].string)
        assertEquals(4, data["fromMonth"]?.jsonPrimitive?.int)
        assertEquals(10, data["toMonth"]?.jsonPrimitive?.int)
        assertEquals("Room", data["scope"].string)
        assertFalse(data["onlySemiHydro"]!!.jsonPrimitive.boolean)
        assertEquals(spot.key.id, data["placeId"].string)
        assertNull(data["tag"].string)
        assertEquals(emptyList<String>(), data["plantIds"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("2026-12-18", data["startsOn"].string)
        assertEquals("Half strength", data["notes"].string)
    }

    @Test
    fun editUpdatesFieldsWhileKeepingStartsOnAndUnknownFields() = runBlocking {
        val store = MemoryRecordStore()
        store.put(
            "careIntervals",
            """{"id":"$intervalId","kind":"Fertilised","feedId":"$feedId","every":2,"unit":"Weeks",""" +
                """"scope":"Everywhere","onlySemiHydro":false,"plantIds":[],"startsOn":"2026-06-01",""" +
                """"notes":"Old","createdAt":"2026-06-01T10:00:00Z","updatedAt":"2026-06-01T10:00:00Z",""" +
                """"futureInfo":{"nested":[1,2]}}""",
        )
        val controller = CareIntervalController(openStore = { store }, active = ActiveRecords(), clock = clock, zone = zone)
        val draft = CareIntervalDraft(
            kind = CareKind.Pruned,
            feedId = feedId,
            everyText = "1",
            unit = IntervalUnit.Months,
            scope = CareScope.Tag,
            tag = "  For   swap ",
            notes = "  Trim back  ",
        )

        val result = controller.save(opened = opened(store), draft = draft, language = "en")

        assertEquals(SaveIntervalResult.Saved, result)
        val updated = store.find(RecordKey(space, RecordKinds.careIntervals.name, intervalId))!!
        assertEquals("Pruned", updated.data["kind"].string)
        assertNull(updated.data["feedId"].string)
        assertEquals(1, updated.data["every"]?.jsonPrimitive?.int)
        assertEquals("Months", updated.data["unit"].string)
        assertEquals("Tag", updated.data["scope"].string)
        assertEquals("For swap", updated.data["tag"].string)
        assertEquals("Trim back", updated.data["notes"].string)
        assertEquals("2026-06-01", updated.data["startsOn"].string)
        assertEquals("""{"nested":[1,2]}""", updated.data["futureInfo"].toString())
    }

    @Test
    fun deleteSoftDeletesAndKeepsUnknownFieldsEvenWhenTurnedOffByWateringKind() = runBlocking {
        val store = MemoryRecordStore()
        store.put("ownCareKinds", """{"id":"$ownWaterId","name":"Bottom water","countsAs":"Watered"}""")
        store.put(
            "careIntervals",
            """{"id":"$intervalId","kind":"Rotated","ownKindId":"$ownWaterId","every":1,"unit":"Weeks",""" +
                """"scope":"Everywhere","startsOn":"2026-06-01","createdAt":"2026-06-01T10:00:00Z",""" +
                """"updatedAt":"2026-06-01T10:00:00Z","futureInfo":{"keep":true}}""",
        )
        val controller = CareIntervalController(openStore = { store }, active = ActiveRecords(), clock = clock, zone = zone)

        // Editing an off interval is refused, deleting it succeeds.
        assertEquals(SaveIntervalResult.Failed, controller.save(opened(store), CareIntervalDraft(), "en"))
        assertEquals(DeleteIntervalResult.Deleted, controller.delete(intervalId))
        val deleted = store.find(RecordKey(space, RecordKinds.careIntervals.name, intervalId))!!
        assertTrue(deleted.data.hasValue("deletedAt"))
        assertEquals(deleted.data["updatedAt"], deleted.data["deletedAt"])
        assertEquals("""{"keep":true}""", deleted.data["futureInfo"].toString())
    }

    @Test
    fun validationFailureCreatesNoOrphanRoom() = runBlocking {
        val store = MemoryRecordStore()
        val controller = CareIntervalController(openStore = { store }, active = ActiveRecords(), clock = clock, zone = zone)
        val bad = CareIntervalDraft(
            everyText = "0",
            scope = CareScope.Room,
            roomText = "Sunroom",
        )

        val result = controller.save(null, bad, "en")

        assertEquals(SaveIntervalResult.Invalid(listOf(CareIntervalProblem.EveryAtLeastOne)), result)
        assertTrue(store.list(space, RecordKinds.places.name).isEmpty())
        assertTrue(store.list(space, RecordKinds.careIntervals.name).isEmpty())
    }

    @Test
    fun helpersAndViewersCannotCreateEditOrDeleteIntervals() = runBlocking {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val active = signedIn(role)
            val store = MemoryRecordStore()
            store.put(
                "careIntervals",
                """{"id":"$intervalId","kind":"Fertilised","every":2,"unit":"Weeks","scope":"Everywhere","startsOn":"2026-06-01"}""",
                target = active.space,
            )
            var savedCalls = 0
            val controller = CareIntervalController(
                openStore = { store }, active = active, clock = clock, zone = zone, saved = { savedCalls++ },
            )
            assertEquals(SaveIntervalResult.Failed, controller.save(null, CareIntervalDraft(), "en"))
            assertEquals(SaveIntervalResult.Failed, controller.save(opened(store, active.space), CareIntervalDraft(everyText = "3"), "en"))
            assertEquals(DeleteIntervalResult.Failed, controller.delete(intervalId))
            assertEquals(0, savedCalls)
            assertEquals(1, store.list(active.space, RecordKinds.careIntervals.name).size)
            assertFalse(store.find(RecordKey(active.space, RecordKinds.careIntervals.name, intervalId))!!.data.hasValue("deletedAt"))
        }
    }

    @Test
    fun doubleTapOnSaveWritesOnlyOnce() = runBlocking {
        val backing = MemoryRecordStore()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val store = BlockingRecordStore(backing, entered, release)
        val controller = CareIntervalController(
            openStore = { store }, active = ActiveRecords(), clock = clock, zone = zone, newId = idSeq(100),
        )

        val first = async { controller.save(null, CareIntervalDraft(), "en") }
        entered.await()
        val second = controller.save(null, CareIntervalDraft(), "en")
        assertEquals(SaveIntervalResult.Busy, second)

        release.complete(Unit)
        assertEquals(SaveIntervalResult.Saved, first.await())
        assertEquals(1, backing.list(space, RecordKinds.careIntervals.name).size)
    }

    @Test
    fun collectionSwitchMidSavePreventsWriting() = runBlocking {
        val backing = MemoryRecordStore()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var current = true
        var savedCalls = 0
        val store = BlockingRecordStore(backing, entered, release)
        val controller = CareIntervalController(
            openStore = { store },
            active = ActiveRecords(),
            clock = clock,
            zone = zone,
            isCurrent = { current },
            saved = { savedCalls++ },
        )

        val job = async { controller.save(null, CareIntervalDraft(), "en") }
        entered.await()
        current = false
        release.complete(Unit)

        assertEquals(SaveIntervalResult.Failed, job.await())
        assertEquals(0, savedCalls)
        assertTrue(backing.list(space, RecordKinds.careIntervals.name).isEmpty())
    }

    @Test
    fun unreadableRecordOrDatabaseErrorRefusesToSaveFromHalfTheRecords() = runBlocking {
        val corrupt = MemoryRecordStore()
        corrupt.put("plants", """{"id":"$plant1","medium":"NotAMedium"}""")
        val corruptController = CareIntervalController(openStore = { corrupt }, active = ActiveRecords(), clock = clock, zone = zone)
        assertEquals(SaveIntervalResult.Failed, corruptController.save(null, CareIntervalDraft(), "en"))
        assertTrue(corrupt.list(space, RecordKinds.careIntervals.name).isEmpty())

        val failingController = CareIntervalController(
            openStore = { throw IllegalStateException("database offline") },
            active = ActiveRecords(),
            clock = clock,
            zone = zone,
        )
        assertEquals(SaveIntervalResult.Failed, failingController.save(null, CareIntervalDraft(), "en"))
    }

    @Test
    fun todayCareSessionLogsAndUndoesForEditorAndHelperAndRefusesViewer() = runBlocking {
        val item1 = CareItemUi(intervalId, plant1, "Fern", null, RowUi(plant1, "Fern", thumb = Thumb(ThumbKind.Plant), description = "Fern"))
        val item2 = CareItemUi(intervalId, plant2, "Fig", null, RowUi(plant2, "Fig", thumb = Thumb(ThumbKind.Plant), description = "Fig"))
        val group = CareGroupUi(
            key = "Repotted:null:null",
            rows = listOf(item1.row, item2.row),
            label = "Repot",
            every = "every 2 weeks",
            kind = CareKind.Repotted,
            items = listOf(item1, item2),
        )

        // Editor: writes careLogs AND timeline entries, and undo deletes careLogs.
        val editorActive = signedIn(CollectionRole.Editor)
        val editorStore = MemoryRecordStore()
        editorStore.put("plants", """{"id":"$plant1","nickname":"Fern"}""", editorActive.space)
        editorStore.put("plants", """{"id":"$plant2","nickname":"Fig"}""", editorActive.space)
        val editorSession = TodayCareSession({ editorStore }, clock, zone, newId = idSeq(200))
        var state = TodayCareState()
        assertTrue(editorSession.log(editorActive, group, listOf(item1, item2), all = true, isCurrent = { true }, saved = {}) { state = it })
        assertEquals(2, editorStore.list(editorActive.space, RecordKinds.careLogs.name).size)
        assertEquals(2, editorStore.list(editorActive.space, RecordKinds.timeline.name).size)
        val action = state.done.getValue(intervalId to plant1)
        assertEquals(2, action.entryIds.size)
        assertTrue(editorSession.undo(editorActive, action, isCurrent = { true }, saved = {}) { state = it })
        assertTrue(editorStore.list(editorActive.space, RecordKinds.careLogs.name).all { it.data.hasValue("deletedAt") })
        assertTrue(state.done.isEmpty())

        // Helper: writes careLogs without timeline, can undo own, cannot undo another person's.
        val helperActive = signedIn(CollectionRole.Helper)
        val helperStore = MemoryRecordStore()
        helperStore.put("plants", """{"id":"$plant1","nickname":"Fern"}""", helperActive.space)
        val helperSession = TodayCareSession({ helperStore }, clock, zone, newId = idSeq(300))
        assertTrue(helperSession.log(helperActive, group, listOf(item1), all = false, isCurrent = { true }, saved = {}) { state = it })
        assertEquals(1, helperStore.list(helperActive.space, RecordKinds.careLogs.name).size)
        assertEquals(0, helperStore.list(helperActive.space, RecordKinds.timeline.name).size)
        val helperAction = state.done.getValue(intervalId to plant1)
        assertTrue(helperSession.undo(helperActive, helperAction, isCurrent = { true }, saved = {}) { state = it })

        // Helper cannot undo someone else's care entry.
        val foreignId = "abcdef00-1234-4567-89ab-000000000999"
        helperStore.put(
            "careLogs",
            """{"id":"$foreignId","plantId":"$plant1","kind":"Repotted","occurredOn":"2026-12-18","createdBy":"$otherPersonId"}""",
            helperActive.space,
        )
        val foreignAction = helperAction.copy(entryIds = listOf(foreignId))
        assertFalse(helperSession.undo(helperActive, foreignAction, isCurrent = { true }, saved = {}) { state = it })
        assertEquals(TodayCareError.UndoFailed, state.error)

        // Viewer: refused on log and undo.
        val viewerActive = signedIn(CollectionRole.Viewer)
        val viewerStore = MemoryRecordStore()
        val viewerSession = TodayCareSession({ viewerStore }, clock, zone)
        assertFalse(viewerSession.log(viewerActive, group, listOf(item1), all = false, isCurrent = { true }, saved = {}) { state = it })
        assertEquals(TodayCareError.LogFailed, state.error)
        assertTrue(viewerStore.list(viewerActive.space, RecordKinds.careLogs.name).isEmpty())
    }

    @Test
    fun todayCareSessionGuardsDoubleTapAndCollectionSwitch() = runBlocking {
        val item = CareItemUi(intervalId, plant1, "Fern", null, RowUi(plant1, "Fern", thumb = Thumb(ThumbKind.Plant), description = "Fern"))
        val group = CareGroupUi(
            key = "Fertilised:null:null",
            rows = listOf(item.row),
            label = "Fertilise",
            every = "every 2 weeks",
            kind = CareKind.Fertilised,
            items = listOf(item),
        )

        // Double tap: second call is ignored and only one care log is written.
        val backing1 = MemoryRecordStore()
        val entered1 = CompletableDeferred<Unit>()
        val release1 = CompletableDeferred<Unit>()
        val session1 = TodayCareSession({ BlockingRecordStore(backing1, entered1, release1) }, clock, zone, newId = idSeq(400))
        val first = async { session1.log(ActiveRecords(), group, listOf(item), false, isCurrent = { true }, saved = {}) {} }
        entered1.await()
        assertFalse(session1.log(ActiveRecords(), group, listOf(item), false, isCurrent = { true }, saved = {}) {})
        release1.complete(Unit)
        assertTrue(first.await())
        assertEquals(1, backing1.list(space, RecordKinds.careLogs.name).size)

        // Collection switch mid-write: nothing is written.
        val backing2 = MemoryRecordStore()
        val entered2 = CompletableDeferred<Unit>()
        val release2 = CompletableDeferred<Unit>()
        var current = true
        var savedCalls = 0
        val session2 = TodayCareSession({ BlockingRecordStore(backing2, entered2, release2) }, clock, zone, newId = idSeq(500))
        val job = async { session2.log(ActiveRecords(), group, listOf(item), false, isCurrent = { current }, saved = { savedCalls++ }) {} }
        entered2.await()
        current = false
        release2.complete(Unit)
        assertFalse(job.await())
        assertEquals(0, savedCalls)
        assertTrue(backing2.list(space, RecordKinds.careLogs.name).isEmpty())
    }

    private fun careGroup(kind: CareKind, plant: String, name: String): CareGroupUi {
        val item = CareItemUi(intervalId + kind.name, plant, name, null, RowUi(plant, name, thumb = Thumb(ThumbKind.Plant), description = name))
        return CareGroupUi(key = "$kind:null:null", rows = listOf(item.row), label = kind.name, kind = kind, items = listOf(item))
    }

    private fun today(vararg care: CareGroupUi, others: List<SectionUi> = emptyList()) = TodayUi.Ready(
        date = "", counts = "", upcoming = null, away = null, back = null, worthALook = null,
        todo = if (care.isEmpty()) others else listOf(SectionUi("care", "Care", care = care.toList())) + others,
    )

    @Test
    fun undoingAGroupSavesEveryDeletionTogetherOrLeavesTheWholeGroupDone() = runBlocking {
        val backing = MemoryRecordStore()
        backing.put("plants", """{"id":"$plant1","nickname":"Fern"}""")
        backing.put("plants", """{"id":"$plant2","nickname":"Fig"}""")
        var full = false
        var notifications = 0
        val batches = mutableListOf<List<String>>()
        val store = object : RecordStore by backing {
            override suspend fun saveLocal(records: List<RawRecord>) {
                batches.add(records.map { it.key.kind }.sorted())
                if (full) error("Disk full")
                backing.saveLocal(records)
            }
        }
        val session = TodayCareSession({ store }, clock, zone, newId = idSeq())
        val first = careGroup(CareKind.Pruned, plant1, "Fern")
        val items = first.items + careGroup(CareKind.Pruned, plant2, "Fig").items
        val group = first.copy(items = items, rows = items.map { it.row })
        val active = ActiveRecords()
        assertTrue(session.log(active, group, items, true, { true }, { notifications++ }) {})
        assertEquals(listOf("careLogs", "careLogs", "timeline", "timeline"), batches.single())
        val action = session.snapshot().done.values.first()
        val before = backing.list(space, "careLogs")
        assertEquals(2, before.size)

        full = true
        assertFalse(session.undo(active, action, { true }, { notifications++ }) {})
        assertEquals(listOf("careLogs", "careLogs"), batches[1])
        assertEquals(before, backing.list(space, "careLogs"))
        assertEquals(2, session.snapshot().done.size)
        assertEquals(1, notifications)

        full = false
        assertTrue(session.undo(active, action, { true }, { notifications++ }) {})
        assertEquals(3, batches.size)
        assertEquals(batches[1], batches[2])
        assertTrue(backing.list(space, "careLogs").all { it.data.hasValue("deletedAt") })
        assertTrue(session.snapshot().done.isEmpty())
        assertEquals(2, notifications)
    }

    @Test
    fun aReloadKeepsACardThatIsDoneWithWhereItStood() = runBlocking {
        val store = MemoryRecordStore()
        store.put("plants", """{"id":"$plant1","nickname":"Fern"}""")
        store.put("plants", """{"id":"$plant2","nickname":"Fig"}""")
        val session = TodayCareSession({ store }, clock, zone, newId = idSeq(600))
        val prune = careGroup(CareKind.Pruned, plant1, "Fern")
        val rotate = careGroup(CareKind.Rotated, plant2, "Fig")
        session.resetIfChanged(ActiveRecords(), LocalDate(2026, 12, 18))
        session.mergeInto(today(prune, rotate), "Care", "Coming up")

        var noted = false
        assertTrue(
            session.log(ActiveRecords(), prune, prune.items, all = true, isCurrent = { true }, saved = {
                // The reload that saving starts must already see the card as done
                noted = session.snapshot().done.isNotEmpty()
            }) {},
        )
        assertTrue(noted)

        val merged = session.mergeInto(today(rotate), "Care", "Coming up")
        assertEquals(listOf(prune.key, rotate.key), merged.todo.single().care.map { it.key })
        assertEquals(listOf(plant1), merged.todo.single().care.first().items.map { it.plantId })

        // With nothing else due for care the section comes back before what follows it
        session.log(ActiveRecords(), rotate, rotate.items, all = true, isCurrent = { true }, saved = {}) {}
        val empty = session.mergeInto(today(others = listOf(SectionUi("changeWater", "Change water"))), "Care", "Coming up")
        assertEquals(listOf("care", "changeWater"), empty.todo.map { it.key })
        assertEquals(listOf(prune.key, rotate.key), empty.todo.first().care.map { it.key })
    }

    @Test
    fun aDoneCardDueAgainSoonIsNotAlsoUnderComingUp() = runBlocking {
        val store = MemoryRecordStore()
        store.put("plants", """{"id":"$plant1","nickname":"Fern"}""")
        store.put("plants", """{"id":"$plant2","nickname":"Fig"}""")
        val session = TodayCareSession({ store }, clock, zone, newId = idSeq(800))
        val prune = careGroup(CareKind.Pruned, plant1, "Fern")
        session.resetIfChanged(ActiveRecords(), LocalDate(2026, 12, 18))
        session.log(ActiveRecords(), prune, prune.items, all = true, isCurrent = { true }, saved = {}) {}

        // Every other day: the reload has the same plant under Coming up
        val again = prune.copy(coming = true)
        val other = careGroup(CareKind.Pruned, plant2, "Fig").items
        val both = again.copy(rows = (again.items + other).map { it.row }, items = again.items + other)
        fun reload(coming: CareGroupUi) = today(others = listOf(
            SectionUi("care", "Care", comingHeading = "Coming up", careComing = listOf(coming)),
        ))
        val alone = session.mergeInto(reload(again), "Care", "Coming up").todo.single()
        assertEquals(listOf(plant1), alone.care.single().items.map { it.plantId })
        assertTrue(alone.careComing.isEmpty())
        assertNull(alone.comingHeading)

        val shared = session.mergeInto(reload(both), "Care", "Coming up").todo.single()
        assertEquals(listOf(plant2), shared.careComing.single().items.map { it.plantId })
        assertEquals("Coming up", shared.comingHeading)
    }

    @Test
    fun aDoneCardDoesNotComeBackWhileAwayOrOnTheDayBack() = runBlocking {
        val store = MemoryRecordStore()
        store.put("plants", """{"id":"$plant1","nickname":"Fern"}""")
        val session = TodayCareSession({ store }, clock, zone, newId = idSeq(900))
        val prune = careGroup(CareKind.Pruned, plant1, "Fern")
        session.resetIfChanged(ActiveRecords(), LocalDate(2026, 12, 18))
        session.log(ActiveRecords(), prune, prune.items, all = true, isCurrent = { true }, saved = {}) {}

        val away = today().copy(away = AwayUi("Away", "1 day to go", "18 Dec", "Back 20 Dec", 0.5f, emptyList(), "", ""))
        assertEquals(away, session.mergeInto(away, "Care", "Coming up"))
        val back = today().copy(back = BackUi("Welcome back", "A week", emptyList()))
        assertEquals(back, session.mergeInto(back, "Care", "Coming up"))
    }

    @Test
    fun aTickMadeWhileTheLogIsReadKeepsItsDoneRow() = runBlocking {
        val store = MemoryRecordStore()
        store.put("plants", """{"id":"$plant1","nickname":"Fern"}""")
        val session = TodayCareSession({ store }, clock, zone, newId = idSeq(950))
        val prune = careGroup(CareKind.Pruned, plant1, "Fern")
        session.resetIfChanged(ActiveRecords(), LocalDate(2026, 12, 18))

        // With nothing ticked there is nothing to look up
        session.pruneDeleted { error("Read the log") }

        val feed = careGroup(CareKind.Fertilised, plant1, "Fern")
        session.log(ActiveRecords(), feed, feed.items, all = false, isCurrent = { true }, saved = {}) {}
        session.pruneDeleted { ids ->
            // What a reload read just before the tick
            session.log(ActiveRecords(), prune, prune.items, all = false, isCurrent = { true }, saved = {}) {}
            ids
        }
        assertEquals(2, session.snapshot().done.size)

        // The next read has the entries, and one without them means the ticks were taken back elsewhere
        session.pruneDeleted { emptySet() }
        assertTrue(session.snapshot().done.isEmpty())
    }

    @Test
    fun aDoneCardDoesNotComeBackOnAnEasyDay() = runBlocking {
        val store = MemoryRecordStore()
        store.put("plants", """{"id":"$plant1","nickname":"Fern"}""")
        val session = TodayCareSession({ store }, clock, zone, newId = idSeq(970))
        val prune = careGroup(CareKind.Pruned, plant1, "Fern")
        session.resetIfChanged(ActiveRecords(), LocalDate(2026, 12, 18))
        session.log(ActiveRecords(), prune, prune.items, all = true, isCurrent = { true }, saved = {}) {}

        val easy = today().copy(easyEnd = "The rest can wait.")
        assertEquals(easy, session.mergeInto(easy, "Care", "Coming up"))
    }

    @Test
    fun aSecondTapOnADoneRowLogsNothingMore() = runBlocking {
        val store = MemoryRecordStore()
        store.put("plants", """{"id":"$plant1","nickname":"Fern"}""")
        val session = TodayCareSession({ store }, clock, zone, newId = idSeq(700))
        val group = careGroup(CareKind.Pruned, plant1, "Fern")

        assertTrue(session.log(ActiveRecords(), group, group.items, false, isCurrent = { true }, saved = {}) {})
        assertFalse(session.log(ActiveRecords(), group, group.items, false, isCurrent = { true }, saved = {}) {})

        assertEquals(1, store.list(space, RecordKinds.careLogs.name).size)
        assertNull(session.snapshot().error)
    }

    @Test
    fun undoFetchesOnlyTheLoggedEntryIdsWithoutScanningAllCareLogs() = runBlocking {
        val backing = MemoryRecordStore()
        backing.put("plants", """{"id":"$plant1","nickname":"Fern"}""")
        for (i in 1..20) {
            backing.put(
                "careLogs",
                """{"id":"abcdef00-1234-4567-89ab-${(1000 + i).toString().padStart(12, '0')}","plantId":"$plant1","kind":"Watered","occurredOn":"2026-12-01"}""",
            )
        }
        var listedCareLogs = 0
        val foundIds = mutableListOf<String>()
        val spy = object : RecordStore by backing {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                if (kind == RecordKinds.careLogs.name) listedCareLogs++
                return backing.list(space, kind)
            }

            override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>): List<RawRecord> {
                if (kind == RecordKinds.careLogs.name) foundIds += ids
                return backing.findMany(space, kind, ids)
            }
        }
        val session = TodayCareSession({ spy }, clock, zone, newId = idSeq(750))
        val group = careGroup(CareKind.Pruned, plant1, "Fern")
        var state = TodayCareState()
        assertTrue(session.log(ActiveRecords(), group, group.items, all = false, isCurrent = { true }, saved = {}) { state = it })

        listedCareLogs = 0
        foundIds.clear()
        val action = state.done.values.single()
        assertTrue(session.undo(ActiveRecords(), action, isCurrent = { true }, saved = {}) { state = it })
        assertEquals(0, listedCareLogs)
        assertEquals(action.entryIds, foundIds)
        assertTrue(backing.find(RecordKey(space, RecordKinds.careLogs.name, action.entryIds.single()))!!.data.hasValue("deletedAt"))
    }

    /** Blocks inside withPullLock so tests can deterministically trigger a double tap or collection switch. */
    private class BlockingRecordStore(
        private val delegate: RecordStore,
        private val entered: CompletableDeferred<Unit>,
        private val release: CompletableDeferred<Unit>,
    ) : RecordStore by delegate {
        override suspend fun <T> withPullLock(block: suspend () -> T): T = delegate.withPullLock {
            entered.complete(Unit)
            release.await()
            block()
        }

        override suspend fun saveLocal(records: List<RawRecord>) = delegate.saveLocal(records)
        override suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord? = delegate.edit(key, edits)
    }

    private val stored = """{"id":"$intervalId","kind":"Pruned","every":2,"unit":"Weeks","scope":"Everywhere","notes":"Old",""" +
        """"startsOn":"2026-06-01","createdAt":"2026-06-01T10:00:00Z","updatedAt":"2026-06-01T10:00:00Z","future":1}"""

    private suspend fun MemoryRecordStore.interval() = find(RecordKey(space, "careIntervals", intervalId))!!.data

    /** What another device saved the day after. */
    private suspend fun MemoryRecordStore.elsewhere(vararg changes: Pair<String, String>) = put("careIntervals",
        changes.fold(stored.replace("\"updatedAt\":\"2026-06-01", "\"updatedAt\":\"2026-06-02")) { json, (from, to) -> json.replace(from, to) })

    private fun controller(store: RecordStore) =
        CareIntervalController(openStore = { store }, active = ActiveRecords(), clock = clock, zone = zone, newId = idSeq(100))

    @Test
    fun aNewerNoteFromAnotherDeviceIsKeptWhenOnlyTheIntervalWasChanged() = runBlocking {
        val store = MemoryRecordStore()
        store.put("careIntervals", stored)
        val opened = opened(store)
        store.elsewhere("\"Old\"" to "\"From elsewhere\"")

        assertEquals(SaveIntervalResult.Saved, controller(store).save(opened, opened.draft.copy(everyText = "3"), "en"))

        val after = store.interval()
        assertEquals(3, after["every"]?.jsonPrimitive?.int)
        assertEquals("From elsewhere", after["notes"].string)
        assertEquals(1, after["future"]?.jsonPrimitive?.int)
    }

    @Test
    fun aNoteChangedInBothPlacesIsAskedAboutAndTheAnswerIsSaved() = runBlocking {
        for (choice in EditChoice.entries) {
            val store = MemoryRecordStore()
            store.put("careIntervals", stored)
            val opened = opened(store)
            store.elsewhere("\"Old\"" to "\"From elsewhere\"")
            val before = store.interval()
            val draft = opened.draft.copy(notes = "Typed here", everyText = "3")

            val asked = controller(store).save(opened, draft, "en") as SaveIntervalResult.Asked
            assertEquals(before, store.interval())

            val conflict = (asked.question as EditQuestion.Newer).conflicts.single()
            assertEquals(listOf("notes"), conflict.fields)
            assertEquals(SaveIntervalResult.Saved, controller(store).save(opened, draft, "en", EditAnswers().pick(conflict, choice)))
            assertEquals(if (choice == EditChoice.Mine) "Typed here" else "From elsewhere", store.interval()["notes"].string)
            assertEquals(3, store.interval()["every"]?.jsonPrimitive?.int)
        }
    }

    @Test
    fun oneDeletedWhileItsFormWasOpenOnlyComesBackWhenAskedFor() = runBlocking {
        val store = MemoryRecordStore()
        store.put("careIntervals", stored)
        val opened = opened(store)
        // Sync leaves only this of a deleted record
        store.put("careIntervals", """{"id":"$intervalId","createdAt":"2026-06-01T10:00:00Z","updatedAt":"2026-06-02T10:00:00Z","deletedAt":"2026-06-02T10:00:00Z"}""")
        val draft = opened.draft.copy(everyText = "3")

        assertEquals(SaveIntervalResult.Asked(EditQuestion.Deleted), controller(store).save(opened, draft, "en"))
        assertTrue(store.interval().hasValue("deletedAt"))

        assertEquals(SaveIntervalResult.Saved, controller(store).save(opened, draft, "en", EditAnswers(bringBack = true)))
        val after = store.interval()
        assertFalse(after.hasValue("deletedAt"))
        assertEquals("Pruned", after["kind"].string)
        assertEquals("Old", after["notes"].string)
        assertEquals("2026-06-01", after["startsOn"].string)
        assertEquals(3, after["every"]?.jsonPrimitive?.int)
        assertEquals(1, after["future"]?.jsonPrimitive?.int)
    }

    @Test
    fun aNewRoomIsOnlyMadeWhenItIsTheOneChosen() = runBlocking {
        for (choice in EditChoice.entries) {
            val store = MemoryRecordStore()
            store.put("careIntervals", stored)
            val opened = opened(store)
            store.elsewhere("\"Everywhere\"" to "\"Tag\",\"tag\":\"Shade\"")
            val draft = opened.draft.setScope(CareScope.Room, false).copy(roomText = "Sunroom / Shelf")
            val controller = controller(store)

            val asked = controller.save(opened, draft, "en") as SaveIntervalResult.Asked
            val conflict = (asked.question as EditQuestion.Newer).conflicts.single()
            assertTrue(store.list(space, "places").isEmpty())

            // The room gets another id each time, which must not make the answer old
            assertEquals(SaveIntervalResult.Saved, controller.save(opened, draft, "en", EditAnswers().pick(conflict, choice)))
            val places = store.list(space, "places")
            assertEquals(if (choice == EditChoice.Mine) 2 else 0, places.size)
            assertEquals(if (choice == EditChoice.Mine) "Room" else "Tag", store.interval()["scope"].string)
            assertEquals(places.lastOrNull()?.key?.id, store.interval()["placeId"].string)
        }
    }

    @Test
    fun aRoomRenamedWhileTheFormWasOpenIsStillTheSameRoom() = runBlocking {
        val room = "abcdef00-1234-4567-89ab-000000000070"
        val store = MemoryRecordStore()
        store.put("places", """{"id":"$room","name":"Living room"}""")
        store.put("careIntervals", stored.replace("\"Everywhere\"", "\"Room\",\"placeId\":\"$room\""))
        val opened = opened(store)
        store.put("places", """{"id":"$room","name":"Lounge"}""")

        assertEquals(SaveIntervalResult.Saved, controller(store).save(opened, opened.draft.copy(everyText = "3"), "en"))
        assertEquals(room, store.interval()["placeId"].string)
        assertEquals(1, store.list(space, "places").size)
    }

    private val inRoom = stored.replace("\"Everywhere\"", "\"Room\",\"placeId\":\"abcdef00-1234-4567-89ab-000000000070\"")
    private suspend fun RecordStore.room(more: String = "") = put("places", """{"id":"abcdef00-1234-4567-89ab-000000000070","name":"Living room"$more}""")

    @Test
    fun aRoomDeletedElsewhereIsNotMadeAgain() = runBlocking {
        val store = MemoryRecordStore()
        store.room()
        store.put("careIntervals", inRoom)
        val opened = opened(store)
        store.room(""","deletedAt":"2026-06-02T10:00:00Z"""")
        val before = store.interval()

        val result = controller(store).save(opened, opened.draft.copy(everyText = "3"), "en")

        assertEquals(1, store.list(space, "places").size)
        assertTrue("$result", result is SaveIntervalResult.Invalid)
        assertEquals(before, store.interval())
    }

    @Test
    fun theNameOfADeletedRoomCanBeTypedAgainForANewOne() = runBlocking {
        val store = MemoryRecordStore()
        store.room()
        store.put("careIntervals", inRoom)
        val opened = opened(store)
        store.room(""","deletedAt":"2026-06-02T10:00:00Z"""")

        val draft = opened.draft.withoutRoom().copy(roomText = "Living room")
        assertEquals(SaveIntervalResult.Saved, controller(store).save(opened, draft, "en"))

        val made = store.list(space, "places").single { it.data["deletedAt"].string == null }
        assertEquals("Living room" to made.key.id, made.data["name"].string to store.interval()["placeId"].string)
    }

    @Test
    fun aRoomDeletedElsewhereIsNoTroubleWhenTheIntervalWasMovedThereToo() = runBlocking {
        val store = MemoryRecordStore()
        store.room()
        store.put("careIntervals", inRoom)
        val opened = opened(store)
        store.room(""","deletedAt":"2026-06-02T10:00:00Z"""")
        store.elsewhere()

        assertEquals(SaveIntervalResult.Saved, controller(store).save(opened, opened.draft.copy(everyText = "3"), "en"))

        assertEquals("Everywhere", store.interval()["scope"].string)
        assertEquals(1, store.list(space, "places").size)
    }

    /** The interval was moved to a room elsewhere, and that room was deleted, while the form showed all plants. */
    private suspend fun movedToARoomThatIsGone(): Triple<MemoryRecordStore, OpenedInterval, CareIntervalDraft> {
        val store = MemoryRecordStore()
        store.put("careIntervals", stored)
        val opened = opened(store)
        store.room(""","deletedAt":"2026-06-02T10:00:00Z"""")
        store.put("careIntervals", inRoom)
        val draft = opened.draft.copy(everyText = "3")
        assertEquals(SaveIntervalResult.Invalid(listOf(CareIntervalProblem.PickRoom)), controller(store).save(opened, draft, "en"))
        val asked = draft.withoutRoom()
        // The form has to show the room it asks for
        assertEquals(CareScope.Room to null, asked.scope to asked.roomText)
        return Triple(store, opened, asked)
    }

    @Test
    fun aRoomIsPickedForAnIntervalMovedToOneThatIsGone() = runBlocking {
        val (store, opened, draft) = movedToARoomThatIsGone()

        assertEquals(SaveIntervalResult.Saved, controller(store).save(opened, draft.copy(roomText = "Sunroom"), "en"))

        val made = store.list(space, "places").single { it.data["deletedAt"].string == null }
        assertEquals("Sunroom" to made.key.id, made.data["name"].string to store.interval()["placeId"].string)
        assertEquals(3, store.interval()["every"]?.jsonPrimitive?.int)
    }

    @Test
    fun allPlantsCanStillBePickedForAnIntervalMovedToARoomThatIsGone() = runBlocking {
        val (store, opened, draft) = movedToARoomThatIsGone()

        assertEquals(SaveIntervalResult.Saved, controller(store).save(opened, draft.setScope(CareScope.Everywhere, false), "en"))

        assertEquals("Everywhere" to null, store.interval()["scope"].string to store.interval()["placeId"].string)
        assertEquals(3, store.interval()["every"]?.jsonPrimitive?.int)
    }

    @Test
    fun aNewRoomIsNotLeftBehindWhenItsIntervalCantBeSaved() = runBlocking {
        val backing = MemoryRecordStore()
        backing.put("careIntervals", stored)
        val opened = opened(backing)
        val store = object : RecordStore by backing {
            override suspend fun saveLocal(records: List<RawRecord>) {
                if (records.any { it.key.kind == "careIntervals" }) error("disk full")
                backing.saveLocal(records)
            }
            override suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord? = error("disk full")
        }

        val draft = opened.draft.setScope(CareScope.Room, false).copy(roomText = "Sunroom")
        assertEquals(SaveIntervalResult.Failed, controller(store).save(opened, draft, "en"))
        assertTrue(backing.list(space, "places").isEmpty())
    }

    @Test
    fun askingForAnotherRoomKeepsThePickedPlants() = runBlocking {
        val asked = CareIntervalDraft(scope = CareScope.PickedPlants, plantIds = listOf("a", "b")).withoutRoom()

        assertEquals(CareScope.Room to null, asked.scope to asked.roomText)
        assertEquals(listOf("a", "b"), asked.setScope(CareScope.PickedPlants, false).plantIds)
        assertEquals("north", CareIntervalDraft(scope = CareScope.Tag, tag = "north").withoutRoom().setScope(CareScope.Tag, false).tag)
    }
}
