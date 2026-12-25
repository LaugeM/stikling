package app.stikling.promises

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import app.stikling.R
import app.stikling.core.edits.EditUnit
import app.stikling.core.model.PromiseState
import app.stikling.core.promises.PromiseRefused
import app.stikling.edits.EditWords
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

@Composable
internal fun promiseEditWords(danish: Boolean): EditWords = PromiseEditWords(LocalResources.current, danish)

/** What the question about a newer version calls the parts of a promise, which is what the form calls them. */
private class PromiseEditWords(private val resources: Resources, private val danish: Boolean) : EditWords {
    override fun heading(unit: EditUnit): String = resources.getString(when (unit.fields.first()) {
        "to" -> R.string.promises_sellers_promises_to
        "count" -> R.string.promises_sellers_promises_how_many
        "price" -> R.string.promises_sellers_promises_price
        "state" -> R.string.promises_sellers_promises_state
        else -> R.string.plant_page_note
    })

    override fun value(unit: EditUnit, values: JsonObject): String? {
        val field = unit.fields.first()
        val value = values[field]?.jsonPrimitive?.contentOrNull
        if (field == "state") return resources.getString(promiseStateName(value?.let(PromiseState::valueOf)))
        if (value == null) return null
        return when (field) {
            "price" -> displayPrice(value, danish)
            else -> value
        }
    }

    override fun reason(reason: Any) = resources.promiseRefusedText(reason as PromiseRefused)
}
