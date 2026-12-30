package app.stikling.edits

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.NumberResult
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class CollectionNumberSessionTest {
    private val store = MemoryRecordStore()
    private val owner = ActiveRecords()
    private var current: ActiveRecords? = owner
    private var notifications = 0

    private fun session(onStore: RecordStore = store, who: ActiveRecords = owner) =
        CollectionNumberSession(onStore, who, { current }, { notifications++ })
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private fun row(n: Int, extra: String = "", kind: String = "plants", forOwner: ActiveRecords = owner) =
        RawRecord.read(forOwner.space, kind, """{"id":"${id(n)}","nickname":"Row $n"$extra}""")

    @Test fun doubleTapAndRetryAfterLostAcknowledgementOnlyWriteOnce() = runBlocking {
        val p = row(1)
        val b = row(2, ""","parentPlantId":"${id(1)}"""", "propagations")
        store.saveLocal(listOf(p, b))
        val s = session()
        val preview = s.open("da")
        val results = List(2) { async { s.apply(preview.stamp, "da") } }.awaitAll()
        assertEquals(1, results.filterIsInstance<NumberResult.Saved>().size)
        assertEquals(1, results.filterIsInstance<NumberResult.Changed>().size)
        val marks = store.pending(owner.space, setOf("plants", "propagations"), 20, null)
        assertTrue(session().apply(preview.stamp, "da") is NumberResult.Changed)
        assertEquals(marks, store.pending(owner.space, setOf("plants", "propagations"), 20, null))
        assertEquals(1, notifications)
        assertEquals(JsonPrimitive("1"), store.find(p.key)!!.data.webField("collectionNumber"))
        assertEquals(JsonPrimitive("1a"), store.find(b.key)!!.data.webField("collectionNumber"))
    }

    @Test fun aChangeToAnUnshownFieldOrANewRowReturnsANewPreviewWithoutWriting() = runBlocking {
        val p = row(1)
        store.saveLocal(listOf(p))
        var injected = false
        val racing = object : RecordStore by store {
            override suspend fun saveCheckedEdits(source: KindSnapshot, records: List<RawRecord>, checkActive: () -> Unit): Boolean {
                if (!injected) {
                    injected = true
                    store.saveLocal(listOf(row(3, ""","collectionNumber":"1"""", "propagations")))
                }
                return store.saveCheckedEdits(source, records, checkActive)
            }
        }
        val s = session(racing)
        val original = s.open("en")
        val edited = row(1, ""","future":{"setting":true}""")
        store.saveLocal(listOf(edited))
        val first = s.apply(original.stamp, "en") as NumberResult.Changed
        assertEquals(original.plan, first.preview.plan)
        assertEquals(edited, store.find(p.key))
        val second = s.apply(first.preview.stamp, "en") as NumberResult.Changed
        assertEquals("2", second.preview.plan.plants.single().code)
        assertEquals(edited, store.find(p.key))
        assertEquals(0, notifications)
        assertTrue(s.apply(second.preview.stamp, "en") is NumberResult.Saved)
        assertEquals(edited.data["future"], store.find(p.key)!!.data["future"])
    }

    @Test fun aZoneChangeCanChangeTheProposedAssignmentEvenWhenBothRawRecordsAreUnchanged() = runBlocking {
        val local = row(1, ""","createdAt":"2026-03-10T10:00:00"""")
        val utc = row(2, ""","createdAt":"2026-03-10T09:00:00Z"""")
        store.saveLocal(listOf(local, utc))
        fun at(zone: TimeZone) = CollectionNumberSession(store, owner, { owner }, { notifications++ }, zone = zone)
        val seen = at(TimeZone.UTC).open("en")
        assertEquals(utc.key, seen.plan.plants.first().key)
        val later = at(TimeZone.of("Europe/Helsinki")).apply(seen.stamp, "en") as NumberResult.Changed
        assertEquals(local.key, later.preview.plan.plants.first().key)
        assertEquals(listOf(local, utc), store.list(owner.space, "plants"))
        assertEquals(0, notifications)
    }

    @Test fun failedSyncNotificationAfterTheCommitReturnsASavedReceipt() = runBlocking {
        val p = row(1)
        store.saveLocal(listOf(p))
        val s = CollectionNumberSession(store, owner, { owner }, { error("refresh unavailable") })
        val shown = s.open("en")
        assertEquals(NumberResult.Saved(1, 0, refreshNeeded = true), s.apply(shown.stamp, "en"))
        assertTrue(s.apply(shown.stamp, "en") is NumberResult.Changed)
        assertEquals(JsonPrimitive("1"), store.find(p.key)!!.data.webField("collectionNumber"))
    }

    @Test fun signedInRolesAndAccountOrCollectionChangeAreCheckedAtCommit() = runBlocking {
        val editor = ActiveRecords(Login(id(80)), id(80), id(81), CollectionRole.Editor)
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            current = editor.copy(role = role)
            var denied = false
            try { session(who = current!!).open("en") } catch (_: IllegalStateException) { denied = true }
            assertTrue(denied)
        }
        val p = row(1, forOwner = editor)
        store.saveLocal(listOf(p))
        for (replacement in listOf(editor.copy(role = CollectionRole.Viewer), editor.copy(collectionId = id(82)), ActiveRecords())) {
            current = editor
            val changing = object : RecordStore by store {
                override suspend fun saveCheckedEdits(source: KindSnapshot, records: List<RawRecord>, checkActive: () -> Unit): Boolean {
                    current = replacement
                    return store.saveCheckedEdits(source, records, checkActive)
                }
            }
            val s = session(changing, editor)
            val shown = s.open("en")
            var denied = false
            try { s.apply(shown.stamp, "en") } catch (_: IllegalStateException) { denied = true }
            assertTrue(denied)
            assertEquals(p, store.find(p.key))
            assertEquals(0, notifications)
        }
        current = editor
        val s = session(who = editor)
        assertEquals(NumberResult.Saved(1, 0), s.apply(s.open("en").stamp, "en"))
    }
}
