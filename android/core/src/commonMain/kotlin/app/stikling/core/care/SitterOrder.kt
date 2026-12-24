package app.stikling.core.care

/** Comparison keys used only for the stable sitter walk, never for what is displayed or saved. */
internal class SitterOrder(private val value: String, private val danish: Boolean) : Comparable<SitterOrder> {
    override fun compareTo(other: SitterOrder) = compareSitterNames(value, other.value, danish)
}

internal fun String.sitterOrder(language: String) = SitterOrder(this, language.substringBefore('-').equals("da", true))
internal expect fun compareSitterNames(a: String, b: String, danish: Boolean): Int
