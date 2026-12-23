package app.stikling.core.plantform

import app.stikling.core.stock.addDecimal
import app.stikling.core.stock.compareDecimal

/** `PotSizeChange.Between`, in exact decimals: a pot of 10.3 cm is not more than 5 cm wider than one of 5.3. */
internal fun isMuchWider(from: String, to: String, limit: String): Boolean {
    // to - from > limit, where a number below zero is moved to the other side
    fun above(value: String) = if (value.startsWith('-')) "0" else value
    fun below(value: String) = if (value.startsWith('-')) value.drop(1) else "0"
    val wider = addDecimal(addDecimal(above(to), below(from)), below(limit))
    return compareDecimal(wider, addDecimal(addDecimal(above(from), above(limit)), below(to))) > 0
}
