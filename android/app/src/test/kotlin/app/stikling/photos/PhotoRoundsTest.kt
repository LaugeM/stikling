package app.stikling.photos

import android.content.Context
import android.net.Uri
import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.care.SubjectType
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.now
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What becomes of picked photos when the app is stopped before they are on their plant. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoRoundsTest {
    /** Ends the work at once, past everything that handles a failure, as when Android stops the app. */
    private class Stopped : Error("The app was stopped")

    private val context: Context = RuntimeEnvironment.getApplication()
    private val clock = object : Clock {
        override fun now(): Instant = app.stikling.today.TodayRecords.now
    }
    private val records = MemoryRecordStore()
    private val images = MemoryMediaStore { now }
    private var active: ActiveRecords? = ActiveRecords()
    private val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(1))
    private val draft = target.copy(id = id(9), draft = true)
    private val opened = mutableMapOf<String, Int>()
    private var process = 0
    private var stopped = 0

    private fun stop(): Nothing {
        stopped = process
        throw Stopped()
    }

    private val root = File(context.filesDir, "photo-inbox")

    private fun inbox() = PhotoInbox(context, clock)

    /** The app as it is after a start. Everything it knows from before is on the phone. */
    private fun start(store: RecordStore = records, media: MediaStore = images, inbox: PhotoInbox = inbox()): Photos {
        val mine = ++process
        return Photos(
            CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> }), inbox,
            // One that was stopped can't tidy up after itself either
            { if (stopped == mine) throw Stopped() else store }, { media },
            { active }, { }, clock, { TimeZone.UTC },
        )
    }

    private fun restarted() = start().also { runBlocking { it.load().join() } }

    private fun plant(number: Int = 1) = runBlocking {
        records.saveLocal(listOf(RawRecord.read(MainSpaces.collection, "plants", """{"id":"${id(number)}","nickname":"Fern"}""")))
    }

    /** A photo in the gallery. [open] gets how many times it has been opened, this one included. */
    private fun photo(name: String, open: (Int) -> Unit = {}): Uri = Uri.parse("content://gallery.test/$name").also { uri ->
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            val times = synchronized(opened) { ((opened[name] ?: 0) + 1).also { opened[name] = it } }
            open(times)
            ByteArrayInputStream(TestPhotos.jpeg())
        }
    }

    private fun stoppedAt(name: String) = photo(name) { if (it == 1) stop() }

    private fun all(kind: String, space: RecordSpace = MainSpaces.collection) = runBlocking { records.list(space, kind) }
    private fun RawRecord.text(name: String) = data.getValue(name).toString().trim('"')
    private fun rights() = context.contentResolver.persistedUriPermissions.map { it.uri }
    private fun notes() = File(root, "rounds").listFiles().orEmpty().filter { it.isFile }.map { it.name }

    private fun nothingLeft() {
        assertEquals(emptyList<String>(), notes())
        assertEquals(emptyList<Uri>(), rights())
    }

    @Test
    fun aRoundIsNotedBeforeThePickerIsLetGo() = runBlocking {
        plant()
        val gate = CountDownLatch(1)
        val photos = start()
        val address = photo("a") { gate.await() }
        val job = photos.add(listOf(address), target)!!
        try {
            assertTrue(notes().any { it.endsWith(".json") })
            assertEquals(listOf(address), rights())
        } finally {
            gate.countDown()
        }
        job.join()
        assertEquals(1, all("photos").size)
        nothingLeft()
    }

    @Test
    fun aStopBeforeTheFirstPhotoIsReadLosesNone() = runBlocking {
        plant()
        start().add(listOf(stoppedAt("a"), photo("b"), photo("c")), target)!!.join()
        assertEquals(0, all("photos").size + inbox().list().size)
        assertEquals(3, rights().size)

        val photos = restarted()
        assertEquals(3, photos.state.value.button!!.added)
        assertEquals(setOf(id(1)), all("photos").map { it.text("subjectId") }.toSet())
        assertEquals(3, all("photos").size)
        assertEquals(1, all("timeline").size)
        assertTrue(photos.state.value.waiting!!.isEmpty() && photos.state.value.missing.isEmpty() && photos.state.value.busy.isEmpty())
        nothingLeft()
    }

    @Test
    fun aStopAfterSomePhotosReadsOnlyTheRest() = runBlocking {
        plant()
        start().add(listOf(photo("a"), photo("b"), stoppedAt("c"), photo("d")), target)!!.join()
        assertEquals(2, inbox().list().size)
        assertEquals(2, rights().size)

        restarted()
        assertEquals(4, all("photos").size)
        assertEquals(mapOf("a" to 1, "b" to 1, "c" to 2, "d" to 1), opened)
        nothingLeft()
    }

    @Test
    fun aStopWhileThePhotosAreAddedPutsThemOnThePlantTheNextTime() = runBlocking {
        plant()
        val stopping = object : MediaStore by images {
            override suspend fun putPhoto(space: RecordSpace, id: String, full: ByteArray, thumbnail: ByteArray?, queue: Boolean) =
                stop()
        }
        start(media = stopping).add(listOf(photo("a"), photo("b")), target)!!.join()
        assertEquals(2, inbox().list().size)
        assertEquals(0, all("photos").size)

        restarted()
        assertEquals(2, all("photos").size)
        assertEquals(mapOf("a" to 1, "b" to 1), opened)
        assertTrue(inbox().list().isEmpty())
        nothingLeft()
    }

    @Test
    fun aStopAfterTheRecordsWereSavedDoublesNothing() = runBlocking {
        plant()
        val stopping = object : RecordStore by records {
            override suspend fun saveLocal(records: List<RawRecord>) {
                this@PhotoRoundsTest.records.saveLocal(records)
                stop()
            }
        }
        start(stopping).add(listOf(photo("a"), photo("b")), target)!!.join()
        assertEquals(2, all("photos").size)

        val photos = restarted()
        assertEquals(2, all("photos").size)
        assertEquals(1, all("timeline").size)
        assertTrue(photos.state.value.waiting!!.isEmpty() && photos.state.value.missing.isEmpty())
        assertEquals(mapOf("a" to 1, "b" to 1), opened)
        nothingLeft()
    }

    @Test
    fun aPhotoWhoseRecordMovedWhenSomeoneSignedInIsNotAddedAgain() = runBlocking {
        plant()
        val who = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Editor)
        inbox().rounds.start(PhotoRound("round", target, 1, listOf(RoundPhoto(id(5), photo("a")))))
        records.saveLocal(listOf(RawRecord.read(who.space, "photos", """{"id":"${id(5)}"}""")))
        active = who

        val photos = restarted()
        assertEquals(emptyMap<String, Int>(), opened)
        assertEquals(0, all("photos").size)
        assertTrue(photos.state.value.waiting!!.isEmpty() && photos.state.value.missing.isEmpty())
        nothingLeft()
    }

    @Test
    fun aRightThatIsRefusedStopsNothing() = runBlocking {
        plant()
        val photos = start(inbox = PhotoInbox(context, clock, takeRight = { throw SecurityException("Refused") }))
        photos.add(listOf(photo("a"), stoppedAt("b")), target)!!.join()
        assertEquals(emptyList<Uri>(), rights())
        // Without the right the photo that wasn't read is out of reach after the stop
        photo("b") { throw SecurityException("Permission Denial") }

        val again = restarted()
        assertEquals(1, all("photos").size)
        assertEquals(1, again.state.value.missing.single().count)
        nothingLeft()
    }

    @Test
    fun howManyAreMissingIsSaidAtEveryStartUntilItIsClosed() = runBlocking {
        plant()
        val gone = { name: String -> photo(name) { if (it == 1) stop() else throw FileNotFoundException() } }
        start().add(listOf(gone("a"), photo("b")), target)!!.join()

        assertEquals(1, restarted().state.value.missing.single().count)
        assertEquals(1, all("photos").size)
        val photos = restarted()
        val missing = photos.state.value.missingFor(target)
        assertEquals(listOf(1), missing.map { it.count })
        assertTrue(photos.state.value.missingFor(target.copy(id = id(2))).isEmpty())

        photos.missingSeen(missing)
        assertTrue(photos.state.value.missing.isEmpty())
        assertTrue(restarted().state.value.missing.isEmpty())
        nothingLeft()
    }

    @Test
    fun aPhotoThatStopsTheAppIsTriedOnceMoreAndThenCountsAsMissing() = runBlocking {
        plant()
        start().add(listOf(photo("bad") { stop() }, photo("good")), target)!!.join()
        restarted()
        assertEquals(0, all("photos").size)

        val photos = restarted()
        assertEquals(2, opened["bad"])
        assertEquals(1, all("photos").size)
        assertEquals(1, photos.state.value.missing.single().count)
        nothingLeft()
        restarted()
        assertEquals(2, opened["bad"])
    }

    @Test
    fun photosThatStopTheAppWhileTheyAreAddedEndUpWaiting() = runBlocking {
        plant()
        var tries = 0
        val stopping = object : MediaStore by images {
            override suspend fun putPhoto(space: RecordSpace, id: String, full: ByteArray, thumbnail: ByteArray?, queue: Boolean) {
                tries++
                stop()
            }
        }
        start(media = stopping).add(listOf(photo("a")), target)!!.join()
        start(media = stopping).load().join()
        val photos = start(media = stopping)
        photos.load().join()

        assertEquals(2, tries)
        assertEquals(1, photos.state.value.waiting!!.size)
        assertEquals(PhotoFailure.NotSaved, photos.state.value.button!!.failure)
        assertTrue(photos.state.value.missing.isEmpty())
        nothingLeft()
    }

    @Test
    fun aPlantThatIsGoneByThenLeavesThePhotosWaiting() = runBlocking {
        start().add(listOf(stoppedAt("a")), target)!!.join()
        val photos = restarted()
        assertEquals(PhotoFailure.SubjectGone, photos.state.value.button!!.failure)
        assertEquals(1, photos.state.value.waiting!!.size)
        nothingLeft()
    }

    @Test
    fun photosForAFormWaitForItAgainAndNotAfterItWasLeft() = runBlocking {
        val first = start()
        first.add(listOf(photo("a"), stoppedAt("b")), draft)!!.join()
        val photos = restarted()
        assertEquals(listOf(id(9), id(9)), photos.state.value.waiting!!.map { it.draft })
        nothingLeft()
        photos.drop(draft).join()

        val other = draft.copy(id = id(8))
        val leaving = start()
        leaving.add(listOf(photo("c"), stoppedAt("d")), other)!!.join()
        leaving.drop(other).join()
        assertTrue(restarted().state.value.waiting!!.isEmpty())
        assertEquals(1, opened["d"])
        nothingLeft()
    }

    @Test
    fun aPhotoTakenOffOrDiscardedDoesNotComeBack() = runBlocking {
        val photos = start()
        photos.add(listOf(photo("a"), stoppedAt("b")), draft)!!.join()
        photos.drop(draft, inbox().list().map { it.id }).join()
        photos.add(listOf(photo("c"), stoppedAt("d")), null)!!.join()
        photos.discard(inbox().list().map { it.id })!!.join()

        assertEquals(2, restarted().state.value.waiting!!.size)
        assertEquals(mapOf("a" to 1, "b" to 2, "c" to 1, "d" to 2), opened)
        nothingLeft()
    }

    @Test
    fun twoRoundsThatWereCutOffEachGoToTheirOwnPlant() = runBlocking {
        plant(1)
        plant(2)
        val photos = start()
        // The same photo can be picked for both, and the first round must not let go of it for the other
        val shared = stoppedAt("both")
        photos.add(listOf(shared), target)!!.join()
        photos.add(listOf(photo("b") { if (it == 1) stop() }, shared), target.copy(id = id(2)))!!.join()
        assertEquals(2, notes().count { it.endsWith(".json") })

        restarted()
        assertEquals(mapOf(id(1) to 1, id(2) to 2), all("photos").groupingBy { it.text("subjectId") }.eachCount())
        nothingLeft()
    }

    @Test
    fun whatWasCutOffGoesBeforeANewRound() = runBlocking {
        plant()
        start().add(listOf(stoppedAt("old")), target)!!.join()
        val photos = start()
        photos.add(listOf(photo("new") { assertEquals(2, opened["old"]) }), target)!!.join()
        assertEquals(2, all("photos").size)
        nothingLeft()
    }

    @Test
    fun aShareThatAndroidStartsOverIsTakenInOnce() = runBlocking {
        val addresses = listOf(photo("a"), stoppedAt("b"))
        start().share("token", addresses).join()
        val photos = start()
        photos.share("token", addresses).join()
        assertEquals(2, photos.state.value.waiting!!.size)
        assertEquals(mapOf("a" to 1, "b" to 2), opened)
        assertTrue(photos.state.value.missing.isEmpty())
        nothingLeft()
    }

    @Test
    fun aNoteThatCannotBeReadIsPutAsideAndItsRightsAreReleased() = runBlocking {
        plant()
        start().add(listOf(stoppedAt("a")), target)!!.join()
        val note = File(root, "rounds").listFiles()!!.single { it.extension == "json" }
        note.writeText("{\"at\":")

        val photos = restarted()
        assertFalse(note.exists())
        assertEquals("{\"at\":", File(root, "rounds/unreadable/${note.name}").readText())
        assertEquals(emptyList<Uri>(), rights())
        photos.add(listOf(photo("b")), target)!!.join()
        assertEquals(1, all("photos").size)

        // It is said at every start until it is closed, without a number, and what couldn't be read is kept
        val missing = restarted().state.value.missing
        assertEquals(listOf(MissingPhotos(note.nameWithoutExtension, null, null)), missing)
        assertTrue(photos.state.value.missingFor(target).isEmpty())
        photos.missingSeen(missing)
        assertTrue(photos.state.value.missing.isEmpty())
        assertTrue(restarted().state.value.missing.isEmpty())
        assertEquals("{\"at\":", File(root, "rounds/unreadable/${note.name}.seen").readText())
    }

    @Test
    fun aCountThatCannotBeReadIsSaidWithoutANumber() {
        val rounds = inbox().rounds
        rounds.end(PhotoRound("first", target, 1, emptyList()), missing = 2)
        File(root, "missing/first.json").writeText("{")
        rounds.end(PhotoRound("second", target, 2, emptyList()), missing = 1)
        assertEquals(listOf(MissingPhotos("second", target, 1), MissingPhotos("first", null, null)), rounds.missing())
        assertEquals(2, inbox().rounds.missing().size)
    }

    @Test
    fun theOnePlantTheyWereForIsOpenedWhenItIsThere() = runBlocking {
        val main = MainSpaces.collection
        val one = MissingPhotos("a", target, 1)
        assertEquals(null, listOf(one).pageIn(records, main))
        plant()
        plant(2)
        records.saveLocal(listOf(RawRecord.read(main, "propagations", """{"id":"${id(3)}"}"""),
            RawRecord.read(main, "plants", """{"id":"${id(4)}","deletedAt":"2026-12-01T00:00:00Z"}""")))
        assertEquals("plant:${id(1)}", listOf(one, one.copy(round = "b")).pageIn(records, main))
        assertEquals("plant:${id(1)}", listOf(one.copy(target = target.copy(draft = true))).pageIn(records, main))
        assertEquals("propagation:${id(3)}", listOf(one.copy(target = target.copy(type = SubjectType.Propagation, id = id(3)))).pageIn(records, main))
        assertEquals(null, listOf(one.copy(target = target.copy(id = id(4)))).pageIn(records, main))
        assertEquals(null, listOf(one, one.copy(target = target.copy(id = id(2)))).pageIn(records, main))
        assertEquals(null, listOf(one, MissingPhotos("c", null, null)).pageIn(records, main))
    }
}
