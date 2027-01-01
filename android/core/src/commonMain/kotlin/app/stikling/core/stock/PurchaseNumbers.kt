package app.stikling.core.stock

import app.stikling.core.model.DotNetText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** TypedNumber + DecimalInput on orders, wishes and stock. Never interpret a separator as thousands. */
object PurchaseNumbers {
    private val decimal = Regex("""[+-]?(?:[0-9]+(?:[.,][0-9]*)?|[.,][0-9]+)""")
    private val grouped = Regex("""[+-]?[1-9][0-9]{0,2}([.,][0-9]{3})+""")

    /** An unchanged stored price is not new input, even if its exact representation has three decimals. */
    fun groupedChange(typed: String, opened: String?) =
        typed != opened && grouped.matches(DotNetText.trim(typed))

    /** Kotlin null = invalid. JSON null = intentionally cleared. No Double, no grouping, no exponent input. */
    fun read(text: String): JsonElement? {
        val token = DotNetText.trim(text)
        if (token.isEmpty()) return JsonNull
        if (!decimal.matches(token)) return null
        return try {
            val value = storedDecimal(JsonPrimitive(token.replace(',', '.'))) ?: return null
            Json.parseToJsonElement(value)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** Exact form text, not the two-decimal display convention used by labels. */
    fun show(value: String?, danish: Boolean): String =
        value?.let { storedDecimal(JsonPrimitive(it)) }.orEmpty().let { if (danish) it.replace('.', ',') else it }
}
