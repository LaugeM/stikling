package app.stikling

import app.stikling.core.media.MediaStore
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.SignInStore
import app.stikling.core.storage.WaitingItem
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.MediaServer
import app.stikling.core.sync.MediaSync
import app.stikling.core.sync.Membership
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.PhotoUsage
import app.stikling.core.sync.StoredPhoto
import app.stikling.core.sync.UploadOutcome
import app.stikling.storage.FileMediaStore
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.io.File
import java.io.IOException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalRemovalTest {
    @get:Rule val folder = TemporaryFolder()

    private val person = id(1)
    private val home = collectionSpace(person, id(3))
    private val work = collectionSpace(person, id(4))
    private val settings = RecordSpace(RecordOwner.Person, person)
    private val kinds = setOf("plants", "photos", "files", "settings")
    private val store = MemoryRecordStore()
    private val forgotten = mutableListOf<RecordSpace>()

    /** The store as a new process opens it. */
    private fun images() = FileMediaStore(folder.root.toPath(), Dispatchers.IO)

    private fun removal(media: MediaStore = images()) = LocalRemoval(store, media, forgotten::add)

    private suspend fun directory(vararg collections: Membership) =
        store.saveDirectory(CollectionDirectory(person, collections.toList(), "Sam"))

    /** Two synced collections with three photos and a file each, and nothing waiting. */
    private suspend fun synced() {
        val media = images()
        for (space in listOf(home, work)) {
            store.saveLocal((5..7).map { record("photos", """{"id":"${id(it)}"}""", space) } + record("files", """{"id":"${id(5)}"}""", space))
            for (n in 5..7) {
                media.putFetchedPhoto(space, id(n), PhotoSize.Thumbnail, byteArrayOf(1))
                media.putFetchedPhoto(space, id(n), PhotoSize.Full, byteArrayOf(2))
            }
            media.putFetchedFile(space, id(5), byteArrayOf(3))
            store.markSent(store.pending(space, kinds, 100, null))
        }
        store.saveLocal(listOf(record("settings", """{"id":"${id(9)}"}""", settings)))
        store.markSent(store.pending(settings, kinds, 100, null))
        directory(Membership(id(3), "Home", CollectionRole.Editor), Membership(id(4), "Work", CollectionRole.Viewer))
        // Saved with no account.
        store.saveLocal(listOf(record("photos", """{"id":"${id(5)}"}""")))
        media.putPhoto(MainSpaces.collection, id(5), byteArrayOf(4), byteArrayOf(5))
    }

    private suspend fun checkEverythingIsHere() {
        for (space in listOf(home, work)) {
            assertEquals(3, store.list(space, "photos").size)
            for (n in 5..7) assertTrue(images().hasPhoto(space, id(n), PhotoSize.Full))
            assertTrue(images().hasFile(space, id(5)))
        }
        assertEquals("Sam", removal().people().single().name)
        assertTrue(store.removals().isEmpty())
    }

    private suspend fun checkOnlySignedOutIsLeft() {
        assertEquals(setOf(MainSpaces.collection), store.recordSpaces())
        assertEquals(setOf(MainSpaces.collection), images().spaces())
        assertArrayEquals(byteArrayOf(4), images().photo(MainSpaces.collection, id(5), PhotoSize.Full))
        assertEquals(1, images().photoUploads(MainSpaces.collection, null, 10).size)
        assertTrue(store.removals().isEmpty())
        assertTrue(removal().people().isEmpty())
        // The folder of the collection itself is gone too.
        assertEquals(listOf(MainSpaces.collection.id), folder.root.list()!!.filter { it != "tmp" })
    }

    @Test
    fun everythingOfThePersonGoesAndWhatHasNoAccountStays() = runBlocking {
        synced()
        assertTrue(removal().remove(person).nothing)
        checkOnlySignedOutIsLeft()
        assertEquals(setOf(home, work, settings), forgotten.toSet())
    }

    private class Killed : Error()

    /** Lets [steps] records be looked up while images are freed, and then the process stops. */
    private fun dyingAfter(steps: Int): MediaStore {
        val media = images()
        var left = steps
        return object : MediaStore by media {
            override suspend fun clearSent(
                space: RecordSpace, accepted: Set<WaitingItem>, inUse: suspend (RecordKey) -> Boolean,
            ) {
                if (left == 0) throw Killed()
                media.clearSent(space, accepted) {
                    if (left-- == 0) throw Killed()
                    inUse(it)
                }
                if (left == 0) throw Killed()
            }
        }
    }

    @Test
    fun aRemovalStoppedAnywhereIsFinishedByTheNextStart() = runBlocking {
        // Eight images and files in all, so this stops before, between and after each of them.
        for (step in 0..8) {
            synced()
            assertTrue(runCatching { removal(dyingAfter(step)).remove(person) }.exceptionOrNull() is Killed)
            assertTrue(store.recordSpaces().none { it == home || it == work || it == settings })
            assertTrue(store.removals().isNotEmpty())
            removal().finish()
            checkOnlySignedOutIsLeft()
        }
    }

    @Test
    fun aRemovalStoppedBeforeTheDatabaseIsDoneChangesNothing() = runBlocking {
        synced()
        val dying = object : SignInStore by store {
            override suspend fun removePerson(
                personId: String, media: Set<RecordSpace>, accepted: Set<WaitingItem>, uploads: Set<WaitingItem>,
            ): Boolean = throw Killed()
        }
        assertTrue(runCatching { LocalRemoval(dying, images(), forgotten::add).remove(person) }.exceptionOrNull() is Killed)
        removal().finish()
        checkEverythingIsHere()
        assertTrue(forgotten.isEmpty())
    }

    @Test
    fun whatANewSignInBroughtBackSurvivesTheRestOfTheRemoval() = runBlocking {
        synced()
        assertTrue(runCatching { removal(dyingAfter(1)).remove(person) }.exceptionOrNull() is Killed)
        val before = forgotten.size
        // The same person signs in again before the rest is freed, and takes a new photo.
        store.saveFromServer(listOf(app.stikling.core.storage.ServerCopy(record("photos", """{"id":"${id(7)}"}""", home), null)))
        directory(Membership(id(3), "Home", CollectionRole.Editor))
        images().putFetchedPhoto(home, id(7), PhotoSize.Thumbnail, byteArrayOf(1))
        images().putPhoto(home, id(8), byteArrayOf(8), byteArrayOf(9))
        repeat(2) { removal().finish() }
        assertTrue(images().hasPhoto(home, id(7), PhotoSize.Thumbnail))
        assertArrayEquals(byteArrayOf(8), images().photo(home, id(8), PhotoSize.Full))
        assertFalse(images().hasPhoto(home, id(6), PhotoSize.Full))
        assertTrue(images().spaces().none { it == work })
        // Its last sync and chosen collection belong to the new sign-in.
        assertEquals(before, forgotten.size)
    }

    @Test
    fun anImageThatCannotBeFreedNowIsFreedLater() = runBlocking {
        synced()
        val media = images()
        val stuck = object : MediaStore by media {
            override suspend fun clearSent(
                space: RecordSpace, accepted: Set<WaitingItem>, inUse: suspend (RecordKey) -> Boolean,
            ) = throw IOException()
        }
        assertTrue(removal(stuck).remove(person).nothing)
        assertTrue(store.removals().isNotEmpty())
        removal().finish()
        checkOnlySignedOutIsLeft()
    }

    private fun Waiting.inNumbers() = copy(items = emptySet(), uploads = emptySet())

    private suspend fun checkRefused(expected: Waiting) {
        assertEquals(expected, removal().check(person).waiting.inNumbers())
        assertEquals(expected, removal().remove(person).inNumbers())
        checkEverythingIsHere()
    }

    @Test
    fun aWaitingChangePhotoOrFileInAnyCollectionStopsTheRemoval() = runBlocking {
        synced()
        images().queuePhotoUpload(work, id(5))
        images().queueFileUpload(home, id(5))
        checkRefused(Waiting(media = 2, canSend = true))
        store.edit(RecordKey(settings, "settings", id(9)), listOf(JsonEdit.Set(listOf(JsonStep.Field("x")), JsonPrimitive(1))))
        checkRefused(Waiting(changes = 1, media = 2, canSend = true))
    }

    @Test
    fun aTagRenameThePublicPagesWaitForStopsTheRemoval() = runBlocking {
        synced()
        val renames = mutableMapOf(home to setOf("1 a"))
        val removal = LocalRemoval(store, images(), forgotten::add) { renames[it].orEmpty() }
        val editor = removal.check(person).waiting
        assertEquals(1, editor.changes)
        assertTrue(editor.canSend)
        assertEquals(editor, removal.remove(person, editor))
        // Only an editor can send it, so now it can only be lost.
        directory(Membership(id(3), "Home", CollectionRole.Viewer), Membership(id(4), "Work", CollectionRole.Viewer))
        val viewer = removal.check(person).waiting
        assertFalse(viewer.canSend)
        assertEquals(viewer, removal.remove(person))
        renames[home] = setOf("1 a", "2 b")
        assertEquals(2, removal.remove(person, viewer).changes)
        checkEverythingIsHere()
        assertTrue(removal.remove(person, removal.check(person).waiting).nothing)
        checkOnlySignedOutIsLeft()
    }

    @Test
    fun whatTheServerTurnedAwayStopsTheRemovalWhileItIsHere() = runBlocking {
        synced()
        directory(Membership(id(3), "Home", CollectionRole.Viewer), Membership(id(4), "Work", CollectionRole.Viewer))
        val photo = RecordKey(home, "photos", id(5))
        store.noteMediaOnlyHere(listOf(photo))
        checkRefused(Waiting(turnedAway = 1))
        store.edit(photo, listOf(JsonEdit.Set(listOf(JsonStep.Field("caption")), JsonPrimitive("x"))))
        store.blockPending(store.pending(home, kinds, 10, null))
        checkRefused(Waiting(turnedAway = 2))
        // Its image has been freed since, so only the record is left to lose.
        images().removePhoto(home, id(5))
        assertEquals(Waiting(turnedAway = 1), removal().remove(person).inNumbers())
    }

    @Test
    fun whatARoleHeldBackCanBeSentOnceTheRoleAllowsIt() = runBlocking {
        suspend fun canSend(role: CollectionRole?): Boolean {
            val work = Membership(id(4), "Work", CollectionRole.Viewer)
            if (role == null) directory(work) else directory(Membership(id(3), "Home", role), work)
            val shown = removal().check(person).waiting
            if (shown.canSend) assertEquals(shown, removal().remove(person, shown))
            return shown.canSend
        }
        suspend fun checkRoles(viewer: Boolean, helper: Boolean, editor: Boolean) {
            assertFalse(canSend(null))
            assertEquals(viewer, canSend(CollectionRole.Viewer))
            assertEquals(helper, canSend(CollectionRole.Helper))
            assertEquals(editor, canSend(CollectionRole.Editor))
        }
        suspend fun start() {
            synced()
            store.markSent(store.pending(home, kinds, 100, null))
            store.forgetMediaOnlyHere(store.mediaOnlyHere(home))
        }
        suspend fun block(record: RawRecord) {
            start()
            store.saveLocal(listOf(record))
            store.blockPending(store.pending(home, kinds, 100, null))
        }
        val mine = "\"createdBy\":\"$person\""

        block(record("plants", """{"id":"${id(8)}"}""", home))
        checkRoles(viewer = false, helper = false, editor = true)
        // A helper sends only their own photos.
        block(record("photos", """{"id":"${id(5)}","createdBy":"${id(2)}"}""", home))
        checkRoles(viewer = false, helper = false, editor = true)
        block(record("photos", """{"id":"${id(5)}",$mine}""", home))
        checkRoles(viewer = false, helper = true, editor = true)
        // The server knows it as someone else's, so only an editor can send it.
        val turnedDown = store.pending(home, kinds, 100, null)
        store.noteRefused(turnedDown.map { WaitingItem(it.key, it.mark) })
        store.blockPending(turnedDown)
        checkRoles(viewer = false, helper = false, editor = true)
        // The server refuses the record itself, so a role changes nothing.
        refuse(home)
        checkRoles(viewer = false, helper = false, editor = false)

        // The images and files have their own notes.
        suspend fun note(kind: String, json: String) {
            start()
            store.saveLocal(listOf(record(kind, json, home)))
            store.markSent(store.pending(home, kinds, 100, null))
            store.noteMediaOnlyHere(listOf(RecordKey(home, kind, id(5))))
        }
        note("photos", """{"id":"${id(5)}",$mine}""")
        checkRoles(viewer = false, helper = true, editor = true)
        store.noteRefusedUploads(listOf(WaitingItem(RecordKey(home, "photos", id(5)), "")))
        checkRoles(viewer = false, helper = false, editor = true)
        note("files", """{"id":"${id(5)}",$mine}""")
        checkRoles(viewer = false, helper = false, editor = true)
        note("photos", """{"id":"${id(5)}",$mine,"deletedAt":"2026-12-01T10:00:00Z"}""")
        checkRoles(viewer = false, helper = false, editor = false)
    }

    @Test
    fun aCollectionTheAccountCannotOpenStopsTheRemoval() = runBlocking {
        synced()
        directory(
            Membership(id(3), "Home", CollectionRole.Editor),
            Membership(id(4), "Work", CollectionRole.Viewer, gone = true, ownerName = "Anna"),
            Membership(id(6), "Empty", CollectionRole.Viewer, gone = true),
        )
        checkRefused(Waiting(gone = listOf(Gone("Work", photos = 3, ownerName = "Anna"))))
        directory(Membership(id(3), "Home", CollectionRole.Editor))
        checkRefused(Waiting(gone = listOf(Gone(null, photos = 3))))
    }

    @Test
    fun imagesWithoutRecordsAndAnUnknownNameAreStillFound() = runBlocking {
        images().putFetchedFile(home, id(5), byteArrayOf(1))
        val found = removal().people().single()
        assertEquals(person, found.personId)
        assertNull(found.name)
        assertEquals(Waiting(gone = listOf(Gone(null))), found.waiting)
    }

    private suspend fun changeSettings(value: Int) =
        store.edit(RecordKey(settings, "settings", id(9)), listOf(JsonEdit.Set(listOf(JsonStep.Field("x")), JsonPrimitive(value))))

    /** Marks what waits in the space as refused by the server, as a sync does. */
    private suspend fun refuse(space: RecordSpace) {
        store.noteRefused(store.pending(space, kinds, 100, null).map { WaitingItem(it.key, it.mark) })
        if (space.owner == RecordOwner.Person) return
        store.noteRefusedUploads(
            images().photoUploads(space, null, 10).map { WaitingItem(RecordKey(space, "photos", it.id), it.mark) } +
                images().fileUploads(space, null, 10).map { WaitingItem(RecordKey(space, "files", it.id), it.mark) },
        )
    }

    /** One of everything that is in the way and can't be sent, in a collection that is open and one that isn't. */
    private suspend fun syncedWithSomethingOfEveryKindInTheWay() {
        synced()
        images().queuePhotoUpload(home, id(5))
        images().putPhoto(home, id(6), byteArrayOf(2), byteArrayOf(1))
        images().queueFileUpload(work, id(5))
        store.edit(RecordKey(home, "photos", id(5)), listOf(JsonEdit.Set(listOf(JsonStep.Field("caption")), JsonPrimitive("x"))))
        store.blockPending(store.pending(home, kinds, 10, null))
        changeSettings(1)
        refuse(settings)
        refuse(home)
        store.noteMediaOnlyHere(listOf(RecordKey(work, "photos", id(7))))
        directory(Membership(id(3), "Home", CollectionRole.Editor), Membership(id(4), "Work", CollectionRole.Viewer, gone = true))
    }

    @Test
    fun whatWasAcceptedGoesTooAlsoWhenItIsStoppedAnywhere() = runBlocking {
        for (step in 0..8) {
            syncedWithSomethingOfEveryKindInTheWay()
            val shown = removal().check(person).waiting
            assertEquals(Waiting(media = 1, turnedAway = 5, gone = listOf(Gone("Work", photos = 3))), shown.inNumbers())
            assertFalse(removal().remove(person).nothing)
            assertTrue(runCatching { removal(dyingAfter(step)).remove(person, shown) }.exceptionOrNull() is Killed)
            removal().finish()
            checkOnlySignedOutIsLeft()
        }
    }

    @Test
    fun anUploadStoppedBetweenItsBytesAndItsEntryIsFinishedToo() = runBlocking {
        syncedWithSomethingOfEveryKindInTheWay()
        val shown = removal().check(person).waiting
        runCatching { removal(dyingAfter(0)).remove(person, shown) }
        File(folder.root, "${home.id}/photos/${id(5)}.full").delete()
        File(folder.root, "${home.id}/photos/${id(5)}.thumb").delete()
        removal().finish()
        checkOnlySignedOutIsLeft()
    }

    @Test
    fun moreThanThePersonWasShownStopsTheRemovalAndIsReturned() = runBlocking {
        syncedWithSomethingOfEveryKindInTheWay()
        val shown = removal().check(person).waiting
        val changes: List<suspend () -> Unit> = listOf(
            // The same number of changes, but one of them is newer than what was shown.
            { changeSettings(2); refuse(settings) },
            { images().queueFileUpload(work, id(5)) },
            { store.noteMediaOnlyHere(listOf(RecordKey(work, "photos", id(6)))) },
            { directory(Membership(id(4), "Work", CollectionRole.Viewer, gone = true)) },
        )
        var accepted = shown
        for (change in changes) {
            change()
            val now = removal().remove(person, accepted)
            assertFalse(now.nothing)
            assertTrue(store.recordSpaces().containsAll(listOf(home, work, settings)))
            assertTrue(store.removals().isEmpty())
            accepted = now
        }
        assertTrue(removal().remove(person, accepted).nothing)
        checkOnlySignedOutIsLeft()
    }

    @Test
    fun whatCanStillBeSentIsNeverRemovedAlsoWhenItWasAccepted() = runBlocking {
        val waits: List<suspend () -> Unit> = listOf(
            { changeSettings(5) },
            { images().queuePhotoUpload(home, id(5)) },
            { images().queueFileUpload(home, id(5)) },
            { store.saveLocal(listOf(record("photos", """{"id":"${id(8)}"}""", home))) },
        )
        for (wait in waits) {
            syncedWithSomethingOfEveryKindInTheWay()
            wait()
            val shown = removal().check(person).waiting
            assertTrue(shown.canSend)
            assertEquals(shown, removal().remove(person, shown))
            assertTrue(store.recordSpaces().containsAll(listOf(home, work, settings)))
            refuse(settings)
            refuse(home)
            assertTrue(removal().remove(person, removal().check(person).waiting).nothing)
            checkOnlySignedOutIsLeft()
        }
    }

    /** A server that answers every image and file the same. */
    private class Answering(private val outcome: UploadOutcome) : MediaServer {
        override suspend fun storedPhotos(collectionId: String, ids: List<String>) = emptyList<StoredPhoto>()
        override suspend fun uploadPhoto(collectionId: String, photoId: String, size: PhotoSize, bytes: ByteArray) = outcome
        override suspend fun downloadPhoto(collectionId: String, photoId: String, size: PhotoSize): ByteArray? = null
        override suspend fun storedFiles(collectionId: String, ids: List<String>) = emptyList<String>()
        override suspend fun uploadFile(collectionId: String, fileId: String, bytes: ByteArray) = outcome
        override suspend fun downloadFile(collectionId: String, fileId: String): ByteArray? = null
        override suspend fun photoUsage(collectionId: String) = PhotoUsage(0, 0)
    }

    /** Deleted to sync and the server, which read the exact name, and shown by the app, which reads the last spelling. */
    private fun deletedByNameOnly(kind: String, n: Int) = record(
        kind, """{"id":"${id(n)}","deletedAt":"2026-12-01T10:00:00Z","DeletedAt":null}""", home,
    )

    private suspend fun checkTheOnlyCopyIsWarnedAbout() {
        val waiting = removal().check(person).waiting
        assertEquals(1, waiting.deletedOnServer)
        assertEquals(Waiting(deletedOnServer = 1, items = waiting.items), waiting)
        assertEquals(waiting, removal().remove(person))
        assertEquals("Sam", removal().people().single().name)
        assertTrue(removal().remove(person, waiting).nothing)
    }

    @Test
    fun aPhotoOrAFileThatOnlySyncCallsDeletedIsWarnedAbout() = runBlocking {
        for ((kind, n) in listOf("photos" to 5, "files" to 5)) {
            synced()
            store.saveLocal(listOf(deletedByNameOnly(kind, n)))
            if (kind == "photos") images().queuePhotoUpload(home, id(n)) else images().queueFileUpload(home, id(n))
            store.markSent(store.pending(home, kinds, 100, null))
            syncMedia(UploadOutcome.Uploaded)

            assertTrue(images().photoUploads(home, null, 10).isEmpty() && images().fileUploads(home, null, 10).isEmpty())
            checkTheOnlyCopyIsWarnedAbout()
        }
    }

    @Test
    fun aPlantThatOnlySyncCallsDeletedIsWarnedAboutInACollectionTheAccountCanOpen() = runBlocking {
        synced()
        store.saveLocal(listOf(deletedByNameOnly("plants", 8)))
        store.markSent(store.pending(home, kinds, 100, null))
        checkTheOnlyCopyIsWarnedAbout()
    }

    @Test
    fun aDeletedRecordGivesNoWarning() = runBlocking {
        synced()
        val deleted = """"deletedAt":"2026-12-01T10:00:00Z""""
        store.saveLocal(listOf("plants" to 8, "photos" to 5, "files" to 5).map { (kind, n) ->
            record(kind, """{"id":"${id(n)}",$deleted}""", home)
        })
        images().queuePhotoUpload(home, id(5))
        images().queueFileUpload(home, id(5))
        store.markSent(store.pending(home, kinds, 100, null))
        syncMedia(UploadOutcome.Uploaded)

        assertEquals(Waiting(), removal().check(person).waiting)
    }

    private suspend fun syncMedia(answer: UploadOutcome) =
        MediaSync(store, images(), Answering(answer), TimeZone.UTC, { home }) { Clock.System.now() }
            .sync(home.id, person, CollectionRole.Editor)

    @Test
    fun whatTheServerTurnedAwayForItsRefusedRecordCannotBeSent() = runBlocking {
        // The server doesn't have the record (404), or has it as deleted (410).
        for (answer in listOf(UploadOutcome.NotYet, UploadOutcome.Gone)) {
            synced()
            val keys = listOf(RecordKey(home, "photos", id(5)), RecordKey(home, "files", id(5)))
            suspend fun change(text: String) {
                for (key in keys) store.edit(key, listOf(JsonEdit.Set(listOf(JsonStep.Field("x")), JsonPrimitive(text))))
            }
            suspend fun refuseRecords() =
                store.noteRefused(store.pending(home, kinds, 100, null).map { WaitingItem(it.key, it.mark) })
            change("a")
            images().queuePhotoUpload(home, id(5))
            images().queueFileUpload(home, id(5))
            refuseRecords()
            // The server can have an older version of the record, and then it takes the bytes.
            checkRefused(Waiting(media = 2, turnedAway = 2, canSend = true))

            syncMedia(answer)
            checkRefused(Waiting(turnedAway = 4))

            // A new change can be accepted, and the bytes after it.
            change("b")
            checkRefused(Waiting(changes = 2, media = 2, canSend = true))
            refuseRecords()
            syncMedia(answer)
            checkRefused(Waiting(turnedAway = 4))
            val pending = store.pending(home, kinds, 100, null)
            store.markSent(pending)
            checkRefused(Waiting(media = 2, canSend = true))

            change("c")
            refuseRecords()
            syncMedia(answer)
            val shown = removal().check(person).waiting
            assertFalse(shown.canSend)
            assertTrue(removal().remove(person, shown).nothing)
            checkOnlySignedOutIsLeft()
        }
    }

    @Test
    fun whatTheRoleDoesNotSendCannotBeSentAndIsStillTold() = runBlocking {
        synced()
        images().queuePhotoUpload(home, id(5))
        images().queueFileUpload(home, id(5))
        suspend fun role(role: CollectionRole) =
            directory(Membership(id(3), "Home", role), Membership(id(4), "Work", CollectionRole.Editor))

        role(CollectionRole.Viewer)
        val viewer = removal().check(person).waiting
        assertFalse(viewer.canSend)
        assertEquals(2, viewer.media)
        // Still on the list, and only a yes to what was shown can take it.
        assertEquals(viewer, removal().remove(person))
        assertEquals(1, images().photoUploads(home, null, 10).size)
        assertEquals(1, images().fileUploads(home, null, 10).size)

        // A helper sends photos, but no files.
        role(CollectionRole.Helper)
        assertTrue(removal().check(person).waiting.canSend)
        images().unlistPhotoUploads(home, images().photoUploads(home, null, 10))
        assertFalse(removal().check(person).waiting.canSend)

        role(CollectionRole.Editor)
        assertTrue(removal().check(person).waiting.canSend)
    }

    @Test
    fun aViewersChangesCannotBeSent() = runBlocking {
        synced()
        store.saveLocal(listOf(record("photos", """{"id":"${id(6)}"}""", work)))
        directory(Membership(id(3), "Home", CollectionRole.Editor), Membership(id(4), "Work", CollectionRole.Viewer))
        val shown = removal().check(person).waiting
        assertFalse(shown.canSend)
        assertEquals(1, shown.changes)
    }

    @Test
    fun aPhotoQueuedAgainAfterTheRemovalWasAcceptedStays() = runBlocking {
        syncedWithSomethingOfEveryKindInTheWay()
        val shown = removal().check(person).waiting
        runCatching { removal(dyingAfter(0)).remove(person, shown) }
        images().queuePhotoUpload(home, id(5))
        removal().finish()
        assertTrue(images().hasPhoto(home, id(5), PhotoSize.Full))
        assertFalse(images().hasPhoto(home, id(6), PhotoSize.Full))
        assertEquals(1, removal().check(person).waiting.media)
    }

    @Test
    fun onlyWhatAnOpenCollectionWaitsWithCanBeSent() = runBlocking {
        synced()
        directory(Membership(id(3), "Home", CollectionRole.Editor), Membership(id(4), "Work", CollectionRole.Editor))
        store.saveLocal(listOf(record("photos", """{"id":"${id(6)}"}""", work)))
        images().queueFileUpload(work, id(5))
        assertTrue(removal().check(person).waiting.canSend)
        directory(Membership(id(3), "Home", CollectionRole.Editor), Membership(id(4), "Work", CollectionRole.Viewer, gone = true))
        assertFalse(removal().check(person).waiting.canSend)
        assertEquals(1, removal().check(person).waiting.changes)
        directory(Membership(id(3), "Home", CollectionRole.Editor))
        assertFalse(removal().check(person).waiting.canSend)
        images().queuePhotoUpload(home, id(5))
        assertTrue(removal().check(person).waiting.canSend)
    }

    @Test
    fun aRecordThatCannotBeReadKeepsItsImageAndTheRestIsStillFreed() = runBlocking {
        synced()
        runCatching { removal(dyingAfter(0)).remove(person) }
        val damaged = object : SignInStore by store {
            override suspend fun find(key: RecordKey): RawRecord? =
                if (key.space == home && key.id == id(5)) error("A stored record does not match its key.") else store.find(key)
        }
        LocalRemoval(damaged, images(), forgotten::add).finish()
        assertTrue(images().hasPhoto(home, id(5), PhotoSize.Full))
        assertFalse(images().hasPhoto(home, id(6), PhotoSize.Full))
        assertFalse(images().spaces().contains(work))
    }

    @Test
    fun oneSpaceThatFailsIsTriedAgainAndDoesNotStopTheOthers() = runBlocking {
        synced()
        runCatching { removal(dyingAfter(0)).remove(person) }
        val media = images()
        val stuck = object : MediaStore by media {
            override suspend fun clearSent(
                space: RecordSpace, accepted: Set<WaitingItem>, inUse: suspend (RecordKey) -> Boolean,
            ) = if (space == home) error("Unexpected") else media.clearSent(space, accepted, inUse)
        }
        removal(stuck).finish()
        assertEquals(setOf(home), store.removals())
        assertFalse(images().spaces().contains(work))
        removal().finish()
        checkOnlySignedOutIsLeft()
    }

    @Test
    fun aRecordTheWebStillReadsIsCountedInWhatWouldBeLost() = runBlocking {
        synced()
        store.saveLocal(listOf(
            record("plants", """{"id":"${id(8)}","deletedAt":"2026-01-01T00:00:00Z","DeletedAt":null}""", work),
            record("plants", """{"id":"${id(9)}","deletedAt":"2026-01-01T00:00:00Z"}""", work),
        ))
        store.markSent(store.pending(work, kinds, 100, null))
        directory(Membership(id(3), "Home", CollectionRole.Editor), Membership(id(4), "Work", CollectionRole.Viewer, gone = true))

        assertEquals(listOf(Gone("Work", plants = 1, photos = 3)), removal().check(person).waiting.gone)
    }
}
