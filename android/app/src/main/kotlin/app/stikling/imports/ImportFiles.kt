package app.stikling.imports

import app.stikling.core.imports.ImportKind
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.personId
import app.stikling.core.sync.CollectionRole
import java.io.File
import java.util.UUID
import kotlinx.serialization.json.*

internal fun importReceiptToken(owner: String, kind: ImportKind) =
    UUID.nameUUIDFromBytes(("import-receipt-v1:" + kind.name + ":" + owner).toByteArray(Charsets.UTF_8)).toString()

/** The private transfer files begin with the exact sheetOwner JSON, optionally followed by
 * the import kind. Match the decoded collection/person, never a prefix of either id.
 * Include AtomicFile's crash remnants and legacy randomly named drafts. */
private data class TransferOwner(val space: String, val person: String?)

private fun transferOwner(file: File): TransferOwner? {
    val header = file.bufferedReader(Charsets.UTF_8).use {
        val chars = CharArray(4096)
        var used = 0
        while (used < chars.size) {
            val next = it.read()
            if (next == -1) return null
            if (next == '\n'.code) break
            chars[used++] = next.toChar()
        }
        if (used == chars.size) return null
        chars.concatToString(0, used)
    }
    val owner = ImportKind.entries.firstOrNull { header.endsWith(it.name) }
        ?.let { header.removeSuffix(it.name) } ?: header
    return runCatching {
        val fields = Json.parseToJsonElement(owner).jsonArray
        require(fields.size == 4)
        TransferOwner(fields[0].jsonPrimitive.content, fields[1].jsonPrimitive.contentOrNull)
    }.getOrNull()
}

/** Called by local removal, while the person is absent from the local directory. */
internal fun forgetImportFiles(root: File, space: RecordSpace) = synchronized(ImportCheckpoint.lock) {
    val person = space.personId
    fun belongs(owner: TransferOwner) =
        if (space.owner == RecordOwner.Person) person != null && owner.person == person
        else owner.space == space.id && owner.person == person
    val knownReceipts = if (space.owner == RecordOwner.Collection) {
        (CollectionRole.entries.map { it.name } + listOf(null)).flatMap { role ->
            listOf("true", "false").flatMap { signed ->
                val owner = Json.encodeToString(listOf(space.id, person, role, signed))
                ImportKind.entries.map { importReceiptToken(owner, it) }
            }
        }.toSet()
    } else emptySet()

    for (directory in listOf(File(root, "import-receipts"), root)) {
        if (!directory.exists()) continue
        val files = checkNotNull(directory.listFiles()) { "Cannot read transfer drafts" }
            .filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .groupBy { it.name.removeSuffix(".new").removeSuffix(".bak") }
        for ((token, siblings) in files) {
            if (token != runCatching { UUID.fromString(token).toString() }.getOrNull()) continue
            val owners = siblings.associateWith(::transferOwner)
            val named = directory != root && token in knownReceipts
            val matched = owners.filterValues { it != null && belongs(it) }.keys
            if (!named && matched.isEmpty()) continue
            val otherOwner = owners.values.any { it != null && !belongs(it) }
            for (file in if (otherOwner) matched else siblings)
                check(file.delete() || !file.exists()) { "Cannot remove transfer draft" }
        }
    }
}
