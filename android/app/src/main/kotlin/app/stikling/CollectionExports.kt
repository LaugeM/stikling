package app.stikling

import app.stikling.core.backup.BackupExport
import app.stikling.core.backup.CsvExport
import app.stikling.core.backup.PhotoFolders
import app.stikling.core.sync.PhotoRules
import app.stikling.core.sync.PhotoSize
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.time.Clock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal enum class Export { Plants, Propagations, Photos }

internal suspend fun StiklingApplication.prepareExport(
    active: ActiveRecords, folder: File, type: Export, gone: Boolean, references: Boolean,
): Pair<List<String>, BackupOutcome> {
    val language = getString(R.string.today_language)
    val now = Clock.System.now()
    val zone = TimeZone.currentSystemDefault()
    val day = now.toLocalDateTime(zone).date
    check(sync.state.value.active == active)
    val file = BackupExport.export(records.open(), active.space, active.person, now)
    if (type != Export.Photos) {
        val name = "stikling-${type.name.lowercase()}-$day.csv"
        File(folder, name).writeBytes(if (type == Export.Plants) CsvExport.plants(file, zone, language) else CsvExport.propagations(file, language))
        return listOf(name) to BackupOutcome(R.string.backup_csv_saved)
    }
    val parts = PhotoFolders.plan(file, zone, gone, references, language).chunked(500)
    val names = mutableListOf<String>()
    var skipped = 0
    var added = 0
    for ((index, entries) in parts.withIndex()) {
        val suffix = if (parts.size == 1) "" else "-${index + 1}-of-${parts.size}"
        val name = "stikling-photos-$day$suffix.zip"
        ZipOutputStream(File(folder, name).outputStream().buffered()).use { zip ->
            zip.setLevel(Deflater.NO_COMPRESSION)
            for ((id, path) in entries) {
                currentCoroutineContext().ensureActive()
                check(sync.state.value.active == active)
                suspend fun local() = media.photo(active.space, id, PhotoSize.Full)?.takeIf { PhotoRules.reads(it) }
                val bytes = local() ?: if (sync.fetchFullPhoto(active.space, id)) local() else null
                val format = bytes?.let(PhotoRules::formatOf)
                if (bytes == null || format == null) {
                    skipped++
                    continue
                }
                zip.putNextEntry(ZipEntry("$path.${format.extension}"))
                zip.write(bytes)
                zip.closeEntry()
                added++
            }
        }
        names += name
    }
    if (added == 0) return emptyList<String>() to BackupOutcome(
        if (skipped == 0) R.string.backup_no_photos else R.string.backup_no_local, skipped = skipped,
    )
    return names to BackupOutcome(R.string.backup_archive_saved, added = added, skipped = skipped)
}
