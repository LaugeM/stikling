package app.stikling

import java.io.EOFException
import java.io.IOException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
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

/** Copy each part to its destination. A copy that takes a provisional name keeps it until its
 * bytes are verified; a copy that can't be renamed is written under its final name at once. */
internal suspend fun <D : Any> publishBackupParts(
    documents: BackupDocuments<D>, picked: D?, parts: List<File>, checkActive: () -> Unit,
) {
    require(picked == null || parts.size == 1)
    val created = mutableListOf<D>()
    // Index in created and final name of each copy still waiting for its final rename.
    val finals = mutableListOf<Pair<Int, String>>()
    // Once a folder copy turned out not to take a provisional name, later parts are created
    // under their real names at once.
    var provisionalNames = true
    try {
        for (part in parts) {
            currentCoroutineContext().ensureActive()
            checkActive()
            val provisional = "stikling-${java.util.UUID.randomUUID()}.partial"
            val document: D = if (picked != null) {
                val info = documents.name(picked)
                // A picker can return an existing file. Never truncate or delete someone else's backup.
                if (hasContent(documents, picked, info)) throw UnsafeBackupDestination()
                created += picked
                if (info != null && info.canRename) {
                    // Stage the picked file under a provisional name, as a folder child is. A rename
                    // that throws or answers with another name leaves the file written as it is.
                    val staged = try { documents.rename(picked, provisional) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { picked }
                    created[created.lastIndex] = staged
                    // Whatever name it has now, it gets its own back at the end.
                    if (documents.name(staged)?.value != info.value) finals += created.lastIndex to info.value
                    staged
                } else picked
            } else if (provisionalNames) {
                val staged = documents.create(provisional)
                created += staged
                val info = documents.name(staged)
                if (info != null && info.canRename && info.value.endsWith(".partial")) {
                    finals += created.lastIndex to part.name
                    staged
                } else {
                    // The provisional copy is of no use here. Remove it and create the part under
                    // its real name, so an older backup is never overwritten.
                    try {
                        documents.remove(staged)
                        created.removeAt(created.lastIndex)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* It stays in created, and the cleanup tries again. */ }
                    provisionalNames = false
                    documents.create(availableName(part.name, documents.names())).also { created += it }
                }
            } else {
                documents.create(availableName(part.name, documents.names())).also { created += it }
            }
            writePart(documents, document, part, checkActive)
        }
        for ((index, base) in finals) {
            currentCoroutineContext().ensureActive()
            checkActive()
            val target = if (picked == null) availableName(base, documents.names()) else base
            // A provider can answer a rename with another name than asked for, such as
            // "name (1).zip". That is a usable final name, so the copy is kept. One still ending
            // in .partial is not.
            val renamed = try { documents.rename(created[index], target) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { created[index] }
            created[index] = renamed
            val ended = documents.name(renamed)?.value
            if (ended != target && (ended == null || ".partial" in ended)) throw IOException("The copy kept its provisional name")
        }
    } catch (failure: Throwable) {
        for (document in created) {
            try { documents.remove(document) } catch (_: Exception) { /* A partial name remains if cleanup is refused. */ }
        }
        throw failure
    }
}

// Write the part and read it back. A copy that can't be opened for reading counts as written.
private suspend fun <D : Any> writePart(documents: BackupDocuments<D>, document: D, part: File, checkActive: () -> Unit) {
    documents.open(document).use { output -> part.inputStream().use { it.copyPart(output, checkActive) } }
    val stored = try { documents.read(document) } catch (_: Exception) { null }
    if (stored != null) stored.use { verifyCopy(part, it, checkActive) }
}

// A picked file that already has content is never written into. When it can't be read, only a
// size of zero or one the provider doesn't tell counts as empty.
private fun <D : Any> hasContent(documents: BackupDocuments<D>, document: D, info: BackupDocumentName?): Boolean {
    try {
        documents.read(document).use { return it.read() != -1 }
    } catch (_: Exception) {
        // A cloud file may not be ready to read yet. Fall back to the size the provider tells.
    }
    return info?.size?.let { it > 0 } == true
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

// Compare the stored copy with the part. Wrong bytes, an early end after at least one byte, or
// more bytes than were written fail the copy. Reading that throws, or an empty copy, counts as
// written: a cloud folder may not have the file ready yet.
private suspend fun verifyCopy(source: File, stored: InputStream, checkActive: () -> Unit) {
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
            try {
                while (got < count) {
                    val n = stored.read(actual, got, count - got)
                    if (n < 0) break
                    got += n
                }
            } catch (_: EOFException) {
                // The end of the stored copy, handled below.
            } catch (_: IOException) {
                // Reading threw and it is not the end of the file. The copy counts as written.
                return
            }
            if (got < count) {
                // The stored copy ended early. Completely empty is kept; ending after bytes is not.
                if (compared + got == 0L) return
                throw IOException("Incomplete export copy")
            }
            for (index in 0 until count) if (actual[index] != expected[index]) throw IOException("Incomplete export copy")
            compared += count
        }
        val extra = try { stored.read() } catch (_: IOException) { null }
        if (extra == null) return // Reading threw. The copy counts as written.
        if (extra != -1) throw IOException("Incomplete export copy")
    }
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
