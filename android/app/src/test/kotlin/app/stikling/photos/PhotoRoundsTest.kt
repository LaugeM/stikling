package app.stikling.photos

import android.content.Context
import android.net.Uri
import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.measurements.MeasureKind
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.media.MediaStore
import app.stikling.core.photos.ProfileAngleDraft
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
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
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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
    private fun start(store: RecordStore = records, media: MediaStore = images, inbox: PhotoInbox = inbox(), photoClock: Clock = clock): Photos {
        val mine = ++process
        return Photos(
            CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> }), inbox,
            // One that was stopped can't tidy up after itself either
            { if (stopped == mine) throw Stopped() else store }, { media },
            { active }, { }, photoClock, { TimeZone.UTC },
        )
    }

    private fun restarted() = start().also { runBlocking { it.load().join() } }

    private fun plant(number: Int = 1) = runBlocking {
        records.saveLocal(listOf(RawRecord.read(MainSpaces.collection, "plants", """{"id":"${id(number)}","nickname":"Fern"}""")))
    }

    /** A photo in the gallery. [open] gets how many times it has been opened, this one included. */
    private fun photo(name: String, app: String = "gallery.test", open: (Int) -> Unit = {}): Uri = Uri.parse("content://$app/$name").also { uri ->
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
        inbox().rounds.start(PhotoRound("round", target, now.toEpochMilliseconds(), listOf(RoundPhoto(id(5), photo("a")))))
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
        assertEquals(PhotoFailure.NotSaved, photos.state.value.missing.single().failure)
        nothingLeft()
    }

    @Test
    fun aPlantThatIsGoneByThenLeavesThePhotosWaiting() = runBlocking {
        start().add(listOf(stoppedAt("a")), target)!!.join()
        val photos = restarted()
        val told = MissingPhotos(photos.state.value.missing.single().round, target, 0, PhotoFailure.SubjectGone)
        assertEquals(listOf(told), photos.state.value.missing)
        assertEquals(1, photos.state.value.waiting!!.size)
        assertEquals(null, listOf(told).pageIn(records, MainSpaces.collection))
        nothingLeft()
        // It is said until the photos have been given to something else
        val again = restarted()
        assertEquals(listOf(told), again.state.value.missing)
        plant(2)
        again.place(again.state.value.waiting!!.map { it.id }, target.copy(id = id(2)), null, null)!!.join()
        assertEquals(1, all("photos").size)
        assertTrue(again.state.value.missing.isEmpty())
        assertTrue(inbox().rounds.missing().isEmpty())
    }

    @Test
    fun severalRoundsThatCannotBeAddedAreAllSaid() = runBlocking {
        val photos = start()
        photos.add(listOf(stoppedAt("a")), target)!!.join()
        photos.add(listOf(stoppedAt("b")), target.copy(id = id(2)))!!.join()
        plant(2)
        records.saveLocal(listOf(RawRecord.read(MainSpaces.collection, "plants", """{"id":"${id(2)}","deletedAt":"2026-12-01T00:00:00Z"}""")))
        val missing = restarted().state.value.missing
        assertEquals(setOf(id(1), id(2)), missing.map { it.target!!.id }.toSet())
        assertEquals(setOf(PhotoFailure.SubjectGone), missing.map { it.failure }.toSet())
    }

    @Test
    fun photosOnTheirWayToAPlantAreNotWaitingUntilTheyCannotBeAdded() = runBlocking {
        start().add(listOf(photo("a"), stoppedAt("b"), photo("c")), target)!!.join()
        val reached = CountDownLatch(1)
        val gate = CountDownLatch(1)
        photo("b") {
            reached.countDown()
            gate.await()
        }
        val photos = start()
        val going = photos.load()
        try {
            // One is in, one is being fetched, and neither can be ticked for something else
            reached.await()
            assertEquals(2, inbox().list().size)
            assertTrue(photos.state.value.waiting!!.isEmpty())
            assertEquals(mapOf(target to 3), photos.state.value.coming)
            assertTrue(target in photos.state.value.busy)
        } finally {
            gate.countDown()
        }
        going.join()
        // The plant isn't there, so now they wait and can be discarded
        assertEquals(3, photos.state.value.waiting!!.size)
        assertTrue(photos.state.value.coming.isEmpty() && photos.state.value.busy.isEmpty())
        photos.discard(photos.state.value.waiting!!.map { it.id })!!.join()
        assertTrue(photos.state.value.waiting!!.isEmpty() && photos.state.value.missing.isEmpty())
        assertTrue(restarted().state.value.waiting!!.isEmpty())
    }

    @Test
    fun aPhotoThatHangsHoldsUpNothingElse() = runBlocking {
        plant()
        start().add(listOf(photo("a") { if (it == 1) stop() }), target)!!.join()
        val reached = CountDownLatch(1)
        val gate = CountDownLatch(1)
        photo("a") {
            reached.countDown()
            gate.await()
        }
        val photos = start()
        val going = photos.load()
        try {
            reached.await()
            val file = photos.newCameraFile().apply { writeBytes(TestPhotos.jpeg()) }
            photos.taken(file, null).join()
            assertEquals(1, photos.state.value.waiting!!.size)
            photos.saveWith(draft, ActiveRecords()) { _, _ ->
                listOf(RawRecord.read(MainSpaces.collection, "plants", """{"id":"${id(9)}","nickname":"New"}"""))
            }
            assertEquals(2, all("plants").size)
            photos.discard(photos.state.value.waiting!!.map { it.id })!!.join()
            assertTrue(photos.state.value.waiting!!.isEmpty())
        } finally {
            gate.countDown()
        }
        going.join()
        assertEquals(1, all("photos").size)
        nothingLeft()
    }

    /** How long each opening of a photo that hangs may take from then on. */
    private val hangs = mutableMapOf<Uri, LinkedBlockingQueue<Duration>>()

    /** Another app that brings nothing of the photo until [gate] opens, the first [times] it is asked. */
    private fun hanging(name: String, gate: CountDownLatch, times: Int = 1): Uri {
        val openings = LinkedBlockingQueue<Duration>()
        return photo(name) {
            openings += if (it <= times) 300.milliseconds else 30.seconds
            if (it <= times) gate.await()
        }.also { hangs[it] = openings }
    }

    /** Gives up a photo soon after it was opened and hangs. A slow machine has time to open it, and for the others. */
    private fun impatient(media: MediaStore = images, takeRight: ((Uri) -> Unit)? = null, store: RecordStore = records): Photos {
        val patience = { uri: Uri -> hangs[uri]?.poll(30, TimeUnit.SECONDS) ?: 30.seconds }
        return start(store, media, inbox = if (takeRight == null) PhotoInbox(context, clock, patience, shortPatience = 30.seconds)
            else PhotoInbox(context, clock, patience, shortPatience = 30.seconds, takeRight = takeRight))
    }

    @Test
    fun aPhotoThatNeverComesLetsTheOthersPastAndIsTriedAgainAtTheNextStart() = runBlocking {
        plant()
        val gate = CountDownLatch(1)
        val photos = impatient()
        try {
            photos.add(listOf(hanging("a", gate), photo("b", "files.test"), photo("c", "files.test")), target)!!.join()
            assertEquals(2, photos.state.value.button!!.added)
            assertEquals(listOf(true), photos.state.value.missingFor(target).map { it.again })
            assertTrue(photos.state.value.busy.isEmpty() && photos.state.value.coming.isEmpty())
            photos.add(listOf(photo("d")), target)!!.join()
            assertEquals(3, all("photos").size)
        } finally {
            gate.countDown()
        }
        // It comes in the end, when nobody waits for it any more
        repeat(200) { if (Thread.getAllStackTraces().keys.any { it.name == "photo-fetch" }) Thread.sleep(50) }
        assertEquals(emptyList<String>(), File(root, "tmp").list().orEmpty().toList())
        assertEquals(3, all("photos").size)

        val again = restarted()
        assertEquals(mapOf("a" to 2, "b" to 1, "c" to 1, "d" to 1), opened)
        assertEquals(4, all("photos").size)
        assertTrue(again.state.value.missing.isEmpty() && again.state.value.waiting!!.isEmpty())
        nothingLeft()
    }

    @Test
    fun aPhotoThatHangsAtTheNextStartTooCountsAsMissing() = runBlocking {
        plant()
        val gate = CountDownLatch(1)
        try {
            impatient().add(listOf(hanging("a", gate, times = 2)), target)!!.join()
            assertEquals(1, rights().size)
            val photos = impatient().also { it.load().join() }
            val missing = photos.state.value.missing.single()
            assertEquals(1 to false, missing.count to missing.again)
            nothingLeft()
        } finally {
            gate.countDown()
        }
        restarted()
        assertEquals(mapOf("a" to 2), opened)
    }

    @Test
    fun twoPhotosFromOneAppThatBothHangAreBothToldAsMissing() = runBlocking {
        plant()
        val gate = CountDownLatch(1)
        try {
            impatient().add(listOf(hanging("a", gate, times = 2), hanging("b", gate, times = 2)), target)!!.join()
            // One of them is tried at each start
            repeat(2) { impatient().load().join() }
            val photos = impatient().also { it.load().join() }
            assertEquals(mapOf("a" to 2, "b" to 2), opened)
            val missing = photos.state.value.missing.single()
            assertEquals(2 to false, missing.count to missing.again)
            nothingLeft()
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun afterOnePhotoHangsTheRestFromThatAppWaitForTheNextStartWithoutATry() = runBlocking {
        plant()
        val gate = CountDownLatch(1)
        try {
            val photos = impatient()
            photos.add(listOf(hanging("a", gate), hanging("b", gate), photo("c"), photo("d", "files.test")), target)!!.join()
            assertEquals(mapOf("a" to 1, "d" to 1), opened)
            assertEquals(1, photos.state.value.button!!.added)
            assertEquals(listOf(true), photos.state.value.missingFor(target).map { it.again })
            val log = File(root, "rounds").listFiles()!!.single { it.extension == "log" }.readLines()
            assertEquals(2, log.count { it.startsWith("read ") })
        } finally {
            gate.countDown()
        }
        restarted()
        assertEquals(4, all("photos").size)
        nothingLeft()
    }

    @Test
    fun afterOnePhotoHangsTheOnesThatCannotBeReadLaterAreTriedNow() = runBlocking {
        plant()
        val gate = CountDownLatch(1)
        val refused = { _: Uri -> throw SecurityException("Refused") }
        try {
            val photos = impatient(takeRight = refused)
            photos.share("token", listOf(hanging("a", gate), photo("b"), hanging("c", gate), photo("d"))).join()
            assertEquals(mapOf("a" to 1, "b" to 1, "c" to 1, "d" to 1), opened)
            assertEquals(2, photos.state.value.waiting!!.size)
            // Nothing can bring the two that hung later, so they are told now
            assertEquals(mapOf(PhotoProblem.Gone to 2), photos.state.value.page!!.problems)
            assertTrue(photos.state.value.missing.isEmpty())

            photos.add(listOf(hanging("e", gate), photo("f")), target)!!.join()
            assertEquals(1, photos.state.value.button!!.added)
            assertEquals(mapOf(PhotoProblem.Gone to 1), photos.state.value.button!!.problems)
            nothingLeft()
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun anAppThatHungGetsOnlyAShortWaitForThePhotosThatCannotWait() {
        val gate = CountDownLatch(1)
        val inbox = PhotoInbox(context, clock, patience = { 1.days }, shortPatience = 300.milliseconds)
        try {
            assertThrows(PhotoHangs::class.java) { inbox.fetch("a", hanging("a", gate), hurried = true) }
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun photosThatStoppedTheAppTwiceAreNotAddedAgainAfterAStartThatLeftThemOut() = runBlocking {
        plant()
        val gate = CountDownLatch(1)
        var adds = 0
        val stopping = object : MediaStore by images {
            override suspend fun putPhoto(space: RecordSpace, id: String, full: ByteArray, thumbnail: ByteArray?, queue: Boolean): Nothing {
                adds++
                stop()
            }
        }
        try {
            impatient(stopping).add(listOf(photo("a", "files.test"), hanging("b", gate, times = 2), hanging("c", gate)), target)!!.join()
            impatient(stopping).load().join()
            assertEquals(2, adds)
            // Here "c" still waits for the next start
            val left = impatient(stopping).also { it.load().join() }
            assertEquals(2, adds)
            assertTrue(left.state.value.missing.any { it.again })
        } finally {
            gate.countDown()
        }
        val photos = start(media = stopping).also { it.load().join() }
        assertEquals(2, adds)
        assertEquals(PhotoFailure.NotSaved, photos.state.value.missing.single().failure)
        assertEquals(2, photos.state.value.waiting!!.size)
        nothingLeft()
    }

    @Test
    fun anAppThatHangsIsAskedOnceForAllTheRoundsThatWereCutOff() = runBlocking {
        plant(1)
        plant(2)
        val gate = CountDownLatch(1)
        val rounds = inbox().rounds
        fun left(id: String, number: Int, vararg photos: Uri) = rounds.start(PhotoRound(id, target.copy(id = id(number)),
            now.toEpochMilliseconds() + number, photos.map { RoundPhoto(it.lastPathSegment!!, it) }))
        left("one", 1, hanging(id(5), gate))
        left("two", 2, hanging(id(6), gate), photo(id(7), "files.test"))
        try {
            val photos = impatient().also { it.load().join() }
            assertEquals(mapOf(id(5) to 1, id(7) to 1), opened)
            assertEquals(setOf(id(1), id(2)), photos.state.value.missing.filter { it.again }.map { it.target!!.id }.toSet())
        } finally {
            gate.countDown()
        }
        restarted()
        assertEquals(setOf(id(5), id(6), id(7)), all("photos").map { it.key.id }.toSet())
        nothingLeft()
    }

    @Test
    fun photosThatComeOverManyStartsAreAllAdded() = runBlocking {
        plant()
        val gate = CountDownLatch(1)
        try {
            impatient().add(listOf(photo("a", "files.test"), hanging("b", gate), photo("c"), hanging("d", gate), photo("e")), target)!!.join()
            assertEquals(1, all("photos").size)
            impatient().load().join()
            assertEquals(2, all("photos").size)
        } finally {
            gate.countDown()
        }
        // Adding some of them worked each time, so it is done a third time too
        val photos = restarted()
        assertEquals(5, all("photos").size)
        assertTrue(photos.state.value.missing.isEmpty() && photos.state.value.waiting!!.isEmpty())
        nothingLeft()
    }

    @Test
    fun whyTheOthersWereNotAddedIsSaidWhileOneStillHangs() = runBlocking {
        val gate = CountDownLatch(1)
        start().add(listOf(stoppedAt("a"), hanging("b", gate), photo("c", "files.test")), target)!!.join()
        try {
            // The plant isn't there
            val photos = impatient().also { it.load().join() }
            assertEquals(1, photos.state.value.waiting!!.size)
            assertEquals(1, photos.state.value.missing.count { it.failure == PhotoFailure.SubjectGone })
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun galleryAndCancellationWaitForRecoveryAndCannotReplaceAnIncomingShot() = runBlocking {
        val photos = start()
        photos.load().join()
        val empty = photos.state.value
        assertTrue(empty.canStartAngle(draft, null, recovered = true))
        assertFalse(empty.canStartAngle(draft, null, recovered = false))
        assertFalse(empty.copy(readFailed = true).canStartAngle(draft, null, recovered = true))
        assertFalse(empty.copy(later = setOf(draft)).canStartAngle(draft, null, recovered = true))
        val (round, file) = photos.prepareRoundShot(draft)
        assertTrue(photos.awaitingShutter(draft))
        assertFalse(photos.state.value.canStartAngle(draft, null, recovered = true))
        assertTrue(photos.state.value.canStartAngle(draft, null, recovered = true, closingShutter = true))
        file.writeBytes(TestPhotos.jpeg())
        photos.finishRoundShot(round, true).join()
        assertFalse(photos.awaitingShutter(draft))
        val restored = restarted().state.value
        assertFalse(restored.canStartAngle(draft, null, recovered = true))
        assertFalse(restored.canStartAngle(draft, null, recovered = true, closingShutter = true))
        val picking = ProfileAngleDraft(saveTarget(target)).aim(draft.id).usePicker()
        assertEquals(draft.id, restored.restoreAngleCandidate(target, picking, recovered = true).kept)
    }

    @Test
    fun aPartialGalleryRetryShowsOnlyTheAcceptedDraftWarningAcrossRestart() = runBlocking {
        val gate = CountDownLatch(1)
        val photos = impatient()
        val slow = photo("expired") { if (it == 1) gate.await() else throw SecurityException("Permission Denial") }
        hangs[slow] = LinkedBlockingQueue(listOf(300.milliseconds, 30.seconds))
        try {
            photos.add(listOf(photo("good", "files.test"), slow), draft)!!.join()
            assertTrue(draft in photos.state.value.later)
            assertTrue(photos.state.value.angleMissing(null, draft).isEmpty())
            gate.countDown()
            photos.retryEntry(draft).single().join()
            val fresh = restarted().state.value
            val pending = ProfileAngleDraft(saveTarget(target)).aim(draft.id).usePicker().captured()
            assertEquals(draft.id, fresh.restoreAngleCandidate(target, pending, recovered = true).kept)
            assertNull(fresh.button)
            val unrelated = listOf(MissingPhotos("page", null, 2), MissingPhotos("subject", draft.copy(draft = false), 3),
                MissingPhotos("other", draft.copy(id = id(10)), 4))
            val mixed = fresh.copy(missing = fresh.missing + unrelated)
            assertEquals(1, mixed.angleMissing(draft, null).single().count)
            assertEquals(draft, mixed.angleMissing(null, draft).single().target)
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun partialGalleryEntryWaitsForRetryAndSavesBothPhotosToThePlantOnce() = runBlocking {
        plant()
        val height = MeasurementForm.fields(emptyList(), emptyList(), MeasureDraft()).single { it.kind == MeasureKind.Height }
        val reading = MeasurementForm.type(height, "7,5", emptyList(), MeasureDraft(), false, true)
        val gate = CountDownLatch(1)
        val photos = impatient()
        try {
            photos.add(listOf(photo("first", "files.test"), hanging("second", gate)), draft)!!.join()
            val first = photos.state.value.waiting!!.single().id
            photos.missingSeen(photos.state.value.missing)
            assertEquals(setOf(draft), photos.state.value.later)
            assertEquals(null, photos.placeEntry(listOf(first), target, null, null, reading, draft))
            assertTrue(all("photos").isEmpty() && all("measurements").isEmpty())
            gate.countDown()
            photos.retryEntry(draft).single().join()
            assertTrue(photos.state.value.later.isEmpty())
            val waiting = photos.state.value.waiting!!
            assertEquals(2, waiting.size)
            assertTrue(waiting.all { it.draft == draft.id && it.draftType == target.type })
            photos.placeEntry(listOf(first), target, null, null, reading, draft)!!.join()
            assertEquals(PhotoFailure.NotSaved, photos.state.value.button?.failure)
            photos.placeEntry(waiting.map { it.id }, target, null, null, reading, draft, id(71))!!.join()
            assertEquals(waiting.map { it.id }.toSet(), all("photos").map { it.key.id }.toSet())
            assertTrue(all("photos").all { it.text("subjectId") == target.id })
            assertEquals("7.5", all("measurements").single().text("value"))
            assertTrue(restarted().state.value.waiting!!.isEmpty())
            nothingLeft()
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun failedFinishKeepsTheDraftBlockedAndOnlyOneRetryCanRun() = runBlocking {
        plant()
        val firstOpen = CountDownLatch(1)
        val retryOpen = CountDownLatch(1)
        val releaseRetry = CountDownLatch(1)
        val second = photo("second") { attempt ->
            if (attempt == 1) firstOpen.await()
            else {
                retryOpen.countDown()
                releaseRetry.await()
            }
        }
        val finishFailsOnce = object : Clock {
            var calls = 0
            override fun now(): Instant {
                // The first call dates the gallery round, the second checks its staged photos.
                if (++calls == 2) error("Could not finish the import")
                return clock.now()
            }
        }
        val photos = start(inbox = PhotoInbox(context, clock, patience = { uri ->
            if (uri == second && firstOpen.count > 0) 300.milliseconds else 30.seconds
        }), photoClock = finishFailsOnce)
        try {
            photos.add(listOf(photo("first", "files.test"), second), draft)!!.join()
            firstOpen.countDown()
            assertEquals(PhotoFailure.NotSaved, photos.state.value.button?.failure)
            val first = photos.state.value.waiting!!.single().id
            assertTrue(draft in photos.state.value.later)
            assertNull(photos.placeEntry(listOf(first), target, null, null, MeasureDraft(), draft))
            val startTogether = CyclicBarrier(2)
            val attempts = List(2) {
                async(Dispatchers.IO) {
                    startTogether.await(10, TimeUnit.SECONDS)
                    photos.retryEntry(draft)
                }
            }
            val retry = attempts.flatMap { it.await() }.single()
            assertTrue(retryOpen.await(10, TimeUnit.SECONDS))
            assertTrue(photos.retryEntry(draft).isEmpty())
            releaseRetry.countDown()
            retry.join()
            assertFalse(draft in photos.state.value.later)
            val waiting = photos.state.value.waiting!!
            assertEquals(2, waiting.size)
            assertTrue(waiting.all { it.draft == draft.id })
        } finally {
            firstOpen.countDown()
            releaseRetry.countDown()
        }
    }

    @Test
    fun aStaleKeepOriginalTapCannotCancelARetryOrItsCompletedImport() = runBlocking {
        val gate = CountDownLatch(1)
        val retry = CountDownLatch(1)
        val replacement = draft.copy(id = id(10))
        val slow = photo("slow") { attempt ->
            if (attempt > 1) retry.countDown()
            gate.await()
        }
        val photos = impatient()
        hangs[slow] = LinkedBlockingQueue(listOf(300.milliseconds, 30.seconds))
        try {
            photos.add(listOf(photo("original")), draft)!!.join()
            val pending = ProfileAngleDraft(saveTarget(target), kept = draft.id).aim(replacement.id).usePicker().captured()
            photos.add(listOf(slow), replacement)!!.join()
            val job = photos.retryEntry(replacement).single()
            assertTrue(retry.await(10, TimeUnit.SECONDS))
            assertEquals(pending, photos.keepOriginal(pending, replacement))
            gate.countDown()
            job.join()
            assertEquals(pending, photos.keepOriginal(pending, replacement))
            assertEquals(replacement.id, photos.state.value.restoreAngleCandidate(target, pending, recovered = true).kept)
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun abandoningADeferredRetakeKeepsTheOriginalAndItsReadingAcrossRestart() = runBlocking {
        plant()
        val photos = impatient()
        val replacement = draft.copy(id = id(10))
        val gate = CountDownLatch(1)
        try {
            photos.add(listOf(photo("original")), draft)!!.join()
            val original = photos.state.value.waiting!!.single().id
            val accepted = ProfileAngleDraft(saveTarget(target), kept = draft.id)
            val height = MeasurementForm.fields(emptyList(), emptyList(), MeasureDraft()).single { it.kind == MeasureKind.Height }
            val reading = MeasurementForm.type(height, "7,5", emptyList(), MeasureDraft(), false, true)
            val pending = accepted.aim(replacement.id).usePicker().captured()
            photos.add(listOf(photo("partial", "files.test"), hanging("late", gate)), replacement)!!.join()
            assertEquals(2, photos.state.value.waiting!!.size)
            assertEquals(pending, photos.keepOriginal(pending, draft))
            val resumed = photos.keepOriginal(pending, replacement)
            assertEquals(accepted, resumed)
            assertTrue(photos.retryEntry(replacement).isEmpty())
            gate.countDown()
            photos.state.first { replacement !in it.busy }
            val fresh = restarted()
            assertEquals(listOf(original), fresh.state.value.waiting!!.map { it.id })
            assertTrue(fresh.state.value.later.isEmpty())
            fresh.placeEntry(listOf(original), target, "Keep this", null, reading, draft, id(71), active)!!.join()
            assertEquals(original, all("photos").single().key.id)
            assertEquals("Keep this", all("timeline").single().text("text"))
            assertEquals(1, all("measurements").size)
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun leavingAPartialPropagationEntryCancelsTheDeferredPhotoAcrossRestart() = runBlocking {
        val form = draft.copy(type = SubjectType.Propagation)
        val gate = CountDownLatch(1)
        val photos = impatient()
        try {
            photos.add(listOf(photo("loose")), null)!!.join()
            val loose = photos.state.value.waiting!!.single().id
            photos.add(listOf(photo("first", "files.test"), hanging("second", gate)), form)!!.join()
            assertEquals(setOf(form), photos.state.value.later)
            assertEquals(2, photos.state.value.waiting!!.size)
            photos.drop(form).join()
            gate.countDown()
            val next = restarted()
            assertEquals(listOf(loose), next.state.value.waiting!!.map { it.id })
            assertTrue(next.state.value.later.isEmpty() && all("photos").isEmpty())
            nothingLeft()
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun aPhotoThatHungIsStillToComeWhenTheLineAboutItIsClosed() = runBlocking {
        val gate = CountDownLatch(1)
        val photos = impatient()
        try {
            photos.add(listOf(hanging("a", gate)), draft)!!.join()
            photos.missingSeen(photos.state.value.missing)
            photos.load().join()
            assertTrue(photos.state.value.missing.isEmpty())
            assertEquals(setOf(draft), photos.state.value.later)
            photos.drop(draft).join()
            assertTrue(photos.state.value.later.isEmpty())
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun aSlowPhotoThatKeepsComingIsNotGivenUp() = runBlocking {
        plant()
        val uri = Uri.parse("content://gallery.test/slow")
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            val bytes = TestPhotos.jpeg()
            object : ByteArrayInputStream(bytes) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    Thread.sleep(150)
                    return super.read(b, off, minOf(len, bytes.size / 10 + 1))
                }
            }
        }
        val photos = start(inbox = PhotoInbox(context, clock, patience = { 1.seconds }))
        photos.add(listOf(uri), target)!!.join()
        assertEquals(1, all("photos").size)
        assertTrue(photos.state.value.missing.isEmpty())
        nothingLeft()
    }

    @Test
    fun aNewPlantIsSavedWithoutThePhotoThatHangsAndGetsItAtTheNextStart() = runBlocking {
        val gate = CountDownLatch(1)
        val photos = impatient()
        var taken = 0
        try {
            photos.add(listOf(hanging("a", gate), photo("b", "files.test")), draft)!!.join()
            photos.saveWith(draft, ActiveRecords()) { _, mine ->
                taken = mine.size
                listOf(RawRecord.read(MainSpaces.collection, "plants", """{"id":"${id(9)}","nickname":"New"}"""))
            }
            assertEquals(1, taken)
            // The page of the plant says that there is one more
            assertEquals(1, photos.state.value.missingFor(draft.copy(draft = false)).size)
        } finally {
            gate.countDown()
        }
        val again = restarted()
        assertEquals(listOf(id(9)), all("photos").map { it.text("subjectId") })
        assertTrue(again.state.value.waiting!!.isEmpty() && again.state.value.missing.isEmpty())
        nothingLeft()
    }

    private fun wish(number: Int) = RawRecord.read(MainSpaces.collection, "wishes", """{"id":"${id(number)}","name":"New"}""")

    @Test
    fun aNewWishGetsThePhotoThatHungAtTheNextStart() = runBlocking {
        val form = PhotoTarget(MainSpaces.collection, SubjectType.Wish, id(9), draft = true)
        val gate = CountDownLatch(1)
        try {
            val photos = impatient()
            photos.add(listOf(hanging("a", gate)), form)!!.join()
            photos.saveWith(form, ActiveRecords(), savedAs = id(9)) { _, _ -> listOf(wish(9)) }
        } finally {
            gate.countDown()
        }
        val again = restarted()
        val saved = all("photos").single()
        assertEquals("Wish", saved.text("subjectType"))
        assertEquals(id(9), saved.text("subjectId"))
        assertEquals(0, again.state.value.button!!.undated)
        assertTrue(again.state.value.waiting!!.isEmpty() && again.state.value.missing.isEmpty())
        nothingLeft()
    }

    private fun plantRecord(number: Int) = RawRecord.read(MainSpaces.collection, "plants", """{"id":"${id(number)}","nickname":"New"}""")

    private fun form(number: Int) = PhotoTarget(MainSpaces.collection, SubjectType.Wish, id(number), draft = true)

    /** Saves a form whose only photo hangs, and lets the photo go, so the next start can read it. */
    private fun savedWithAHangingPhoto(
        target: PhotoTarget, savedAs: String = target.id, store: RecordStore = records, plan: () -> List<RawRecord>,
    ): Result<Unit> = runBlocking {
        val gate = CountDownLatch(1)
        try {
            val photos = impatient(store = store)
            photos.add(listOf(hanging("a", gate)), target)!!.join()
            runCatching { photos.saveWith(target, ActiveRecords(), savedAs) { _, _ -> plan() } }
        } finally {
            gate.countDown()
        }
    }

    /** The app was stopped before the saved form closed, so it comes back, and the person leaves it. */
    private fun leftAfterAStop(target: PhotoTarget) = start().also {
        runBlocking {
            it.drop(target).join()
            it.load().join()
        }
    }

    @Test
    fun leavingTheSavedFormOfANewPlantThatCameBackKeepsItsLatePhoto() = runBlocking {
        savedWithAHangingPhoto(draft) { listOf(plantRecord(9)) }.getOrThrow()

        val photos = leftAfterAStop(draft)
        assertEquals(listOf(id(9)), all("photos").map { it.text("subjectId") })
        assertTrue(photos.state.value.waiting!!.isEmpty() && photos.state.value.missing.isEmpty())
        nothingLeft()
    }

    @Test
    fun aStopRightAfterTheSaveStillKeepsTheLatePhotoOfTheNewWish() = runBlocking {
        val stopping = object : RecordStore by records {
            override suspend fun saveLocal(records: List<RawRecord>) {
                this@PhotoRoundsTest.records.saveLocal(records)
                stop()
            }
        }
        assertTrue(savedWithAHangingPhoto(form(8), id(9), stopping) { listOf(wish(9)) }.isFailure)

        leftAfterAStop(form(8))
        assertEquals(listOf(id(9)), all("photos").map { it.text("subjectId") })
        nothingLeft()
    }

    @Test
    fun aStoredWishWhoseSaveFailedGetsNoPhotoWhenItsFormIsLeft() = runBlocking {
        records.saveLocal(listOf(wish(3)))
        val failing = object : RecordStore by records {
            override suspend fun saveLocal(records: List<RawRecord>): Unit = throw IllegalStateException("Made up")
        }
        val gate = CountDownLatch(1)
        try {
            val photos = impatient(store = failing)
            photos.add(listOf(hanging("a", gate)), form(8))!!.join()
            assertTrue(runCatching { photos.saveWith(form(8), ActiveRecords(), id(3)) { _, _ -> listOf(wish(3)) } }.isFailure)
            photos.drop(form(8)).join()
        } finally {
            gate.countDown()
        }
        assertTrue(restarted().state.value.waiting!!.isEmpty())
        assertEquals(0, all("photos").size)
        nothingLeft()
    }

    @Test
    fun aPhotoAddedAfterTheSaveIsDroppedWhenTheFormThatCameBackIsLeft() = runBlocking {
        savedWithAHangingPhoto(draft) { listOf(plantRecord(9)) }.getOrThrow()
        val gate = CountDownLatch(1)
        try {
            val photos = impatient().also { it.load().join() }
            photos.add(listOf(hanging("b", gate)), draft)!!.join()
            photos.drop(draft).join()
        } finally {
            gate.countDown()
        }
        assertTrue(restarted().state.value.waiting!!.isEmpty())
        assertEquals(1, all("photos").size)
        assertEquals(1, opened["b"])
        nothingLeft()
    }

    private fun gotInTheMeantime(became: String) = runBlocking {
        records.saveLocal(listOf(RawRecord.read(MainSpaces.collection, "wishes",
            """{"id":"${id(3)}","name":"New","isGot":true,"gotOn":"2026-12-20",$became}""")))
    }

    @Test
    fun aShelfPhotoThatArrivesAfterOppositeRoomMergesUsesTheRoomThePickerKeeps() = runBlocking {
        val shelf = PhotoTarget(MainSpaces.collection,SubjectType.Place,id(8),draft=true)
        fun room(n: Int,fields: String) = RawRecord.read(shelf.space,"places","""{"id":"${id(n)}",$fields}""")
        savedWithAHangingPhoto(shelf,id(3)) { listOf(room(3,""""name":"Later room"""")) }.getOrThrow()
        val older = room(4,""""name":"First room","createdAt":"2025-01-01T00:00:00Z","deletedAt":"2026-01-01T00:00:00Z","mergedIntoId":"${id(3)}"""")
        val later = room(3,""""name":"Later room","createdAt":"2025-01-02T00:00:00Z","deletedAt":"2026-01-01T00:00:00Z","mergedIntoId":"${id(4)}"""")
        records.saveLocal(listOf(later,older))
        val photos = restarted()
        val saved = all("photos").single()
        assertEquals("Place",saved.text("subjectType")); assertEquals(id(4),saved.text("subjectId"))
        assertTrue(photos.state.value.waiting!!.isEmpty())
        assertEquals(setOf(older.json,later.json),all("places").map { it.json }.toSet())
    }

    @Test
    fun aLateShelfPhotoStillWaitsIfItsRoomWasDeletedForSyncWithoutAMerge() = runBlocking {
        val shelf = PhotoTarget(MainSpaces.collection,SubjectType.Place,id(8),draft=true)
        val room = RawRecord.read(shelf.space,"places","""{"id":"${id(3)}","name":"Old room"}""")
        savedWithAHangingPhoto(shelf,id(3)) { listOf(room) }.getOrThrow()
        val gone = RawRecord.read(shelf.space,"places","""{"id":"${id(3)}","deletedAt":"2026-01-01T00:00:00Z","DeletedAt":null}""")
        records.saveLocal(listOf(gone))
        val photos = restarted()
        assertTrue(all("photos").isEmpty())
        assertEquals(1,photos.state.value.waiting!!.size)
        assertEquals(PhotoFailure.SubjectGone,photos.state.value.missing.single().failure)
        assertEquals(gone.json,all("places").single().json)
    }

    @Test
    fun aLatePhotoFollowsAGotWishToItsPlant() = runBlocking {
        savedWithAHangingPhoto(form(8), id(3)) { listOf(wish(3)) }.getOrThrow()
        plant(4)
        gotInTheMeantime(""""plantId":"${id(4)}"""")

        val photos = restarted()
        val photo = all("photos").single()
        assertEquals(listOf("Plant", id(4), "true"), listOf("subjectType", "subjectId", "isReference").map { photo.text(it) })
        // As when the wish was got, there is no history entry and no cover
        assertTrue(all("timeline").isEmpty())
        assertFalse("coverPhotoId" in all("plants").single().data)
        assertTrue(photos.state.value.waiting!!.isEmpty() && photos.state.value.missing.isEmpty())
        nothingLeft()
    }

    @Test
    fun aLatePhotoFollowsAGotWishToItsPropagation() = runBlocking {
        savedWithAHangingPhoto(form(8), id(3)) { listOf(wish(3)) }.getOrThrow()
        records.saveLocal(listOf(RawRecord.read(MainSpaces.collection, "propagations", """{"id":"${id(5)}"}""")))
        gotInTheMeantime(""""propagationId":"${id(5)}"""")

        restarted()
        val photo = all("photos").single()
        assertEquals(listOf("Propagation", id(5), "true"), listOf("subjectType", "subjectId", "isReference").map { photo.text(it) })
    }

    @Test
    fun aLatePhotoStaysOnAGotWishWhosePlantIsGone() = runBlocking {
        savedWithAHangingPhoto(form(8), id(3)) { listOf(wish(3)) }.getOrThrow()
        records.saveLocal(listOf(RawRecord.read(MainSpaces.collection, "plants", """{"id":"${id(4)}","deletedAt":"2026-12-21T00:00:00Z"}""")))
        gotInTheMeantime(""""plantId":"${id(4)}"""")

        restarted()
        val photo = all("photos").single()
        assertEquals(listOf("Wish", id(3), "false"), listOf("subjectType", "subjectId", "isReference").map { photo.text(it) })
    }

    @Test
    fun aLatePhotoOfAWishThatWasDeletedWaits() = runBlocking {
        savedWithAHangingPhoto(form(8), id(3)) { listOf(wish(3)) }.getOrThrow()
        records.saveLocal(listOf(RawRecord.read(MainSpaces.collection, "wishes", """{"id":"${id(3)}","deletedAt":"2026-12-21T00:00:00Z"}""")))

        val photos = restarted()
        assertEquals(0, all("photos").size)
        assertEquals(1, photos.state.value.waiting!!.size)
        assertEquals(PhotoFailure.SubjectGone, photos.state.value.missing.single().failure)
        nothingLeft()
    }

    @Test
    fun aWishThatMovedWhenSomeoneSignedInGetsTheLatePhoto() = runBlocking {
        // Signing in moved the wish, so it is only in the other space by the next start
        savedWithAHangingPhoto(form(8), id(3)) { listOf(plantRecord(1)) }.getOrThrow()
        val who = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Editor)
        records.saveLocal(listOf(RawRecord.read(who.space, "wishes", """{"id":"${id(3)}","name":"New"}""")))
        active = who

        val photos = restarted()
        assertEquals(listOf(id(3)), all("photos", who.space).map { it.text("subjectId") })
        assertEquals(0, all("photos").size)
        assertTrue(photos.state.value.waiting!!.isEmpty() && photos.state.value.missing.isEmpty())
        nothingLeft()
    }

    @Test
    fun aFormSavedWhileItsNoteCannotBeReadStillSendsThePhotoOn() = runBlocking {
        records.saveLocal(listOf(wish(3)))
        val gate = CountDownLatch(1)
        try {
            impatient().add(listOf(hanging("a", gate)), form(8))!!.join()
        } finally {
            gate.countDown()
        }
        val note = File(root, "rounds").listFiles()!!.single { it.extension == "json" }
        val text = note.readText()
        note.delete()
        note.mkdir()
        restarted().saveWith(form(8), ActiveRecords(), id(3)) { _, _ -> listOf(wish(3)) }

        note.delete()
        note.writeText(text)
        restarted()
        assertEquals(listOf(id(3)), all("photos").map { it.text("subjectId") })
        nothingLeft()
    }

    @Test
    fun aStoredWishGetsThePhotoThatHungOnlyWhenItsFormWasSaved() = runBlocking {
        records.saveLocal(listOf(wish(3)))
        val gate = CountDownLatch(1)
        // Each opening of the form has an id of its own
        try {
            val photos = impatient()
            photos.add(listOf(hanging("a", gate)), form(8))!!.join()
            photos.add(listOf(hanging("b", gate)), form(9))!!.join()
            photos.saveWith(form(8), ActiveRecords(), savedAs = id(3)) { _, _ -> listOf(wish(3)) }
        } finally {
            gate.countDown()
        }
        val again = restarted()
        assertEquals(listOf(id(3)), all("photos").map { it.text("subjectId") })
        assertEquals(listOf(id(9)), again.state.value.waiting!!.map { it.draft })
        assertTrue(again.state.value.missing.isEmpty())
        nothingLeft()
    }

    @Test
    fun onlyThePhotosThatAreMissingYetCountAsOnTheirWay() = runBlocking {
        val gate = CountDownLatch(1)
        val first = impatient()
        first.add(listOf(photo("b"), hanging("a", gate)), draft)!!.join()
        first.saveWith(draft, ActiveRecords()) { _, _ ->
            listOf(RawRecord.read(MainSpaces.collection, "plants", """{"id":"${id(9)}","nickname":"New"}"""))
        }
        val reached = CountDownLatch(1)
        photo("a") {
            reached.countDown()
            gate.await()
        }
        val photos = start()
        val going = photos.load()
        try {
            reached.await()
            assertEquals(mapOf(draft.copy(draft = false) to 1), photos.state.value.coming)
        } finally {
            gate.countDown()
        }
        going.join()
        assertTrue(photos.state.value.coming.isEmpty())
    }

    @Test
    fun aNewPlantThatMovedWhenSomeoneSignedInGetsThePhotoThatHung() = runBlocking {
        val gate = CountDownLatch(1)
        try {
            impatient().add(listOf(hanging("a", gate)), draft)!!.join()
        } finally {
            gate.countDown()
        }
        // It was saved on the phone, and signing in moved it
        val who = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Editor)
        records.saveLocal(listOf(RawRecord.read(who.space, "plants", """{"id":"${id(9)}","nickname":"New"}""")))
        active = who

        val photos = restarted()
        assertEquals(listOf(id(9)), all("photos", who.space).map { it.text("subjectId") })
        assertEquals(0, all("photos").size)
        assertTrue(photos.state.value.waiting!!.isEmpty() && photos.state.value.missing.isEmpty())
        nothingLeft()
    }

    @Test
    fun aFormLeftWhileItsNoteCannotBeReadGetsNoPhotos() = runBlocking {
        start().add(listOf(photo("a"), stoppedAt("b")), draft)!!.join()
        val note = File(root, "rounds").listFiles()!!.single { it.extension == "json" }
        val text = note.readText()
        note.delete()
        note.mkdir()
        restarted().drop(draft).join()

        note.delete()
        note.writeText(text)
        assertTrue(restarted().state.value.waiting!!.isEmpty())
        assertEquals(mapOf("a" to 1, "b" to 1), opened)
        nothingLeft()
    }

    @Test
    fun aPhotoThatHangsIsNotTriedAgainForAFormThatWasLeft() = runBlocking {
        val gate = CountDownLatch(1)
        val photos = impatient()
        try {
            photos.add(listOf(hanging("a", gate)), draft)!!.join()
            photos.drop(draft).join()
            assertTrue(photos.state.value.missing.isEmpty())
        } finally {
            gate.countDown()
        }
        assertTrue(restarted().state.value.waiting!!.isEmpty())
        assertEquals(mapOf("a" to 1), opened)
        nothingLeft()
    }

    @Test
    fun aNewPlantIsSavedWithItsOwnPhotosThatWereCutOff() = runBlocking {
        start().add(listOf(photo("a"), stoppedAt("b")), draft)!!.join()
        val photos = start()
        var taken = 0
        photos.saveWith(draft, ActiveRecords()) { _, mine ->
            taken = mine.size
            emptyList()
        }
        assertEquals(2, taken)
    }

    @Test
    fun twoStopsInARowWithNothingTakenInGiveUpTheRound() = runBlocking {
        plant()
        val bad = (1..10).map { photo("bad$it") { stop() } }
        start().add(bad, target)!!.join()
        restarted()
        val photos = restarted()
        assertEquals(2, opened.values.sum())
        assertEquals(10, photos.state.value.missing.single().count)
        nothingLeft()
    }

    @Test
    fun aPhotoTakenInBetweenTwoStopsKeepsTheRoundGoing() = runBlocking {
        plant()
        start().add(listOf(photo("bad1") { stop() }, photo("a"), photo("bad2") { stop() }, photo("b")), target)!!.join()
        repeat(3) { restarted() }
        // Every photo that can be read is in, and the two that can't be are counted
        val photos = restarted()
        assertEquals(2, all("photos").size)
        assertEquals(2, photos.state.value.missing.single().count)
        assertTrue(opened.values.all { it <= 2 })
        nothingLeft()
    }

    @Test
    fun aShareThatWasDiscardedDoesNotComeBackWhenAndroidStartsItOver() = runBlocking {
        val addresses = listOf(photo("a"), photo("b"))
        val first = start()
        first.share("token", addresses).join()
        first.discard(first.state.value.waiting!!.map { it.id })!!.join()

        val photos = start()
        photos.share("token", addresses).join()
        assertTrue(photos.state.value.waiting!!.isEmpty())
        assertEquals(mapOf("a" to 1, "b" to 1), opened)
        photos.share("another", addresses).join()
        assertEquals(2, photos.state.value.waiting!!.size)
        nothingLeft()
    }

    @Test
    fun onlyTheLatestSharesAreRemembered() {
        val rounds = inbox().rounds
        for (n in 1..60) rounds.end(PhotoRound("share$n", null, 1, emptyList()))
        rounds.end(PhotoRound("picked", target, 1, emptyList()))
        assertEquals((11..60).map { "share$it" }, (1..60).map { "share$it" }.filter(inbox().rounds::isFinished))
        assertFalse(inbox().rounds.isFinished("picked"))
    }

    @Test
    fun aRoundThatCannotGoOnIsSaidAndTriedAgainWithItsRights() = runBlocking {
        plant()
        start().add(listOf(photo("a"), stoppedAt("b")), target)!!.join()
        val held = rights()
        val closed = object : RecordStore by records {
            override suspend fun find(key: RecordKey): RawRecord? = throw IllegalStateException("Made up")
        }
        val photos = start(closed)
        photos.load().join()
        val missing = photos.state.value.missing.single()
        assertTrue(missing.again)
        assertEquals(1, photos.state.value.waiting!!.size)
        assertTrue(photos.state.value.busy.isEmpty())
        assertEquals(held, rights())
        photos.missingSeen(listOf(missing))
        assertTrue(photos.state.value.missing.isEmpty())

        assertTrue(restarted().state.value.missing.isEmpty())
        assertEquals(2, all("photos").size)
        nothingLeft()
    }

    @Test
    fun theRightToAPhotoIsKeptUntilItIsCountedAsMissing() = runBlocking {
        plant()
        start().add(listOf(photo("gone") { if (it == 1) stop() else throw FileNotFoundException() }), target)!!.join()
        // A file where the folder should be makes the count impossible to write, as a full phone does
        val folder = File(root, "missing").apply { writeText("") }
        val photos = restarted()
        assertTrue(photos.state.value.missing.single().again)
        assertEquals(1, rights().size)
        assertTrue(notes().isNotEmpty())

        folder.delete()
        assertEquals(1, restarted().state.value.missing.single().count)
        nothingLeft()
    }

    @Test
    fun aNoteThatCannotBeReadNowIsTriedAgainAtTheNextStart() = runBlocking {
        plant()
        start().add(listOf(stoppedAt("a")), target)!!.join()
        val note = File(root, "rounds").listFiles()!!.single { it.extension == "json" }
        val text = note.readText()
        // Reading a folder fails the way a disk that doesn't answer does
        note.delete()
        note.mkdir()
        val photos = restarted()
        assertTrue(note.exists())
        assertTrue(photos.state.value.missing.isEmpty())
        assertEquals(1, rights().size)

        note.delete()
        note.writeText(text)
        restarted()
        assertEquals(1, all("photos").size)
        nothingLeft()
    }

    @Test
    fun aPhotoThatWasDiscardedWhileItsNoteCouldNotBeReadStaysAway() = runBlocking {
        plant()
        start().add(listOf(photo("a"), stoppedAt("b")), target)!!.join()
        val note = File(root, "rounds").listFiles()!!.single { it.extension == "json" }
        val text = note.readText()
        note.delete()
        note.mkdir()
        val photos = restarted()
        photos.discard(photos.state.value.waiting!!.map { it.id }.also { assertEquals(1, it.size) })!!.join()
        assertTrue(photos.state.value.waiting!!.isEmpty())

        note.delete()
        note.writeText(text)
        assertTrue(restarted().state.value.waiting!!.isEmpty())
        assertEquals(mapOf("a" to 1, "b" to 2), opened)
        assertEquals(1, all("photos").size)
        nothingLeft()
    }

    @Test
    fun aRoundOlderThanThirtyDaysCountsAsMissing() = runBlocking {
        plant()
        val day = 24L * 60 * 60 * 1000
        fun left(id: String, days: Int, photo: String) = inbox().rounds.start(
            PhotoRound(id, target, now.toEpochMilliseconds() - days * day, listOf(RoundPhoto(photo, photo(photo)))),
        )
        left("old", 31, id(5))
        left("newer", 29, id(6))
        val photos = restarted()
        assertEquals(mapOf(id(6) to 1), opened)
        assertEquals(listOf(id(6)), all("photos").map { it.key.id })
        assertEquals(listOf(MissingPhotos("old", target, 1)), photos.state.value.missing)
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

        // The last spelling says whether it is deleted
        val again = listOf(one.copy(target = target.copy(id = id(4))))
        records.saveLocal(listOf(RawRecord.read(main, "plants", """{"id":"${id(4)}","deletedAt":"2026-12-01T00:00:00Z","DeletedAt":null}""")))
        assertEquals("plant:${id(4)}", again.pageIn(records, main))
        records.saveLocal(listOf(RawRecord.read(main, "plants", """{"id":"${id(4)}","deletedAt":null,"DeletedAt":"2026-12-01T00:00:00Z"}""")))
        assertEquals(null, again.pageIn(records, main))
    }
}
