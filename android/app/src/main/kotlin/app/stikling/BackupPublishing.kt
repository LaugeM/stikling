package app.stikling

import java.io.DataInputStream
import java.io.IOException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One directory grant or one file picked for this export. The provider owns the document names. */
internal data class BackupDocumentName(val value: String, val canRename: Boolean)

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

/** Keep every public copy provisional until its provider has closed it and returned all the bytes. */
internal suspend fun <D : Any> publishBackupParts(
    documents: BackupDocuments<D>, picked: D?, parts: List<File>, checkActive: () -> Unit,
) {
    require(picked == null || parts.size == 1)
    val created = mutableListOf<D>()
    val finalNames = mutableListOf<String>()
    try {
        for (part in parts) {
            currentCoroutineContext().ensureActive()
            checkActive()
            val provisional = "stikling-${java.util.UUID.randomUUID()}.partial"
            val document = picked ?: documents.create(provisional)
            // A picker can return an existing file. Never truncate or delete someone else's backup.
            if (picked != null && documents.read(document).use { it.read() } != -1) throw UnsafeBackupDestination()
            created += document
            val index = created.lastIndex
            val name = documents.name(document)?.takeIf { it.canRename }?.value ?: throw UnsafeBackupDestination()
            // Directories start with a provisional child: even a process death immediately after
            // create must not leave a final-looking filename. The picker creates its own blank file.
            finalNames += if (picked == null) part.name else name
            val staged = if (picked == null) document else documents.rename(document, provisional)
            created[index] = staged
            // Some providers ignore the new suffix or add the original extension back.
            val stagedName = documents.name(staged)
            if (stagedName == null || !stagedName.canRename || !stagedName.value.endsWith(".partial")) throw UnsafeBackupDestination()
            documents.open(staged).use { output -> part.inputStream().use { it.copyPart(output, checkActive) } }
            documents.read(staged).use { stored -> verifyCopy(part, stored, checkActive) }
        }
        for ((index, name) in finalNames.withIndex()) {
            currentCoroutineContext().ensureActive()
            checkActive()
            val target = if (picked == null) availableName(name, documents.names()) else name
            created[index] = documents.rename(created[index], target)
            if (documents.name(created[index])?.value != target) throw UnsafeBackupDestination()
        }
    } catch (failure: Throwable) {
        for (document in created) {
            try { documents.remove(document) } catch (_: Exception) { /* A partial name remains if cleanup is refused. */ }
        }
        throw failure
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

private suspend fun verifyCopy(source: File, stored: InputStream, checkActive: () -> Unit) {
    val readBack = DataInputStream(stored)
    val expected = ByteArray(64 * 1024)
    val actual = ByteArray(expected.size)
    source.inputStream().use { input ->
        while (true) {
            currentCoroutineContext().ensureActive()
            checkActive()
            val count = input.read(expected)
            if (count < 0) break
            readBack.readFully(actual, 0, count)
            for (index in 0 until count) if (actual[index] != expected[index]) throw IOException("Incomplete export copy")
        }
        if (readBack.read() != -1) throw IOException("Incomplete export copy")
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
