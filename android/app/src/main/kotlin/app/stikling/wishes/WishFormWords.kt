package app.stikling.wishes

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import app.stikling.R
import app.stikling.core.edits.EditUnit
import app.stikling.core.wishes.WishError
import app.stikling.core.wishes.WishPriority
import app.stikling.core.wishes.WishWrites
import app.stikling.edits.EditWords
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal val WishError.message
    get() = when (this) {
        WishError.NeedsName -> R.string.wishes_wish_needs_name
        WishError.QualifierNeedsSpecies -> R.string.wishes_err_qualifier_needs_species
        WishError.QualifierNeedsGenus -> R.string.wishes_err_qualifier_needs_genus
        WishError.NegativePrice -> R.string.wishes_wish_price_negative
        WishError.PriceNotNumber -> R.string.plant_form_err_not_number
    }

internal val WishPriority.label
    get() = when (this) {
        WishPriority.MustHave -> R.string.wishes_wish_priority_must_have
        WishPriority.Want -> R.string.wishes_wish_priority_want
        WishPriority.Maybe -> R.string.wishes_wish_priority_maybe
    }

@Composable
internal fun wishWords(language: String): EditWords = WishFormWords(LocalResources.current, language)

/** What the question about a newer version calls the parts of a wish, which is what the form calls them. */
private class WishFormWords(private val resources: Resources, private val language: String) : EditWords {
    override fun heading(unit: EditUnit) = resources.getString(when (unit.fields.first()) {
        "genus" -> R.string.plant_form_name
        "name" -> R.string.wishes_wish_edit_own_name
        "priority" -> R.string.wishes_wish_edit_priority
        "foundAt" -> R.string.wishes_wish_edit_found_at
        "mostToPay" -> R.string.wishes_wish_edit_most_to_pay
        else -> R.string.ci_notes
    })

    override fun value(unit: EditUnit, values: JsonObject): String? {
        fun text(field: String) = (values[field] as? JsonPrimitive)?.contentOrNull
        val field = unit.fields.first()
        return when (field) {
            "genus" -> listOfNotNull(resources.getString(R.string.wishes_name_lost).takeIf { text("nameQualifier") == "Unknown" }, WishWrites.displayName(values))
                .joinToString(" · ").ifEmpty { null }
            "priority" -> text(field)?.let { name -> WishPriority.entries.firstOrNull { it.name == name } }?.let { resources.getString(it.label) }
            "mostToPay" -> text(field)?.let { if (language == "da") it.replace('.', ',') else it }
            else -> text(field)
        }
    }

    override fun reason(reason: Any) = resources.getString((reason as WishError).message)
}
