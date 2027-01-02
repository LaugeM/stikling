package app.stikling.core.wishes

import app.stikling.core.plantform.formText
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.today.sortName
import kotlinx.serialization.json.JsonNull

/** A wish the plant list's search found. [botanical] is whether the name is its botanical name, shown in italics. */
data class WishMatch(val id: String, val name: String, val botanical: Boolean)

/**
 * `WishSearch.OpenWishes` on the web: the open wishes that match the plant list's search, so a search shows what is
 * on the wishlist too. Nothing typed matches nothing, since the list shows them only while searching.
 */
object WishSearch {
    private fun RawRecord.live(field: String) = data.webField(field).let { it == null || it == JsonNull }

    /** The open wishes that match [text], sorted by the name each is shown with. */
    fun openWishes(wishes: List<RawRecord>, text: String?, names: WishNames, labels: WishFallbacks, language: String): List<WishMatch> {
        val typed = formText(text) ?: return emptyList()
        return wishes.mapNotNull { record ->
            if (!record.live("deletedAt") || !record.live("gotOn")) return@mapNotNull null
            val form = runCatching { WishScreenActions.opened(record.data) }.getOrNull() ?: return@mapNotNull null
            if (!WishScreenRules.match(form, typed, names)) return@mapNotNull null
            val botanical = runCatching { WishWrites.botanicalName(record.data) }.getOrNull()
            val name = botanical ?: WishWrites.displayName(record.data)
                ?: if (form.nameQualifier == "Unknown") labels.unknown else labels.unnamed
            WishMatch(record.key.id, name, botanical != null)
        }.sortedBy { it.name.sortName(language) }
    }
}
