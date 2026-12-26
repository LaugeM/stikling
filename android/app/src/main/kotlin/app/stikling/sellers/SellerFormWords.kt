package app.stikling.sellers

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import app.stikling.R
import app.stikling.core.edits.EditUnit
import app.stikling.core.sellers.SellerKind
import app.stikling.edits.EditWords
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Composable
internal fun sellerWords(text: SellersText): EditWords = SellerFormWords(LocalResources.current, text)

/** What the question about a newer version calls the parts of a seller, which is what the form calls them. */
private class SellerFormWords(private val resources: Resources, private val text: SellersText) : EditWords {
    override fun heading(unit: EditUnit) = resources.getString(when (unit.fields.first()) {
        "name" -> R.string.promises_sellers_supplies_name
        "kind" -> R.string.promises_sellers_supplies_what_it_is
        else -> R.string.promises_sellers_supplies_notes
    })

    override fun value(unit: EditUnit, values: JsonObject): String? {
        val field = unit.fields.first()
        val value = (values[field] as? JsonPrimitive)?.contentOrNull ?: return null
        return if (field == "kind") text.kind(SellerKind.valueOf(value)) else value
    }

    // Every version of a seller can be saved, so there is never one to give
    override fun reason(reason: Any) = reason.toString()
}
