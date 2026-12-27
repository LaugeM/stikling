package app.stikling.core.care

import app.stikling.core.model.displayNameOrder

/** Comparison keys used only for the stable sitter walk, never for what is displayed or saved. */
internal class SitterOrder(private val value: String, private val danish: Boolean) : Comparable<SitterOrder> {
    override fun compareTo(other: SitterOrder) = displayNameOrder(danish).compare(value, other.value)
}

internal fun String.sitterOrder(language: String) = SitterOrder(this, language.substringBefore('-').equals("da", true))
