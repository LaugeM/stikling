package app.stikling

import android.net.Uri
import android.os.Looper
import app.stikling.core.storage.MainSpaces
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.time.Clock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupViewModelTest {
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val space = MainSpaces.collection

    @After
    fun closeTheStore() = runBlocking { app.records.close() }

    private fun BackupViewModel.waitFor(what: (BackupState) -> Boolean): BackupState {
        val deadline = System.currentTimeMillis() + 20_000
        while (!what(state.value) && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            runBlocking { withTimeoutOrNull(10) { state.first { what(it) } } }
        }
        return state.value
    }

    private fun records(photoBytes: Boolean) = runBlocking {
        val store = app.records.open()
        val updated = "2026-11-01T12:00:00.0000000+00:00"
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","updatedAt":"$updated"}""")
        store.put(
            "photos",
            """{"id":"${id(2)}","subjectType":"Plant","subjectId":"${id(1)}","updatedAt":"$updated"}""",
        )
        if (photoBytes) {
            val image = "RIFF\u0004\u0000\u0000\u0000WEBPimage".encodeToByteArray()
            app.media.putPhoto(space, id(2), image, image, queue = false)
        }
    }

    // Makes a backup into a file and returns what the person is told and the ZIP that was written.
    private fun make(): Pair<BackupOutcome?, File> {
        val target = File.createTempFile("backup", ".zip").also { it.deleteOnExit() }
        val active = runBlocking { app.sync.active() }
        val model = BackupViewModel(app, active)
        model.make()
        val destination = model.waitFor { it is BackupState.Destination }
        assertTrue("The backup should be ready to save, but was $destination", destination is BackupState.Destination)
        model.picked(Uri.fromFile(target))
        val done = model.waitFor { it is BackupState.Idle }
        return (done as BackupState.Idle).outcome to target
    }

    @Test
    fun aBackupMissingAPhotoIsSavedButDoesNotCountAsTheLastOne() {
        records(photoBytes = false)

        val (outcome, saved) = make()

        assertEquals(BackupOutcome(R.string.backup_partial, photos = 1), outcome)
        ZipFile(saved).use { assertTrue(it.getEntry("data.json") != null) }
        assertNull(app.backupDays.read(space))
    }

    @Test
    fun aPickerReturningAnExistingBackupKeepsItsContentsAndDoesNotAdvanceTheLastBackupDay() {
        records(photoBytes = true)
        val old = File.createTempFile("previous", ".zip").also { it.deleteOnExit() }
        val original = "previous export".encodeToByteArray()
        old.writeBytes(original)
        val model = BackupViewModel(app, runBlocking { app.sync.active() })
        model.make()
        assertTrue(model.waitFor { it is BackupState.Destination } is BackupState.Destination)
        model.picked(Uri.fromFile(old))
        val done = model.waitFor { it is BackupState.Idle } as BackupState.Idle
        assertEquals(BackupOutcome(R.string.backup_choose_safe_destination), done.outcome)
        org.junit.Assert.assertArrayEquals(original, old.readBytes())
        assertNull(app.backupDays.read(space))
    }

    private fun backupWith(extra: String): File {
        val file = File.createTempFile("backup", ".zip").also { it.deleteOnExit() }
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("data.json"))
            zip.write(
                """{"version":1,"app":"Stikling","exportedAt":"2026-12-01T12:00:00Z",$extra"plants":[]}"""
                    .encodeToByteArray(),
            )
            zip.closeEntry()
        }
        return file
    }

    private fun restored(file: File): Pair<BackupSummary, BackupOutcome?> {
        val model = BackupViewModel(app, runBlocking { app.sync.active() })
        model.read(listOf(Uri.fromFile(file)))
        val confirm = model.waitFor { it is BackupState.Confirm } as BackupState.Confirm
        confirm.confirmed.complete(Unit)
        val done = model.waitFor { it is BackupState.Idle } as BackupState.Idle
        return confirm.summary to done.outcome
    }

    @Test
    fun aRestoreSaysWhenTheBackupHasListsThisVersionDoesNotKnow() {
        val (summary, outcome) = restored(backupWith(""""moonPhases":[{"id":"${id(9)}"}],"""))

        assertTrue(summary.unknown)
        assertEquals(BackupOutcome(R.string.backup_unchanged, unknown = true), outcome)
    }

    @Test
    fun anEmptyUnknownListAndAnOrdinaryBackupSayNothing() {
        for (extra in listOf(""""moonPhases":[],"note":"hello",""", "")) {
            val (summary, outcome) = restored(backupWith(extra))

            assertFalse(summary.unknown)
            assertEquals(BackupOutcome(R.string.backup_unchanged), outcome)
        }
    }

    @Test
    fun aReadableSmallCopyKeepsTheThumbnailAndDoesNotAdvanceTheReminder() {
        records(photoBytes = true)
        val active = runBlocking { app.sync.active() }
        BackupChoices(app, active.space.id).set(readable = true, small = true)
        val (outcome, saved) = make()
        assertEquals(BackupOutcome(R.string.backup_small_saved), outcome)
        assertNull(app.backupDays.read(space))
        ZipFile(saved).use {
            assertNull(it.getEntry("photos/${id(2)}.webp"))
            val html = it.getInputStream(it.getEntry("index.html")).bufferedReader().use { page -> page.readText() }
            assertTrue(html.contains("Fern"))
            assertTrue(html.contains("data:image/webp;base64,"))
        }
        BackupChoices(app, active.space.id).set(readable = true, small = false)
    }

    @Test
    fun photosAndSpreadsheetsCanBeSavedOfflineWithoutRecordingABackup() = runBlocking<Unit> {
        records(photoBytes = true)
        val active = app.sync.active()
        val folder = File(app.cacheDir, "exports").apply { mkdirs() }
        for (type in Export.entries) {
            val (names, _) = app.prepareExport(active, folder, type, true, true)
            val file = File(folder, names.single())
            when (type) {
                Export.Plants -> assertTrue(file.readText().contains("Fern"))
                Export.Propagations -> assertTrue(file.readText().contains("Parent plant"))
                Export.Photos -> ZipFile(file).use { assertTrue(it.entries().nextElement().name.startsWith("Plants/Fern/")) }
            }
        }
        assertNull(app.backupDays.read(space))
    }

    @Test
    fun leavingBeforePackingStartsReturnsToTheBackupChoices() {
        val worker = StandardTestDispatcher()
        val model = BackupViewModel(app, runBlocking { app.sync.active() }, worker)
        model.make()
        assertEquals(BackupState.Busy(R.string.backup_packing), model.state.value)
        model.cancel()
        worker.scheduler.advanceUntilIdle()
        assertEquals(BackupState.Idle(), model.state.value)
        assertNull(app.backupDays.read(space))
    }

    @Test
    fun theSavedPhotoZipIncludesReferenceOriginalsUnlessTurnedOff() {
        records(photoBytes = true)
        val original = "RIFF\u0004\u0000\u0000\u0000WEBPreference".encodeToByteArray()
        val active = runBlocking {
            app.records.open().put(
                "photos",
                """{"id":"${id(3)}","subjectType":"Plant","subjectId":"${id(1)}","isReference":true,"updatedAt":"2026-11-02T12:00:00Z"}""",
            )
            app.media.putPhoto(space, id(3), original, "thumbnail".encodeToByteArray(), queue = false)
            app.sync.active()
        }
        val model = BackupViewModel(app, active)
        for (include in listOf(true, false)) {
            val file = File.createTempFile("photos", ".zip").also { it.deleteOnExit() }
            if (include) model.export(Export.Photos) else model.export(Export.Photos, references = false)
            assertTrue(model.waitFor { it is BackupState.Destination } is BackupState.Destination)
            model.picked(Uri.fromFile(file))
            val done = model.waitFor { it is BackupState.Idle } as BackupState.Idle
            val count = if (include) 2 else 1
            assertEquals(BackupOutcome(R.string.backup_archive_saved, added = count), done.outcome)
            ZipFile(file).use { zip ->
                val entries = zip.entries().asSequence().toList()
                assertEquals(count, entries.size)
                assertEquals(1, entries.count { it.name.substringBeforeLast('/') == "Plants/Fern" })
                if (include) {
                    val reference = entries.single { it.name.substringBeforeLast('/') == "Plants/Fern/Reference" }
                    assertArrayEquals(original, zip.getInputStream(reference).use { it.readBytes() })
                }
            }
        }
        assertNull(app.backupDays.read(space))
    }

    @Test
    fun aCompleteBackupIsSavedAndRecordsTheDay() {
        records(photoBytes = true)

        val (outcome, saved) = make()

        assertEquals(BackupOutcome(R.string.backup_saved), outcome)
        ZipFile(saved).use { assertTrue(it.getEntry("photos/${id(2)}.webp") != null) }
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        assertEquals(today, app.backupDays.read(space))
    }

    @Test
    fun workLeftByAProcessThatDiedIsClearedAtTheNextStartAndNothingElseIs() {
        // A folder of its own, since the app clears its cache folder in the background when it starts
        val cache = File(app.cacheDir, "earlier-process").also { it.mkdirs() }
        val old = File(cache, "backup-old").also { it.mkdirs() }
        File(old, "0.zip").writeText("half a backup")
        val image = File(cache, "image").also { it.writeText("another cache") }
        for (file in listOf(old, image)) assertTrue(file.setLastModified(System.currentTimeMillis() - 60_000))

        // What a new process does. A backup that has begun since then must be left alone.
        val started = System.currentTimeMillis() - 30_000
        val running = File(cache, "backup-running").also { it.mkdirs() }
        clearOldBackupWork(cache, started)

        assertFalse(old.exists())
        assertTrue(running.exists())
        assertTrue(image.exists())
    }
}
