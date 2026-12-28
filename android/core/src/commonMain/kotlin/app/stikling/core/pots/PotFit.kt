package app.stikling.core.pots

import app.stikling.core.stock.addDecimal
import app.stikling.core.stock.compareDecimal
import app.stikling.core.stock.storedDecimal
import kotlinx.serialization.json.JsonPrimitive

/**
 * The sizes of a nursery pot, or only a width typed in a shop. Only compared with outer pots, so
 * nothing is stored. Measurements are canonical decimal strings, as LibraryPot.from and
 * potLengthFromInput produce.
 */
data class NurserySize(val topCm: String, val bottomCm: String?, val heightCm: String?, val rimMm: String?) {
    companion object {
        /** The sizes of a pot, or null when it has no width across the top. */
        fun of(pot: LibraryPot): NurserySize? =
            pot.topCm?.let { top -> NurserySize(top, pot.bottomCm, pot.heightCm, pot.rimMm) }

        /** Just a width, with nothing else known. */
        fun width(topCm: String) = NurserySize(topCm, null, null, null)
    }
}

enum class PotFitKind { GoesIn, HangsOnRim, TooNarrow }

data class PotFitResult(
    val outer: LibraryRow,
    val kind: PotFitKind,
    /** How much wider the opening is than the part that has to go in. Zero for TooNarrow. */
    val spareCm: String,
    /** Goes in or hangs, with less than half a centimetre to spare. */
    val tight: Boolean,
    /** The outer pot has no rim filled in, so its outside width was used. */
    val openingIsOutside: Boolean,
    /** The nursery pot's bottom is wider than the outer pot's, so it may stop short of the floor. */
    val bottomTighter: Boolean,
    /** How much taller the nursery pot is, when both heights are known. */
    val tallerByCm: String?,
)

/** Compares the sizes of a nursery pot with the outer pots. It does not say what to do with a plant. */
object PotFits {
    private const val TightBelowCm = "0.5"

    /**
     * The form's rim field also takes the wall of a plain pot. Under this it is taken to be a wall,
     * which has nothing to hang from.
     */
    private const val MinHangingRimMm = "4"

    fun check(nursery: NurserySize, outer: LibraryRow): PotFitResult {
        val pot = outer.pot
        val nTop = requireNotNull(canonicalOrNull(nursery.topCm)) { "A nursery size needs a width across the top." }
        val nRim = canonicalOrNull(nursery.rimMm)
        val inside = pot.insideWidthCm()
        val opening = inside ?: canonicalOrNull(pot.topCm) ?: "0"
        val outside = inside == null

        val kind: PotFitKind
        val spare: String
        if (compareNumbers(nTop, opening) <= 0) {
            kind = PotFitKind.GoesIn
            spare = minus(opening, nTop)
        } else if (nRim != null && compareNumbers(nRim, MinHangingRimMm) >= 0) {
            // The part below the rim is what has to go through the opening
            val below = minus(nTop, rimWidthCm(nRim))
            if (compareNumbers(below, opening) <= 0) {
                kind = PotFitKind.HangsOnRim
                spare = minus(opening, below)
            } else {
                kind = PotFitKind.TooNarrow
                spare = "0"
            }
        } else {
            kind = PotFitKind.TooNarrow
            spare = "0"
        }

        val fits = kind != PotFitKind.TooNarrow
        val nHeight = canonicalOrNull(nursery.heightCm)
        val oHeight = canonicalOrNull(pot.heightCm)
        val taller = if (fits && nHeight != null && oHeight != null && compareNumbers(nHeight, oHeight) > 0)
            minus(nHeight, oHeight) else null
        val nBottom = canonicalOrNull(nursery.bottomCm)
        val oBottom = canonicalOrNull(pot.bottomCm)
        val bottomTighter = kind == PotFitKind.GoesIn && nBottom != null && oBottom != null &&
            compareNumbers(nBottom, minus(oBottom, rimWidthCm(canonicalOrNull(pot.rimMm) ?: "0"))) > 0

        return PotFitResult(outer, kind, spare, fits && compareNumbers(spare, TightBelowCm) < 0,
            outside, bottomTighter, taller)
    }

    /** The free outer pots with a size, ordered by how well they fit. */
    fun list(nursery: NurserySize, rows: List<LibraryRow>): List<PotFitResult> =
        rows.filter { row -> row.pot.kind == LibraryKind.Outer && row.free > 0 && row.pot.topCm != null }
            .map { row -> check(nursery, row) }
            .sortedWith { a, b ->
                var c = a.kind.ordinal.compareTo(b.kind.ordinal)
                if (c == 0 && a.kind != PotFitKind.TooNarrow) c = compareNumbers(a.spareCm, b.spareCm)
                if (c == 0 && a.kind == PotFitKind.TooNarrow)
                    c = compareNumbers(b.outer.pot.topCm ?: "0", a.outer.pot.topCm ?: "0")
                c
            }

    /** Free outer pots that can't be checked because they have no width. */
    fun countWithoutSize(rows: List<LibraryRow>): Int =
        rows.count { row -> row.pot.kind == LibraryKind.Outer && row.free > 0 && row.pot.topCm == null }
}

/** A stored measurement as a canonical decimal string, or null when it isn't filled in or can't be read. */
private fun canonicalOrNull(text: String?): String? = text?.let {
    runCatching { storedDecimal(JsonPrimitive(it)) }.getOrNull()
}

/** Compares two canonical decimal strings, signs included. */
private fun compareNumbers(a: String, b: String): Int = when {
    a.startsWith('-') && !b.startsWith('-') -> -1
    !a.startsWith('-') && b.startsWith('-') -> 1
    a.startsWith('-') -> -compareDecimal(a.drop(1), b.drop(1))
    else -> compareDecimal(a, b)
}

/** a - b, as a canonical decimal string. */
private fun minus(a: String, b: String): String {
    val magA = a.removePrefix("-")
    val magB = b.removePrefix("-")
    return when {
        a.startsWith('-') == b.startsWith('-') -> {
            val c = compareDecimal(magA, magB)
            when {
                c == 0 -> "0"
                c > 0 -> potWidthDifference(magA, magB).let { d -> if (a.startsWith('-')) "-$d" else d }
                else -> potWidthDifference(magB, magA).let { d -> if (a.startsWith('-')) d else "-$d" }
            }
        }
        !a.startsWith('-') -> addDecimal(magA, magB)
        else -> "-" + addDecimal(magA, magB)
    }
}

/** a - b for a >= b, two amounts that aren't below zero. */
internal fun potWidthDifference(a: String, b: String): String {
    val scale = maxOf(a.substringAfter('.', "").length, b.substringAfter('.', "").length)
    fun digits(n: String) = n.substringBefore('.') + n.substringAfter('.', "").padEnd(scale, '0')
    val length = maxOf(digits(a).length, digits(b).length)
    val x = digits(a).padStart(length, '0')
    val y = digits(b).padStart(length, '0')
    var borrow = 0
    val out = buildString {
        for (i in x.indices.reversed()) {
            val d = x[i].digitToInt() - y[i].digitToInt() - borrow
            append(if (d < 0) d + 10 else d)
            borrow = if (d < 0) 1 else 0
        }
    }.reversed()
    return canonical(if (scale == 0) out else out.dropLast(scale) + "." + out.takeLast(scale))
}

/**
 * A rim in millimetres as the centimetres its two walls take from a width, the way Pot.InsideTopCm
 * counts it: a millimetre on each side subtracts one fifth of a centimetre.
 */
internal fun rimWidthCm(value: String): String {
    if (value.startsWith('-')) return "-" + rimWidthCm(value.drop(1))
    val pieces = value.split('.')
    val fracSize = pieces.getOrNull(1).orEmpty().length + 1
    var carry = 0
    val doubled = buildString {
        for (c in pieces.joinToString("").reversed()) {
            val n = 2 * c.digitToInt() + carry
            append(n % 10)
            carry = n / 10
        }
        if (carry != 0) append(carry)
    }.reversed().padStart(fracSize + 1, '0')
    return requireNotNull(canonicalOrNull(doubled.dropLast(fracSize) + "." + doubled.takeLast(fracSize)))
}

/** A computed decimal as a canonical string: no leading or trailing zeros, and no negative zero. */
private fun canonical(text: String): String {
    val negative = text.startsWith('-')
    val unsigned = text.removePrefix("-")
    val whole = unsigned.substringBefore('.').trimStart('0').ifEmpty { "0" }
    val fraction = unsigned.substringAfter('.', "").trimEnd('0')
    val plain = if (fraction.isEmpty()) whole else "$whole.$fraction"
    return if (negative && plain != "0") "-$plain" else plain
}
