package app.stikling.transfer

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.os.Build
import android.os.ParcelFileDescriptor
import app.stikling.StiklingApplication
import app.stikling.storage.AndroidRecordStorage
import java.io.File
import java.io.FileInputStream
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.runBlocking

/**
 * Android's way in to [PhoneTransfer]. It answers only a transfer straight to another phone. A
 * backup to the cloud gets nothing, whatever the rules in the manifest say, and neither does a
 * phone too old to say which of the two it is making.
 */
class TransferAgent : BackupAgent() {
    private val transfer by lazy { PhoneTransfer(filesDir, getDatabasePath(AndroidRecordStorage.DATABASE_NAME)) }

    override fun onFullBackup(data: FullBackupDataOutput) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        if (data.transportFlags and FLAG_DEVICE_TO_DEVICE_TRANSFER == 0) return
        // Android calls this twice, first only to measure. It doesn't say which of the two it is.
        runBlocking {
            val app = applicationContext as? StiklingApplication
            if (app == null) {
                // Android usually starts the agent in a process of its own, without the app in it.
                transfer.adopt()
                transfer.send { fullBackupFile(it, data) }
            } else app.sync.betweenRuns(1.minutes) {
                // This also waits until the first opening is done with the images.
                transfer.send(app.records::holdingWrites) { fullBackupFile(it, data) }
            }
        }
    }

    override fun onRestoreFile(
        data: ParcelFileDescriptor, size: Long, destination: File, type: Int, mode: Long, mtime: Long,
    ) {
        if (type == TYPE_FILE) transfer.receive(FileInputStream(data.fileDescriptor), size, destination)
    }

    override fun onRestoreFinished() = transfer.received()

    // For the older way of backing up, which the manifest turns off.
    override fun onBackup(old: ParcelFileDescriptor?, data: BackupDataOutput?, new: ParcelFileDescriptor?) = Unit

    override fun onRestore(data: BackupDataInput?, version: Int, new: ParcelFileDescriptor?) = Unit
}
