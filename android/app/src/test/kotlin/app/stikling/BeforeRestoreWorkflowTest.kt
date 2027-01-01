package app.stikling

import android.net.Uri
import android.os.Looper
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordKey
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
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

    private fun start(): BackupViewModel {
        runBlocking {
            app.records.open().put("plants", """{"id":"${id(31)}","nickname":"First","futureHint":true,"updatedAt":"2025-01-01T00:00:00Z"}""")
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
        confirm.confirmed.complete(Unit)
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

        // The safety copy contains the old data, not a forced undo of a newer living record.
        val old = BackupViewModel(app, runBlocking { app.sync.active() })
        old.read(listOf(Uri.fromFile(saved)))
        old.await<BackupState.Confirm>().confirmed.complete(Unit)
        old.await<BackupState.Destination>()
        old.picked(Uri.fromFile(folder.newFile("second-safety.zip")))
        assertEquals(R.string.backup_restored, old.await<BackupState.Idle>().outcome?.message)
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
