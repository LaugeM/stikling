package app.stikling.core.imports

import app.stikling.core.fields.*
import app.stikling.core.measurements.text
import app.stikling.core.model.DotNetEnum
import app.stikling.core.pots.nameBasedRecordId
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import kotlinx.serialization.json.JsonPrimitive
import kotlin.uuid.Uuid

/** A reviewed reactivation belongs to one removed record, not just a column name. */
data class FieldReactivation(val id: String, val version: String)

class ImportDefinitions internal constructor(
    val live: List<OwnFieldsPageRow>,
    removed: List<RawRecord>,
    private val disputed: List<RawRecord> = emptyList(),
) {
    private val removedById = removed.associateBy { it.key.id }

    /** OwnFieldWrites.add looks up a removed definition by its last name; a minimal
     * sync tombstone has no name and is found by the id derived from the heading. */
    internal fun forNewField(requested: OwnTarget, names: FieldNames): OwnTarget? {
        // Sync reads the exact deletion stamp, the web the last spelling. Do not treat
        // a disagreement as a free name or as permission to revive that definition.
        if (disputed.any { it.key.id == requested.id || names.equal(it.data.text("name").orEmpty(), requested.name) })
            return null
        val matching = removedById.values.filter { names.equal(it.data.text("name").orEmpty(), requested.name) }
        if (matching.size > 1) return null
        val row = matching.singleOrNull() ?: removedById[fieldId(requested.name)]?.takeIf {
            it.data.text("name").isNullOrEmpty()
        } ?: return requested.takeIf { it.restoring == null }
        if (requested.restoring != null && requested.restoring.id != row.key.id) return null
        // The same id can return as a different tombstone, even with the same deletion time.
        val bound = FieldReactivation(row.key.id, nameBasedRecordId(Uuid.parse(row.key.id), row.json))
        // A newer client's kind must not be reinterpreted as Text. Keep an unreadable cell in notes.
        val kind = row.data.webField("kind")
        if (kind != null && (kind !is JsonPrimitive || !kind.isString ||
                DotNetEnum.parse(kind.content, FieldKind.entries) == null)) return null
        val settings = try { OwnFieldsPageLoader.definition(row) } catch (_: IllegalArgumentException) { return null }
        // A bare tombstone has no settings to reuse. For a full definition keep
        // its actual type, flags and choices rather than overwriting them with guesses.
        return if (row.isBare()) requested.copy(restoring = bound)
        else OwnTarget(settings.name.ifEmpty { requested.name }, settings.kind, choices = settings.choices,
            link = settings.isLink, several = settings.severalPicks, restoring = bound)
    }

    private fun RawRecord.isBare() = data.text("name").isNullOrEmpty() &&
        listOf("kind", "choices", "isLink", "severalPicks").all { data.webField(it) == null }

    /** Whether the kind is the person's to choose: for a new field, and for a removed one that sync kept no kind for. */
    fun mayChooseKind(own: OwnTarget) =
        own.existingId == null && (own.restoring == null || removedById[own.restoring.id]?.isBare() == true)

    /** A heading that can't become a field, for instance since two removed fields have its name, isn't offered as one. */
    fun offersNewField(heading: String, danish: Boolean) =
        forNewField(OwnTarget(heading.trim().take(OwnFieldsPageRules.maxNameLength), FieldKind.Text), FieldNames(danish)) != null

    companion object { val Empty = ImportDefinitions(emptyList(), emptyList()) }
}
