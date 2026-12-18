package app.stikling.storage

import app.stikling.core.media.MediaStore
import app.stikling.storage.contract.MediaStoreContract
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers

class FileMediaStoreTest : MediaStoreContract() {

    private val folders = mutableListOf<File>()

    override fun newStore(now: () -> Instant): MediaStore {
        val folder = Files.createTempDirectory("stikling-file-media-store-")
        folders += folder.toFile()
        return FileMediaStore(folder, Dispatchers.IO, now)
    }

    @AfterTest
    fun deleteFolders() {
        folders.forEach { check(it.deleteRecursively()) }
    }
}
