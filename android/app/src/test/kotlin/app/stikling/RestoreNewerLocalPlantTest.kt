package app.stikling

import android.net.Uri
import android.os.Looper
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordKey
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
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
class RestoreNewerLocalPlantTest {
    @get:Rule val folder = TemporaryFolder()
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication

    @After fun close() = runBlocking { app.records.close() }

    private inline fun <reified T : BackupState> BackupViewModel.until(): T {
        val deadline = System.currentTimeMillis() + 20_000
        while (state.value !is T && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            runBlocking { withTimeoutOrNull(10) { state.first { it is T } } }
        }
        assertTrue("Expected ${T::class.simpleName}, saw ${state.value}", state.value is T)
        return state.value as T
    }

    @Test fun restoringAnOlderZipDoesNotDeleteTheNewerPlantWhenItsSafetyCopyIsRefused() {
        val plant = id(39)
        val mine = """{"id":"$plant","updatedAt":"2023-01-01T00:00:00Z","UpdatedAt":"2026-01-01T00:00:00Z","nickname":"Still here","futureField":{"colour":"green"}}"""
        runBlocking { app.records.open().put("plants", mine) }
        val archive = folder.newFile("stikling-backup-2024-06-01.zip")
        ZipOutputStream(archive.outputStream()).use {
            it.putNextEntry(ZipEntry("data.json"))
            it.write("""{"app":"Stikling","version":1,"exportedAt":"2024-06-01T00:00:00Z","plants":[{"id":"$plant","updatedAt":"2024-01-01T00:00:00Z","deletedAt":"2024-01-01T00:00:00Z"}]}""".encodeToByteArray())
            it.closeEntry()
        }
        val model = BackupViewModel(app, runBlocking { app.sync.active() })
        model.choices.set(readable = false, small = false)
        model.read(listOf(Uri.fromFile(archive)))
        val confirmation = model.until<BackupState.Confirm>()
        assertTrue(confirmation.summary.saveFirst)
        confirmation.confirmed.complete(Unit)
        // The two spellings of the date disagree, so a copy could not promise to keep both. The person goes on without one.
        model.until<BackupState.SafetyChoice>().retry.complete(false)
        assertEquals(R.string.backup_unchanged, model.until<BackupState.Idle>().outcome?.message)
        val key = RecordKey(MainSpaces.collection, "plants", plant)
        assertEquals(mine, runBlocking { app.records.open().find(key)?.json })
    }
}
