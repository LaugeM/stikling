package app.stikling.numbers

import app.stikling.core.stats.YearSaveTicket
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Length-prefixed fields make the fingerprint stable across processes and unambiguous. */
internal fun yearFingerprint(fields: List<String?>): String {
    val digest=MessageDigest.getInstance("SHA-256")
    for (field in fields) {
        val bytes=field?.encodeToByteArray()
        val n=bytes?.size ?: -1
        repeat(4) { i -> digest.update((n shr (24-8*i)).toByte()) }
        if (bytes!=null) digest.update(bytes)
    }
    return digest.digest().hex()
}
private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }

internal suspend fun yearFileHash(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer=ByteArray(32768)
        while (true) {
            currentCoroutineContext().ensureActive()
            val n=input.read(buffer);if(n<0)break
            digest.update(buffer,0,n)
        }
    }
    return digest.digest().hex()
}

/** Only orphans are this old, since a finished save removes its own. It is a week and not a day, so a save that
 * still waits for the document picker outlives the process being stopped. */
internal fun cleanYearSaves(files: File, before: Long = System.currentTimeMillis() - 7L*24*60*60*1000) {
    File(files, "year-pending").listFiles()?.filter { it.lastModified() < before }?.forEach { it.deleteRecursively() }
}

/** A save has its own durable, unshared payload while the document picker is in front.
 * Saved-state contains only a ticket. The new Activity opens the same file after revalidating it.
 */
internal class YearPendingStore(private val files: File, private val cache: File) {
    private val root=File(files,"year-pending")
    private fun payload(ticket: YearSaveTicket): File {
        require(YearSaveTicket.restore(ticket.saved())==ticket)
        val folder=File(root,ticket.token)
        val payload=File(folder,"payload")
        check(folder.canonicalFile.parentFile==root.canonicalFile && payload.canonicalFile.parentFile==folder.canonicalFile)
        return payload
    }

    internal suspend fun preparePayload(file: File,owner: String,deck: String,photos: String,
        checkCurrent: () -> Unit): YearSaveTicket {
        val sources=File(cache,"year-cards").canonicalFile
        check(file.canonicalFile.parentFile?.parentFile==sources && file.isFile && file.length()>0)
        checkCurrent()
        root.mkdirs()
        cleanYearSaves(files)
        val ticket=YearSaveTicket(UUID.randomUUID().toString(),file.name,owner,deck,photos,yearFileHash(file),file.length())
        val pending=payload(ticket)
        check(pending.parentFile?.mkdir()==true)
        try {
            pending.outputStream().use { out -> copy(file,out,checkCurrent) }
            check(pending.length()==ticket.length && yearFileHash(pending)==ticket.content)
            checkCurrent()
            return ticket
        } catch (e: Throwable) {
            remove(ticket)
            throw e
        }
    }

    internal suspend fun writePayload(ticket: YearSaveTicket,owner: String,deck: String,photos: String,
        checkCurrent: () -> Unit,destination: () -> OutputStream) = copyLock.withLock {
        check(ticket.matches(owner,deck,photos))
        val source=payload(ticket)
        // Do not open or truncate the new document until we know the exact original payload is still here.
        check(source.isFile && source.length()==ticket.length && yearFileHash(source)==ticket.content)
        checkCurrent()
        destination().use { out -> copy(source,out,checkCurrent) }
        checkCurrent()
    }

    fun remove(ticket: YearSaveTicket) {
        payload(ticket).parentFile?.deleteRecursively()
    }

    private suspend fun copy(source: File,out: OutputStream,checkCurrent: () -> Unit) {
        source.inputStream().use { input ->
            val buffer=ByteArray(32768)
            while (true) {
                currentCoroutineContext().ensureActive();checkCurrent()
                val n=input.read(buffer);if(n<0)break
                out.write(buffer,0,n)
            }
        }
    }
    private companion object { val copyLock=Mutex() }
}
