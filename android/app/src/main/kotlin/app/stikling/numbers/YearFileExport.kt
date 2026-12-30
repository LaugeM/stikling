package app.stikling.numbers

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import app.stikling.photos.PhotoInbox
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** As the copies of orders and labels: a shared one is kept a day, for an app that reads it late. */
internal fun cleanYearCopies(cache: File, before: Long = System.currentTimeMillis() - 24L*60*60*1000) {
    File(cache, "year-cards").listFiles()?.filter { it.lastModified() < before }?.forEach { it.deleteRecursively() }
}

internal class YearFiles(private val media: YearMediaAccess) {
    // The exported originals never replace or edit collection records/media.
    suspend fun images(year: Int, specs: List<YearArtwork>): List<File> = withContext(Dispatchers.IO) {
        require(specs.isNotEmpty())
        val folder = folder()
        try {
            specs.map { spec ->
                media.checkOwner()
                val output = File(folder, "stikling-$year-${spec.card.id}.jpg")
                val picture = drawYearArtwork(spec, spec.format.width, media::photo).bitmap
                try { output.outputStream().use { check(picture.compress(Bitmap.CompressFormat.JPEG, 94, it)) } }
                finally { picture.recycle() }
                media.checkOwner();output
            }
        } catch (e: Throwable) {
            folder.deleteRecursively();throw e
        }
    }

    suspend fun archive(year: Int, files: List<File>): File = withContext(Dispatchers.IO) {
        require(files.isNotEmpty())
        media.checkOwner()
        val archive = File(files.first().parentFile, "stikling-$year.zip")
        try {
            ZipOutputStream(archive.outputStream()).use { zip ->
                files.forEach { file ->
                    currentCoroutineContext().ensureActive();media.checkOwner()
                    zip.putNextEntry(ZipEntry(file.name));file.inputStream().use { it.copyTo(zip) };zip.closeEntry()
                }
            }
            archive
        } catch (e: Throwable) { archive.delete();throw e }
    }

    suspend fun movie(year: Int, specs: List<YearArtwork>, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = folder()
        try {
            val output = File(dir, "stikling-$year-year.mp4")
            makeYearVideo(output, specs, media, progress)
            media.checkOwner()
            output
        } catch (e: Throwable) { dir.deleteRecursively();throw e }
    }

    /** The same private, expiring directory for a single plant card or its time-lapse. */
    suspend fun export(name: String, write: suspend (File) -> Unit): File {
        val dir = folder()
        try {
            val file = File(dir, name)
            write(file)
            currentCoroutineContext().ensureActive()
            media.checkOwner()
            return file
        } catch (failure: Throwable) {
            dir.deleteRecursively()
            throw failure
        }
    }

    private fun folder(): File {
        media.checkOwner()
        val root = File(media.app.cacheDir, "year-cards")
        root.mkdirs()
        cleanYearCopies(media.app.cacheDir)
        return File(root, UUID.randomUUID().toString()).apply { check(mkdir()) }
    }
}

/** The user chooses where to send; URI grants are only for these explicit selected exports. */
internal fun yearShareIntent(context: Context, files: List<File>, mime: String): Intent {
    require(files.isNotEmpty())
    val uris = ArrayList(files.map { FileProvider.getUriForFile(context, PhotoInbox.authority(context), it) })
    val send = Intent(if (uris.size==1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).setType(mime)
    if (uris.size==1) send.putExtra(Intent.EXTRA_STREAM,uris.single())
    else send.putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris)
    send.clipData = ClipData.newUri(context.contentResolver,"Stikling", uris.first()).apply {
        uris.drop(1).forEach { addItem(ClipData.Item(it)) }
    }
    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return send
}
