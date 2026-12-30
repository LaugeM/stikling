package app.stikling.core.dictionary

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.EditQuestion
import app.stikling.core.edits.EditShape
import app.stikling.core.model.DotNetText
import app.stikling.core.names.NameWrites
import app.stikling.core.names.NoteLevel
import app.stikling.core.names.PlantDictionary
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeletedByNameOnly
import app.stikling.core.storage.setEdits
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Where the note on a name is kept. The same name has the same note on every device. */
@Serializable
data class NoteName(val level: NoteLevel, val key: String) {
    val id get() = NameWrites.noteId(level, key)

    companion object {
        /** An old name is followed to the one it goes by now. Null when the level needs a part the name doesn't have. */
        fun of(dictionary: PlantDictionary, level: NoteLevel, genus: String?, species: String?, cultivar: String?): NoteName? {
            val (g, s) = dictionary.current(genus, species)
            return NameWrites.noteKey(level, g, s, cultivar)?.let { NoteName(level, it) }
        }
    }
}

data class NameNote(val level: NoteLevel, val text: String)

/** A note as it was when the writing began. [row] is null when there was none, and [removedAt] tells when one was removed before that. */
@Serializable
data class OpenedNote(val name: NoteName, val row: JsonObject? = null, val removedAt: String? = null) {
    val text get() = row?.noteText().orEmpty()

    /** Whether saving [typed] would change the note. Spaces around it are not kept. */
    fun changedBy(typed: String) = DotNetText.trim(typed) != text

    companion object {
        fun of(name: NoteName, stored: RawRecord?) = when {
            stored == null -> OpenedNote(name)
            stored.data.isRemoved() -> OpenedNote(name, removedAt = stored.data.webField("updatedAt").string)
            else -> OpenedNote(name, stored.data)
        }
    }
}

/** `NameNoteService`: the person's own notes on names. */
class NameNotes(private val store: RecordStore, private val space: RecordSpace) {
    suspend fun stored(name: NoteName): RawRecord? = store.find(RecordKey(space, RecordKinds.nameNotes.name, name.id))

    /** Whether there is a note on any name. */
    suspend fun any(): Boolean = store.listReadable(space, RecordKinds.nameNotes.name).any { !it.data.isRemoved() }

    /** The notes a plant's names have, genus first and cultivar last. Only the ones that are written. */
    suspend fun forName(dictionary: PlantDictionary, genus: String?, species: String?, cultivar: String?): List<NameNote> =
        NoteLevel.entries.mapNotNull { NoteName.of(dictionary, it, genus, species, cultivar) }.mapNotNull { name ->
            stored(name)?.data?.takeUnless { it.isRemoved() }?.noteText()?.takeIf(String::isNotEmpty)?.let { NameNote(name.level, it) }
        }

    companion object {
        /** The longest note, as in the web app. */
        const val LONGEST = 2000

        private val shape = EditShape()

        /**
         * What saving [typed] on a name writes, where [stored] is the note as it is now. Stops with [AskFirst] when the note
         * was changed or removed somewhere else while it was written on. Text with nothing in it removes the note.
         */
        fun save(
            stored: RawRecord?, opened: OpenedNote, typed: String, answers: EditAnswers, context: WriteContext, role: CollectionRole,
        ): List<RecordWrite> {
            val name = opened.name
            val mine = DotNetText.trim(typed)
            fun write(rows: List<RawRecord>, text: String) = NameWrites.writeNote(rows, name.level, name.key, text, context, role)

            // What was changed only elsewhere stays, and what was changed in both places is asked about
            fun merged(row: RawRecord): String {
                fun fields(text: String) = JsonObject(mapOf("text" to JsonPrimitive(text)))
                return shape.merge(fields(opened.text), fields(mine), fields(row.data.noteText()), answers)["text"].string.orEmpty()
            }

            // Sync may have deleted the note under its exact field name while an older alias still looks live.
            // Compare against that deletion; it takes the same explicit answer as any other restore.
            val latest = if (stored != null && stored.data.isDeletedByNameOnly())
                stored.edit(stored.data.setEdits("deletedAt", stored.data.getValue("deletedAt"))) else stored
            if (latest != null && !latest.data.isRemoved()) return write(listOf(latest), merged(latest))
            if (mine.isEmpty()) return emptyList()
            if (opened.row != null) {
                val base = EditBase.of(latest, RawRecord.read(context.space, RecordKinds.nameNotes.name, opened.row.toString()), answers, context)
                return base.writes(write(listOf(base.row), merged(base.row)), context)
            }
            // The first note on a name also goes over one removed before the writing began
            if (latest == null || at(latest.data.webField("updatedAt").string, context) == at(opened.removedAt, context))
                return write(listOfNotNull(latest), mine)
            if (!answers.bringBack) throw AskFirst(EditQuestion.Deleted)
            return write(listOf(latest), merged(latest))
        }

        private fun at(text: String?, context: WriteContext) = timestamp(text, context.zone)
    }
}

private fun JsonObject.noteText() = webField("text").string.orEmpty()
