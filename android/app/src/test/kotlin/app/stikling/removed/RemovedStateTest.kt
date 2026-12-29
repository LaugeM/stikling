package app.stikling.removed

import app.stikling.ActiveRecords
import app.stikling.core.storage.*
import app.stikling.storage.FileMediaStore
import java.nio.file.Files
import kotlinx.serialization.json.JsonNull
import app.stikling.core.tidy.*
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.storage.contract.MemoryRecordStore
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone
import org.junit.Assert.*
import org.junit.Test

class RemovedStateTest {
    private val now = Instant.parse("2026-01-15T10:00:00Z")
    private val clock = object : Clock { override fun now() = this@RemovedStateTest.now }
    private val owner = ActiveRecords()
    private var current: ActiveRecords? = owner
    private val store = MemoryRecordStore()
    private val media = MemoryMediaStore { now }
    private val labels = RemovedPageLabels("unknown", "unknown", "note") { it }
    private val raw = RawRecord.read(owner.space, "plants",
        """{"id":"abcdef00-1234-4567-89ab-000000000001","nickname":"Fern","updatedAt":"2026-01-14T09:00:00Z","deletedAt":"2026-01-14T09:00:00Z"}""")
    private fun session() = RemovedSession(store, media, owner, { current }, clock, TimeZone.UTC)
    private fun state(scope: CoroutineScope, open: suspend () -> RemovedSession = { session() },
        put: suspend (RemovedSession, RemovedPageRow, RemovedPageLabels) -> RemovedRestored? = { s,r,l -> s.restore(r,l) },
        changed: (ActiveRecords) -> Unit = {}) =
        RemovedScreenState(scope, { current }, { open() }, put, changed)

    @Test fun failedOpenDoesNotKeepTheWrongOwnerAndRetryCanRead() = runBlocking {
        var times = 0
        store.saveLocal(listOf(raw))
        val s = state(this, open = { if (++times == 1) error("test") else session() })
        s.load(owner, labels); yield()
        assertTrue(s.failed(owner)); assertNull(s.page(owner))
        s.load(owner, labels); yield()
        assertFalse(s.failed(owner)); assertEquals("Fern", s.page(owner)!!.sections.single().rows.single().title)
    }

    @Test fun aSecondTapWhileSavingIsIgnoredAndANewProcessDoesNotReplayTheWrite() = runBlocking {
        store.saveLocal(listOf(raw))
        val gate = CompletableDeferred<Unit>()
        var attempts = 0; var writes = 0
        val s = state(this, put = { session,row,l ->
            attempts++; gate.await(); session.restore(row,l)
        }, changed = { writes++ })
        s.load(owner, labels); yield()
        val row = s.page(owner)!!.sections.single().rows.single()
        s.restore(owner,row,labels); s.restore(owner,row,labels); yield()
        assertTrue(s.busy(owner)); assertEquals(1,attempts)
        gate.complete(Unit); yield(); yield()
        assertEquals(1,writes); assertTrue(s.page(owner)!!.empty)
        val reopened = state(this, put = { _,_,_ -> error("stale repeated write") })
        reopened.load(owner, labels); yield()
        assertTrue(reopened.page(owner)!!.empty); assertNull(reopened.notice(owner)); assertFalse(reopened.busy(owner))
    }

    @Test fun theNoticeGoesWhenThePlantIsRemovedOnceMore() = runBlocking {
        store.saveLocal(listOf(raw))
        val s = state(this)
        s.load(owner, labels); yield()
        val row = s.page(owner)!!.sections.single().rows.single()
        s.restore(owner, row, labels); yield(); yield()
        assertEquals(RemovedNotice.Done(row), s.notice(owner))
        s.load(owner, labels); yield()
        assertEquals(RemovedNotice.Done(row), s.notice(owner))
        store.saveLocal(listOf(raw))
        s.load(owner, labels); yield()
        assertNull(s.notice(owner))
        assertFalse(s.page(owner)!!.empty)
    }

    @Test fun aRemovedPropagationWithTheSameIdLeavesTheNoticeOfThePlant() = runBlocking {
        val cutting = RawRecord.read(owner.space, "propagations",
            """{"id":"${raw.key.id}","nickname":"Cutting","updatedAt":"2026-01-14T09:00:00Z","deletedAt":"2026-01-14T09:00:00Z"}""")
        store.saveLocal(listOf(raw, cutting))
        val s = state(this)
        s.load(owner, labels); yield()
        val row = s.page(owner)!!.sections.flatMap { it.rows }.single { it.item.kind == RemovedKind.Plant }
        s.restore(owner, row, labels); yield(); yield()
        assertEquals(RemovedNotice.Done(row), s.notice(owner))
        assertEquals(RemovedKind.Propagation, s.page(owner)!!.sections.single().rows.single().item.kind)
    }

    @Test fun aCollectionChangeWhileOpeningDoesNotExposeRows() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val s = state(this, open = { gate.await(); session() })
        s.load(owner, labels); yield(); current = null
        gate.complete(Unit); yield()
        assertNull(s.page(owner)); assertNull(s.notice(owner))
    }

    /** A real on-disk staged upload, with a synthetic obstruction exactly at install after commit. */
    @Test fun committedPhotoCleanupIsNotARetryAndTheNextRestoreWaitsForIt() = runBlocking {
        val folder = Files.createTempDirectory("removed-test")
        try {
            val files = FileMediaStore(folder, Dispatchers.Unconfined) { now }
            val first = "abcdef00-1234-4567-89ab-000000000022"
            val second = "abcdef00-1234-4567-89ab-000000000023"
            fun photo(id: String) = RawRecord.read(owner.space, "photos",
                """{"id":"$id","subjectId":"${raw.key.id}","subjectType":"Plant","updatedAt":"2026-01-14T09:00:00Z","deletedAt":"2026-01-14T09:00:00Z"}""")
            store.saveLocal(listOf(raw, photo(first), photo(second)))
            for (id in listOf(first, second))
                files.putPhoto(owner.space, id, byteArrayOf(1,2), byteArrayOf(3), queue = false)
            val obstruct = folder.resolve(owner.space.id).resolve("photo-uploads").resolve(first)
            var commits = 0
            val obstructed = object : RecordStore by store {
                override suspend fun saveRestore(records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
                    batch: RestoreBatch?, checkActive: () -> Unit) {
                    store.saveRestore(records, originals, batch, checkActive)
                    commits++
                    if (commits == 1) Files.createDirectories(obstruct)
                }
            }
            var notices = 0
            val state = state(this, open = { RemovedSession(obstructed, files, owner, { current }, clock, TimeZone.UTC) },
                changed = { notices++ })
            fun row(id: String) = state.page(owner)!!.sections.flatMap { it.rows }.single { it.item.id == id }
            state.load(owner, labels); yield()
            val old = row(first)
            state.restore(owner, old, labels); yield(); yield()
            assertEquals(JsonNull, store.find(photo(first).key)!!.data["deletedAt"])
            assertEquals("The committed restore must be announced as done, with media pending",
                RemovedNotice.Done(old, mediaPending = true), state.notice(owner))
            assertEquals("The committed restore must notify sync exactly once", 1, notices)
            assertFalse(state.busy(owner))
            state.restore(owner, old, labels); yield()
            assertEquals(1, commits)
            state.restore(owner, row(second), labels); yield(); yield()
            assertEquals("The earlier unfinished media restore must not commit this photo", 1, commits)
            assertEquals(photo(second), store.find(photo(second).key))
            assertEquals(1, notices)
            assertNotNull(state.notice(owner))
            assertEquals(RemovedNotice.EarlierUnfinished, state.notice(owner))
            // Simulate resolving the obstacle and reopening the app. A new process installs the
            // original receipt once; the second photo only comes back on an explicit new tap.
            Files.delete(obstruct)
            val reopened = FileMediaStore(folder, Dispatchers.Unconfined) { now }
            reopened.recoverRestores(store)
            assertEquals(listOf(first), reopened.photoUploads(owner.space, null, 10).map { it.id })
            val next = RemovedSession(store, reopened, owner, { current }, clock, TimeZone.UTC)
            val shown = next.load(labels).sections.flatMap { it.rows }.single { it.item.id == second }
            assertNotNull(next.restore(shown, labels))
            assertEquals(listOf(first,second), reopened.photoUploads(owner.space, null, 10).map { it.id })
            assertTrue(next.load(labels).empty)
        } finally { folder.toFile().deleteRecursively() }
    }

    @Test fun failureBeforeCommitKeepsTheRowAndDoesNotNotifySync() = runBlocking {
        val folder = Files.createTempDirectory("removed-rollback-test")
        try {
            val files = FileMediaStore(folder, Dispatchers.Unconfined) { now }
            val id = "abcdef00-1234-4567-89ab-000000000022"
            val p = RawRecord.read(owner.space, "photos",
                """{"id":"$id","subjectId":"${raw.key.id}","subjectType":"Plant","updatedAt":"2026-01-14T09:00:00Z","deletedAt":"2026-01-14T09:00:00Z"}""")
            store.saveLocal(listOf(raw,p))
            files.putPhoto(owner.space, id, byteArrayOf(1,2), byteArrayOf(3), queue = false)
            var fail = true; var notices = 0
            val guarded = object : RecordStore by store {
                override suspend fun saveRestore(records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
                    batch: RestoreBatch?, checkActive: () -> Unit) {
                    if (fail) error("synthetic transaction failure")
                    store.saveRestore(records, originals, batch, checkActive)
                }
            }
            val state = state(this, open = { RemovedSession(guarded, files, owner, { current }, clock, TimeZone.UTC) },
                changed = { notices++ })
            state.load(owner, labels); yield()
            val shown = state.page(owner)!!.sections.flatMap { it.rows }.single { it.item.id == id }
            state.restore(owner, shown, labels); yield(); yield()
            assertTrue(state.notice(owner) is RemovedNotice.Failed)
            assertEquals(0, notices); assertEquals(p, store.find(p.key))
            assertTrue(files.photoUploads(owner.space, null, 10).isEmpty())
            fail = false
            state.restore(owner, shown, labels); yield(); yield()
            assertEquals(RemovedNotice.Done(shown), state.notice(owner)); assertEquals(1, notices)
            assertEquals(listOf(id), files.photoUploads(owner.space, null, 10).map { it.id })
        } finally { folder.toFile().deleteRecursively() }
    }
}
