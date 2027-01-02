package app.stikling

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Process
import android.os.storage.StorageManager
import android.text.format.Formatter
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.core.backup.ArchivePhotoList
import app.stikling.problems.Muted
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** Only the app's own usage, including local records/media, never device-wide free space. */
@Composable
internal fun StorageEstimate(app: StiklingApplication, revision: Long) {
    SettingsTitle(R.string.archive_storage)
    val used by produceState<Long?>(null, app, revision) {
        value = withContext(Dispatchers.IO) {
            try {
                val storage = checkNotNull(app.getSystemService(StorageManager::class.java))
                val stats = checkNotNull(app.getSystemService(StorageStatsManager::class.java))
                stats.queryStatsForUid(storage.getUuidForPath(app.filesDir), Process.myUid()).dataBytes
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        }
    }
    val bytes = used
    Muted(if (bytes != null) stringResource(R.string.archive_using, Formatter.formatFileSize(app, bytes))
        else stringResource(R.string.archive_no_estimate))
    if (bytes != null) Muted(stringResource(R.string.archive_removed_photos))
}

@Composable
internal fun ArchiveControls(app: StiklingApplication, active: ActiveRecords, gone: Boolean, references: Boolean,
    setGone: (Boolean) -> Unit, setReferences: (Boolean) -> Unit, download: () -> Unit) {
    val view by app.collectionView.collectAsStateWithLifecycle()
    key(active, view) {
        val count by produceState<Int?>(null, active, view) {
            if (view.space != active.space) return@produceState
            value = withContext(Dispatchers.IO) {
                try { ArchivePhotoList(TimeZone.currentSystemDefault()).count(app.records.open(), active.space) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { -1 }
            }
        }
        SettingsTitle(R.string.backup_archive)
        Muted(stringResource(R.string.archive_photos_intro))
        when (count) {
            -1 -> Announced { Text(stringResource(R.string.archive_unreadable_photos)) }
            0 -> Muted(stringResource(R.string.archive_empty_photos))
        }
        val enabled = (count ?: 0) > 0
        BackupCheck(R.string.backup_gone, gone, enabled, setGone)
        BackupCheck(R.string.backup_references, references, enabled, setReferences)
        OutlineButton(stringResource(R.string.backup_download), download, enabled = enabled)
    }
}
