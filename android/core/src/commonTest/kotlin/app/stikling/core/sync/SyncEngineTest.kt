package app.stikling.core.sync

import app.stikling.core.storage.webField

import app.stikling.core.backup.BackupFile
import app.stikling.core.backup.BackupMerge
import app.stikling.core.backup.BackupRestore
import app.stikling.core.goldenVectors
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.model.NotifyDays
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.pots.PotWrites
import app.stikling.core.reminders.DailyReminders
import app.stikling.core.sellers.SellerWrites
import app.stikling.core.settings.SettingsWrites
import app.stikling.core.settings.ThemeMode
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.PendingChange
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner as SpaceOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.RestoreBatch
import app.stikling.core.storage.ServerCopy
import app.stikling.core.storage.WaitingItem
import app.stikling.core.storage.storedUpdatedAt
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private const val person = "abcdef00-1234-4567-89ab-000000000002"
private val home = RecordSpace(SpaceOwner.Collection, "home")
private val personal = RecordSpace(SpaceOwner.Person, person)
private val now = Instant.parse("2026-12-01T10:00:00Z")
private val zone = TimeZone.UTC
private val synced = SyncState(0, SyncKinds.all.joinToString(","))

private class Device : RecordStore {
    override suspend fun <T> withPullLock(block: suspend () -> T): T = block()

    val records = mutableMapOf<RecordKey, RawRecord>()
    val marks = mutableMapOf<RecordKey, String>()
    val states = mutableMapOf<RecordSpace, SyncState>()
    val directories = mutableMapOf<String, CollectionDirectory>()
    private var mark = 0
    var beforeSave: suspend () -> Unit = {}
    var beforeClear: suspend () -> Unit = {}

    override suspend fun find(key: RecordKey) = records[key]
    override suspend fun list(space: RecordSpace, kind: String) =
        records.values.filter { it.key.space == space && it.key.kind == kind }.sortedBy { it.key.id }

    override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
        ids.mapNotNull { find(RecordKey(space, kind, it)) }

    override suspend fun edit(key: RecordKey, edits: List<JsonEdit>) =
        find(key)?.edit(edits)?.also { saveLocal(listOf(it)) }

    override suspend fun saveRestore(
        records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
        batch: RestoreBatch?, checkActive: () -> Unit,
    ) {
        checkActive()
        saveLocal(records)
    }

    override suspend fun saveLocal(records: List<RawRecord>) {
        for (record in records) {
            this.records[record.key] = record
            marks[record.key] = (++mark).toString()
        }
    }

    override suspend fun replaceLocal(change: PendingChange, record: RawRecord) {
        check(marks[change.key] == change.mark)
        records.remove(change.key)
        marks.remove(change.key)
        saveLocal(listOf(record))
    }

    override suspend fun saveFromServer(copies: List<ServerCopy>): Set<RecordKey> {
        beforeSave()
        return copies.mapNotNull { copy ->
            val key = copy.record.key
            if (storedUpdatedAt(find(key)) != copy.expectedUpdatedAt) return@mapNotNull null
            records[key] = copy.record
            marks.remove(key)
            key
        }.toSet()
    }

    override suspend fun pending(space: RecordSpace, kinds: Set<String>, max: Int, after: RecordKey?) =
        marks.keys.filter { it.space == space && it.kind in kinds && (after == null || it.path > after.path) }
            .sortedBy { it.path }.take(max).map { PendingChange(it, marks.getValue(it), records[it]) }

    private val RecordKey.path get() = "$kind/$id"

    override suspend fun isPending(key: RecordKey) = key in marks

    override suspend fun markSent(sent: List<PendingChange>) {
        beforeClear()
        for (entry in sent) if (marks[entry.key] == entry.mark) marks.remove(entry.key)
    }

    override suspend fun blockPending(blocked: List<PendingChange>) {
        beforeClear()
        for (entry in blocked) if (marks[entry.key] == entry.mark) blockedNotes += WaitingItem(entry.key, entry.mark)
    }

    val blockedNotes = mutableListOf<WaitingItem>()
    val refusedNotes = mutableListOf<WaitingItem>()

    override suspend fun noteRefused(changes: List<WaitingItem>) {
        refusedNotes += changes
    }

    override suspend fun queueAll(space: RecordSpace) {
        records.keys.filter { it.space == space }.forEach { marks[it] = (++mark).toString() }
    }

    override suspend fun syncState(space: RecordSpace) = states[space]
    override suspend fun saveSyncState(space: RecordSpace, state: SyncState) { states[space] = state }
    override suspend fun directory(personId: String) = directories[personId]
    override suspend fun saveDirectory(directory: CollectionDirectory) { directories[directory.personId] = directory }
}

private class Server : SyncServer {
    var me = Me(person, listOf(Membership(home.id, "Home", CollectionRole.Editor)))
    var settings: String? = null
    val firstPuts = mutableListOf<Boolean>()
    var put: (String) -> String? = { settings = it; it }
    val calls = mutableListOf<String>()
    val batches = mutableListOf<List<SyncRecord>>()
    val changes = mutableListOf<SyncRecord>()
    var pageSize = SyncRules.BATCH_SIZE
    var onPull: suspend (Long) -> PullResponse = { after ->
        val records = changes.drop(after.toInt()).take(pageSize)
        val next = after + records.size
        PullResponse(records, next, more = next < changes.size, startOver = after > changes.size)
    }
    var onPush: suspend (List<SyncRecord>) -> PushResponse = { batch ->
        changes += batch.map { it.copy(data = SyncRules.asStored(it.kind, it.data, zone), createdBy = person) }
        PushResponse(emptyList(), emptyList())
    }

    override suspend fun getMe(): Me {
        calls += "me"
        return me
    }

    override suspend fun pull(collectionId: String, after: Long): PullResponse {
        calls += "pull $collectionId $after"
        return onPull(after)
    }

    override suspend fun push(collectionId: String, records: List<SyncRecord>): PushResponse {
        calls += "push $collectionId"
        batches += records
        return onPush(records)
    }

    override suspend fun getSettings(): String? {
        calls += "get settings"
        return settings
    }

    override suspend fun putSettings(settings: String, first: Boolean): String? {
        calls += "put settings"
        firstPuts += first
        return put(settings)
    }
}

class SyncEngineTest {
    private val server = Server()
    private val phone = Device()
    private val other = Device()

    private fun engine(device: Device = phone) = SyncEngine(device, server, zone) { now }

    private suspend fun sync(device: Device = phone, role: CollectionRole = CollectionRole.Editor) =
        engine(device).syncCollection(home.id, person, role)

    private fun record(
        n: Int = 1,
        day: Int = 1,
        name: String = "Fern",
        kind: String = "plants",
        space: RecordSpace = home,
        extra: String = "",
    ): RawRecord {
        val id = "550e8400-e29b-41d4-a716-${n.toString().padStart(12, '0')}"
        val date = "2026-11-0${day}T12:00:00Z"
        return RawRecord.read(space, kind, """{"id":"$id","updatedAt":"$date","name":"$name"$extra}""")
    }

    private fun RawRecord.wire() = SyncRecord(key.kind, json)

    private fun cases(name: String) = wireJson.parseToJsonElement(goldenVectors(name)).jsonObject
        .getValue("cases").jsonArray.map { it.jsonObject }


    @Test
    fun aPendingMergeFromAnOlderVersionSurvivesUpload() {
        val json = """{"id":"$person","updatedAt":"$now","deletedAt":"$now","MergedIntoId":"$SETTINGS_ID"}"""
        for (kind in listOf("places", "sellers")) {
            val upload = SyncEngine.forPush(kind, json, person, CollectionRole.Editor)!!
            val stored = SyncRules.asStored(kind, upload.data, zone).recordObject()!!
            assertEquals(JsonPrimitive(SETTINGS_ID), stored["mergedIntoId"])
        }
    }

    @Test
    fun unknownSettingsWithDistinctSpellingsSurviveWhenTheServerHasNeither() = runTest {
        val local = """{"id":"$SETTINGS_ID","updatedAt":"$now","deletedAt":null,"future":1,"Future":2}"""
        val saved = afterFirstRace(local, otherChoices)
        assertEquals(JsonPrimitive(1), saved["future"])
        assertEquals(JsonPrimitive(2), saved["Future"])
    }

    @Test
    fun aRestoredUnknownSettingDoesNotReplaceTheServersChoice() = runTest {
        val local = """{"id":"$SETTINGS_ID","updatedAt":"$now","deletedAt":null,"futureOption":false,"language":"en"}"""
        val theirs = """{"id":"$SETTINGS_ID","updatedAt":"$now","FutureOption":true}"""
        val saved = afterFirstRace(local, theirs)
        assertEquals(JsonPrimitive(true), saved.webField("futureOption"))
        assertEquals(JsonPrimitive("en"), saved["language"])
    }

    @Test
    fun recordsMadeFromAnInterruptedUploadGiveWayWhenTheFirstDeviceFinishes() = runTest {
        val plants = listOf("Oak", "Elm", "Ash").mapIndexed { i, name ->
            record(i + 1, extra = ""","source":"$name"""")
        }
        val batch = record(4, kind = "propagations", extra = ""","container":"Jar"""")
        val ctx = WriteContext(home, now, zone, null) { error("Unexpected id") }
        val editor = CollectionRole.Editor
        val subjects = plants + batch
        phone.saveLocal(subjects)
        server.changes += subjects.map { it.wire() }
        sync(other)
        val batches = other.list(home, "propagations")
        val sellers = SellerWrites(emptyList(), ctx, editor).adoptSources(other.list(home, "plants"), batches)
            .writes.map { (it as RecordWrite.New).record }
        val pot = PotWrites.adoptContainers(batches, emptyList(), ctx, editor).single().record
        val another = PotWrites.adoptContainers(batches + record(5, kind = "propagations",
            extra = ""","container":"Jar""""), emptyList(), ctx, editor).single().record
        assertTrue(SyncRules.replaces(another.json, pot.json, zone))
        assertFalse(SyncRules.replaces(pot.json, another.json, zone))
        fun original(row: RawRecord, fields: String) = RawRecord.read(home, row.key.kind,
            """{"id":"${row.key.id}","updatedAt":"2026-11-02T00:00:00Z",$fields}""")
        val waiting = listOf(
            original(sellers[0], """"name":"Renamed""""),
            original(sellers[1], """"deletedAt":"2026-11-02T00:00:00Z","mergedIntoId":"${sellers[0].key.id}""""),
            original(sellers[2], """"deletedAt":"2026-11-02T00:00:00Z""""),
            original(pot, """"name":"Jar","owned":7"""),
        )
        phone.saveLocal(waiting)
        other.saveLocal(sellers + pot)
        sync(other)
        sync(phone)
        sync(other)
        for (row in waiting) {
            assertEquals(row.data, phone.find(row.key)?.data)
            assertEquals(row.data, other.find(row.key)?.data)
            val stored = server.changes.map { RawRecord.read(home, it.kind, it.data) }.last { it.key == row.key }
            assertEquals(row.data, stored.data)
        }
    }

    @Test
    fun returningDeletionVectorsPullOnceAndKeepTheWinningCopy() = runTest {
        val vectors = cases("returning-deletion")
        assertTrue(vectors.isNotEmpty())
        for (row in vectors) {
            val name = row["name"].string
            val input = row.getValue("input").jsonObject
            val expected = row.getValue("expected").jsonObject
            val kind = input.getValue("kind").jsonPrimitive.content
            val current = RawRecord.read(home, kind, input.getValue("current").toString())
            val device = Device()
            device.states[home] = synced
            device.records[current.key] = current
            server.changes.clear()
            server.changes += SyncRecord(kind, input.getValue("incoming").toString())
            assertEquals(expected.getValue("received").jsonPrimitive.int, sync(device).received, name)
            assertEquals(expected["kept"], device.find(current.key)?.data, name)
            assertTrue(device.marks.isEmpty(), name)
        }
        assertEquals(vectors.size, server.calls.size)
    }

    @Test
    fun everyRoleVectorChecksPermissionAndWhatLeavesTheDevice() = runTest {
        val vectors = cases("may-send")
        assertTrue(vectors.isNotEmpty())
        for (row in vectors) {
            val input = row.getValue("input").jsonObject
            val kind = input.getValue("kind").jsonPrimitive.content
            val data = input.getValue("data")
            val who = input.getValue("personId").jsonPrimitive.content
            for (role in CollectionRole.entries) {
                val name = "${row["name"]} $role"
                val expected = row.getValue("expected").jsonObject.getValue(role.name).jsonPrimitive.boolean
                val upload = SyncEngine.forPush(kind, data.toString(), who, role)
                assertEquals(if (expected) SyncRecord(kind, data.toString()) else null, upload, name)
                val device = Device()
                server.changes.clear()
                server.batches.clear()
                server.settings = null
                when {
                    data !is JsonObject -> assertFailsWith<IllegalArgumentException>(name) {
                        RawRecord.read(home, kind, data.toString())
                    }
                    kind == SyncKinds.SETTINGS -> {
                        device.saveLocal(listOf(RawRecord.read(personal, kind, data.toString())))
                        server.me = Me(who, listOf(Membership(home.id, "Home", role)))
                        assertEquals(1, engine(device).syncAll().settings.sent, name)
                        assertEquals(data.toString(), server.settings, name)
                        assertTrue(server.batches.isEmpty(), name)
                    }
                    else -> {
                        val record = RawRecord.read(home, kind, data.toString())
                        device.saveLocal(listOf(record))
                        val result = engine(device).syncCollection(home.id, who, role)
                        val known = SyncKinds.isCollection(kind)
                        assertEquals(if (known && expected) 1 else 0, result.sent, name)
                        assertEquals(if (known && !expected) 1 else 0, result.blocked, name)
                        assertEquals(!known || !expected, record.key in device.marks, name)
                        assertEquals(known && expected, server.batches.isNotEmpty(), name)
                        assertEquals(data, device.find(record.key)?.data, name)
                    }
                }
            }
        }
    }

    @Test
    fun firstSyncMergesExistingRecordsThenOnlyChangesTravel() = runTest {
        val a = record()
        val b = record(2)
        phone.records[a.key] = a
        other.records[b.key] = b
        assertEquals(SyncResult(0, 1, 0), sync())
        assertEquals(SyncResult(1, 1, 0), sync(other))
        assertEquals(SyncResult(1, 0, 0), sync())
        assertEquals(b.json, phone.find(b.key)?.json)
        assertEquals(a.json, other.find(a.key)?.json)
        assertEquals(SyncResult(0, 0, 0), sync())
        val edited = record(day = 2)
        other.saveLocal(listOf(edited))
        assertEquals(1, sync(other).sent)
        assertEquals(1, sync().received)
        assertEquals(edited.json, phone.find(a.key)?.json)
        assertTrue(phone.marks.isEmpty())
    }

    @Test
    fun localEditBeatsThePreviousCopyEvenWhenTheClockIsHoursBehind() = runTest {
        val previous = now + SyncRules.maxAhead
        val next = SyncRules.nextUpdatedAt(previous, now)
        assertEquals(previous + 100.nanoseconds, next)
        assertEquals(now, SyncRules.nextUpdatedAt(now - 5.minutes, now))
        val plant = record()
        fun at(stamp: Instant) = plant.edit(listOf(JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), JsonPrimitive(stamp.toString()))))
        server.changes += at(previous).wire()
        phone.saveLocal(listOf(at(next)))
        assertEquals(SyncResult(0, 1, 0), sync())
        assertEquals(at(next).wire(), server.batches.single().single())
    }

    @Test
    fun aLocalEditCanCorrectATimestampTooFarInTheFuture() = runTest {
        val future = now + 365.days
        val corrected = SyncRules.nextUpdatedAt(future, now)
        assertEquals(now, corrected)
        val plant = record()
        val path = listOf(JsonStep.Field("updatedAt"))
        phone.saveLocal(listOf(plant.edit(listOf(JsonEdit.Set(path, JsonPrimitive(future.toString()))))))
        server.onPush = { batch ->
            val problem = SyncRules.problem(batch.single().data, now, zone)
            PushResponse(emptyList(), listOfNotNull(problem?.let { RefusedRecord(0, it) }))
        }
        assertEquals(1, sync().refused)
        phone.edit(plant.key, listOf(JsonEdit.Set(path, JsonPrimitive(corrected.toString()))))
        assertEquals(SyncResult(0, 1, 0), sync())
        assertTrue(phone.marks.isEmpty())
    }

    @Test
    fun newerOfflineEditWinsAndOlderOneGivesWayWithoutAPush() = runTest {
        val newer = record(day = 3)
        val older = record(day = 1)
        server.changes += record(day = 2).wire()
        phone.saveLocal(listOf(newer))
        other.saveLocal(listOf(older))
        assertEquals(SyncResult(0, 1, 0), sync())
        assertEquals(SyncResult(1, 0, 0), sync(other))
        assertEquals(newer.json, other.find(older.key)?.json)
        assertTrue(other.marks.isEmpty())
    }

    @Test
    fun pushAppliesANewerServerCopyAndCountsItAsReceived() = runTest {
        val winner = record(day = 2)
        phone.saveLocal(listOf(record()))
        server.onPush = { PushResponse(listOf(winner.wire()), emptyList()) }
        assertEquals(SyncResult(1, 1, 0), sync())
        assertEquals(winner.json, phone.find(winner.key)?.json)
        assertTrue(phone.marks.isEmpty())
    }

    @Test
    fun deletionSpreadsStrippedAndBackupBringsItBackOnBothDevices() = runTest {
        val plant = record()
        phone.saveLocal(listOf(plant))
        sync()
        sync(other)
        val at = JsonPrimitive("2026-11-02T12:00:00Z")
        val deleted = phone.edit(plant.key, listOf(
            JsonEdit.Set(listOf(JsonStep.Field("deletedAt")), at),
            JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), at),
        ))!!
        sync()
        assertEquals(0, sync().received)
        assertEquals(deleted.json, phone.find(plant.key)?.json)
        assertEquals(1, sync(other).received)
        val stripped = other.find(plant.key)!!.data
        assertEquals(at, stripped["deletedAt"])
        assertFalse("name" in stripped)
        val restored = BackupMerge.merge(
            listOf(deleted), listOf(plant), now,
            { RecordStamp.read(it.json, zone)!! },
            withUpdatedAt = { value, stamp -> value.edit(listOf(JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), JsonPrimitive(stamp.toString())))) },
        )
        phone.saveLocal(restored.toSave)
        assertEquals(1, sync().sent)
        assertEquals(1, sync(other).received)
        assertEquals(restored.toSave.single().json, other.find(plant.key)?.json)
    }

    @Test
    fun aRemovedOwnKindReachesTheOtherDevicesWithItsLastName() = runTest {
        val kinds = listOf("ownCareKinds", "ownMeasureKinds").map { record(name = "Misted", kind = it, extra = ""","isLength":true""") }
        phone.saveLocal(kinds)
        sync()
        sync(other)
        val at = JsonPrimitive("2026-11-02T12:00:00Z")
        for (kind in kinds) phone.edit(kind.key, listOf(
            JsonEdit.Set(listOf(JsonStep.Field("name")), JsonPrimitive("Fogged")),
            JsonEdit.Set(listOf(JsonStep.Field("deletedAt")), at),
            JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), at),
        ))
        sync()
        assertEquals(2, sync(other).received)
        for (kind in kinds) {
            val here = other.find(kind.key)!!
            assertEquals(setOf("id", "updatedAt", "deletedAt", "name"), here.data.keys)
            assertEquals(mapOf(kind.key.id to "Fogged"), MeasurementForm.kindNames(listOf(here)))
        }
        assertEquals(0, sync(other).sent)
        assertEquals(0, sync().received)
    }

    @Test
    fun tiesConvergeAndEquivalentJsonDoesNotReplaceTheLocalText() = runTest {
        val a = record(name = "Aloe")
        val z = record(name = "Zamioculcas")
        phone.saveLocal(listOf(a))
        other.saveLocal(listOf(z))
        sync()
        sync(other)
        sync()
        assertEquals(z.json, phone.find(a.key)?.json)
        assertEquals(z.json, other.find(a.key)?.json)
        assertTrue(phone.marks.isEmpty() && other.marks.isEmpty())
        val alternate = """{"name":"\u005Aamioculcas", "updatedAt":"2026-11-01T12:00:00Z", "id":"${a.key.id}"}"""
        server.changes += SyncRecord("plants", alternate)
        assertEquals(0, sync().received)
        assertEquals(z.json, phone.find(a.key)?.json)
    }

    @Test
    fun unknownNestedFieldsAndDuplicateKeysSurviveAnUneditedRoundTrip() = runTest {
        val extra = ""","steps":[{"unknown":1,"unknown":2}],"ingredients":[{"quantity":1.00,"future":[null]}]"""
        val records = listOf("soilMixes", "treatmentPlans", "files").map { record(kind = it, extra = extra) }
        phone.saveLocal(records)
        assertEquals(3, sync().sent)
        assertEquals(3, sync(other).received)
        for (record in records) assertEquals(record.json, other.find(record.key)?.json)
    }

    @Test
    fun concurrentEditSurvivesPullAndIsSentInstead() = runTest {
        val original = record()
        val latest = record(day = 3)
        phone.records[original.key] = original
        server.changes += record(day = 2).wire()
        phone.beforeSave = { phone.saveLocal(listOf(latest)) }
        assertEquals(SyncResult(1, 1, 0), sync())
        assertEquals(latest.wire(), server.batches.single().single())
        assertEquals(latest.json, phone.find(original.key)?.json)
    }

    @Test
    fun concurrentEditSurvivesBothAcknowledgementAndRoleBlock() = runTest {
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Editor)) {
            val device = Device()
            val latest = record(day = 2)
            device.saveLocal(listOf(record()))
            device.beforeClear = { device.saveLocal(listOf(latest)) }
            sync(device, role)
            assertEquals(latest.key, device.marks.keys.single())
            assertEquals(latest.json, device.find(latest.key)?.json)
        }
    }

    @Test
    fun pullPagesAdvanceEvenPastUnknownAndBrokenRecords() = runTest {
        server.pageSize = 2
        server.changes += SyncRecord("plants", "{}")
        server.changes += record(kind = "future").wire()
        server.changes += (1..5).map { record(it).wire() }
        assertEquals(5, sync().received)
        assertEquals(listOf("pull home 0", "pull home 2", "pull home 4", "pull home 6"), server.calls)
        assertEquals(5, phone.records.size)
        assertEquals(synced.copy(cursor = 7), phone.states[home])
    }

    @Test
    fun changedKindsRestartThePullWithoutQueueingLocalRecords() = runTest {
        val local = record()
        phone.records[local.key] = local
        phone.states[home] = SyncState(1, "plants,settings")
        server.changes += record(2).wire()
        assertEquals(SyncResult(1, 0, 0), sync())
        assertEquals(synced.copy(cursor = 1), phone.states[home])
    }

    @Test
    fun serverRollbackQueuesEverythingAndRestartsAtZero() = runTest {
        phone.saveLocal(listOf(record()))
        sync()
        sync()
        server.changes.clear()
        server.calls.clear()
        assertEquals(SyncResult(0, 1, 0), sync())
        assertEquals(listOf("pull home 1", "pull home 0", "push home"), server.calls)
        assertEquals(listOf(record().wire()), server.batches.last())
    }

    @Test
    fun whatTheServerAlreadyHasIsNotHeldBackByTheRole() = runTest {
        // The push reached the server and its answer was lost, or the server asked to start over.
        val at = ""","deletedAt":"2026-11-01T12:00:00Z","notes":"Kept here""""
        val own = listOf(record(1), record(2, extra = at), record(3, kind = "ownCareKinds", extra = at))
        phone.saveLocal(own)
        server.changes += own.map { SyncRecord(it.key.kind, SyncRules.asStored(it.key.kind, it.json, zone)) }
        assertEquals(SyncResult(0, 0, 0), sync(role = CollectionRole.Viewer))
        assertTrue(phone.marks.isEmpty() && phone.blockedNotes.isEmpty())
        for (record in own) assertEquals(record.json, phone.find(record.key)?.json)

        // The server keeps the last name of a removed kind, so another name still waits.
        phone.saveLocal(listOf(record(3, name = "Aloe", kind = "ownCareKinds", extra = at)))
        phone.states[home] = synced
        assertEquals(1, sync(role = CollectionRole.Viewer).blocked)
    }

    @Test
    fun theServersAuthorIsTakenOnATie() = runTest {
        val photo = record(kind = "photos", extra = ""","createdBy":null""")
        phone.saveLocal(listOf(photo))
        server.changes += photo.wire().copy(createdBy = person)
        assertEquals(1, sync(role = CollectionRole.Helper).received)
        assertEquals(JsonPrimitive(person), phone.find(photo.key)!!.data["createdBy"])
        assertTrue(phone.marks.isEmpty() && phone.blockedNotes.isEmpty())
        phone.states[home] = synced
        assertEquals(0, sync(role = CollectionRole.Helper).received)
    }

    @Test
    fun aLongPullReachesTheLastRecordInOneSync() = runTest {
        server.pageSize = 1
        server.changes += (1..105).map { record(it).wire() }
        val result = sync()
        assertEquals(105, result.received)
        assertEquals(105L, phone.states[home]?.cursor)
        assertEquals(record(105).json, phone.find(record(105).key)?.json)
        assertFalse(result.more)
    }

    @Test
    fun aStalledPullStillSendsLocalEditsWithoutRepeatingTheSameRequest() = runTest {
        phone.states[home] = synced.copy(cursor = 3)
        phone.saveLocal(listOf(record()))
        server.onPull = { PullResponse(emptyList(), it, true) }
        val result = sync()
        assertEquals(1, result.sent)
        assertTrue(result.more)
        assertEquals(listOf("pull home 3", "push home"), server.calls)
    }

    @Test
    fun aSecondRequestToStartOverWaitsForTheNextSync() = runTest {
        phone.states[home] = synced.copy(cursor = 3)
        phone.saveLocal(listOf(record()))
        server.onPull = { PullResponse(emptyList(), 0, more = true, startOver = true) }
        val result = sync()
        assertEquals(1, result.sent)
        assertTrue(result.more)
        assertEquals(listOf("pull home 3", "pull home 0", "push home"), server.calls)
    }

    @Test
    fun endlessEmptyPagesStopEvenIfTheServerAdvancesTheCursorAndPushStillRuns() = runTest {
        server.onPull = { PullResponse(emptyList(), it + 1, true) }
        phone.saveLocal(listOf(record()))
        val result = sync()
        assertEquals(1, result.sent)
        assertTrue(result.more)
        assertEquals(100L, phone.states[home]?.cursor)
        assertEquals(101, server.calls.size)
        server.onPull = { PullResponse(emptyList(), it, false) }
        assertFalse(sync().more)
    }

    @Test
    fun aRepeatedPageOfPendingChangesIsNotCountedTwice() = runTest {
        val batch = List(SyncRules.BATCH_SIZE) { PendingChange(record().key, "mark", null, unreadable = true) }
        var rounds = 0
        val store = object : RecordStore by phone {
            override suspend fun pending(space: RecordSpace, kinds: Set<String>, max: Int, after: RecordKey?) =
                batch.also { rounds++ }
        }
        val result = SyncEngine(store, server, zone) { now }.syncCollection(home.id, person, CollectionRole.Editor)
        assertTrue(result.more)
        assertEquals(2, rounds)
        assertEquals(SyncRules.BATCH_SIZE, result.refused)
    }

    @Test
    fun aPendingRecordAfterOneHundredFullPagesOfRefusalsStillTravels() = runTest {
        val refused = 100 * SyncRules.BATCH_SIZE
        val last = record(refused + 1)
        val store = object : RecordStore by phone {
            override suspend fun pending(space: RecordSpace, kinds: Set<String>, max: Int, after: RecordKey?): List<PendingChange> {
                val start = after?.id?.substringAfterLast('-')?.toInt() ?: 0
                return (start + 1..minOf(start + max, refused + 1)).map { n ->
                    if (n == refused + 1) PendingChange(last.key, "pending", last)
                    else {
                        val id = "550e8400-e29b-41d4-a716-${n.toString().padStart(12, '0')}"
                        PendingChange(last.key.copy(id = id), "unreadable", null, unreadable = true)
                    }
                }
            }
        }
        val result = SyncEngine(store, server, zone) { now }.syncCollection(home.id, person, CollectionRole.Editor)
        assertEquals(1, result.sent)
        assertEquals(refused, result.refused)
        assertEquals(listOf(last.wire()), server.batches.single())
        assertFalse(result.more)
    }

    @Test
    fun aFailedPageIsFetchedAgainFromTheLastSavedCursor() = runTest {
        server.pageSize = 1
        server.changes += listOf(record().wire(), record(2).wire())
        phone.beforeSave = { if (phone.records.isNotEmpty()) error("Write failed") }
        assertFailsWith<IllegalStateException> { sync() }
        assertEquals(1L, phone.states[home]?.cursor)
        phone.beforeSave = {}
        assertEquals(SyncResult(1, 0, 0), sync())
        assertEquals(listOf("pull home 0", "pull home 1", "pull home 1"), server.calls)
    }

    @Test
    fun aCollectionDoesNotImportOrPushPersonalSettings() = runTest {
        val settings = record(kind = "settings")
        server.changes += settings.wire()
        phone.saveLocal(listOf(settings))
        assertEquals(SyncResult(0, 0, 0), sync())
        assertEquals(settings.key, phone.marks.keys.single())
        assertTrue(server.batches.isEmpty())
        assertNull(server.settings)
        assertEquals(SyncResult(0, 0, 0), sync(other))
        assertTrue(other.records.isEmpty())
    }

    @Test
    fun cancellationStopsPaging() = runTest {
        server.onPull = {
            currentCoroutineContext().cancel()
            PullResponse(emptyList(), it + 1, true)
        }
        assertFailsWith<CancellationException> { coroutineScope { sync() } }
        assertEquals(1, server.calls.size)
    }

    @Test
    fun fullBatchOfRefusalsDoesNotStarveLaterChangesOrRetryUntilNextSync() = runTest {
        val records = (1..SyncRules.BATCH_SIZE + 5).map { record(it) }
        phone.saveLocal(records)
        server.onPush = { batch ->
            val refused = if (server.batches.size == 1) batch.indices.map { RefusedRecord(it, "late") } else emptyList()
            PushResponse(emptyList(), refused)
        }
        assertEquals(SyncResult(0, 5, 500), sync())
        assertEquals(listOf(500, 5), server.batches.map { it.size })
        assertEquals(records.take(500).map { it.key }.toSet(), phone.marks.keys)
        assertEquals(SyncResult(0, 500, 0), sync())
        assertTrue(phone.marks.isEmpty())
    }

    @Test
    fun wholePagesBlockedByTheRoleDoNotHideLaterChangesOrRepeatWithinARun() = runTest {
        val plants = (1..2 * SyncRules.BATCH_SIZE).map { record(it) }
        val note = record(kind = "timeline", extra = ""","kind":"Note","createdBy":"$person"""")
        phone.saveLocal(plants + note)
        server.onPush = { PushResponse(emptyList(), emptyList()) }

        assertEquals(SyncResult(0, 1, 0, plants.size), sync(role = CollectionRole.Helper))
        assertEquals(listOf(note.wire()), server.batches.single())
        assertEquals(SyncResult(0, 0, 0, plants.size), sync(role = CollectionRole.Helper))
        assertEquals(1, server.batches.size)
        assertEquals(SyncResult(0, plants.size, 0), sync())
        assertEquals(plants.map { it.wire() }, server.batches.drop(1).flatten())
        assertTrue(phone.marks.isEmpty())
    }

    @Test
    fun helperRefusalsBlockOnlyThoseEntriesWithTheFirstReasonForEachIndex() = runTest {
        val logs = (1..4).map { record(it, kind = "careLogs", extra = ""","createdBy":"$person"""") }
        val plant = record()
        phone.saveLocal(logs + plant)
        server.onPush = {
            PushResponse(emptyList(), listOf(
                RefusedRecord(0, "A helper can't change this kind of record."),
                RefusedRecord(0, "late"),
                RefusedRecord(1, "Only the person who added it can change it."),
                RefusedRecord(2, "late"),
            ))
        }
        assertEquals(SyncResult(0, 1, 1, 3), sync(role = CollectionRole.Helper))
        assertEquals(logs.map { it.wire() }, server.batches.single())
        val waiting = logs.take(3) + plant
        assertEquals(waiting.map { it.key }.toSet(), phone.marks.keys)
        fun note(record: RawRecord) = WaitingItem(record.key, phone.marks.getValue(record.key))
        assertEquals(setOf(note(logs[0]), note(logs[1]), note(plant)), phone.blockedNotes.toSet())
        // The first two were turned down although a helper should have been able to send them.
        assertEquals(setOf(note(logs[0]), note(logs[1]), note(logs[2])), phone.refusedNotes.toSet())
        assertEquals(5, phone.records.size)

        server.onPush = { PushResponse(emptyList(), emptyList()) }
        assertEquals(SyncResult(0, 4, 0), sync())
        assertEquals(waiting.map { it.wire() }, server.batches.last())
        assertTrue(phone.marks.isEmpty())
    }

    @Test
    fun creatorComesFromTheEnvelopeOnlyForHelperKinds() = runTest {
        for (kind in HelperSync.kinds) {
            val mine = record(kind = kind, extra = ""","kind":"Note","createdBy":"wrong"""")
            server.changes += mine.wire().copy(createdBy = person.uppercase())
            server.changes += record(2, kind = kind, extra = ""","createdBy":"wrong"""").wire()
        }
        server.changes += record().wire()
        sync(role = CollectionRole.Helper)
        assertFalse("createdBy" in phone.find(record().key)!!.data)
        for (kind in HelperSync.kinds) {
            val (mine, unknown) = phone.list(home, kind)
            assertEquals(person, mine.data["createdBy"].string)
            assertEquals(JsonNull, unknown.data["createdBy"])
            phone.edit(mine.key, listOf(JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), JsonPrimitive(now.toString()))))
        }
        assertEquals(4, sync(role = CollectionRole.Helper).sent)
    }

    @Test
    fun missingRecordIsClearedWithoutSendingOrDropping() = runTest {
        phone.marks[record().key] = "old"
        assertEquals(SyncResult(0, 0, 0), sync())
        assertTrue(phone.marks.isEmpty())
    }

    @Test
    fun settingsMergeAcrossDevicesAndRefusedSettingsStayPending() = runTest {
        val dark = record(kind = "settings", space = personal, name = "Dark")
        val light = record(kind = "settings", space = personal, name = "Light", day = 2)
        phone.records[dark.key] = dark
        server.put = { null }
        assertEquals(SyncResult(0, 0, 1), engine().syncSettings(person))
        assertEquals(dark.key, phone.marks.keys.single())
        assertEquals(phone.marks.map { WaitingItem(it.key, it.value) }, phone.refusedNotes)
        server.put = { server.settings = it; it }
        assertEquals(SyncResult(0, 1, 0), engine().syncSettings(person))
        other.saveLocal(listOf(light))
        assertEquals(SyncResult(0, 1, 0), engine(other).syncSettings(person))
        assertEquals(SyncResult(1, 0, 0), engine().syncSettings(person))
        assertEquals(light.json, phone.find(dark.key)?.json)
        assertTrue(server.batches.isEmpty())
    }

    @Test
    fun firstSettingsRaceReplaysOnlyTheKeysThePhoneEdited() = runTest {
        val id = app.stikling.core.model.SETTINGS_ID
        val local = """{"id":"$id","createdAt":"$now","updatedAt":"$now","notifyAt":"09:30:00","notifyWeekdays":null,"notifyOn":"EveryDay","highContrast":true}"""
        val remote = """{"id":"$id","createdAt":"2026-10-01T10:00:00Z","updatedAt":"$now",
            "theme":"Dark","notifyOn":"Picked","highContrast":false,"notifyWeekdays":["Monday"],"future":{"items":[1,{"x":true}]}}"""
        phone.saveLocal(listOf(RawRecord.read(personal, SyncKinds.SETTINGS, local)))
        server.put = {
            if (server.settings == null) {
                server.settings = remote
                throw SyncHttpException(412)
            }
            server.settings = it
            it
        }

        assertEquals(SyncResult(1, 1, 0), engine().syncSettings(person))

        assertEquals(listOf(true, false), server.firstPuts)
        assertEquals(listOf("get settings", "put settings", "get settings", "put settings"), server.calls)
        val merged = phone.list(personal, SyncKinds.SETTINGS).single()
        assertEquals(merged.json, server.settings)
        assertEquals(JsonPrimitive("09:30:00"), merged.data["notifyAt"])
        assertEquals(JsonNull, merged.data["notifyWeekdays"])
        assertEquals(JsonPrimitive("EveryDay"), merged.data["notifyOn"])
        assertEquals(JsonPrimitive(true), merged.data["highContrast"])
        val changed = setOf("notifyAt", "notifyWeekdays", "notifyOn", "highContrast", "updatedAt")
        assertEquals(remote.recordObject()!! - changed, merged.data - changed)
        assertTrue(RecordStamp.read(merged.json, zone)!!.updatedAt > now)
        assertTrue(phone.marks.isEmpty())
    }

    @Test
    fun firstSyncKeepsAnExplicitEasyDayChoiceAndIgnoresAWebDefault() = runTest {
        val remote = """{"id":"$SETTINGS_ID","createdAt":"2026-10-01T10:00:00Z","updatedAt":"$now",
            "theme":"Dark","easyDay":"2026-11-30","future":{"items":[1,{"x":true}]}}"""
        val original = remote.recordObject()!! - "updatedAt"
        val local = """{"id":"$SETTINGS_ID","createdAt":"$now","updatedAt":"$now","easyDay":"""
        for (choice in listOf(JsonPrimitive("2026-12-02"), JsonNull)) {
            assertEquals(original + ("easyDay" to choice), afterFirstRace("$local$choice}", remote) - "updatedAt")
        }
        val fromWeb = """${local}null,"deletedAt":null}"""
        assertEquals(original, afterFirstRace(fromWeb, remote) - "updatedAt")
    }

    @Test
    fun everySettingHasItsDefault() {
        val untouched = cases("first-settings").first { it["name"].string == "only defaults here" }
        val local = untouched.getValue("input").jsonObject.getValue("local").jsonObject
        assertEquals(local - SyncRules.keptWhenDeleted.toSet(), settingDefaults)
    }

    @Test
    fun firstSettingsThatHoldEveryFieldOnlyAddWhatDiffersFromTheDefaults() = runTest {
        for (case in cases("first-settings")) {
            val name = case["name"].string
            val input = case.getValue("input").jsonObject
            val local = input.getValue("local").toString()
            val device = Device()
            val api = Server()
            device.saveLocal(listOf(RawRecord.read(personal, SyncKinds.SETTINGS, local)))
            api.put = {
                if (api.settings == null) {
                    api.settings = input.getValue("theirs").toString()
                    throw SyncHttpException(412)
                }
                api.settings = it
                it
            }

            SyncEngine(device, api, zone) { now }.syncSettings(person)

            assertEquals(case.getValue("expected").jsonObject - "updatedAt", api.settings!!.recordObject()!! - "updatedAt", name)
            assertEquals(api.settings, device.list(personal, SyncKinds.SETTINGS).single().json, name)
        }
    }

    /** Sync [local] as the first settings while another device gets [theirs] to the server first. */
    private suspend fun afterFirstRace(local: String, theirs: String): JsonObject {
        val device = Device()
        val api = Server()
        device.saveLocal(listOf(RawRecord.read(personal, SyncKinds.SETTINGS, local)))
        api.put = {
            if (api.settings == null) {
                api.settings = theirs
                throw SyncHttpException(412)
            }
            api.settings = it
            it
        }
        SyncEngine(device, api, zone) { now }.syncSettings(person)
        assertTrue(device.marks.isEmpty())
        assertEquals(api.settings, device.list(personal, SyncKinds.SETTINGS).single().json)
        return api.settings!!.recordObject()!!
    }

    private val otherChoices = """{"id":"$SETTINGS_ID","createdAt":"$now","updatedAt":"$now","deletedAt":null,
        "theme":"Dark","photoReminder":true,"dailyRound":true,"language":"da","notifyOn":"Picked"}"""

    @Test
    fun aSettingPickedOnThePhoneIsTheOnlyOneToMoveAlsoWhenItIsTheDefault() = runTest {
        val context = WriteContext(personal, now, zone, person) { error("No id is needed.") }
        val theirs = otherChoices.recordObject()!!

        val first = (SettingsWrites(context, null).setTheme(ThemeMode.System) as RecordWrite.New).record
        assertEquals(theirs - "updatedAt" + ("theme" to JsonPrimitive("System")), afterFirstRace(first.json, otherChoices) - "updatedAt")

        // With both of these set, the record must still not be taken for one from the web.
        val both = first.edit((SettingsWrites(context, first).setPhotoReminder(false) as RecordWrite.Edit).edits)
        val picked = mapOf("theme" to JsonPrimitive("System"), "photoReminder" to JsonPrimitive(false))
        assertEquals(theirs - "updatedAt" + picked, afterFirstRace(both.json, otherChoices) - "updatedAt")
    }

    @Test
    fun pickingTheDefaultOnThisPhoneWinsOverBothSpellingsOfTheRemoteSetting() = runTest {
        val ctx = WriteContext(personal, now, zone, person) { error("No id is needed.") }
        val first = (SettingsWrites(ctx, null).setTheme(ThemeMode.System) as RecordWrite.New).record
        val theirs = """{"id":"$SETTINGS_ID","updatedAt":"$now","theme":"Dark","Theme":"Light","language":"da","future":42}"""

        val result = afterFirstRace(first.json, theirs)

        assertEquals(JsonPrimitive("System"), result.webField("theme"))
        assertEquals(JsonPrimitive("System"), result["theme"])
        assertFalse("Theme" in result)
        assertEquals(JsonPrimitive("da"), result["language"])
        assertEquals(JsonPrimitive(42), result["future"])
        // A whole record restored with an older member spelling is not an explicit default choice.
        val restored = """{"id":"$SETTINGS_ID","createdAt":"$now","updatedAt":"$now","DeletedAt":null,"theme":"System"}"""
        assertEquals(JsonPrimitive("Dark"), afterFirstRace(restored, otherChoices)["theme"])
        val numbered = restored.replace("\"System\"", "0")
        assertEquals(JsonPrimitive("Dark"), afterFirstRace(numbered, otherChoices)["theme"])
    }

    @Test
    fun aRecordFromAnOlderWebVersionKeepsItsChoicesAndTheOtherDevices() = runTest {
        // The first web version knew two settings. Its default theme can't be told from an untouched one.
        val old = """{"id":"$SETTINGS_ID","createdAt":"$now","updatedAt":"$now","deletedAt":null,"theme":"System","photoReminder":true}"""
        val theirs = otherChoices.replace("\"photoReminder\":true", "\"photoReminder\":false")
        val merged = afterFirstRace(old, theirs)
        assertEquals(theirs.recordObject()!! - "updatedAt" + ("photoReminder" to JsonPrimitive(true)), merged - "updatedAt")
    }

    @Test
    fun firstSettingsGetTheSameDateInEverySpelling() = runTest {
        val local = """{"id":"$SETTINGS_ID","createdAt":"$now","updatedAt":"$now","deletedAt":null,"theme":"System","photoReminder":true}"""
        val theirs = """{"id":"$SETTINGS_ID","createdAt":"$now","updatedAt":"$now","deletedAt":null,"theme":"Dark","UpdatedAt":"$now"}"""

        val merged = afterFirstRace(local, theirs)

        assertEquals(JsonPrimitive(true), merged["photoReminder"])
        assertTrue(RecordStamp.read(merged, zone)!!.updatedAt > now)
        assertEquals(merged["updatedAt"], merged["UpdatedAt"])
    }

    @Test
    fun firstSettingsAreDatedPastEverySpellingOfTheServersTime() = runTest {
        val local = """{"id":"$SETTINGS_ID","createdAt":"$now","updatedAt":"$now","deletedAt":null,"theme":"System","photoReminder":true}"""
        val theirs = """{"id":"$SETTINGS_ID","createdAt":"$now","updatedAt":"$now","deletedAt":null,"theme":"Dark","UpdatedAt":"${now + 1.minutes}"}"""

        val merged = afterFirstRace(local, theirs)

        assertTrue(RecordStamp.read(merged, zone)!!.updatedAt > now + 1.minutes)
    }

    @Test
    fun firstSettingsUnderAnotherIdLeaveOnlyTheMergedRecord() = runTest {
        assertEquals(SyncResult(0, 0, 0), engine().syncSettings(person))
        val json = """{"id":"$SETTINGS_ID","createdAt":"$now","updatedAt":"$now","notifyAt":"09:30:00"}"""
        phone.saveLocal(listOf(RawRecord.read(personal, SyncKinds.SETTINGS, json)))
        server.settings = """{"id":"$person","updatedAt":"$now","theme":"Dark"}"""

        engine().syncSettings(person)

        val merged = phone.list(personal, SyncKinds.SETTINGS).single()
        assertEquals(person, merged.key.id)
        assertEquals(JsonPrimitive("09:30:00"), merged.data["notifyAt"])
        assertEquals(merged.json, server.settings)
        assertTrue(phone.marks.isEmpty())
    }

    @Test
    fun aTimePickedOnAnotherDeviceWinsOverTheFallbackAfterARecheck() = runTest {
        val engine = engine()
        phone.saveSyncState(personal, synced.copy(cursor = 1))
        val reminders = DailyReminders(phone, personal, home, zone) { engine.pullSettings(personal) }
        assertEquals(LocalTime(8, 0), reminders.ensureTime())
        assertEquals(2L, phone.syncState(personal)?.cursor)
        reminders.setDays(NotifyDays.RoundDays, now)
        server.put = {
            if (server.settings == null) {
                server.settings = """{"id":"$SETTINGS_ID","updatedAt":"$now","notifyAt":"14:00:00"}"""
                throw SyncHttpException(412)
            }
            server.settings = it
            it
        }
        assertEquals(SyncResult(1, 1, 0), engine.syncSettings(person))
        assertEquals(listOf(true, false), server.firstPuts)
        assertEquals("14:00:00", reminders.settings().notifyAt)
        assertEquals(NotifyDays.RoundDays, reminders.settings().notifyOn)
    }

    @Test
    fun failedRetryKeepsTheMergedRecordPending() = runTest {
        val id = app.stikling.core.model.SETTINGS_ID
        val local = """{"id":"$id","updatedAt":"$now","notifyAt":"09:30:00"}"""
        phone.saveLocal(listOf(RawRecord.read(personal, SyncKinds.SETTINGS, local)))
        server.put = {
            if (server.settings != null) throw SyncHttpException(503)
            server.settings = """{"id":"$id","updatedAt":"$now","theme":"Dark"}"""
            throw SyncHttpException(412)
        }

        assertEquals(503, assertFailsWith<SyncHttpException> { engine().syncSettings(person) }.status)
        val pending = phone.pending(personal, setOf(SyncKinds.SETTINGS), 1, null).single().record!!
        assertEquals(JsonPrimitive("Dark"), pending.data["theme"])
        assertEquals(JsonPrimitive("09:30:00"), pending.data["notifyAt"])

        server.put = { server.settings = it; it }
        assertEquals(SyncResult(0, 1, 0), engine().syncSettings(person))
        assertEquals(pending.json, server.settings)
        assertEquals(listOf(true, false, false), server.firstPuts)
        assertTrue(phone.marks.isEmpty())
    }

    @Test
    fun firstEditSurvivesAnOfflineIntervalBeforeTheNextPull() = runTest {
        assertEquals(SyncResult(0, 0, 0), engine().syncSettings(person))
        val id = app.stikling.core.model.SETTINGS_ID
        val json = """{"id":"$id","createdAt":"$now","updatedAt":"$now","notifyOn":"EveryDay"}"""
        phone.saveLocal(listOf(RawRecord.read(personal, SyncKinds.SETTINGS, json)))
        server.settings = """{"id":"$person","updatedAt":"$now","theme":"Dark","notifyOn":"Picked"}"""
        assertEquals(SyncResult(1, 1, 0), engine().syncSettings(person))
        assertEquals(listOf(false), server.firstPuts)
        val merged = server.settings!!.recordObject()!!
        assertEquals(JsonPrimitive(person), merged["id"])
        assertEquals(JsonPrimitive("Dark"), merged["theme"])
        assertEquals(JsonPrimitive("EveryDay"), merged["notifyOn"])
        assertTrue(phone.marks.isEmpty())
    }

    @Test
    fun putSettingsAppliesTheVersionTheServerKept() = runTest {
        val winner = record(kind = "settings", space = personal, day = 2)
        phone.saveLocal(listOf(record(kind = "settings", space = personal)))
        server.put = { winner.json }
        assertEquals(SyncResult(1, 1, 0), engine().syncSettings(person))
        assertEquals(winner.json, phone.find(winner.key)?.json)
        assertTrue(phone.marks.isEmpty())
    }

    @Test
    fun unreadableSettingsStayNotReadyWhileCollectionsStillSync() = runTest {
        server.me = Me(person, listOf(Membership(home.id, "Home", CollectionRole.Editor, true, true)), "Sam")
        server.settings = """{"id":"abcdef00-1234-4567-89ab-0000000000aa","updatedAt":"not a time","theme":"Dark"}"""
        var pulled = false
        engine().syncAll(onSettingsPulled = { pulled = true })
        assertEquals(listOf("me", "get settings", "pull home 0"), server.calls)
        assertFalse(pulled)
        assertTrue(phone.list(personal, "settings").isEmpty())
        assertNotEquals(1L, phone.states[personal]?.cursor)
    }

    @Test
    fun allSyncsSettingsOnceThenCollectionsInServerOrderAndKeepsMissingOnesOffline() = runTest {
        val office = RecordSpace(SpaceOwner.Collection, "office")
        val old = RecordSpace(SpaceOwner.Collection, "old")
        val removed = Membership(old.id, "Old", CollectionRole.Editor, true, true)
        val helper = Membership(office.id, "Office", CollectionRole.Helper)
        val viewer = Membership(home.id, "Home", CollectionRole.Viewer)
        phone.saveDirectory(CollectionDirectory(person, listOf(removed)))
        phone.states[old] = synced.copy(cursor = 77)
        server.me = Me(person, listOf(helper, viewer), "Sam")
        phone.saveLocal(listOf(record(space = old)))
        val marks = phone.marks.toMap()
        phone.saveLocal(listOf(record(space = personal, kind = "settings")))
        phone.saveLocal(listOf(record(space = office, kind = "photos", extra = ""","createdBy":"$person"""")))
        phone.saveLocal(listOf(record()))
        server.onPush = { PushResponse(emptyList(), emptyList()) }
        val result = engine().syncAll()
        assertEquals(now, result.syncedAt)
        assertEquals(listOf("me", "get settings", "put settings", "pull office 0", "push office", "pull home 0"), server.calls)
        assertEquals(SyncResult(0, 1, 0), result.settings)
        assertEquals(SyncResult(0, 1, 0), result.collections[office.id])
        assertEquals(SyncResult(0, 0, 0, 1), result.collections[home.id])
        assertEquals(marks, phone.marks.filterKeys { it.space == old })
        assertEquals(setOf(record().key), phone.marks.keys - marks.keys)
        assertEquals(77L, phone.states[old]?.cursor)
        assertEquals(record(space = old).json, phone.find(marks.keys.single())?.json)
        val gone = Membership(old.id, "Old", CollectionRole.Viewer, gone = true)
        assertEquals(CollectionDirectory(person, listOf(helper, viewer, gone), "Sam"), phone.directory(person))
        assertNull(phone.directory("other"))
    }

    @Test
    fun restoreWaitsForARunningSync() = runTest {
        val engine = engine()
        val pulling = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        server.onPull = {
            pulling.complete(Unit)
            resume.await()
            PullResponse(emptyList(), 0, false)
        }
        val sync = async { engine.syncAll() }
        pulling.await()
        val plant = record()
        val file = BackupFile(exportedAt = now, lists = mapOf("plants" to listOf(plant.data)))
        val restore = async(start = CoroutineStart.UNDISPATCHED) {
            engine.exclusive { BackupRestore.restore(phone, file, home, personal, now, zone) }
        }
        assertFalse(restore.isCompleted)
        assertNull(phone.find(plant.key))

        resume.complete(Unit)
        assertEquals(0, sync.await().collections.getValue(home.id).sent)
        assertEquals(1, restore.await().counts.added)
        assertEquals(plant.data, phone.find(plant.key)?.data)
        assertEquals(plant.key, phone.marks.keys.single())
    }

    @Test
    fun aServerCopyReplacesAnUnreadableLocalUpdateDate() = runTest {
        val valid = record()
        val broken = valid.edit(listOf(JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), JsonPrimitive("bad"))))
        phone.saveLocal(listOf(broken))
        server.changes += valid.wire()

        assertEquals(SyncResult(1, 0, 0), sync())
        assertEquals(valid.json, phone.find(valid.key)?.json)
        assertTrue(phone.marks.isEmpty())
    }

    @Test
    fun noCollectionsLeavesTheStoredDirectoryAloneAndSyncsSettings() = runTest {
        val previous = CollectionDirectory(person, server.me.collections, "Sam")
        phone.saveDirectory(previous)
        phone.saveLocal(listOf(record(kind = "settings", space = personal)))
        server.me = Me(person, emptyList())

        val run = engine().syncAll()

        assertEquals(previous, phone.directory(person))
        assertEquals(listOf("me", "get settings", "put settings"), server.calls)
        assertEquals(1, run.settings.sent)
        assertTrue(run.collections.isEmpty())
        assertTrue(run.failed.isEmpty())
    }

    @Test
    fun aFailedCollectionDoesNotStopTheNextOne() = runTest {
        server.me = Me(person, listOf("home", "office", "garden").map { Membership(it, it, CollectionRole.Editor) })
        var attempt = 0
        server.onPull = {
            when (++attempt) {
                1 -> throw SyncHttpException(403)
                2 -> error("Connection lost")
                else -> PullResponse(emptyList(), 0, false)
            }
        }

        val run = engine().syncAll()

        assertEquals(mapOf("home" to 403, "office" to 0), run.failed)
        assertEquals(mapOf("garden" to SyncResult(0, 0, 0)), run.collections)
    }

    @Test
    fun unauthorizedStopsTheRunAndCancellationPropagates() = runTest {
        server.me = Me(person, listOf("home", "office").map { Membership(it, it, CollectionRole.Editor) })
        server.onPull = { throw SyncHttpException(401) }
        val run = engine().syncAll()
        assertEquals(mapOf(home.id to 401), run.failed)
        assertTrue(run.collections.isEmpty())
        assertEquals(listOf("me", "get settings", "pull home 0"), server.calls)

        server.onPull = { throw CancellationException("Cancelled") }
        assertFailsWith<CancellationException> { engine().syncAll() }
    }

    @Test
    fun failuresOfMeAndSettingsPropagateBeforeAnyCollectionRuns() = runTest {
        val unavailable = object : SyncServer by server {
            override suspend fun getMe(): Me = throw SyncHttpException(503)
        }
        assertFailsWith<SyncHttpException> { SyncEngine(phone, unavailable, zone) { now }.syncAll() }
        phone.saveLocal(listOf(record(kind = "settings", space = personal)))
        server.put = { throw SyncHttpException(503) }
        assertFailsWith<SyncHttpException> { engine().syncAll() }
        assertEquals(listOf("me", "get settings", "put settings"), server.calls)
    }

    @Test
    fun anUnreadablePendingRecordIsRefusedAndKeepsItsMark() = runTest {
        val broken = record().key
        val valid = record(2)
        phone.marks[broken] = "keep"
        phone.saveLocal(listOf(valid))
        val store = object : RecordStore by phone {
            override suspend fun pending(space: RecordSpace, kinds: Set<String>, max: Int, after: RecordKey?) =
                phone.pending(space, kinds, max, after).map {
                    if (it.key == broken) it.copy(unreadable = true) else it
                }
        }

        val result = SyncEngine(store, server, zone) { now }.syncAll()

        assertEquals(SyncResult(0, 1, 1), result.collections[home.id])
        assertEquals(listOf(valid.wire()), server.batches.single())
        assertEquals(mapOf(broken to "keep"), phone.marks)
    }

    @Test
    fun aRecordBeyondTheWireDepthLimitStaysPendingAndTheRestOfTheBatchTravels() = runTest {
        val nested = "[".repeat(65) + "0" + "]".repeat(65)
        val deep = record(extra = ""","nested":$nested""")
        val valid = record(2)
        phone.saveLocal(listOf(deep, valid))

        assertEquals(SyncResult(0, 1, 1), sync())
        assertEquals(listOf(valid.wire()), server.batches.single())
        assertEquals(deep.key, phone.marks.keys.single())
    }

    @Test
    fun errorDuringPushKeepsChangesForNextTime() = runTest {
        phone.saveLocal(listOf(record()))
        server.onPush = { throw SyncHttpException(403) }
        assertFailsWith<SyncHttpException> { sync() }
        assertEquals(record().key, phone.marks.keys.single())
    }
}
