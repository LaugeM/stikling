package app.stikling.wishes

import app.stikling.core.stock.PurchaseNumbers
import app.stikling.core.wishes.WishForm
import app.stikling.core.wishes.WishScreenActions
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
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
    /** The language the price is read in, as the form opened. */
    val danish: Boolean = false,
    /** The whole wish as the form opened it, which is what comes back if it was deleted since. Null for a new one. */
    val row: JsonObject? = null,
    /** True when [row] had photos, which are deleted with a wish. */
    val hadPhotos: Boolean = false,
    /** What the form started from, for one that was new when it was saved and whose wish was changed after that. */
    val madeFrom: WishFormDraft? = null,
) {
    fun toForm() = formWithPrice(price())

    private fun formWithPrice(price: JsonElement?) =
        WishForm(genus, species, cultivar, nameQualifier, priority, nameNote, name, foundAt, notes, price)

    /**
     * The price as a number, or null when the text can't be read. An emptied box says JsonNull rather than null when
     * the form opened with a price, so a merge sees the clearing even when neither text reads as a number.
     */
    private fun price(checkGrouping: Boolean = true): JsonElement? {
        val text = priceText.trim()
        if (text.isNotEmpty()) return if (checkGrouping && groupedPrice) null else PurchaseNumbers.read(text)
        return if (opened?.priceText?.isNotBlank() == true) JsonNull else null
    }

    /** The wish before anything was changed here, or null for a form kept from before the app remembered it. */
    fun startedAs(): WishForm? =
        // A resumed baseline is already saved text, not newly typed input; its exact decimal can look grouped.
        madeFrom?.let { it.formWithPrice(it.price(checkGrouping = false)) } ?: row?.let(WishScreenActions::opened)

    /** What is typed, where a price that wasn't touched is the one the wish had, also when the form can't read it. */
    fun typedAs(): WishForm =
        if (row == null || priceText != opened?.priceText) toForm() else toForm().copy(mostToPay = WishScreenActions.opened(row).mostToPay)

    /** A price that is stored already is never wrong, whatever it looks like. */
    val groupedPrice get() = PurchaseNumbers.groupedChange(priceText, opened?.priceText)

    val priceWrong: Boolean
        get() = priceText.isNotBlank() && priceText != opened?.priceText && price() == null

    val changed: Boolean get() = removedPhotoIds.isNotEmpty() || opened == null || typed() != opened.typed()

    private fun typed() = copy(isNew = false, removedPhotoIds = emptyList(), opened = null, row = null, hadPhotos = false, madeFrom = null)

    /**
     * What is typed for a new wish that turned out to be [stored] already, as when the app was stopped right after it
     * was saved. Only what was changed since it was [sent] to be saved is still a change.
     */
    fun continued(stored: WishFormDraft, sent: WishFormDraft?): WishFormDraft {
        require(isNew && !stored.isNew && stored.id == id)
        val base = sent ?: opened
        fun plantName(form: WishFormDraft) = listOf(form.genus, form.species, form.cultivar, form.nameQualifier, form.nameNote)
        val renamed = base == null || plantName(this) != plantName(base)

        /** [stored] with what was changed since then taken from [from]. The name of the plant is always from one of them. */
        fun with(from: WishFormDraft): WishFormDraft {
            fun <T> pick(field: (WishFormDraft) -> T) = field(if (base == null || field(this) != field(base)) from else stored)
            val name = if (renamed) from else stored
            return stored.copy(
                genus = name.genus, species = name.species, cultivar = name.cultivar, nameQualifier = name.nameQualifier, nameNote = name.nameNote,
                priority = pick { it.priority }, name = pick { it.name }, foundAt = pick { it.foundAt }, notes = pick { it.notes },
                priceText = pick { it.priceText },
            )
        }
        val next = with(this)
        return if (base == null || stored.row?.let(WishScreenActions::changedSinceMade) != true) next
            else next.copy(madeFrom = with(base).copy(opened = null, row = null))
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
        /** The form as it opens, with a comma for the decimals of the price in Danish. */
        fun fromForm(id: String, isNew: Boolean, form: WishForm, danish: Boolean, row: JsonObject? = null, hadPhotos: Boolean = false): WishFormDraft {
            val price = (form.mostToPay as? JsonPrimitive)?.takeIf { it != JsonNull }?.contentOrNull.orEmpty()
            val draft = WishFormDraft(
                id, isNew, form.genus, form.species, form.cultivar, form.nameQualifier, form.priority, form.nameNote,
                form.name, form.foundAt, form.notes, if (danish) price.replace('.', ',') else price, danish = danish,
            )
            return draft.copy(opened = draft, row = row, hadPhotos = hadPhotos)
        }
    }
}
