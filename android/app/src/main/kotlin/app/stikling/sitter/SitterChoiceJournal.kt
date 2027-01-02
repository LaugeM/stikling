package app.stikling.sitter

import app.stikling.core.care.SitterPicks
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

internal interface SitterPickJournal {
    suspend fun read(): SitterPicks
    fun admit(picks: SitterPicks)
    suspend fun checkpoint()
}

/** Both files are private to this collection, outside of sync and backup. The receipt is a
 * write-ahead snapshot: returning from a tap means its displayed choices can be recovered even
 * if Android kills the process before the database writer or its checkpoint ever runs. */
internal class SitterChoiceJournal(private val folder: File) : SitterPickJournal {
    private val file = File(folder, "pending-choices.json").toPath()
    private val receipt = File(folder, "pending-choices.next").toPath()

    override suspend fun read(): SitterPicks = withContext(Dispatchers.IO) {
        synchronized(rename) {
            // An unreadable receipt must never fall back to an older, potentially less private paper.
            val newest = if (Files.notExists(receipt)) file else receipt
            if (Files.notExists(newest)) SitterPicks() else Json.decodeFromString<SitterPicks>(newest.toFile().readText())
        }
    }

    // This short synchronous admission is intentional: no visible choice or printable selection
    // can get ahead of the durable receipt. The collection write itself needn't answer for any tap.
    override fun admit(picks: SitterPicks) {
        folder.mkdirs()
        val temp = File.createTempFile("picks", null, folder)
        try {
            temp.outputStream().use {
                it.write(Json.encodeToString(picks).toByteArray())
                it.fd.sync()
            }
            synchronized(rename) {
                Files.move(temp.toPath(), receipt, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temp.delete()
        }
    }

    // Promote the latest receipt, never a stale copy captured by an earlier suspended coroutine.
    // An empty receipt clears the earlier choices too. Moving it over the old file is one atomic step.
    override suspend fun checkpoint(): Unit = withContext(Dispatchers.IO) {
        synchronized(rename) {
            if (!Files.notExists(receipt))
                Files.move(receipt, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            Unit
        }
    }

    private companion object {
        val rename = Any()
    }
}
