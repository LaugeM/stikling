package app.stikling.core.photos

import app.stikling.core.care.SubjectType
import app.stikling.core.storage.webField
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.model.RecordReader
import app.stikling.core.model.SearchText
import app.stikling.core.model.Subject
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.today.displayName
import app.stikling.core.today.sortName
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** The text without capitals and accents, as the web's `SearchText.Fold`: å is found by a, ø by o and æ by ae. */
internal fun folded(text: String): String = buildString {
    for (c in decomposed(text)) {
        if (c.category == CharCategory.NON_SPACING_MARK) continue
        when (val lower = c.lowercaseChar()) {
            'ø' -> append('o')
            'æ' -> append("ae")
            else -> append(lower)
        }
    }
}

/** The text in Unicode normalization form D, where an accented letter is the letter followed by its accent. */
internal expect fun decomposed(text: String): String

/** A plant or a propagation photos can be added to. [coverId] is the photo it is shown by. */
class PhotoDestination internal constructor(val subject: Subject, private val number: String?, val coverId: String?) {
    val id = subject.id
    val type = if (subject is Plant) SubjectType.Plant else SubjectType.Propagation
    /** Stable key for picking a row: a plant and a propagation may have the same id. */
    val choiceKey = "${type.name}:$id"

    private val names = with(subject) {
        val botanical = listOf(genus, species, cultivar, nameNote).any { !it.isNullOrBlank() }
        val full = if (!botanical) null else when (this) {
            is Plant -> copy(nickname = null)
            is Propagation -> copy(nickname = null)
        }.displayName("en")
        folded(listOfNotNull(nickname, genus, species, cultivar, nameNote, full).filter { it.isNotBlank() }.joinToString(" "))
    }

    internal fun matches(word: String): Boolean {
        if (word in names) return true
        val start = code(word) ?: return false
        return start.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } && code(number)?.startsWith(start) == true
    }

    private fun code(text: String?) = text.orEmpty().trim().lowercase().removePrefix("#").trim().ifEmpty { null }
}

/**
 * The plants in the collection and the propagations still going, in one list by name, as the web's
 * `PhotoDestinations`. A record that can't be read is left out of the choices, as it is on the lists.
 */
class PhotoDestinations internal constructor(val all: List<PhotoDestination>) {
    /** Restore the row picked on this screen, but never silently substitute another kind or a hidden row. */
    fun selected(key: String?, shown: List<PhotoDestination>): PhotoDestination? {
        if (key == null) return null
        // A screen saved by an earlier version has only the id. Accept it only if unambiguous in the whole collection.
        return if (':' in key) shown.firstOrNull { it.choiceKey == key }
        else all.singleOrNull { it.id == key }?.takeIf { it in shown }
    }

    /** The subject named by the result of adding photos. */
    fun find(type: SubjectType, id: String) = all.firstOrNull { it.type == type && it.id == id }

    /** Every word has to appear in one of the names or start the number. */
    fun search(text: String): List<PhotoDestination> {
        val words = SearchText.words(text)
        return if (words.isEmpty()) all else all.filter { row -> words.all(row::matches) }
    }

    companion object {
        suspend fun load(store: RecordStore, space: RecordSpace, zone: TimeZone, language: String): PhotoDestinations {
            require(space.owner == RecordOwner.Collection)
            // The web hides known references and deletions. A chosen photo may not have synced yet.
            val hidden = store.listReadable(space, RecordKinds.photos.name)
                .filter { it.data.hidesCover() }.mapTo(mutableSetOf()) { it.key.id }
            val reader = RecordReader(zone)
            suspend fun read(kind: RecordKind, decode: (JsonObject) -> Subject?) = store.listReadable(space, kind.name).mapNotNull { raw ->
                val subject = try { decode(raw.data) } catch (_: IllegalArgumentException) { null } ?: return@mapNotNull null
                val chosen = guid(raw.data.webField("coverPhotoId").string)
                PhotoDestination(subject, raw.data.webField("collectionNumber").string, chosen?.takeUnless { it in hidden })
            }
            val plants = read(RecordKinds.plants) { data -> reader.decode<Plant>(data)?.takeIf { it.inCollection } }
            val propagations = read(RecordKinds.propagations) { data -> reader.decode<Propagation>(data)?.takeIf { it.isActive } }
            return PhotoDestinations((plants + propagations)
                .sortedWith(compareBy({ it.subject.displayName(language, list = true).sortName(language) }, { it.id })))
        }

        private fun JsonObject.hidesCover(): Boolean {
            val deleted = webField("deletedAt")
            if (deleted != null && deleted != JsonNull) return true
            val reference = webField("isReference") as? JsonPrimitive
            if (reference == null || reference.isString || reference.booleanOrNull != true) return false
            val value = webField("subjectType") ?: return true // The default photo subject in C# is Plant.
            val type = (value as? JsonPrimitive)?.let { DotNetEnum.parse(it.content, SubjectType.entries, ignoreCase = true) }
            return type == SubjectType.Plant || type == SubjectType.Propagation
        }
    }
}
