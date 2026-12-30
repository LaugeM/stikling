package app.stikling

import java.io.EOFException
import java.io.IOException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** One directory grant or one file picked for this export. The provider owns the document names. */
internal data class BackupDocumentName(val value: String, val canRename: Boolean, val size: Long? = null)

internal interface BackupDocuments<D : Any> {
    fun create(name: String): D
    fun names(): Set<String>
    fun name(document: D): BackupDocumentName?
    fun rename(document: D, name: String): D
    fun open(document: D): OutputStream
    fun read(document: D): InputStream
    fun remove(document: D)
}

internal class UnsafeBackupDestination : IOException()

private class ShortCopy : IOException("Incomplete export copy")

/**
 * Copy each part to its destination. A copy keeps a provisional name until its bytes are verified. In
 * a place that can't rename, and in a file the person picked, it is written under its final name at
 * once, and emptied if it can't be finished or removed.
 *
 * False when a copy was saved but could not be read back, so nobody knows whether it is whole.
 */
internal suspend fun <D : Any> publishBackupParts(
    documents: BackupDocuments<D>, picked: D?, parts: List<File>, checkActive: () -> Unit,
): Boolean {
    require(picked == null || parts.size == 1)
    var checked = true
    val created = mutableListOf<D>()
    // Index in created and final name of each copy still waiting for its final rename.
    val finals = mutableListOf<Pair<Int, String>>()
    try {
        for (part in parts) {
            currentCoroutineContext().ensureActive()
            checkActive()
            // A picker can return an existing file. Never truncate or delete someone else's backup.
            if (picked != null && mayHaveContent(documents, picked, documents.name(picked))) throw UnsafeBackupDestination()
            val document = picked ?: documents.create(availableName(part.name, documents.names()))
            created += document
            val info = documents.name(document)
            // Android gives access to the picked file under the name it has, and a phone can take it away
            // when the file is renamed. Access to a folder also covers the new name.
            if (picked == null && info?.canRename == true) {
                // A rename that throws leaves the file to be written as it is.
                val staged = try { documents.rename(document, "stikling-${java.util.UUID.randomUUID()}.partial") }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { document }
                created[created.lastIndex] = staged
                // Whatever name it has now, it gets its own back at the end.
                if (documents.name(staged)?.value != info.value)
                    finals += created.lastIndex to part.name
            }
            if (!writePart(documents, created.last(), part, checkActive)) checked = false
        }
        for ((index, base) in finals) {
            currentCoroutineContext().ensureActive()
            checkActive()
            val target = availableName(base, documents.names())
            // A provider can answer a rename with another name than asked for, such as
            // "name (1).zip". That is a usable final name, so the copy is kept. One still ending
            // in .partial is not.
            val renamed = try { documents.rename(created[index], target) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            if (renamed != null) created[index] = renamed
            val ended = try { documents.name(created[index])?.value }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            when {
                ended == null && renamed == null -> throw IOException("The copy kept its provisional name")
                // Renamed, but the name can't be read. A good copy is never removed for that.
                ended == null -> checked = false
                ended != target && ".partial" in ended -> throw IOException("The copy kept its provisional name")
            }
        }
    } catch (failure: Throwable) {
        for (document in created) discard(documents, document)
        throw failure
    }
    return checked
}

// Remove a copy that can't be used. Where that is refused it is emptied, so half a backup is never
// taken for a whole one.
private fun <D : Any> discard(documents: BackupDocuments<D>, document: D) {
    try {
        documents.remove(document)
    } catch (_: Exception) {
        try { documents.open(document).close() } catch (_: Exception) { /* The place refuses everything. */ }
    }
}

// Write the part and read it back. A cloud folder may not have the copy ready at once, so it gets a
// little time. False when it still can't be read.
private suspend fun <D : Any> writePart(documents: BackupDocuments<D>, document: D, part: File, checkActive: () -> Unit): Boolean {
    documents.open(document).use { output -> part.inputStream().use { it.copyPart(output, checkActive) } }
    val waits = listOf(0L, 300L, 1_000L)
    var short: ShortCopy? = null
    for (wait in waits) {
        delay(wait)
        val stored = try { documents.read(document) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { continue }
        try {
            if (verifyCopy(part, stored, checkActive)) return true
        } catch (e: ShortCopy) {
            // The place may still be taking the end of it in.
            short = e
        } finally {
            // The bytes are compared by now, so a close that fails says nothing about the copy.
            try { stored.close() } catch (_: Exception) { }
        }
    }
    // It never came to be whole while anybody looked
    short?.let { throw it }
    return false
}

// Whether a picked file has content, or can't be shown to be empty. It is never written into then.
private suspend fun <D : Any> mayHaveContent(documents: BackupDocuments<D>, document: D, info: BackupDocumentName?): Boolean {
    val size = info?.size
    if (size != null && size > 0) return true
    return try {
        fun hasBytes() = documents.read(document).use { it.read() != -1 }
        // Without a size, a file that isn't fetched yet can look empty, so look once more
        hasBytes() || size == null && run { delay(1_000); hasBytes() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A new cloud file may not be ready to read yet. Then only a size of zero says it is empty.
        size == null
    }
}

// Keep any previous export. This follows the browser writer's name (2), name (3), … rule.
private fun availableName(name: String, names: Set<String>): String {
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    var next = name
    var number = 2
    while (names.any { it.equals(next, ignoreCase = true) }) {
        next = "${name.take(dot)} (${number++})${name.drop(dot)}"
    }
    return next
}

// Compare the stored copy with the part. Wrong bytes, an early end after at least one byte, or more
// bytes than were written fail the copy. False when it reads as empty or reading it stops.
private suspend fun verifyCopy(source: File, stored: InputStream, checkActive: () -> Unit): Boolean {
    val expected = ByteArray(64 * 1024)
    val actual = ByteArray(expected.size)
    var compared = 0L
    source.inputStream().use { input ->
        while (true) {
            currentCoroutineContext().ensureActive()
            checkActive()
            val count = input.read(expected)
            if (count < 0) break
            var got = 0
            var stopped = false
            try {
                while (got < count) {
                    val n = stored.read(actual, got, count - got)
                    if (n < 0) break
                    got += n
                }
            } catch (_: EOFException) {
                // The end of the stored copy, handled below.
            } catch (_: IOException) {
                stopped = true
            }
            // What was read has to be right, also when reading stopped after it.
            for (index in 0 until got) if (actual[index] != expected[index]) throw IOException("Incomplete export copy")
            if (stopped) return false
            compared += got
            if (got < count) {
                if (compared == 0L) return false
                throw ShortCopy()
            }
        }
        // Every byte is there. More of them than were written is not the same file.
        val extra = try { stored.read() } catch (_: EOFException) { -1 } catch (_: IOException) { return false }
        if (extra != -1) throw IOException("Incomplete export copy")
    }
    return true
}

internal suspend fun InputStream.copyPart(output: OutputStream, checkActive: () -> Unit = {}) {
    val buffer = ByteArray(64 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        checkActive()
        val count = read(buffer)
        if (count < 0) break
        output.write(buffer, 0, count)
    }
}
