package app.stikling.core.pots

import app.stikling.core.stock.storedDecimal
import kotlinx.serialization.json.JsonPrimitive

/** One validation message and the box it belongs to. */
data class PotFormIssue(val field: String, val key: String)

/**
 * The pot form while it is open. [opened] is the value the form started with, [values] follows
 * every readable number, and [typed] keeps the text in each number box exactly as it was entered.
 */
data class PotFormDraft(
    val id: String,
    val isNew: Boolean,
    val opened: LibraryPot,
    val values: LibraryPot,
    val typed: Map<String, String> = emptyMap(),
) {
    val kind get() = values.kind
    val name get() = values.name
    val material get() = values.material
    val colour get() = values.colour
    val topCm get() = values.topCm
    val bottomCm get() = values.bottomCm
    val heightCm get() = values.heightCm
    val rimMm get() = values.rimMm
    val owned get() = values.owned
    val watering get() = values.watering
    val notes get() = values.notes
    val isContainer get() = values.isContainer
    val hasDetails get() = values.hasDetails

    fun shown(field: String, inches: Boolean): String = typed[field] ?: storedShown(values, field, inches)

    /** Keeps the text, and changes the stored value only when the text can be read. */
    fun number(field: String, text: String, inches: Boolean): PotFormDraft {
        require(field in numberFields)
        val original = storedShown(opened, field, inches)
        if (text.trim().replace(',', '.') == original.trim().replace(',', '.')) {
            return copy(values = values.withNumber(field, opened.number(field)), typed = typed - field)
        }
        val read = if (field == "owned") countInput(text) else lengthInput(text, inches, field == "rimMm")
        val next = when {
            read.invalid -> values
            field == "owned" -> if (read.stored == null) values else values.copy(owned = read.stored.toInt())
            else -> values.withNumber(field, read.stored)
        }
        return copy(values = next, typed = typed + (field to text))
    }

    fun isWrong(field: String, inches: Boolean): Boolean {
        val text = typed[field] ?: return false
        if (text.trim().isEmpty()) return false
        return if (field == "owned") countInput(text).invalid
        else lengthInput(text, inches, field == "rimMm").invalid
    }

    /** The messages in web order, with the box each one belongs to. */
    fun errors(inches: Boolean): List<PotFormIssue> {
        val wrong = numberFields.filter { isWrong(it, inches) }
        val result = mutableListOf<PotFormIssue>()
        for (field in wrong) result.add(PotFormIssue(field, "NotANumber"))
        if (typed["owned"]?.trim()?.isEmpty() == true) result.add(PotFormIssue("owned", "PotNeedsOne"))
        for (key in PotsLibraryForm.errors(values)) {
            if (key == "PotMeasurement") {
                for (field in listOf("topCm", "bottomCm", "heightCm", "rimMm")) {
                    if (field !in wrong && values.number(field)?.let(::positive)?.not() == true)
                        result.add(PotFormIssue(field, key))
                }
            } else {
                val field = when (key) {
                    "PotNeedsNameContainer" -> "name"
                    "PotNeedsOne" -> "owned"
                    "PotBottomWider" -> "bottomCm"
                    "PotRimTooWide" -> "rimMm"
                    else -> "topCm"
                }
                if (field !in wrong) result.add(PotFormIssue(field, key))
            }
        }
        return result.distinct()
    }

    fun update(change: (LibraryPot) -> LibraryPot) = copy(values = change(values))

    fun pickKind(picked: LibraryKind, editing: Boolean, materialPicked: Boolean): PotFormDraft {
        val next = values.pickKind(picked, editing, materialPicked)
        return copy(values = next, typed = if (next.isContainer) typed - "rimMm" else typed)
    }

    fun pickMaterial(picked: LibraryMaterial) = copy(values = values.pickMaterial(picked))
    fun toggleColour(picked: LibraryColour) = copy(values = values.toggleColour(picked))
    fun pickWatering(picked: LibraryWatering) = copy(values = values.pickWatering(picked))
    fun selfWatering(enabled: Boolean) = copy(values = values.selfWatering(enabled))
    fun insideWidthCm() = values.insideWidthCm()

    /**
     * The same form on top of [newest], a record changed on another device since the form opened.
     * What was changed here stays, and every other field shows the newest value. A number typed
     * another way without changing it, like 10.0 for 10, gives way to the newest one too.
     */
    fun onto(newest: LibraryPot): PotFormDraft {
        fun <T> pick(field: (LibraryPot) -> T): T =
            if (field(values) != field(opened)) field(values) else field(newest)
        // A choice and the unknown value behind it belong together
        val kind = pick { it.kind to it.unknownOptions["group"] }
        val material = pick { it.material to it.unknownOptions["material"] }
        val colour = pick { it.colour to it.unknownOptions["colour"] }
        val watering = pick { it.watering to it.unknownOptions["selfWatering"] }
        val unknown = mapOf("group" to kind.second, "material" to material.second,
            "colour" to colour.second, "selfWatering" to watering.second)
        val stillTyped = typed.filterKeys { values.number(it) != opened.number(it) }
        return copy(opened = newest, typed = stillTyped, values = LibraryPot(
            kind = kind.first, name = pick { it.name }, material = material.first, colour = colour.first,
            topCm = pick { it.topCm }, bottomCm = pick { it.bottomCm }, heightCm = pick { it.heightCm },
            rimMm = pick { it.rimMm }, owned = pick { it.owned }, watering = watering.first,
            notes = pick { it.notes },
            unknownOptions = buildMap { unknown.forEach { (key, value) -> if (value != null) put(key, value) } },
        ))
    }

    /**
     * The next size is a new form and a new id, with the measurements cleared as on the web. All
     * that was typed has been saved by now, so none of it counts as unsaved.
     */
    fun anotherSize(newId: String): PotFormDraft {
        val next = values.anotherSize()
        return PotFormDraft(newId, true, next, next)
    }

    companion object {
        fun new(id: String, pot: LibraryPot) = PotFormDraft(id, true, pot, pot)
        fun edit(id: String, pot: LibraryPot) = PotFormDraft(id, false, pot, pot)

        private val numberFields = setOf("topCm", "bottomCm", "heightCm", "rimMm", "owned")
    }
}

private data class PotNumber(val stored: String?, val invalid: Boolean)

private fun LibraryPot.number(field: String): String? = when (field) {
    "topCm" -> topCm
    "bottomCm" -> bottomCm
    "heightCm" -> heightCm
    "rimMm" -> rimMm
    "owned" -> owned.toString()
    else -> null
}

private fun LibraryPot.withNumber(field: String, value: String?): LibraryPot = when (field) {
    "topCm" -> copy(topCm = value)
    "bottomCm" -> copy(bottomCm = value)
    "heightCm" -> copy(heightCm = value)
    "rimMm" -> copy(rimMm = value)
    "owned" -> copy(owned = value?.toInt() ?: owned)
    else -> this
}

private fun storedShown(pot: LibraryPot, field: String, inches: Boolean): String = when (field) {
    "topCm" -> potLengthToInput(pot.topCm, inches)
    "bottomCm" -> potLengthToInput(pot.bottomCm, inches)
    "heightCm" -> potLengthToInput(pot.heightCm, inches)
    "rimMm" -> potLengthToInput(pot.rimMm, inches, millimetres = true)
    "owned" -> pot.owned.toString()
    else -> ""
}

private fun positive(value: String) = !value.startsWith('-') && value != "0"

private fun lengthInput(typed: String, inches: Boolean, millimetres: Boolean): PotNumber {
    val text = typed.trim()
    if (text.isEmpty()) return PotNumber(null, false)
    val plain = canonical(text.replace(',', '.')) ?: return PotNumber(null, true)
    val converted = if (inches) multiply(plain, if (millimetres) "25.4" else "2.54") else plain
    return if (converted == null) PotNumber(null, true) else PotNumber(converted, false)
}

private fun countInput(typed: String): PotNumber {
    val text = typed.trim()
    if (text.isEmpty()) return PotNumber(null, false)
    if (!Regex("[+-]?[0-9]+").matches(text)) return PotNumber(null, true)
    val value = text.toIntOrNull() ?: return PotNumber(null, true)
    return PotNumber(value.toString(), false)
}

/** The stored centimetres or millimetres for text typed in the chosen unit, without display rounding. */
fun potLengthFromInput(typed: String, inches: Boolean, millimetres: Boolean = false): String? =
    lengthInput(typed, inches, millimetres).stored

/** The invariant text for a stored length in an input box. Inch input is rounded as on the web. */
fun potLengthToInput(value: String?, inches: Boolean, millimetres: Boolean = false): String {
    if (value == null) return ""
    val plain = canonical(value) ?: return value
    return if (inches) divideRounded(plain, if (millimetres) 1 else 2, 2) ?: value else plain
}

private fun canonical(text: String): String? = try {
    storedDecimal(JsonPrimitive(text))
} catch (_: IllegalArgumentException) {
    null
}

private data class DecimalParts(val negative: Boolean, val digits: String, val scale: Int)

private fun parts(text: String): DecimalParts? {
    val plain = canonical(text) ?: return null
    val match = Regex("(-?)([0-9]+)(?:\\.([0-9]+))?").matchEntire(plain) ?: return null
    val fraction = match.groupValues[3]
    val digits = (match.groupValues[2] + fraction).trimStart('0').ifEmpty { "0" }
    return DecimalParts(match.groupValues[1] == "-", digits, if (digits == "0") 0 else fraction.length)
}

private fun format(parts: DecimalParts): String {
    if (parts.digits == "0") return "0"
    val padded = parts.digits.padStart(parts.scale + 1, '0')
    val plain = if (parts.scale == 0) padded
    else padded.dropLast(parts.scale) + "." + padded.takeLast(parts.scale)
    return (if (parts.negative) "-" else "") + plain
}

private fun multiply(left: String, right: String): String? {
    val a = parts(left) ?: return null
    val b = parts(right) ?: return null
    return canonical(format(DecimalParts(a.negative xor b.negative, multiplyDigits(a.digits, b.digits), a.scale + b.scale)))
}

private fun multiplyDigits(left: String, right: String): String {
    if (left == "0" || right == "0") return "0"
    val result = IntArray(left.length + right.length)
    for (i in left.indices.reversed()) {
        for (j in right.indices.reversed()) {
            val at = i + j + 1
            val product = (left[i].digitToInt() * right[j].digitToInt()) + result[at]
            result[at] = product % 10
            result[i + j] += product / 10
        }
    }
    return result.joinToString("").trimStart('0').ifEmpty { "0" }
}

/** Divides by 2.54 when [divisorScale] is 2, or by 25.4 when it is 1, and rounds half to even. */
private fun divideRounded(value: String, divisorScale: Int, places: Int): String? {
    val decimal = parts(value) ?: return null
    if (decimal.digits == "0") return "0"
    val shift = divisorScale + places
    val quotient: String
    val comparison: Int
    if (decimal.scale <= shift) {
        val numerator = decimal.digits + "0".repeat(shift - decimal.scale)
        val (q, remainder) = divide254(numerator)
        quotient = q
        comparison = (remainder * 2).compareTo(254)
    } else {
        val drop = decimal.scale - shift
        val whole = decimal.digits.dropLast(drop).ifEmpty { "0" }
        val discarded = decimal.digits.takeLast(drop).padStart(drop, '0')
        val (q, remainder) = divide254(whole)
        quotient = q
        val twice = addDigits(multiplyDigits(remainder.toString(), "2") + "0".repeat(drop), multiplyDigits(discarded, "2"))
        comparison = compareDigits(twice, "254" + "0".repeat(drop))
    }
    val rounded = if (comparison > 0 || comparison == 0 && quotient.last().digitToInt() % 2 == 1)
        increment(quotient) else quotient
    val padded = rounded.padStart(places + 1, '0')
    val whole = padded.dropLast(places)
    val fraction = padded.takeLast(places).trimEnd('0')
    val plain = if (fraction.isEmpty()) whole else "$whole.$fraction"
    return if (decimal.negative && plain != "0") "-$plain" else plain
}

private fun divide254(digits: String): Pair<String, Int> {
    var remainder = 0
    val quotient = buildString {
        for (digit in digits) {
            val next = remainder * 10 + digit.digitToInt()
            append((next / 254).digitToChar())
            remainder = next % 254
        }
    }.trimStart('0').ifEmpty { "0" }
    return quotient to remainder
}

private fun addDigits(left: String, right: String): String {
    var i = left.length - 1
    var j = right.length - 1
    var carry = 0
    val result = StringBuilder()
    while (i >= 0 || j >= 0 || carry != 0) {
        val sum = (if (i >= 0) left[i--].digitToInt() else 0) +
            (if (j >= 0) right[j--].digitToInt() else 0) + carry
        result.append((sum % 10).digitToChar())
        carry = sum / 10
    }
    return result.reverse().toString().trimStart('0').ifEmpty { "0" }
}

private fun compareDigits(left: String, right: String): Int {
    val a = left.trimStart('0').ifEmpty { "0" }
    val b = right.trimStart('0').ifEmpty { "0" }
    return a.length.compareTo(b.length).takeIf { it != 0 } ?: a.compareTo(b)
}

private fun increment(digits: String): String {
    val result = digits.toCharArray()
    var at = result.lastIndex
    while (at >= 0 && result[at] == '9') {
        result[at] = '0'
        at--
    }
    if (at < 0) return "1" + result.concatToString()
    result[at] = (result[at].digitToInt() + 1).digitToChar()
    return result.concatToString()
}
