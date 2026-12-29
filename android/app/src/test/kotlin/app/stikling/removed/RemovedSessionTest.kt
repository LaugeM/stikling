package app.stikling.removed

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.media.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.RecordStamp
import app.stikling.core.tidy.*
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.storage.contract.MemoryRecordStore
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RemovedSessionTest {
    private val now = Instant.parse("2026-01-15T10:00:00Z")
    private val clock = object : Clock { override fun now() = this@RemovedSessionTest.now }
    private val at = "2026-01-14T09:30:00Z"
    private val store = MemoryRecordStore()
    private val media = MemoryMediaStore { now }
    private val active = ActiveRecords()
    private var current: ActiveRecords? = active
    private val labels = RemovedPageLabels("unknown", "unknown cutting", "note") { "Photo of $it" }
    private fun session(s: RecordStore = store, m: MediaStore = media, owner: ActiveRecords = active) =
        RemovedSession(s, m, owner, { current }, clock, TimeZone.UTC)
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"
    private fun raw(kind: String, n: Int, extra: String, date: String = at) = RawRecord.read(active.space, kind,
        """{"id":"${id(n)}","updatedAt":"$date","deletedAt":"$date",$extra}""")
    private val plant get() = raw("plants", 1, """"nickname":"Fern","future":12""")
    private val photo get() = raw("photos", 2, """"subjectId":"${id(1)}","subjectType":"Plant"""".trimEnd())
    private val note get() = raw("timeline", 3, """"subjectId":"${id(1)}","subjectType":"Plant","kind":"Note","photoIds":["${id(2)}"]""")
    private fun rows(page: RemovedPage) = page.sections.flatMap { it.rows }
    private suspend fun photoSet() {
        store.saveLocal(listOf(plant, photo, note))
        media.putPhoto(active.space, id(2), byteArrayOf(1,2), byteArrayOf(3), queue = false)
    }
    private suspend fun freshRow() = rows(session().load(labels)).single { it.item.kind == RemovedKind.Photo }

    @Test fun groupRestoreIsAtomicAndTheSecondClickDoesNotWrite() = runBlocking {
        photoSet()
        val row = freshRow()
        assertEquals("Fern", row.alsoPutsBack)
        assertEquals("plants/" + id(1), session().restore(row, labels)?.row?.openLink)
        assertNull(session().restore(row, labels))
        for (r in listOf(plant, photo, note)) assertEquals(JsonNull, store.find(r.key)!!.data["deletedAt"])
        assertEquals(JsonPrimitive(12), store.find(plant.key)!!.data["future"])
        assertEquals(listOf(id(2)), media.photoUploads(active.space, null, 10).map { it.id })
        assertTrue(session().load(labels).empty)
    }

    @Test fun restoringAPlantLeavesItsLiveNoteAndOlderDeletionsAlone() = runBlocking {
        val live = note.edit(listOf(JsonEdit.Set(listOf(JsonStep.Field("deletedAt")), JsonNull)))
        val old = raw("plants", 4, """"nickname":"Ivy"""", "2025-11-01T10:00:00Z")
        store.saveLocal(listOf(plant, live, old))
        val before = store.pending(active.space, setOf("plants", "timeline"), 10, null)
        val shown = rows(session().load(labels)).single()
        assertEquals(plant.key.id, shown.item.id)
        assertNotNull(session().restore(shown, labels))
        assertEquals(live.json, store.find(live.key)!!.json)
        assertEquals(old.json, store.find(old.key)!!.json)
        assertEquals(before.filterNot { it.key == plant.key },
            store.pending(active.space, setOf("plants", "timeline"), 10, null).filterNot { it.key == plant.key })
        assertTrue(session().load(labels).empty)
    }

    @Test fun aLateAcknowledgementOfTheDeletionCannotClearTheRestoredRecords() = runBlocking {
        photoSet()
        val kinds = setOf("plants", "photos", "timeline")
        val deletions = store.pending(active.space, kinds, 10, null)
        assertEquals(3, deletions.size)
        assertNotNull(session().restore(freshRow(), labels))
        store.markSent(deletions)
        assertEquals(setOf(plant.key, photo.key, note.key),
            store.pending(active.space, kinds, 10, null).map { it.key }.toSet())
        assertEquals(JsonPrimitive(id(1)), store.find(photo.key)!!.data["subjectId"])
        assertEquals(JsonArray(listOf(JsonPrimitive(id(2)))), store.find(note.key)!!.data["photoIds"])
    }

    @Test fun aFailedUploadFlushLeavesTheDeletionAndItsSyncMarkIntact() = runBlocking {
        photoSet()
        val before = store.pending(active.space, setOf("photos"), 10, null)
        val failing = object : MediaStore by media {
            override suspend fun flushRestore(space: RecordSpace) = error("failed to flush")
        }
        assertTrue(runCatching { session(m = failing).restore(freshRow(), labels) }.isFailure)
        assertEquals(before, store.pending(active.space, setOf("photos"), 10, null))
        assertTrue(media.photoUploads(active.space, null, 10).isEmpty())
        for (r in listOf(plant, photo, note)) assertEquals(r.json, store.find(r.key)!!.json)
    }

    @Test fun aFailureInsideTheTransactionRollsBackPhotoQueueAndCanBeRetried() = runBlocking {
        photoSet()
        val row = freshRow()
        val fail = object : RecordStore by store {
            override suspend fun saveRestore(records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
                batch: RestoreBatch?, checkActive: () -> Unit) = error("synthetic transaction failure")
        }
        assertTrue(runCatching { session(fail).restore(row, labels) }.isFailure)
        assertTrue(media.photoUploads(active.space, null, 10).isEmpty())
        for (r in listOf(plant, photo, note)) assertEquals(JsonPrimitive(at), store.find(r.key)!!.data["deletedAt"])
        assertNotNull(session().restore(row, labels))
    }

    @Test fun laterRemovalAndPhotoWithOnlyAThumbnailAreNotRestored() = runBlocking {
        photoSet()
        val row = freshRow()
        val again = raw("photos", 2, """"subjectId":"${id(1)}","subjectType":"Plant"""", "2026-01-15T09:00:00Z")
        store.saveLocal(listOf(again))
        assertNull(session().restore(row, labels))
        val newRemoval = freshRow()
        media.removePhoto(active.space, id(2))
        media.putFetchedPhoto(active.space, id(2), PhotoSize.Thumbnail, byteArrayOf(3))
        assertNull(session().restore(newRemoval, labels))
        assertEquals(1, session().load(labels).stripped)
        assertTrue(media.photoUploads(active.space, null, 10).isEmpty())
        assertEquals(JsonPrimitive(at), store.find(plant.key)!!.data["deletedAt"])
    }

    @Test fun aStalePhotoTapCannotUndoItsNewerSyncDeletionHiddenByAnOlderWebSpelling() = runBlocking {
        aStaleTapWithMixedDeletionSpellings(changeOwner = false)
    }

    @Test fun aStalePhotoTapCannotUndoTheOwnersNewerSyncDeletionHiddenByAnOlderWebSpelling() = runBlocking {
        aStaleTapWithMixedDeletionSpellings(changeOwner = true)
    }

    @Test fun restoringANewerPhotoRemovalDoesNotBringBackAnIndependentlyRemovedOlderEntry() = runBlocking {
        photoSet()
        val newer = "2026-01-15T09:00:00Z"
        val latestPhoto = raw("photos", 2, """"subjectId":"${id(1)}","subjectType":"Plant","DeletedAt":"$at"""", newer)
        store.saveLocal(listOf(latestPhoto))
        val selected = freshRow()
        val priorNote = store.find(note.key)
        assertNotNull(session().restore(selected, labels))
        assertEquals("Its deletion was on the previous day, not the current photo-removal step", priorNote, store.find(note.key))
        assertEquals(0, selected.daysAgo)
    }

    private suspend fun aStaleTapWithMixedDeletionSpellings(changeOwner: Boolean) {
        photoSet()
        val old = freshRow()
        val newer = "2026-01-15T09:00:00Z"
        val changed = if (changeOwner) raw("plants", 1, """"nickname":"Fern","future":12,"DeletedAt":"$at"""", newer)
            else raw("photos", 2, """"subjectId":"${id(1)}","subjectType":"Plant","DeletedAt":"$at"""", newer)
        store.saveLocal(listOf(changed))
        val before = listOf(plant, photo, note).associate { it.key to store.find(it.key) }
        val pending = store.pending(active.space, setOf("plants", "photos", "timeline"), 10, null)
        assertEquals(Instant.parse(newer), RecordStamp.read(changed.json, TimeZone.UTC)!!.deletedAt)
        assertNull("An earlier button must not clear the newer deletion used by sync", session().restore(old, labels))
        for ((key, record) in before) assertEquals(record, store.find(key))
        assertEquals(pending, store.pending(active.space, setOf("plants", "photos", "timeline"), 10, null))
        assertTrue(media.photoUploads(active.space, null, 10).isEmpty())

        // Renewing consent to the current snapshot still works; an ambiguous former snapshot is not a permanent ban.
        assertNotNull(session().restore(freshRow(), labels))
        val saved = store.find(changed.key)!!
        assertEquals(JsonNull, saved.data["DeletedAt"])
        assertNull(RecordStamp.read(saved.json, TimeZone.UTC)!!.deletedAt)
        assertEquals(listOf(id(2)), media.photoUploads(active.space, null, 10).map { it.id })
    }

    @Test fun aFreshPhotoTapCannotRestoreToAnOwnerStillDeletedForSync() = runBlocking {
        aFreshTapWithHiddenOwnerDeletion(RemovedKind.Photo)
    }

    @Test fun aFreshNoteTapCannotRestoreToAnOwnerStillDeletedForSync() = runBlocking {
        aFreshTapWithHiddenOwnerDeletion(RemovedKind.Note)
    }

    private suspend fun aFreshTapWithHiddenOwnerDeletion(kind: RemovedKind) {
        photoSet()
        fun selected(page: RemovedPage) = rows(page).single { it.item.kind == kind }
        val old = selected(session().load(labels))
        val newer = "2026-01-15T09:00:00Z"
        val mixedOwner = raw("plants", 1, """"nickname":"Fern","future":12,"DeletedAt":null""", newer)
        store.saveLocal(listOf(mixedOwner))
        val before = listOf(plant, photo, note).associate { it.key to store.find(it.key) }
        val kinds = setOf("plants", "photos", "timeline")
        val pending = store.pending(active.space, kinds, 10, null)
        assertEquals(Instant.parse(newer), RecordStamp.read(mixedOwner.json, TimeZone.UTC)!!.deletedAt)
        val fresh = selected(session().load(labels))
        assertFalse(fresh.item.owner!!.isRemoved)
        assertNull(fresh.alsoPutsBack)
        assertEquals(RemovalSpellings(null, Instant.parse(newer)), fresh.ownerRemovalSpellings)
        assertNull(session().restore(old, labels))
        assertNull("A fresh ${kind.name} tap must not report success while its owner is still deleted for sync",
            session().restore(fresh, labels))
        for ((key, record) in before) assertEquals(record, store.find(key))
        assertEquals(pending, store.pending(active.space, kinds, 10, null))
        assertTrue(media.photoUploads(active.space, null, 10).isEmpty())

        // The user can retry once an update makes the owner unambiguously live.
        val live = mixedOwner.edit(listOf(JsonEdit.Set(listOf(JsonStep.Field("deletedAt")), JsonNull)))
        store.saveLocal(listOf(live))
        assertNotNull(session().restore(selected(session().load(labels)), labels))
        assertEquals(live, store.find(live.key))
        assertNull(RecordStamp.read(store.find(if (kind == RemovedKind.Photo) photo.key else note.key)!!.json,
            TimeZone.UTC)!!.deletedAt)
        assertEquals(if (kind == RemovedKind.Photo) listOf(id(2)) else emptyList<String>(),
            media.photoUploads(active.space, null, 10).map { it.id })
    }

    @Test fun aPhotoClickNeverUndoesAnOwnersNewerRemoval() = runBlocking {
        newerOwnerDeletion(RemovedKind.Photo)
    }

    @Test fun aNoteClickNeverUndoesAnOwnersNewerRemoval() = runBlocking {
        newerOwnerDeletion(RemovedKind.Note)
    }

    private suspend fun newerOwnerDeletion(kind: RemovedKind) {
        photoSet()
        val old = rows(session().load(labels)).single { it.item.kind == kind }
        val shownOwner = rows(session().load(labels)).single { it.item.kind == RemovedKind.Plant }
        assertNotNull(session().restore(shownOwner, labels))
        val newerTime = "2026-01-15T09:00:00Z"
        val newOwner = raw("plants", 1, """"nickname":"Fern","future":12""", newerTime)
        store.saveLocal(listOf(newOwner))
        assertNull("A stale ${kind.name} click cannot undo a second deletion", session().restore(old, labels))
        assertEquals(newOwner, store.find(plant.key))
        assertEquals(if (kind == RemovedKind.Photo) photo else note, store.find(if (kind == RemovedKind.Photo) photo.key else note.key))
        val fresh = rows(session().load(labels)).single { it.item.kind == kind }
        assertNotNull(session().restore(fresh, labels))
        assertEquals(JsonNull, store.find(plant.key)!!.data["deletedAt"])
    }

    @Test fun aPhotoClickCannotRestoreANewerPlantRemovalWhenACuttingHasTheSameId() = runBlocking {
        aPlantChildWithAnUnrelatedCutting(RemovedKind.Photo)
    }

    @Test fun aNoteClickCannotRestoreANewerPlantRemovalWhenACuttingHasTheSameId() = runBlocking {
        aPlantChildWithAnUnrelatedCutting(RemovedKind.Note)
    }

    private suspend fun aPlantChildWithAnUnrelatedCutting(kind: RemovedKind) {
        photoSet()
        val other = RawRecord.read(active.space, "propagations",
            """{"id":"${id(1)}","nickname":"Unrelated cutting","deletedAt":null}""")
        store.saveLocal(listOf(other))
        val old = rows(session().load(labels)).single { it.item.kind == kind }
        val shownOwner = rows(session().load(labels)).single { it.item.kind == RemovedKind.Plant }
        assertNotNull(session().restore(shownOwner, labels))
        val later = raw("plants", 1, """"nickname":"Fern","future":12""", "2026-01-15T09:00:00Z")
        store.saveLocal(listOf(later))

        // The stale tap must do nothing, even though the other subject never changed.
        assertNull("A stale ${kind.name} tap must keep the new plant removal", session().restore(old, labels))
        assertEquals(later, store.find(plant.key))
        assertEquals(note, store.find(note.key))
        assertEquals(photo, store.find(photo.key))
        assertEquals(other, store.find(other.key))
        assertTrue(media.photoUploads(active.space, null, 10).isEmpty())

        val fresh = rows(session().load(labels)).single { it.item.kind == kind }
        assertEquals("Fern", fresh.alsoPutsBack)
        assertEquals("plants/" + id(1), fresh.openLink)
        assertEquals(fresh, session().restore(fresh, labels)?.row)
        assertEquals(JsonNull, store.find(plant.key)!!.data["deletedAt"])
        assertEquals(other, store.find(other.key))
        assertNull(session().restore(fresh, labels))
        assertEquals(if (kind == RemovedKind.Photo) listOf(id(2)) else emptyList<String>(),
            media.photoUploads(active.space, null, 10).map { it.id })
    }

    @Test fun aPhotoCanStillBeRestoredWhenItsOwnerIsAlreadyBack() = runBlocking {
        photoSet()
        val old = freshRow()
        val shownOwner = rows(session().load(labels)).single { it.item.kind == RemovedKind.Plant }
        assertNotNull(session().restore(shownOwner, labels))
        val kept = store.find(plant.key)
        assertNotNull(session().restore(old, labels))
        assertEquals(kept, store.find(plant.key))
    }

    @Test fun revokedRoleAndOtherOwnerNeverReadOrSave() = runBlocking {
        store.saveLocal(listOf(plant))
        val row = rows(session().load(labels)).single()
        val noReads = object : RecordStore by store {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> = throw AssertionError("read")
        }
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            current = ActiveRecords(Login("synthetic"), role = role)
            assertTrue(runCatching { session(noReads, owner = current!!).load(labels) }.exceptionOrNull() is IllegalStateException)
            assertTrue(runCatching { session().restore(row, labels) }.isFailure)
        }
        assertEquals(JsonPrimitive(at), store.find(plant.key)!!.data["deletedAt"])
    }

    @Test fun roleChangeDuringTheCommitRollsBackBothSides() = runBlocking {
        photoSet()
        val row = freshRow()
        val roles = object : RecordStore by store {
            override suspend fun saveRestore(records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
                batch: RestoreBatch?, checkActive: () -> Unit) = store.saveRestore(records, originals, batch) {
                current = null
                checkActive()
            }
        }
        assertTrue(runCatching { session(roles).restore(row, labels) }.isFailure)
        assertEquals(photo, store.find(photo.key))
        assertTrue(media.photoUploads(active.space, null, 10).isEmpty())
    }

    @Test fun bothTimestampSpellingsAreSafeForTheNextSync() = runBlocking {
        val mixed = RawRecord.read(active.space, "plants", """{"id":"${id(1)}","nickname":"Fern","updatedAt":"2026-01-15T10:00:03Z","UpdatedAt":"2026-01-25T10:00:00Z","deletedAt":"$at","DeletedAt":"$at"}""")
        store.saveLocal(listOf(mixed))
        session().restore(rows(session().load(labels)).single(), labels)
        val after = store.find(mixed.key)!!
        assertEquals(Instant.parse("2026-01-15T10:00:03.0000001Z"), RecordStamp.read(after.json, TimeZone.UTC)!!.updatedAt)
        assertNull(RecordStamp.read(after.json, TimeZone.UTC)!!.deletedAt)
        assertTrue(session().load(labels).empty)
    }
}
