package app.stikling

import android.content.res.Configuration
import android.net.Uri
import android.os.Looper
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordKey
import app.stikling.core.sync.PhotoSize
import app.stikling.storage.backup.BackupZipReader
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.time.Clock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BeforeRestoreWorkflowTest {
    @get:Rule val folder = TemporaryFolder()
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val key = RecordKey(MainSpaces.collection, "plants", id(31))

    @After fun close() = runBlocking { app.records.close() }

    private fun nickname() = runBlocking { app.records.open().find(key)?.data?.get("nickname")?.jsonPrimitive?.content }

    private fun review(updatedAt: String = "2025-01-01T00:00:00Z"): BackupViewModel {
        runBlocking {
            app.records.open().put("plants", """{"id":"${id(31)}","nickname":"First","futureHint":true,"updatedAt":"$updatedAt"}""")
        }
        val archive = folder.newFile("stikling-backup-2030-01-01.zip")
        ZipOutputStream(archive.outputStream()).use {
            it.putNextEntry(ZipEntry("data.json"))
            it.write("""{"version":1,"app":"Stikling","exportedAt":"2030-01-01T00:00:00Z","plants":[{"id":"${id(31)}","nickname":"Second","updatedAt":"2030-01-01T00:00:00Z"}]}""".encodeToByteArray())
            it.closeEntry()
        }
        val active = runBlocking { app.sync.active() }
        val model = BackupViewModel(app, active)
        model.choices.set(readable = false, small = true)
        model.read(listOf(Uri.fromFile(archive)))
        val confirm = model.await<BackupState.Confirm>()
        assertTrue(confirm.summary.saveFirst)
        return model
    }

    private fun start(): BackupViewModel {
        val model = review()
        model.await<BackupState.Confirm>().confirmed.complete(Unit)
        val destination = model.await<BackupState.Destination>()
        assertTrue(destination.names.single().startsWith("stikling-before-restore"))
        assertEquals("First", nickname())
        return model
    }

    private inline fun <reified T : BackupState> BackupViewModel.await(): T {
        val deadline = System.currentTimeMillis() + 20_000
        while (state.value !is T && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            // Wakes as soon as the state arrives, and lets the main looper run in between.
            runBlocking { withTimeoutOrNull(10) { state.first { it is T } } }
        }
        assertTrue("Expected ${T::class.simpleName}, saw ${state.value}", state.value is T)
        return state.value as T
    }

    @Test fun anEditWhileChoosingTheDestinationCannotBeReplacedByANewerBackup() {
        val model = start()
        runBlocking {
            app.records.open().put("plants", """{"id":"${id(31)}","nickname":"In between","updatedAt":"2026-01-01T00:00:00Z"}""")
        }
        model.picked(Uri.fromFile(folder.newFile("first.zip")))
        assertEquals(R.string.backup_changed, model.await<BackupState.Idle>().outcome?.message)
        assertEquals("In between", nickname())
    }

    @Test fun aBadLocalDateNeedsAnExplicitSkipBeforeAMergeThatCanReadTheInput() {
        val model = review("bad")
        model.await<BackupState.Confirm>().confirmed.complete(Unit)
        val choice = model.await<BackupState.SafetyChoice>()
        assertEquals("First", nickname())
        choice.retry.complete(false)
        assertEquals(R.string.backup_restored, model.await<BackupState.Idle>().outcome?.message)
        assertEquals("Second", nickname())
        assertNull(app.backupDays.read(MainSpaces.collection))
    }

    @Test fun aNameTheRestorePickerRejectsRequiresAnotherDecisionBeforeMerging() {
        val model = start()
        model.picked(Uri.fromFile(folder.newFile("collection-part-1-of-2.zip")))
        val choice = model.await<BackupState.SafetyChoice>()
        assertNull(app.backupDays.read(MainSpaces.collection))
        assertEquals("First", nickname())
        choice.retry.complete(true)
        model.await<BackupState.Destination>()
        model.picked(Uri.fromFile(folder.newFile("collection.zip")))
        assertEquals(R.string.backup_restored, model.await<BackupState.Idle>().outcome?.message)
        assertNotNull(app.backupDays.read(MainSpaces.collection))
    }

    @Test fun anUnavailableSavedFolderOffersTheChoiceBeforeOpeningAnotherPicker() {
        val model = review()
        model.choices.options.value = model.choices.options.value.copy(folder = Uri.parse("content://missing/tree/old"))
        model.await<BackupState.Confirm>().confirmed.complete(Unit)
        model.await<BackupState.SafetyChoice>().retry.complete(true)
        model.await<BackupState.Destination>()
        model.picked(null)
        model.await<BackupState.Idle>()
        assertEquals("First", nickname())
        assertNull(app.backupDays.read(MainSpaces.collection))
    }

    @Test fun thePlanDescribesOnlyTheSafetyCopySinceADeletedItemCanReturnEvenWhenOlder() {
        fun plan(language: String): String {
            val configuration = Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
            return app.createConfigurationContext(configuration).getString(R.string.backup_plan)
        }
        assertEquals("Before restoring, save a full backup that contains what’s here now.", plan("en"))
        assertEquals("Først gemmes en fuld sikkerhedskopi som indeholder det der er her nu.", plan("da"))
    }

    @Test fun aCacheWriteFailureOffersRetryAndKeepsTheReviewedZip() {
        val model = review()
        // Fail the first cache allocation for the safety copy, after the incoming ZIP was read.
        val work = app.cacheDir.listFiles()!!.single { it.name.startsWith("backup-") && File(it, "0.zip").isFile }
        val blocked = File(work, "safety")
        assertTrue(blocked.createNewFile())
        model.await<BackupState.Confirm>().confirmed.complete(Unit)
        val choice = model.await<BackupState.SafetyChoice>()
        assertEquals("First", nickname())
        assertNull(app.backupDays.read(MainSpaces.collection))
        choice.retry.complete(true)
        model.await<BackupState.Destination>()
        model.picked(Uri.fromFile(folder.newFile("after-retry.zip")))
        assertEquals(R.string.backup_restored, model.await<BackupState.Idle>().outcome?.message)
        assertEquals("Second", nickname())
    }

    @Test fun aPhotoLiveUnderTheLastSpellingNeedsItsBytesOrAnExplicitSkip() {
        runBlocking {
            app.records.open().put("photos", """{"id":"${id(4)}","updatedAt":"2025-01-01T00:00:00Z","deletedAt":"2025-01-01T00:00:00Z","DeletedAt":null}""")
        }
        val model = review()
        model.await<BackupState.Confirm>().confirmed.complete(Unit)
        val choice = model.await<BackupState.SafetyChoice>()
        assertEquals("First", nickname())
        choice.retry.complete(false)
        assertEquals(R.string.backup_restored, model.await<BackupState.Idle>().outcome?.message)
        assertNull(app.backupDays.read(MainSpaces.collection))
    }

    @Test fun anExistingDestinationIsNeverOverwrittenAndCancelLeavesTheLocalPlant() {
        val model = start()
        val previous = folder.newFile("already.zip").apply { writeText("existing bytes") }
        model.picked(Uri.fromFile(previous))
        model.await<BackupState.SafetyChoice>()
        assertEquals("First", nickname())
        assertEquals("existing bytes", previous.readText())
        model.cancel()
        model.await<BackupState.Idle>()
        assertEquals("First", nickname())
    }

    @Test fun theFullCheckedCopyKeepsTheOriginalAndFutureFieldsBeforeMerging() {
        val full = "RIFF\u0004\u0000\u0000\u0000WEBPfull".encodeToByteArray()
        val thumb = "RIFF\u0004\u0000\u0000\u0000WEBPthumb".encodeToByteArray()
        runBlocking {
            app.records.open().put("photos", """{"id":"${id(4)}","subjectId":"${id(31)}","updatedAt":"2025-01-01T00:00:00Z"}""")
            app.media.putPhoto(MainSpaces.collection, id(4), full, thumb, queue = false)
        }
        val model = start()
        val saved = folder.newFile("safety.zip")
        model.picked(Uri.fromFile(saved))
        assertEquals(R.string.backup_restored, model.await<BackupState.Idle>().outcome?.message)
        assertEquals("Second", nickname())
        ZipFile(saved).use { zip ->
            val json = zip.getInputStream(zip.getEntry("data.json")).bufferedReader().use { it.readText() }
            assertTrue(json.contains("First"))
            assertTrue(json.contains("futureHint"))
            assertFalse(json.contains("Second"))
        }
        assertNotNull(app.backupDays.read(MainSpaces.collection))

        runBlocking {
            val empty = MemoryRecordStore()
            val media = MemoryMediaStore { Clock.System.now() }
            BackupZipReader.restore(saved, empty, media, MainSpaces.collection, MainSpaces.person, Clock.System.now(), TimeZone.UTC)
            assertEquals("First", empty.find(key)?.data?.get("nickname")?.jsonPrimitive?.content)
            assertEquals("true", empty.find(key)?.data?.get("futureHint")?.jsonPrimitive?.content)
            assertArrayEquals(full, media.photo(MainSpaces.collection, id(4), PhotoSize.Full))
            assertArrayEquals(thumb, media.photo(MainSpaces.collection, id(4), PhotoSize.Thumbnail))
        }

        // The safety copy contains the old data, not a forced undo of a newer living record.
        val old = BackupViewModel(app, runBlocking { app.sync.active() })
        old.read(listOf(Uri.fromFile(saved)))
        old.await<BackupState.Confirm>().confirmed.complete(Unit)
        old.await<BackupState.Destination>()
        old.picked(Uri.fromFile(folder.newFile("second-safety.zip")))
        assertEquals(R.string.backup_unchanged, old.await<BackupState.Idle>().outcome?.message)
        assertEquals("Second", nickname())
    }

    @Test fun onlyAnExplicitSkipLetsTheMergeContinueWithoutSaving() {
        val model = start()
        val previous = folder.newFile("already.zip").apply { writeText("existing bytes") }
        model.picked(Uri.fromFile(previous))
        val choice = model.await<BackupState.SafetyChoice>()
        assertEquals("First", nickname())
        choice.retry.complete(false)
        assertEquals(R.string.backup_restored, model.await<BackupState.Idle>().outcome?.message)
        assertEquals("existing bytes", previous.readText())
        assertEquals("Second", nickname())
        assertNull(app.backupDays.read(MainSpaces.collection))
    }
}
