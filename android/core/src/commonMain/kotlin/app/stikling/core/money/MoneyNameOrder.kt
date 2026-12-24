package app.stikling.core.money

import app.stikling.core.model.DotNetText
import app.stikling.core.stock.compareStockLetters
import app.stikling.core.today.compareNames

/** The money page orders punctuation at primary strength. The stock comparator only separates
 * spaces and hyphens; the C# money vectors also cover the other ASCII punctuation weights.
 * Delegate the letter and accent weights to the existing platform comparators. */
internal class MoneyNameOrder(name: String, private val danish: Boolean) : Comparable<MoneyNameOrder> {
    private val folded = DotNetText.lower(name).replace('µ', 'μ').let { if (danish) it.replace("aa", "å") else it }

    override fun compareTo(other: MoneyNameOrder): Int {
        val rhs = other.folded
        var i = 0
        var j = 0
        var accentTie = 0
        while (i < folded.length && j < rhs.length) {
            val leftSymbol = punctuation.indexOf(folded[i])
            val rightSymbol = punctuation.indexOf(rhs[j])
            if (leftSymbol >= 0 || rightSymbol >= 0) {
                val order = when {
                    leftSymbol < 0 -> 1
                    rightSymbol < 0 -> -1
                    else -> leftSymbol.compareTo(rightSymbol)
                }
                if (order != 0) return order
                i++; j++
            } else {
                val startI = i
                val startJ = j
                while (i < folded.length && folded[i] !in punctuation) i++
                while (j < rhs.length && rhs[j] !in punctuation) j++
                val a = folded.substring(startI, i)
                val b = rhs.substring(startJ, j)
                val order = compareStockLetters(a, b, danish)
                if (order != 0) return order
                if (accentTie == 0) accentTie = compareNames(a, b, danish)
            }
        }
        val tail = (folded.length - i).compareTo(rhs.length - j)
        return if (tail == 0) accentTie else tail
    }

    private companion object {
        // Primary order of ASCII punctuation in en-GB and da-DK, as verified by Money.ByYear.
        const val punctuation = " _-,;:!?.'\"()[]{}@*/\\&#%`^+<=>|~$"
    }
}

internal fun String.moneyNameOrder(language: String) = MoneyNameOrder(this, language.substringBefore('-').equals("da", true))
