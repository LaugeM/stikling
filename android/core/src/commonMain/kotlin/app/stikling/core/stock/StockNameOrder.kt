package app.stikling.core.stock

import app.stikling.core.model.DotNetText
import app.stikling.core.today.compareNames

/** The stock pages use CurrentCultureIgnoreCase, not the platform's case-sensitive Danish tie-break.
 * Keep spaces and hyphens as separate comparison units: .NET orders both before the following
 * letter, while a JDK word collator can give them only a secondary weight. Keep the display name intact. */
internal class StockNameOrder(name: String, private val danish: Boolean) : Comparable<StockNameOrder> {
    private val folded = DotNetText.lower(name).replace('µ','μ').let { if (danish) it.replace("aa","å") else it }
    private fun separator(c: Char) = c == ' ' || c == '-'
    override fun compareTo(other: StockNameOrder): Int {
        val rhs = other.folded
        var i = 0
        var j = 0
        var firstAccentDifference = 0
        while (i < folded.length && j < rhs.length) {
            val leftSeparator = separator(folded[i])
            val rightSeparator = separator(rhs[j])
            if (leftSeparator || rightSeparator) {
                val order = when {
                    !leftSeparator -> 1
                    !rightSeparator -> -1
                    else -> folded[i].compareTo(rhs[j])
                }
                if (order != 0) return order
                i++; j++
            } else {
                val startI = i
                val startJ = j
                while (i < folded.length && !separator(folded[i])) i++
                while (j < rhs.length && !separator(rhs[j])) j++
                val left = folded.substring(startI, i)
                val right = rhs.substring(startJ, j)
                val order = compareStockLetters(left, right, danish)
                if (order != 0) return order
                if (firstAccentDifference == 0) firstAccentDifference = compareNames(left, right, danish)
            }
        }
        val tail = (folded.length - i).compareTo(rhs.length - j)
        if (tail != 0) return tail
        // Every word and separator tied at primary strength. Accents can now break the tie.
        return firstAccentDifference
    }
}
internal expect fun compareStockLetters(a: String, b: String, danish: Boolean): Int

internal fun String.shelfOrder(language: String) = StockNameOrder(this,language.substringBefore('-').equals("da",true))
