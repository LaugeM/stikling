package app.stikling.wishes

import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.wishes.WishForm
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What is typed in the form, saved with the screen. The price is kept as text, with a comma or a point. */
@Serializable
internal data class WishFormDraft(
    val id: String,
    val isNew: Boolean,
    val genus: String? = null,
    val species: String? = null,
    val cultivar: String? = null,
    val nameQualifier: String? = null,
    val priority: String? = null,
    val nameNote: String? = null,
    val name: String? = null,
    val foundAt: String? = null,
    val notes: String? = null,
    val priceText: String = "",
    val removedPhotoIds: List<String> = emptyList(),
    /** The form as it opened, to know what was changed. */
    val opened: WishFormDraft? = null,
) {
    fun toForm() = WishForm(genus, species, cultivar, nameQualifier, priority, nameNote, name, foundAt, notes,
        priceText.trim().ifEmpty { null }?.let { units.read(PRICE, it) })

    /** A price that is stored already is never wrong, whatever it looks like. */
    val priceWrong: Boolean
        get() = priceText.isNotBlank() && priceText != opened?.priceText && units.read(PRICE, priceText) == null

    val changed: Boolean get() = removedPhotoIds.isNotEmpty() || opened == null || typed() != opened.typed()

    private fun typed() = copy(isNew = false, removedPhotoIds = emptyList(), opened = null)

    /**
     * What is typed for a new wish that turned out to be [stored] already, as when the app was stopped right after it
     * was saved. Only what was changed since it was [sent] to be saved is still a change.
     */
    fun continued(stored: WishFormDraft, sent: WishFormDraft?): WishFormDraft {
        require(isNew && !stored.isNew && stored.id == id)
        val base = sent ?: opened
        fun <T> pick(field: (WishFormDraft) -> T) = field(if (base == null || field(this) != field(base)) this else stored)
        return stored.copy(
            genus = pick { it.genus }, species = pick { it.species }, cultivar = pick { it.cultivar },
            nameQualifier = pick { it.nameQualifier }, priority = pick { it.priority }, nameNote = pick { it.nameNote },
            name = pick { it.name }, foundAt = pick { it.foundAt }, notes = pick { it.notes }, priceText = pick { it.priceText },
        )
    }

    fun applyChanges(changes: Map<String, String>): WishFormDraft = changes.entries.fold(this) { draft, (key, value) ->
        when (key) {
            "genus" -> draft.copy(genus = value.ifEmpty { null })
            "species" -> draft.copy(species = value.ifEmpty { null })
            "cultivar" -> draft.copy(cultivar = value.ifEmpty { null })
            else -> draft
        }
    }

    companion object {
        private val units = PlantFormUnits()
        private const val PRICE = "pricePaid"

        /** The form as it opens, with a comma for the decimals of the price in Danish. */
        fun fromForm(id: String, isNew: Boolean, form: WishForm, danish: Boolean): WishFormDraft {
            val price = (form.mostToPay as? JsonPrimitive)?.takeIf { it != JsonNull }?.contentOrNull.orEmpty()
            val draft = WishFormDraft(
                id, isNew, form.genus, form.species, form.cultivar, form.nameQualifier, form.priority, form.nameNote,
                form.name, form.foundAt, form.notes, if (danish) price.replace('.', ',') else price,
            )
            return draft.copy(opened = draft)
        }
    }
}
