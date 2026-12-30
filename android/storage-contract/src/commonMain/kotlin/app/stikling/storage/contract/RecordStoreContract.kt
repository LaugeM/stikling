package app.stikling.storage.contract

import app.stikling.core.model.Weekday
import app.stikling.core.settings.Frost
import app.stikling.core.settings.LengthUnit
import app.stikling.core.settings.SettingsWrites
import app.stikling.core.settings.TemperatureUnit
import app.stikling.core.settings.TextSize
import app.stikling.core.settings.ThemeMode
import app.stikling.core.settings.saveSetting
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.PendingChange
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.RestoreBatch
import app.stikling.core.storage.ServerCopy
import app.stikling.core.storage.SignInStore
import app.stikling.core.storage.WaitingItem
import app.stikling.core.storage.adoptSettings
import app.stikling.core.storage.countPending
import app.stikling.core.storage.forSubject
import app.stikling.core.storage.signedInCollection
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.edits.CollectionNumberFlow
import app.stikling.core.care.SubjectType
import app.stikling.core.photos.PhotoWrites
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.photos.ghostChoices
import app.stikling.core.timeline.MentionReader
import app.stikling.core.timeline.MentionTarget
import app.stikling.core.today.Mentions
import app.stikling.core.today.PlantLogWrites
import app.stikling.core.edits.NumberResult
import app.stikling.core.storage.KindSnapshot
import app.stikling.core.sync.Membership
import app.stikling.core.sync.SyncState
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.assertFalse
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The tests every [RecordStore] passes. Each implementation has a test class that
 * extends this one and supplies a fresh store per test.
 */
abstract class RecordStoreContract {

    protected abstract fun newStore(): SignInStore

    @Test fun collectionNumberPreviewAndConfirmationUseFreshRowsAndNeverReplayACommit() = runTest {
        val store = newStore()
        val plant = record(collection)
        val cutting = record(collection, "propagations", secondId, ""","parentPlantId":"$firstId"""")
        store.saveLocal(listOf(plant, cutting))
        val ctx = WriteContext(collection, Instant.parse("2026-03-01T10:00:00Z"), TimeZone.UTC, null) { error("No new ids") }
        var editor = true
        var raced = false
        val flow = CollectionNumberFlow(store, { ctx }, { check(editor) },
            { source, plan -> source.kinds.values.flatten().joinToString("|") { row -> row.json } + plan }) { source, edits, check ->
            if (!raced) {
                raced = true
                // Simulate a plant taking #1 on another writer between the re-read and the commit.
                store.saveLocal(listOf(record(collection, id = thirdId, extra = ""","collectionNumber":"1"""")))
            }
            store.saveCheckedEdits(source, source.materialize(edits), check)
        }
        val original = flow.open("en")
        assertEquals("1", original.plan.plants.single().code)
        assertEquals("1a", original.plan.cuttings.single().code)
        val changed = flow.apply(original.stamp, "en") as NumberResult.Changed
        assertEquals(plant, store.find(plant.key))
        assertEquals(cutting, store.find(cutting.key))
        assertEquals("2", changed.preview.plan.plants.single().code)
        editor = false
        assertFailsWith<IllegalStateException> { flow.apply(changed.preview.stamp, "en") }
        editor = true
        assertEquals(NumberResult.Saved(1, 1), flow.apply(changed.preview.stamp, "en"))
        val marks = store.pending(collection, setOf("plants", "propagations"), 20, null)
        assertTrue(flow.apply(changed.preview.stamp, "da") is NumberResult.Changed)
        assertEquals(marks, store.pending(collection, setOf("plants", "propagations"), 20, null))
        assertEquals(JsonPrimitive("2a"), store.find(cutting.key)!!.data["collectionNumber"])
        assertEquals(plant.data["future"], store.find(plant.key)!!.data["future"])
    }

    @Test fun collectionNumberConfirmationKeepsTheCuttingsNoteLinksAndCameraTarget() = runTest {
        val store = newStore()
        val plant = record(collection, extra = ""","nickname":"Fern"""")
        val cutting = record(collection, "propagations", secondId, ""","nickname":"Baby fern","parentPlantId":"$firstId"""")
        store.saveLocal(listOf(plant, cutting))
        // Two collections really can contain the same record ids, e.g. after a backup restore.
        store.saveLocal(listOf(record(otherCollection, "propagations", secondId, ""","nickname":"Other cutting""""),
            record(otherCollection, "photos", firstId, ""","subjectType":"Propagation","subjectId":"$secondId","takenAt":"2026-03-01T09:00:00Z"""")))
        var next = 10
        val now = Instant.parse("2026-03-01T10:00:00Z")
        val ctx = WriteContext(collection, now, TimeZone.UTC, thirdId) {
            "abcdef00-1234-4567-89ab-" + (++next).toString().padStart(12, '0')
        }
        val numbers = CollectionNumberFlow(store, { ctx }, {},
            { source, plan -> source.kinds.values.flatten().joinToString("|") { it.json } + plan }) { source, edits, check ->
            store.saveCheckedEdits(source, source.materialize(edits), check)
        }
        val preview = numbers.open("en")

        // While the editor has the preview open, the helper picks this cutting in a plant note
        // and adds a photo on the round. Both go through the ordinary offline write rules.
        fun reader(space: RecordSpace) = MentionReader(store, space, TimeZone.UTC, "en") { "Pot" }
        val target = reader(collection).choices(firstId).single()
        assertEquals(MentionTarget(SubjectType.Propagation, secondId), target.target)
        val note = PlantLogWrites(ctx, CollectionRole.Helper).addNote(listOf(firstId), "Beside @Baby fern", picked = listOf(target.raw()))
        val photo = StoredPhoto(thirdId, 120, 80, null, null, now)
        val pictures = PhotoWrites(ctx, CollectionRole.Helper).add(cutting, listOf(photo))
        store.saveLocal((note + pictures).map { (it as RecordWrite.New).record })

        assertEquals(NumberResult.Saved(1, 1), numbers.apply(preview.stamp, "en"))
        assertEquals(JsonPrimitive("1a"), store.find(cutting.key)!!.data["collectionNumber"])
        val saved = store.find((note.single() as RecordWrite.New).record.key)!!
        assertEquals(setOf(target.target), reader(collection).profile(firstId, Mentions.stored(saved.data)).live)
        assertEquals(firstId, reader(collection).profile(secondId, emptyList()).notes.single().sourceId)
        assertEquals(listOf(thirdId), store.ghostChoices(collection, target.target.kind, secondId, TimeZone.UTC).map { it.id })

        assertTrue(reader(otherCollection).profile(secondId, emptyList()).notes.isEmpty())
        assertEquals(listOf(firstId), store.ghostChoices(otherCollection, target.target.kind, secondId, TimeZone.UTC).map { it.id })
        assertNull(store.find(RecordKey(otherCollection, "propagations", secondId))!!.data["collectionNumber"])
    }

    @Test fun collectionNumberSnapshotRejectsNewRowsUnchangedTargetsAndLostAccessAtomically() = runTest {
        val store = newStore()
        val a = record(collection)
        val b = record(collection, "propagations", secondId)
        val held = record(collection, id = thirdId)
        store.saveLocal(listOf(a, b))
        suspend fun snapshot() = KindSnapshot(collection,
            listOf("plants", "propagations").associateWith { store.list(collection, it) })
        val before = snapshot()
        val numbered = listOf(record(collection, extra = ""","collectionNumber":"1""""),
            record(collection, "propagations", secondId, ""","collectionNumber":"1a""""))
        store.saveLocal(listOf(held)) // Not one of the proposed writes, but it can take a proposed number.
        assertFalse(store.saveCheckedEdits(before, numbered) {})
        val newer = snapshot()
        val marks = store.pending(collection, setOf("plants", "propagations"), 20, null)
        assertFailsWith<IllegalStateException> { store.saveCheckedEdits(newer, numbered) { error("role changed") } }
        assertEquals(listOf(a, b), listOf(store.find(a.key), store.find(b.key)))
        assertEquals(marks, store.pending(collection, setOf("plants", "propagations"), 20, null))
        assertTrue(store.saveCheckedEdits(newer, numbered) {})
        assertFalse(store.saveCheckedEdits(newer, numbered) {}) // Same confirmation twice.
        assertEquals(numbered, listOf(store.find(a.key), store.find(b.key)))
        assertEquals(held, store.find(held.key))
    }

    private val collection = RecordSpace(RecordOwner.Collection, "local")
    private val otherCollection = RecordSpace(RecordOwner.Collection, "elsewhere")
    private val person = RecordSpace(RecordOwner.Person, "local")

    private val firstId = "550e8400-e29b-41d4-a716-446655440000"
    private val secondId = "550e8400-e29b-41d4-a716-446655440001"
    private val thirdId = "550e8400-e29b-41d4-a716-446655440002"

    private fun record(
        space: RecordSpace,
        kind: String = "plants",
        id: String = firstId,
        extra: String = "",
    ) = RawRecord.read(space, kind, """{"id":"$id","future":{"keep":true}$extra}""")

    /** saveLocal takes one space per call, so a test saves its records space by space. */
    private suspend fun RecordStore.saveAll(records: List<RawRecord>) {
        records.groupBy { it.key.space }.values.forEach { saveLocal(it) }
    }

    private fun set(field: String, value: String) =
        JsonEdit.Set(listOf(JsonStep.Field(field)), JsonPrimitive(value))

    @Test
    fun subjectReadsFollowChangesAndIgnoreOtherReferences() = runTest {
        val store = newStore()
        val kind = "timeline"
        fun row(space: RecordSpace, id: String) = record(space, kind, id,
            ""","subjectId":"$secondId","SubjectId":"${thirdId.uppercase()}"""")
        val first = row(collection, firstId)
        val second = row(collection, secondId)
        val unrelated = record(collection, kind, thirdId, ""","pottedWithPlantId":"$thirdId"""")
        store.saveAll(listOf(second, unrelated, first, row(person, firstId), row(otherCollection, firstId)))
        assertEquals(listOf(first, second), store.forSubject(collection, kind, thirdId.uppercase()))
        assertTrue(store.forSubject(collection, kind, secondId).isEmpty())
        assertTrue(store.forSubject(collection, kind, "invalid").isEmpty())
        val edited = store.edit(first.key, listOf(set("subjectId", secondId)))
        assertEquals(listOf(edited), store.forSubject(collection, kind, secondId))
        store.saveFromServer(listOf(ServerCopy(record(collection, kind, secondId), null)))
        assertTrue(store.forSubject(collection, kind, thirdId).isEmpty())
    }

    @Test
    fun requeuingPersonalSettingsKeepsTheCollectionsLocalMediaNotes() = runTest {
        val store = newStore()
        val photo = record(collection, "photos")
        store.noteMediaOnlyHere(listOf(photo.key))
        val before = store.onlyHere(collection).media
        assertEquals(listOf(photo.key), before.map { it.key })

        // The signed-out personal and collection stores share an id, not their data.
        store.queueAll(person)
        assertEquals(before, store.onlyHere(collection).media)
        store.queueAll(collection)
        assertTrue(store.onlyHere(collection).media.isEmpty())
    }

    @Test
    fun aFailedRestoreKeepsTheOriginalRecordsAndChangeMarksInBothSpaces() = runTest {
        val store = newStore()
        val plant = record(collection)
        val settings = record(person, "settings")
        store.saveAll(listOf(plant, settings, record(otherCollection, "elsewhere")))
        val before = store.pending(collection, setOf("plants"), 10, null)
        val personal = store.pending(person, setOf("settings"), 10, null)
        val newKind = record(collection, "photos")
        val changes = listOf(plant.edit(listOf(set("nickname", "New"))), newKind, settings)
        val batch = RestoreBatch(collection, "test-batch")
        val originals = mapOf(plant.key to plant, newKind.key to null, settings.key to settings)
        assertFailsWith<IllegalStateException> {
            store.saveRestore(changes, originals, batch) { error("Signed out") }
        }
        assertEquals(before, store.pending(collection, setOf("plants"), 10, null))
        assertEquals(personal, store.pending(person, setOf("settings"), 10, null))
        assertNull(store.find(newKind.key))
        assertNull(store.committedRestore(collection))
        store.saveRestore(changes, originals, batch) {}
        assertEquals(batch.id, store.committedRestore(collection))
        assertNull(store.committedRestore(otherCollection))
        assertNull(store.syncState(collection))
        assertEquals(newKind, store.find(newKind.key))
        assertNotEquals(personal, store.pending(person, setOf("settings"), 10, null))
        assertFailsWith<IllegalStateException> { store.saveRestore(changes, originals) {} }
    }

    @Test
    fun aPullBetweenTheRecheckAndTheWriteWaitsAndChecksTheNewStamp() = runTest {
        val store = newStore()
        val incoming = record(collection, "careLogs")
        val local = record(collection, "careLogs", extra = ""","updatedAt":"2026-12-17T10:00:00Z"""")
        val pull = store.withPullLock {
            assertNull(store.find(local.key))
            val racing = async(start = CoroutineStart.UNDISPATCHED) {
                store.saveFromServer(listOf(ServerCopy(incoming, null)))
            }
            assertTrue(racing.isActive)
            store.saveLocal(listOf(local))
            racing
        }
        assertTrue(pull.await().isEmpty())
        assertEquals(listOf(local), store.list(collection, "careLogs"))
        assertEquals(local, store.pending(collection, setOf("careLogs"), 2, null).single().record)
    }

    @Test
    fun signInMovesRawRecordsAndMarksOnlyTheWinners() = runTest {
        val store = newStore()
        val source = MainSpaces.collection
        val older = ""","updatedAt":"2026-03-16T18:24:09Z""""
        val newer = ""","updatedAt":"2026-03-17T18:24:09Z""""
        val local = record(source, extra = newer)
        val remote = record(collection, id = secondId, extra = newer)
        val unknown = record(source, "future", extra = """, "extra" : [1, 2]""")
        val photo = record(source, "photos", extra = newer)
        val unrelated = record(otherCollection)
        val settings = record(MainSpaces.person, "settings")
        store.saveAll(listOf(local, record(source, id = secondId, extra = older), photo, settings, unrelated))
        store.saveFromServer(listOf(ServerCopy(unknown, null)))
        store.saveFromServer(listOf(remote, record(collection, extra = older)).map { ServerCopy(it, null) })

        store.moveSignedOut(source, collection, TimeZone.UTC)
        val kinds = setOf("plants", "photos", "future")
        val moved = store.pending(collection, kinds, 10, null)
        assertEquals(setOf(local.json, unknown.json, photo.json), moved.map { it.record!!.json }.toSet())
        assertEquals(remote, store.find(remote.key))
        assertEquals(unrelated, store.find(unrelated.key))
        assertEquals(settings, store.find(settings.key))
        for (kind in kinds) assertTrue(store.list(source, kind).isEmpty())
        val cleanup = store.pending(source, kinds, 10, null).single()
        assertEquals(photo.key, cleanup.key)
        assertNull(cleanup.record)
        store.moveSignedOut(source, collection, TimeZone.UTC)
        assertEquals(moved, store.pending(collection, kinds, 10, null))
        assertEquals(cleanup, store.pending(source, kinds, 10, null).single())

        store.moveSignedOut(MainSpaces.person, person, TimeZone.UTC)
        assertEquals(settings.json, store.pending(person, setOf("settings"), 1, null).single().record?.json)
        assertNull(store.find(settings.key))
        assertFailsWith<IllegalArgumentException> { store.moveSignedOut(source, source, TimeZone.UTC) }
    }

    @Test
    fun aSyncedSpaceMovesIntoAnotherAndDiscardOnlyRemoves() = runTest {
        val store = newStore()
        val old = otherCollection
        val sent = record(old)
        val photo = record(old, "photos", id = secondId)
        store.saveFromServer(listOf(ServerCopy(sent, null), ServerCopy(photo, null)))
        store.saveLocal(listOf(record(old, id = secondId)))
        store.blockPending(store.pending(old, setOf("plants"), 10, null))

        assertEquals(listOf(photo.key), store.readableKeys(old, setOf("photos")))
        assertEquals(0, store.moveSignedOut(old, collection, TimeZone.UTC))
        assertEquals(setOf(firstId, secondId), store.pending(collection, setOf("plants", "photos"), 10, null).map { it.key.id }.toSet())
        assertEquals(photo.key, store.pending(old, setOf("photos"), 10, null).single().key)
        assertTrue(store.list(old, "plants").isEmpty())

        val again = record(old, "plants", id = thirdId)
        store.saveLocal(listOf(again))
        assertEquals(0, store.moveSignedOut(old, collection, TimeZone.UTC, discard = true))
        assertNull(store.find(again.key.copy(space = collection)))
        assertTrue(store.list(old, "plants").isEmpty())
        assertTrue(store.pending(old, setOf("plants"), 10, null).isEmpty())
    }

    private fun settings(space: RecordSpace, at: String, fields: String) =
        RawRecord.read(space, "settings", """{"id":"$firstId","updatedAt":"$at"$fields}""")

    private fun RawRecord.field(name: String) = data[name]?.jsonPrimitive?.content

    @Test
    fun adoptedSettingsAreDatedPastEverySpellingOfTheirTime() = runTest {
        val store = newStore()
        val now = Instant.parse("2026-12-20T12:00:00Z")
        val own = settings(person, "2026-12-10T07:00:00Z", ""","UpdatedAt":"2026-12-20T12:01:00Z","theme":"dark"""")
        store.saveFromServer(listOf(ServerCopy(own, null)))
        store.saveLocal(listOf(settings(MainSpaces.person, "2026-12-15T09:00:00Z", ""","sort":"name"""")))

        assertEquals(0, store.adoptSettings(person, TimeZone.UTC, now))

        assertTrue(Instant.parse(store.find(own.key)!!.field("updatedAt")!!) > Instant.parse("2026-12-20T12:01:00Z"))
    }

    @Test
    fun anOlderSignedOutSettingIsDiscardedAndANewerOneOnlyPatches() = runTest {
        val store = newStore()
        val zone = TimeZone.UTC
        val now = Instant.parse("2026-12-20T12:00:00Z")
        // Each side holds a value the other lacks and one they disagree on.
        val own = settings(person, "2026-12-10T07:00:00Z", ""","notifyAt":"07:00","theme":"dark"""")
        store.saveFromServer(listOf(ServerCopy(own, null)))
        store.saveLocal(listOf(settings(MainSpaces.person, "2026-12-01T09:00:00Z", ""","notifyAt":"09:00","sort":"name"""")))

        assertEquals(0, store.adoptSettings(person, zone, now))
        assertEquals(own, store.find(own.key))
        assertTrue(store.pending(person, setOf("settings"), 10, null).isEmpty())
        assertTrue(store.list(MainSpaces.person, "settings").isEmpty())

        store.saveLocal(listOf(settings(MainSpaces.person, "2026-12-15T09:00:00Z", ""","notifyAt":"09:30","sort":"name"""")))
        assertEquals(0, store.adoptSettings(person, zone, now))
        val mine = store.find(own.key)!!
        assertEquals("09:30", mine.field("notifyAt"))
        assertEquals("dark", mine.field("theme"))
        assertEquals("name", mine.field("sort"))
        assertEquals(now.toString().removeSuffix("Z"), mine.field("updatedAt")!!.take(19))
        assertEquals(1, store.pending(person, setOf("settings"), 10, null).size)
        assertTrue(store.list(MainSpaces.person, "settings").isEmpty())
    }

    /** The fields that differ after [signedOut] is folded into an account with choices of its own. */
    private suspend fun movedAtSignIn(signedOut: RawRecord): Map<String, String?> {
        val store = newStore()
        val own = settings(person, "2026-12-10T07:00:00Z", ""","deletedAt":null,"theme":"Dark","photoReminder":true,
            "dailyRound":true,"language":"da","notifyOn":"Picked","roundDays":["Friday"]""")
        store.saveFromServer(listOf(ServerCopy(own, null)))
        store.saveLocal(listOf(signedOut))
        assertEquals(0, store.adoptSettings(person, TimeZone.UTC, Instant.parse("2026-12-20T12:00:00Z")))
        val mine = store.find(own.key)!!.data
        return mine.filter { (name, value) -> name != "updatedAt" && own.data[name] != value }.mapValues { it.value.jsonPrimitive.content }
    }

    @Test
    fun onlyTheSettingChangedWhileSignedOutMovesAtSignIn() = runTest {
        val context = WriteContext(MainSpaces.person, Instant.parse("2026-12-15T09:00:00Z"), TimeZone.UTC, null) { error("No id is needed.") }
        fun first(change: SettingsWrites.() -> RecordWrite) = (SettingsWrites(context, null).change() as RecordWrite.New).record
        assertEquals(mapOf<String, String?>("textSize" to "Larger"), movedAtSignIn(first { setTextSize(TextSize.Larger) }))
        assertEquals(mapOf<String, String?>("theme" to "System"), movedAtSignIn(first { setTheme(ThemeMode.System) }))
        assertEquals(mapOf<String, String?>("photoReminder" to "false"), movedAtSignIn(first { setPhotoReminder(false) }))
    }

    /**
     * Every choice on the Settings page and Today, picked signed out as the value it already showed. The account has
     * another value of each.
     */
    @Test
    fun aDefaultPickedWhileSignedOutStaysAtSignIn() = runTest {
        val account = settings(person, "2026-12-10T07:00:00Z", ""","deletedAt":null,"lengths":"Inches","temperatures":"Fahrenheit",
            "photoReminder":true,"goodMonthsLine":true,"stocktakeReminder":true,"promisesOnToday":true,"wateringReminder":true,
            "emptyOuterPotMinutes":0,"dailyRound":true,"roundDays":["Monday"],"potUpWarnCm":9,"cleanWeeks":8,"quarantineDays":28,
            "quarantineNewPlants":true,"easyDay":"2026-12-15","latitude":55.68,"firstFrost":"10-15","lastFrost":"04-30"""")
        val same = listOf<SettingsWrites.() -> RecordWrite>(
            { setLengths(LengthUnit.Centimetres) }, { setTemperatures(TemperatureUnit.Celsius) }, { setPhotoReminder(false) },
            { setGoodMonthsLine(false) }, { setStocktakeReminder(false) }, { setPromisesOnToday(false) }, { setWateringReminder(false) },
            { setEmptyOuterPotMinutes(60) }, { setDailyRound(false) }, { setRoundDay(Weekday.Monday, false) }, { setPotUpWarnCm("5") },
            { setCleanWeeks(4) }, { setQuarantineDays(14) }, { setQuarantineNewPlants(false) }, { setEasyDay(null) },
            { setLatitude(null) }, { setFrostMonth(Frost.First, null) }, { setFrostMonth(Frost.Last, null) },
        )
        val fields = listOf("lengths", "temperatures", "photoReminder", "goodMonthsLine", "stocktakeReminder", "promisesOnToday",
            "wateringReminder", "emptyOuterPotMinutes", "dailyRound", "roundDays", "potUpWarnCm", "cleanWeeks", "quarantineDays",
            "quarantineNewPlants", "easyDay", "latitude", "firstFrost", "lastFrost")
        val now = Instant.parse("2026-12-15T09:00:00Z")
        val context = WriteContext(MainSpaces.person, now, TimeZone.UTC, null) { error("No id is needed.") }

        // One at a time, and then all of them in one record
        for (picks in same.map(::listOf) + listOf(same)) {
            val store = newStore()
            store.saveFromServer(listOf(ServerCopy(account, null)))
            for (pick in picks) assertTrue(store.saveSetting(context, null, pick))
            val picked = store.list(MainSpaces.person, "settings").single().data
            assertEquals(picks.size, fields.count { it in picked })

            assertEquals(0, store.adoptSettings(person, TimeZone.UTC, Instant.parse("2026-12-20T12:00:00Z")))

            val mine = store.find(account.key)!!.data
            for (field in fields) assertEquals(if (field in picked) picked[field] else account.data[field], mine[field], field)
            assertTrue(fields.none { it in picked && mine[it] == account.data[it] })
        }
    }

    @Test
    fun aWebBackupRestoredWhileSignedOutMovesWhatDiffersFromTheDefaults() = runTest {
        val restored = settings(MainSpaces.person, "2026-12-15T09:00:00Z",
            ""","deletedAt":null,"theme":"System","photoReminder":false,"dailyRound":false,"language":null,"cleanWeeks":6""")
        assertEquals(mapOf<String, String?>("cleanWeeks" to "6"), movedAtSignIn(restored))
    }

    @Test
    fun aSlowClockStillGivesAPatchedSettingTheNewestStamp() = runTest {
        val store = newStore()
        val zone = TimeZone.UTC
        val own = settings(person, "2026-12-20T12:00:00Z", ""","theme":"dark"""")
        store.saveFromServer(listOf(ServerCopy(own, null)))
        store.saveLocal(listOf(settings(MainSpaces.person, "2026-12-20T12:04:00Z", ""","notifyAt":"09:30"""")))

        // The phone's clock reads 11:50, ten minutes behind the person's record and fourteen behind the signed-out one.
        assertEquals(0, store.adoptSettings(person, zone, Instant.parse("2026-12-20T11:50:00Z")))
        val mine = store.find(own.key)!!
        assertEquals("09:30", mine.field("notifyAt"))
        val stamp = Instant.parse(mine.field("updatedAt")!!)
        assertTrue(stamp > Instant.parse("2026-12-20T12:04:00Z"))
    }

    @Test
    fun blockingAnOldMarkKeepsANewerEditAndNeverDeletesARecord() = runTest {
        val store = newStore()
        val a = record(collection)
        val b = record(collection, id = secondId)
        store.saveLocal(listOf(a, b))
        val before = store.pending(collection, setOf("plants"), 10, null)
        store.edit(a.key, listOf(set("nickname", "Fern")))
        store.blockPending(before)
        val pending = store.pending(collection, setOf("plants"), 10, null)
        assertEquals(listOf(a.key, b.key), pending.map { it.key })
        assertNotEquals(before.first().mark, pending.first().mark)
        assertFalse(pending.first().blocked)
        assertEquals(before.last().copy(blocked = true), pending.last())
        assertEquals(1, store.countPending(collection, setOf("plants")))
        assertTrue(store.isPending(b.key))
        assertEquals(b.json, store.find(b.key)?.json)
        store.markSent(before)
        assertEquals(listOf(pending.first()), store.pending(collection, setOf("plants"), 10, null))
        assertFalse(store.isPending(b.key))
        assertTrue(store.onlyHere(collection).turnedAway.isEmpty())
    }

    @Test
    fun blockedAndNewChangesShareOneCursorAndKeepTheirMarks() = runTest {
        val store = newStore()
        val plants = setOf("plants")
        val rows = (1..1003).map { record(collection, id = firstId.dropLast(4) + it.toString().padStart(4, '0')) }
        store.saveLocal(rows)
        val original = store.pending(collection, plants, rows.size, null)
        val blocked = original.filterIndexed { i, _ -> i != 500 && i != 1001 }
        store.blockPending(blocked)
        val first = store.pending(collection, plants, 500, null)
        val second = store.pending(collection, plants, 500, first.last().key)
        val last = store.pending(collection, plants, 500, second.last().key)
        val all = first + second + last
        assertEquals(original, all.map { it.copy(blocked = false) })
        assertEquals(1001, all.count { it.blocked })
        assertEquals(2, store.countPending(collection, plants))
        assertEquals(1001, store.onlyHere(collection).turnedAway.size)
        val refused = first.first()
        store.noteRefused(listOf(WaitingItem(refused.key, refused.mark)))
        assertEquals(3, store.countPending(collection, plants))
        assertEquals(1001, store.onlyHere(collection).turnedAway.size)
        store.markSent(all)
        assertTrue(store.pending(collection, plants, 1, null).isEmpty())
        assertTrue(store.onlyHere(collection).records.isEmpty())
    }

    @Test
    fun queueAllGivesFreshMarksToEveryRecordInOneSpace() = runTest {
        val store = newStore()
        val a = record(collection)
        val b = record(collection, "files", extra = ""","deletedAt":"2026-03-16T18:24:09Z"""")
        val c = record(person)
        val kinds = setOf("plants", "files")
        store.saveAll(listOf(a, c))
        store.saveFromServer(listOf(ServerCopy(b, null)))
        val old = store.pending(collection, kinds, 10, null)
        val personal = store.pending(person, kinds, 10, null).single().mark
        store.queueAll(collection)
        store.markSent(old)
        val queued = store.pending(collection, kinds, 10, null)
        assertEquals(setOf(a.key, b.key), queued.map { it.key }.toSet())
        assertEquals(2, queued.map { it.mark }.distinct().size)
        assertEquals(personal, store.pending(person, kinds, 10, null).single().mark)
        store.queueAll(collection)
        assertTrue(store.pending(collection, kinds, 10, null).none { next -> queued.any { it.mark == next.mark } })
    }

    @Test
    fun manyReturnsOnlyTheRequestedIdsOfOneKindAndSpace() = runTest {
        val store = newStore()
        val a = record(collection)
        val b = record(collection, id = secondId)
        store.saveAll(listOf(a, b, record(person), record(collection, "files")))
        assertEquals(a.json, store.findMany(collection, "plants", listOf(firstId, firstId, thirdId)).single().json)
        assertTrue(store.findMany(collection, "plants", emptyList()).isEmpty())
    }

    @Test
    fun cursorsAndKnownKindsBelongToOneSpace() = runTest {
        val store = newStore()
        assertNull(store.syncState(collection))
        store.saveSyncState(collection, SyncState(1, "plants"))
        store.saveSyncState(person, SyncState(0, "settings"))
        store.saveSyncState(collection, SyncState(Long.MAX_VALUE, "plants,files"))
        assertNull(store.syncState(otherCollection))
        assertEquals(SyncState(Long.MAX_VALUE, "plants,files"), store.syncState(collection))
        assertEquals(SyncState(0, "settings"), store.syncState(person))
    }

    @Test
    fun theDirectoryBelongsToOnePersonAndDoesNotSyncAsARecord() = runTest {
        val store = newStore()
        val home = Membership(firstId, "Home", CollectionRole.Editor, true, true, "A")
        val gone = Membership(secondId, "Other", CollectionRole.Helper, gone = true)
        val directory = CollectionDirectory(person.id, listOf(home, gone), "A")
        store.saveDirectory(directory)
        assertEquals(directory, store.directory(person.id))
        assertNull(store.directory(secondId))
        assertTrue(store.pending(person, setOf("settings"), 1, null).isEmpty())
        store.saveDirectory(directory.copy(collections = listOf(home)))
        assertEquals(listOf(home), store.directory(person.id)?.collections)
    }

    @Test
    fun findAndListReturnStoredRecordsVerbatim() = runTest {
        val store = newStore()
        val big = RawRecord.read(
            collection,
            "plants",
            """{"id":"$firstId","big":123456789012345678901234567890,"nested":{"unknown":[1,{"x":null}]}}""",
        )
        val tombstone = record(collection, id = secondId, extra = """, "deletedAt": "2026-03-16T18:24:09Z" """)
        val upperCaseKind = record(collection, kind = "Plants")
        val unknownKind = record(collection, kind = "futureKind")
        val elsewhere = record(otherCollection)
        val personal = record(person, kind = "settings")
        store.saveAll(listOf(big, tombstone, upperCaseKind, unknownKind, elsewhere, personal))

        assertEquals(big.json, store.find(big.key)?.json)
        assertEquals(upperCaseKind.json, store.find(big.key.copy(kind = "Plants"))?.json)
        assertNull(store.find(big.key.copy(kind = "Plant")))
        assertEquals(listOf(big.key, tombstone.key), store.list(collection, "plants").map { it.key })
        assertEquals(big.json, store.list(collection, "plants").first().json)
        assertEquals(tombstone.json, store.list(collection, "plants").last().json)
        assertEquals(listOf(upperCaseKind.key), store.list(collection, "Plants").map { it.key })
        assertEquals(listOf(unknownKind.key), store.list(collection, "futureKind").map { it.key })
        assertEquals(listOf(elsewhere.key), store.list(otherCollection, "plants").map { it.key })
        assertEquals(listOf(personal.key), store.list(person, "settings").map { it.key })
        assertNull(store.find(record(person).key))
        assertEquals(emptyList(), store.list(person, "plants"))
    }

    @Test
    fun editOfAMissingRecordReturnsNullAndAddsNoEntry() = runTest {
        val store = newStore()
        val key = record(collection).key
        assertNull(store.edit(key, listOf(set("nickname", "Fern"))))
        assertNull(store.find(key))
        assertEquals(emptyList(), store.pending(collection, setOf("plants"), 10, null))
    }

    @Test
    fun editThatChangesNothingWritesNothingAndKeepsTheMark() = runTest {
        val store = newStore()
        val original = record(collection)
        store.saveLocal(listOf(original))
        val before = store.pending(collection, setOf("plants"), 10, null).single()

        val result = store.edit(original.key, listOf(JsonEdit.Remove(listOf(JsonStep.Field("absent")))))

        assertEquals(original.json, result?.json)
        assertEquals(original.json, store.find(original.key)?.json)
        val after = store.pending(collection, setOf("plants"), 10, null).single()
        assertEquals(before.mark, after.mark)
    }

    @Test
    fun editGivesSyncTheDatesThatThePagesRead() = runTest {
        val store = newStore()
        val key = record(collection).key
        store.saveLocal(listOf(RawRecord.read(collection, "plants",
            """{"id":"${key.id}","deletedAt":"2026-12-01T08:00:00Z","DeletedAt":null,"UpdatedAt":"2026-12-02T08:00:00Z"}""")))

        store.edit(key, listOf(set("nickname", "Fern"), set("UpdatedAt", "2026-12-03T08:00:00Z")))

        val data = checkNotNull(store.find(key)).data
        assertEquals("null", data["deletedAt"].toString())
        assertEquals("2026-12-03T08:00:00Z", data["updatedAt"]?.jsonPrimitive?.content)
    }

    @Test
    fun editThatThrowsKeepsTheRecordAndTheChangeList() = runTest {
        val store = newStore()
        val original = record(collection)
        store.saveLocal(listOf(original))
        val before = store.pending(collection, setOf("plants"), 10, null).single()

        assertFailsWith<IllegalArgumentException> {
            store.edit(
                original.key,
                listOf(
                    set("nickname", "New"),
                    JsonEdit.Set(listOf(JsonStep.Field("unknownParent"), JsonStep.Field("child")), JsonPrimitive("new")),
                ),
            )
        }

        assertEquals(original.json, store.find(original.key)?.json)
        val after = store.pending(collection, setOf("plants"), 10, null).single()
        assertEquals(before.mark, after.mark)
    }

    @Test
    fun editStoresReturnsAndListsTheNewRecord() = runTest {
        val store = newStore()
        val original = record(collection)
        store.saveLocal(listOf(original))
        val oldMark = store.pending(collection, setOf("plants"), 10, null).single().mark

        val changed = store.edit(original.key, listOf(set("nickname", "Fern")))

        assertEquals("Fern", changed?.data?.get("nickname")?.jsonPrimitive?.content)
        assertEquals(changed?.json, store.find(original.key)?.json)
        val pending = store.pending(collection, setOf("plants"), 10, null).single()
        assertEquals(changed?.key, pending.key)
        assertEquals(changed?.json, pending.record?.json)
        assertNotEquals(oldMark, pending.mark)
    }

    @Test
    fun saveLocalPutsEveryRecordOnTheChangeListWithAFreshMark() = runTest {
        val store = newStore()
        val first = record(collection, id = firstId)
        val second = record(collection, id = secondId)
        store.saveLocal(listOf(first, second))

        val pending = store.pending(collection, setOf("plants"), 10, null)
        assertEquals(listOf(first.key, second.key), pending.map { it.key })
        assertTrue(pending.all { it.mark.isNotBlank() })
        assertEquals(first.json, pending[0].record?.json)

        store.saveLocal(listOf(record(collection, id = firstId, extra = """, "nickname": "x" """)))
        val again = store.pending(collection, setOf("plants"), 10, null)
        assertEquals(2, again.size)
        assertNotEquals(pending[0].mark, again.single { it.key == first.key }.mark)
        assertEquals(pending[1].mark, again.single { it.key == second.key }.mark)
    }

    @Test
    fun saveLocalAcrossTwoSpacesThrowsAndKeepsRecordsAndChangeList() = runTest {
        val store = newStore()
        val before = record(collection)
        store.saveLocal(listOf(before))
        val pendingBefore = store.pending(collection, setOf("plants"), 10, null).map { it.key to it.mark }

        val extra = record(collection, id = secondId)
        val personal = record(person)
        assertFailsWith<IllegalArgumentException> { store.saveLocal(listOf(extra, personal)) }

        assertEquals(before.json, store.find(before.key)?.json)
        assertNull(store.find(extra.key))
        assertNull(store.find(personal.key))
        assertEquals(pendingBefore, store.pending(collection, setOf("plants"), 10, null).map { it.key to it.mark })
        assertEquals(emptyList(), store.pending(person, setOf("plants"), 10, null))
    }

    @Test
    fun saveFromServerWritesACopyWhoseExpectedTextMatchesAndTakesItOffTheList() = runTest {
        val store = newStore()
        val stored = record(collection, extra = """, "updatedAt": "2026-03-16T18:24:09Z" """)
        store.saveLocal(listOf(stored))
        assertEquals(1, store.pending(collection, setOf("plants"), 10, null).size)

        val pulled = record(collection, extra = """, "updatedAt": "2026-03-17T09:00:00Z", "name": "new" """)
        val written = store.saveFromServer(listOf(ServerCopy(pulled, "2026-03-16T18:24:09Z")))

        assertEquals(setOf(stored.key), written)
        assertEquals(pulled.json, store.find(stored.key)?.json)
        assertEquals(emptyList(), store.pending(collection, setOf("plants"), 10, null))
    }

    @Test
    fun saveFromServerSkipsACopyWhoseExpectedTextDiffers() = runTest {
        val store = newStore()
        val stored = record(collection, extra = """, "updatedAt": "2026-03-16T18:24:09Z" """)
        store.saveLocal(listOf(stored))
        val before = store.pending(collection, setOf("plants"), 10, null).single()

        // The same instant spelled with milliseconds is still a different text.
        val pulled = record(collection, extra = """, "updatedAt": "2026-03-17T09:00:00Z" """)
        val written = store.saveFromServer(listOf(ServerCopy(pulled, "2026-03-16T18:24:09.000Z")))

        assertEquals(emptySet(), written)
        assertEquals(stored.json, store.find(stored.key)?.json)
        val after = store.pending(collection, setOf("plants"), 10, null).single()
        assertEquals(before.mark, after.mark)
    }

    @Test
    fun saveFromServerWritesIntoAMissingRecordOnlyWhenExpectedIsNull() = runTest {
        val store = newStore()
        val pulled = record(collection, extra = """, "updatedAt": "2026-03-17T09:00:00Z" """)
        assertEquals(setOf(pulled.key), store.saveFromServer(listOf(ServerCopy(pulled, null))))
        assertEquals(pulled.json, store.find(pulled.key)?.json)
        assertEquals(emptyList(), store.pending(collection, setOf("plants"), 10, null))

        // A stored record is not missing, so a null expectation no longer matches it.
        val other = record(collection, id = secondId, extra = """, "updatedAt": "2026-03-16T18:24:09Z" """)
        store.saveLocal(listOf(other))
        val replacement = record(collection, id = secondId, extra = """, "updatedAt": "2026-03-18T00:00:00Z" """)
        assertEquals(emptySet(), store.saveFromServer(listOf(ServerCopy(replacement, null))))
        assertEquals(other.json, store.find(other.key)?.json)
        assertEquals(1, store.pending(collection, setOf("plants"), 10, null).size)
    }

    @Test
    fun saveFromServerTreatsMissingNullAndNonStringUpdatedAtAsTheContractSays() = runTest {
        val store = newStore()
        val noField = record(collection, id = firstId)
        val nullField = record(collection, id = secondId, extra = """, "updatedAt": null """)
        val numberField = record(collection, id = thirdId, extra = """, "updatedAt": 1710000000 """)
        store.saveLocal(listOf(noField, nullField, numberField))

        // A missing field and a JSON null both count as null, so a null expectation writes them.
        assertEquals(
            setOf(noField.key, nullField.key),
            store.saveFromServer(
                listOf(
                    ServerCopy(record(collection, id = firstId, extra = """, "updatedAt": "2026-03-17T09:00:00Z" """), null),
                    ServerCopy(record(collection, id = secondId, extra = """, "updatedAt": "2026-03-17T09:00:00Z" """), null),
                ),
            ),
        )

        // A non-string updatedAt never matches, neither null nor its own text.
        val replacement = record(collection, id = thirdId, extra = """, "updatedAt": "2026-03-17T09:00:00Z" """)
        assertEquals(emptySet(), store.saveFromServer(listOf(ServerCopy(replacement, null))))
        assertEquals(emptySet(), store.saveFromServer(listOf(ServerCopy(replacement, "1710000000"))))
        assertEquals(numberField.json, store.find(numberField.key)?.json)
    }

    @Test
    fun saveFromServerLetsALaterCopySeeAnEarlierWriteInTheSameCall() = runTest {
        val store = newStore()
        val first = record(collection, extra = """, "updatedAt": "2026-03-16T18:24:09Z" """)
        val second = record(collection, extra = """, "updatedAt": "2026-03-17T09:00:00Z" """)

        val written = store.saveFromServer(
            listOf(
                ServerCopy(first, null),
                ServerCopy(second, "2026-03-16T18:24:09Z"),
            ),
        )

        assertEquals(setOf(first.key), written)
        assertEquals(second.json, store.find(first.key)?.json)
    }

    @Test
    fun saveFromServerAcrossTwoSpacesThrowsAndWritesNothing() = runTest {
        val store = newStore()
        val before = record(collection)
        store.saveLocal(listOf(before))
        assertEquals(emptySet<RecordKey>(), store.saveFromServer(emptyList()))

        assertFailsWith<IllegalArgumentException> {
            store.saveFromServer(
                listOf(
                    ServerCopy(record(collection, id = secondId), null),
                    ServerCopy(record(person), null),
                ),
            )
        }

        assertEquals(before.json, store.find(before.key)?.json)
        assertNull(store.find(record(collection, id = secondId).key))
        assertNull(store.find(record(person).key))
        assertEquals(1, store.pending(collection, setOf("plants"), 10, null).size)
    }

    @Test
    fun isPendingUntilTheChangeIsTakenOffTheList() = runTest {
        val store = newStore()
        val plant = record(collection, kind = "plants", id = firstId)
        store.saveAll(listOf(plant))

        assertTrue(store.isPending(plant.key))
        assertFalse(store.isPending(record(collection, kind = "plants", id = secondId).key))
        assertFalse(store.isPending(record(collection, kind = "photos", id = firstId).key))
        assertFalse(store.isPending(record(otherCollection, kind = "plants", id = firstId).key))

        // A refused change stays on the list, and is still waiting.
        val change = store.pending(collection, setOf("plants"), 10, null).single()
        store.noteRefused(listOf(WaitingItem(change.key, change.mark)))
        assertTrue(store.isPending(plant.key))

        store.markSent(listOf(change))
        assertFalse(store.isPending(plant.key))
    }

    @Test
    fun pendingReturnsOnlyTheAskedSpaceAndKindsInKeyOrderWithMaxAndAfter() = runTest {
        val store = newStore()
        val plantA = record(collection, kind = "plants", id = firstId)
        val plantB = record(collection, kind = "plants", id = secondId)
        val setting = record(collection, kind = "settings", id = firstId)
        val elsewhere = record(otherCollection, kind = "plants", id = firstId)
        val personal = record(person, kind = "plants", id = firstId)
        store.saveAll(listOf(plantA, plantB, setting, elsewhere, personal))

        // Only the asked space and kinds, ordered by kind then id, each with the record as it is now.
        val all = store.pending(collection, setOf("plants", "settings"), 10, null)
        assertEquals(listOf(plantA.key, plantB.key, setting.key), all.map { it.key })
        assertEquals(plantA.json, all.single { it.key == plantA.key }.record?.json)
        assertEquals(listOf(plantA.key, plantB.key), store.pending(collection, setOf("plants"), 10, null).map { it.key })
        assertEquals(emptyList<PendingChange>(), store.pending(person, setOf("settings"), 10, null))

        // max limits the entries, and a max of zero or less returns nothing.
        assertEquals(listOf(plantA.key), store.pending(collection, setOf("plants", "settings"), 1, null).map { it.key })
        assertEquals(emptyList<PendingChange>(), store.pending(collection, setOf("plants"), 0, null))
        assertEquals(emptyList<PendingChange>(), store.pending(collection, setOf("plants"), -1, null))

        // after is strictly after in kind/id order, and its kind may be one that is not returned.
        assertEquals(listOf(plantB.key), store.pending(collection, setOf("plants"), 10, plantA.key).map { it.key })
        assertEquals(emptyList<PendingChange>(), store.pending(collection, setOf("plants"), 10, plantB.key))
        assertEquals(listOf(setting.key), store.pending(collection, setOf("settings"), 10, plantA.key).map { it.key })
        assertEquals(emptyList<PendingChange>(), store.pending(collection, setOf("settings"), 10, setting.key))

        // The record is the current one.
        store.edit(plantA.key, listOf(set("nickname", "Fern")))
        val edited = store.pending(collection, setOf("plants"), 10, null).single { it.key == plantA.key }
        assertEquals("Fern", edited.record?.data?.get("nickname")?.jsonPrimitive?.content)

        // An after key from another space is refused.
        assertFailsWith<IllegalArgumentException> {
            store.pending(collection, setOf("plants"), 10, elsewhere.key)
        }
    }

    @Test
    fun markSentRemovesEntriesWhoseMarkStillMatches() = runTest {
        val store = newStore()
        val original = record(collection)
        store.saveLocal(listOf(original))
        val sent = store.pending(collection, setOf("plants"), 10, null).single()

        // The record changed again after it was read, so its mark no longer matches.
        store.edit(original.key, listOf(set("nickname", "Fern")))
        store.markSent(listOf(sent))
        val still = store.pending(collection, setOf("plants"), 10, null)
        assertEquals(1, still.size)
        assertNotEquals(sent.mark, still[0].mark)

        store.markSent(listOf(still[0]))
        assertEquals(emptyList(), store.pending(collection, setOf("plants"), 10, null))

        // A mark that does not match removes nothing.
        val second = record(collection, id = secondId)
        store.saveLocal(listOf(second))
        val entry = store.pending(collection, setOf("plants"), 10, null).single { it.key == second.key }
        store.markSent(listOf(entry.copy(mark = "some-other-mark")))
        assertEquals(1, store.pending(collection, setOf("plants"), 10, null).count { it.key == second.key })

        // Entries from two spaces in one call are refused and remove nothing.
        val personal = record(person)
        store.saveLocal(listOf(personal))
        assertFailsWith<IllegalArgumentException> {
            store.markSent(listOf(entry, store.pending(person, setOf("plants"), 10, null).single()))
        }
        assertEquals(1, store.pending(collection, setOf("plants"), 10, null).count { it.key == second.key })
        assertEquals(1, store.pending(person, setOf("plants"), 10, null).size)
    }

    @Test
    fun replacingARecordLeavesOnlyTheNewOneOrChangesNothing() = runTest {
        val store = newStore()
        store.saveLocal(listOf(record(person, "settings")))
        suspend fun pending() = store.pending(person, setOf("settings"), 10, null)
        val old = pending().single()
        val merged = record(person, "settings", secondId, ""","theme":"Dark"""")
        // Changed since it was read, so that change must not be lost.
        store.edit(old.key, listOf(set("theme", "Light")))
        assertFailsWith<IllegalStateException> { store.replaceLocal(old, merged) }
        assertEquals(old.key, store.list(person, "settings").single().key)

        store.replaceLocal(pending().single(), merged)
        assertEquals(listOf(merged), store.list(person, "settings"))
        assertEquals(merged.key, pending().single().key)

        val again = record(person, "settings", secondId, ""","theme":"System"""")
        store.replaceLocal(pending().single(), again)
        assertEquals(listOf(again), store.list(person, "settings"))
        assertEquals(1, pending().size)

        assertFailsWith<IllegalArgumentException> {
            store.replaceLocal(pending().single(), record(collection, "settings"))
        }
    }

    @Test
    fun concurrentEditsOnTheSameRecordBothLand() = runTest {
        val store = newStore()
        val original = record(collection)
        store.saveLocal(listOf(original))

        val first = async { store.edit(original.key, listOf(set("nickname", "Fern"))) }
        val second = async {
            store.edit(
                original.key,
                listOf(JsonEdit.Set(listOf(JsonStep.Field("future"), JsonStep.Field("count")), JsonPrimitive(2))),
            )
        }

        assertTrue(listOf(first, second).awaitAll().all { it != null })
        val final = store.find(original.key)!!.data
        assertEquals(JsonPrimitive("Fern"), final["nickname"])
        assertEquals(JsonPrimitive(2), final["future"]?.jsonObject?.get("count"))
        assertEquals(JsonPrimitive(true), final["future"]?.jsonObject?.get("keep"))
    }

    private val home = signedInCollection("sam", "home")
    private val samSettings = RecordSpace(RecordOwner.Person, "sam")
    private val kinds = setOf("plants", "photos", "settings", "someday")

    /** What two people and someone with no account have here, with nothing waiting for the two. */
    private suspend fun threeOwners(store: SignInStore): List<RawRecord> {
        val sams = listOf(record(home), record(home, "photos"), record(samSettings, "settings"))
        val others = listOf(
            record(signedInCollection("samuel", "home")),
            record(signedInCollection("alex", "home")),
            record(RecordSpace(RecordOwner.Person, "alex"), "settings"),
            record(MainSpaces.collection),
            record(MainSpaces.person, "settings"),
        )
        for (space in (sams + others).map { it.key.space }) store.saveSyncState(space, SyncState(7, "plants"))
        store.saveAll(sams)
        sams.map { it.key.space }.distinct().forEach { store.markSent(store.pending(it, kinds, 10, null)) }
        store.saveAll(others)
        for (person in listOf("sam", "alex")) {
            store.saveDirectory(CollectionDirectory(person, listOf(Membership("home", "Home", CollectionRole.Editor))))
        }
        return others
    }

    /** Waiting changes, changes turned away, and photos and files turned away. */
    private suspend fun SignInStore.counts(space: RecordSpace) =
        onlyHere(space).run { listOf(changes.size, turnedAway.size, media.size) }

    @Test
    fun removingAPersonTakesNothingFromAnyoneElse() = runTest {
        val store = newStore()
        val others = threeOwners(store)
        val media = signedInCollection("sam", "only-images")
        assertEquals(setOf("sam", "alex"), store.people())
        assertTrue(store.removePerson("sam", setOf(media)))

        assertEquals(others.map { it.key.space }.toSet(), store.recordSpaces())
        for (record in others) {
            assertEquals(record, store.find(record.key))
            assertEquals(SyncState(7, "plants"), store.syncState(record.key.space))
            assertEquals(1, store.pending(record.key.space, kinds, 10, null).size)
        }
        assertEquals(setOf("alex"), store.people())
        assertNull(store.syncState(home))
        assertNull(store.syncState(samSettings))
        assertNull(store.directory("sam"))

        // The receipts stay until each space's images are freed.
        assertEquals(setOf(home, samSettings, media), store.removals())
        store.removalDone(home)
        assertEquals(setOf(samSettings, media), store.removals())
        // Nothing is left to remove, and asking twice does no harm.
        assertTrue(store.removePerson("sam", emptySet()))
        assertEquals(others.map { it.key.space }.toSet(), store.recordSpaces())
    }

    @Test
    fun retryingRemovalKeepsTheUploadReceiptUntilCleanupFinishes() = runTest {
        val store = newStore()
        val upload = WaitingItem(record(home, "photos").key, "first-queue-mark")
        assertTrue(store.removePerson("sam", setOf(home), uploads = setOf(upload)))
        assertEquals(setOf(upload), store.removedUploads(home))

        // The app stopped after the image was freed, before its queue entry was cleared.
        // On the next removal the bytes are gone, so the media store no longer lists this space.
        assertTrue(store.removePerson("sam", emptySet()))
        assertTrue(home in store.removals())
        assertEquals(setOf(upload), store.removedUploads(home))
        // A later explicit choice for the same upload replaces the first mark.
        val next = upload.copy(mark = "next-queue-mark")
        assertTrue(store.removePerson("sam", setOf(home), uploads = setOf(next)))
        assertEquals(setOf(next), store.removedUploads(home))
        store.removalDone(home)
        assertTrue(store.removedUploads(home).isEmpty())
    }

    @Test
    fun onlyAPersonsOwnSpacesCanBeRemoved() = runTest {
        val store = newStore()
        val others = threeOwners(store)
        assertFailsWith<IllegalArgumentException> { store.removePerson(MainSpaces.person.id, emptySet()) }
        for (space in listOf(MainSpaces.collection, signedInCollection("alex", "home"))) {
            assertFailsWith<IllegalArgumentException> { store.removePerson("sam", setOf(space)) }
        }
        assertEquals(others.size + 2, store.recordSpaces().size)
        assertTrue(store.removals().isEmpty())
    }

    @Test
    fun aRecordOfAnyKindThatIsStillWaitingStopsTheWholeRemoval() = runTest {
        for (waiting in listOf(record(home, "someday"), record(samSettings, "settings"), record(home, extra = ""","deletedAt":"x""""))) {
            val store = newStore()
            threeOwners(store)
            store.saveLocal(listOf(waiting))
            assertEquals(listOf(1, 0, 0), store.counts(waiting.key.space))
            assertFalse(store.removePerson("sam", emptySet()))
            assertEquals(waiting, store.find(waiting.key))
            assertTrue(store.find(record(home, "photos").key) != null)
            assertTrue("sam" in store.people())
            assertTrue(store.removals().isEmpty())
        }
    }

    @Test
    fun aChangeTheServerTurnedAwayIsRememberedUntilTheServersCopyReplacesIt() = runTest {
        val store = newStore()
        threeOwners(store)
        val plant = record(home)
        store.edit(plant.key, listOf(set("nickname", "Fern")))
        val first = store.pending(home, kinds, 10, null)
        store.edit(plant.key, listOf(set("nickname", "Ivy")))
        // Changed again since, so it is still waiting and hasn't been turned away.
        store.blockPending(first)
        assertEquals(listOf(1, 0, 0), store.counts(home))
        store.blockPending(store.pending(home, kinds, 10, null))
        assertEquals(listOf(0, 1, 0), store.counts(home))
        val blocked = store.pending(home, kinds, 10, null).single()
        assertTrue(blocked.blocked)
        assertEquals(blocked.mark, store.turnedAwayMark(plant.key))
        assertEquals(setOf(WaitingItem(plant.key, blocked.mark)), store.onlyHere(home).blocked)
        assertEquals(0, store.countPending(home, kinds))
        assertFalse(store.removePerson("sam", emptySet()))

        // Changed once more it waits again, and is counted once.
        store.edit(plant.key, listOf(set("nickname", "Palm")))
        store.markSent(listOf(blocked))
        assertEquals(listOf(1, 0, 0), store.counts(home))
        store.blockPending(store.pending(home, kinds, 10, null))
        store.queueAll(home)
        assertEquals(listOf(2, 0, 0), store.counts(home))
        store.blockPending(store.pending(home, kinds, 10, null))
        assertEquals(listOf(0, 2, 0), store.counts(home))
        store.saveFromServer(listOf(ServerCopy(plant, null), ServerCopy(record(home, "photos"), null)))
        assertEquals(listOf(0, 0, 0), store.counts(home))
        assertTrue(store.removePerson("sam", emptySet()))
    }

    @Test
    fun aPhotoTheServerTurnedAwayIsRememberedApartFromItsRecord() = runTest {
        val store = newStore()
        threeOwners(store)
        val photo = record(home, "photos")
        store.noteMediaOnlyHere(listOf(photo.key))
        store.noteMediaOnlyHere(listOf(photo.key))
        assertEquals(listOf(0, 0, 1), store.counts(home))
        store.saveFromServer(listOf(ServerCopy(photo, null)))
        assertEquals(listOf(WaitingItem(photo.key, "")), store.onlyHere(home).media)
        assertEquals(listOf(photo.key), store.mediaOnlyHere(home))
        assertTrue(store.onlyHere(signedInCollection("alex", "home")).media.isEmpty())
        store.removePerson("sam", emptySet())
        assertTrue(store.onlyHere(home).media.isEmpty())
    }

    @Test
    fun aNoteAboutAPhotoGoesWhenTheServerHasItOrItIsQueuedAgainOrItsRecordIsMoved() = runTest {
        val store = newStore()
        threeOwners(store)
        val photo = record(home, "photos").key
        val other = RecordKey(signedInCollection("alex", "home"), "photos", photo.id)
        store.noteMediaOnlyHere(listOf(photo, photo.copy(kind = "files"), other))
        store.forgetMediaOnlyHere(listOf(photo))
        assertEquals(listOf(WaitingItem(photo.copy(kind = "files"), "")), store.onlyHere(home).media)
        store.queueAll(home)
        assertTrue(store.onlyHere(home).media.isEmpty())
        store.noteMediaOnlyHere(listOf(photo))
        store.moveSignedOut(home, signedInCollection("sam", "work"), TimeZone.UTC, false)
        assertTrue(store.onlyHere(home).media.isEmpty())
        assertEquals(1, store.onlyHere(other.space).media.size)
    }

    @Test
    fun whatThePersonAcceptedGoesAndAnythingNewerStopsIt() = runTest {
        val store = newStore()
        val others = threeOwners(store)
        val plant = record(home)
        store.edit(plant.key, listOf(set("nickname", "Fern")))
        val shown = store.onlyHere(home).records.toSet()
        assertFalse(store.removePerson("sam", emptySet()))
        // The same plant changed once more isn't what the person saw.
        store.edit(plant.key, listOf(set("nickname", "Ivy")))
        assertFalse(store.removePerson("sam", emptySet(), shown))
        assertTrue(store.find(plant.key) != null)
        assertTrue(store.removals().isEmpty())

        val upload = WaitingItem(RecordKey(home, "photos", plant.key.id), "queued")
        val foreign = upload.copy(key = upload.key.copy(space = signedInCollection("alex", "home")))
        assertFailsWith<IllegalArgumentException> { store.removePerson("sam", emptySet(), emptySet(), setOf(foreign)) }
        assertTrue(store.removePerson("sam", emptySet(), store.onlyHere(home).records.toSet(), setOf(upload)))
        assertEquals(others.map { it.key.space }.toSet(), store.recordSpaces())
        assertEquals(setOf(upload), store.removedUploads(home))
        assertTrue(store.removedUploads(samSettings).isEmpty())
        // The receipt itself isn't something that waits.
        assertEquals(listOf(0, 0, 0), store.counts(home))
        store.removalDone(home)
        assertTrue(store.removedUploads(home).isEmpty())
    }

    @Test
    fun aRefusedChangeStaysOnTheListButCountsAsTurnedAwayUntilItIsChangedAgain() = runTest {
        val store = newStore()
        threeOwners(store)
        for (key in listOf(record(home).key, record(samSettings, "settings").key)) {
            store.edit(key, listOf(set("x", "1")))
            val pending = store.pending(key.space, kinds, 10, null).single()
            store.noteRefused(listOf(WaitingItem(key, pending.mark)))
            assertEquals(listOf(0, 1, 0), store.counts(key.space))
            assertEquals(1, store.pending(key.space, kinds, 10, null).size)
            assertFalse(store.removePerson("sam", emptySet()))
            store.edit(key, listOf(set("x", "2")))
            assertEquals(listOf(1, 0, 0), store.counts(key.space))
        }
        val change = store.pending(home, kinds, 10, null).single()
        assertEquals(null, store.turnedAwayMark(change.key))
        store.noteRefused(listOf(WaitingItem(change.key, change.mark)))
        assertEquals(change.mark, store.turnedAwayMark(change.key))
        store.blockPending(listOf(change))
        assertEquals(store.onlyHere(home).turnedAway.single().mark, store.turnedAwayMark(change.key))
        store.edit(change.key, listOf(set("x", "3")))
        assertEquals(null, store.turnedAwayMark(change.key))
        val upload = WaitingItem(record(home, "photos").key, "mark")
        store.noteRefusedUploads(listOf(upload))
        assertEquals(setOf(upload), store.onlyHere(home).refusedUploads)
        // What the server refused among uploads doesn't count as a record.
        assertEquals(listOf(1, 0, 0), store.counts(home))
    }
}
