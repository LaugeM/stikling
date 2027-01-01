package app.stikling.core.pots

import app.stikling.core.model.DotNetText

/** The comparison keeps its last accepted width when DecimalInput refuses new text. Nothing is stored. */
data class PotFitWidth(val cm: String? = null, val problem: Problem? = null) {
    enum class Problem { NotNumber, BelowZero }

    fun change(typed: String, inches: Boolean): PotFitWidth {
        val text = DotNetText.trim(typed)
        if (text.isEmpty()) return PotFitWidth()
        // TypedNumber accepts either decimal sign, but not the exponent notation allowed in stored JSON.
        val number = text.trimEnd('\u0000')
        if (!decimal.matches(number)) return copy(problem = Problem.NotNumber)
        val plain = potLengthFromInput(number, inches = false) ?: return copy(problem = Problem.NotNumber)
        if (plain.startsWith('-')) return copy(problem = Problem.BelowZero)
        if (plain == "0") return PotFitWidth() // Accepted by Min=0, but not a width to compare.
        val cm = if (inches) potLengthFromInput(plain, inches = true) else plain
        return if (cm == null) copy(problem = Problem.NotNumber) else PotFitWidth(cm)
    }

    private companion object {
        val decimal = Regex("""[+-]?(?:[0-9]+(?:[.,][0-9]*)?|[.,][0-9]+)""")
    }
}
