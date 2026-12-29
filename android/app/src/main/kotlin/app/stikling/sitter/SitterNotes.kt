package app.stikling.sitter

import app.stikling.core.care.SitterChoices
import app.stikling.core.storage.RecordSpace
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Free text can include an address or key location. Never put it in a collection write. */
internal class SitterNotes(base: File, space: RecordSpace) {
    private val folder = folder(base, space)

    fun applyTo(choices: SitterChoices): SitterChoices =
        fields.fold(choices) { result, field ->
            val file = File(folder, field)
            if (file.exists()) result.withField(field, file.readText()) else result
        }

    fun save(field: String, text: String) {
        require(field in fields)
        folder.mkdirs()
        val temp = File.createTempFile("note", null, folder)
        try {
            temp.writeText(text)
            Files.move(
                temp.toPath(),
                File(folder, field).toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            temp.delete()
        }
    }

    companion object {
        val fields = setOf("ownWords", "meterWhere", "generalNote")

        fun folder(base: File, space: RecordSpace) =
            File(
                File(base, "sitter-notes"),
                UUID.nameUUIDFromBytes(space.id.toByteArray()).toString(),
            )
    }
}
