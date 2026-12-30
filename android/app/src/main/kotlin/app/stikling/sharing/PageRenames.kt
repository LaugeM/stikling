package app.stikling.sharing

import app.stikling.core.storage.RecordSpace
import app.stikling.core.tags.PageTagRename
import java.io.File
import java.util.UUID
import kotlin.time.Instant
import kotlinx.serialization.json.*

/** Only committed tag edits get a file. Sync sends them in order, even after a restart. */
internal class PageRenames(private val base: File) {
    private fun folder(space: RecordSpace) = File(File(base, "page-renames"), UUID.nameUUIDFromBytes(space.id.toByteArray()).toString())

    /** A mark for each rename that hasn't been sent. */
    @Synchronized
    fun waiting(space: RecordSpace): Set<String> =
        folder(space).listFiles().orEmpty().filter { it.name.toLongOrNull() != null }
            .mapTo(mutableSetOf()) { "${it.name} ${it.readText()}" }

    @Synchronized
    fun forget(space: RecordSpace) = check(folder(space).deleteRecursively())

    @Synchronized
    fun add(space: RecordSpace, rename: PageTagRename, at: Instant) {
        val dir = folder(space)
        check(dir.isDirectory || dir.mkdirs())
        val next = (dir.listFiles()!!.mapNotNull { it.name.toLongOrNull() }.maxOrNull() ?: 0L) + 1
        val temp = File(dir, "pending")
        temp.writeText(buildJsonObject {
            put("from", rename.from)
            put("to", rename.to)
            put("at", at.toString())
        }.toString())
        check(temp.renameTo(File(dir, next.toString())))
    }

    /** AppSync serializes sends and removal. Do not hold up local edits while the server answers. */
    suspend fun send(space: RecordSpace, post: suspend (JsonObject) -> Unit) {
        val files = synchronized(this) {
            folder(space).listFiles().orEmpty().filter { it.name.toLongOrNull() != null }.sortedBy { it.name.toLong() }
        }
        for (file in files) {
            try {
                post(Json.parseToJsonElement(file.readText()).jsonObject)
            } catch (e: SharingFailure) {
                if (e.status !in 400..499 || e.status in listOf(401, 408, 426, 429)) throw e
            }
            synchronized(this) { check(file.delete()) }
        }
    }
}
