package app.stikling.core.measurements

import app.stikling.core.fields.FieldNames
import app.stikling.core.model.DotNetEnum
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import kotlin.time.Instant

/** One value of an entry, as stored. A length is in cm. */
data class EntryMeasure(
    val entryId: String, val kind: MeasureKind?, val ownKindId: String?, val name: String?, val length: Boolean, val value: JsonPrimitive,
) {
    val key get() = kind?.name ?: ownKindId.orEmpty()
}

/** A kind of measurement the person added. */
data class OwnKindChoice(val id: String, val name: String, val length: Boolean)

/** One box: a built-in kind or an own kind. [name] is null for a built-in kind. */
data class MeasureField(val kind: MeasureKind?, val ownKindId: String?, val name: String?, val length: Boolean) {
    val key get() = kind?.name ?: ownKindId.orEmpty()
}

@Serializable
data class TypedKind(val name: String, val length: Boolean)

/**
 * What was typed in the measurement boxes. Only boxes that were changed are in [typed], so the others follow what is
 * stored, also when another device changes it. An empty text takes a stored value away.
 */
@Serializable
data class MeasureDraft(
    /** Null is open when the entry has measurements. */
    val open: Boolean? = null,
    val typed: Map<String, String> = emptyMap(),
    /** The unit and the language the numbers were typed in. */
    val inches: Boolean = false,
    val danish: Boolean = false,
    /** The own kinds that were typed in, so their boxes stay if another device removes them. */
    val kinds: Map<String, TypedKind> = emptyMap(),
    /** What each box showed when it was first typed in. */
    val before: Map<String, String> = emptyMap(),
) {
    val hasInput get() = typed.values.any { it.isNotBlank() }
    val isChanged get() = typed.isNotEmpty()
}

enum class MeasureError { NotANumber, Negative, NotWhole, KindGone }

data class MeasureRead(val values: List<MeasureValue>, val errors: Map<String, MeasureError>)

object MeasurementForm {
    /**
     * The live values of each entry, one for each kind (the newest if a merge made two), in the web's order.
     * To show them, give [kindNames] so own kinds go by the last name they had.
     */
    fun byEntry(
        rows: List<RawRecord>, zone: TimeZone, danish: Boolean, kindNames: Map<String, String> = emptyMap(),
    ): Map<String, List<EntryMeasure>> {
        val names = FieldNames(danish)
        return rows.mapNotNull { row -> read(row)?.let { it to (row.updated(zone) ?: Instant.DISTANT_PAST) } }
            .sortedByDescending { it.second }.map { it.first }.distinctBy { it.entryId to it.key }
            .map { value -> value.ownKindId?.let(kindNames::get)?.let { value.copy(name = it) } ?: value }
            .groupBy { it.entryId }.mapValues { (_, values) ->
                values.sortedWith { a, b ->
                    (a.kind?.ordinal ?: Int.MAX_VALUE).compareTo(b.kind?.ordinal ?: Int.MAX_VALUE)
                        .takeIf { it != 0 } ?: names.compare(a.name.orEmpty(), b.name.orEmpty())
                }
            }
    }

    /** The name of every stored own kind by id, removed ones too. One stored without a name is left out. */
    fun kindNames(rows: List<RawRecord>): Map<String, String> = rows.mapNotNull { row ->
        row.data.webField("name").string?.takeIf { it.isNotBlank() }?.let { row.key.id to it }
    }.toMap()

    /** The order in which the first of two values of a kind is the one that counts. */
    fun newestFirst(rows: List<RawRecord>, zone: TimeZone) = rows.sortedByDescending { it.updated(zone) ?: Instant.DISTANT_PAST }

    fun isDeleted(row: RawRecord) = row.data.webField("deletedAt").let { it != null && it != JsonNull }

    /** The rows a correction may change. One whose value can't be read is left alone. */
    fun readable(rows: List<RawRecord>) = rows.filter { read(it) != null }

    private fun RawRecord.updated(zone: TimeZone) = timestamp(data.webField("updatedAt").string, zone)

    private fun read(row: RawRecord): EntryMeasure? = try {
        val data = row.data
        val deleted = data.webField("deletedAt").let { it != null && it != JsonNull }
        val entry = guid(data.webField("entryId").string)
        val kind = data.webField("kind").string?.let { DotNetEnum.parse(it, MeasureKind.entries) }
        val own = if (kind == null) guid(data.webField("ownKindId").string) else null
        if (deleted || entry == null || kind == null && own == null) null else {
            val value = (data.webField("value") ?: JsonPrimitive(0)) as? JsonPrimitive
            val length = kind?.let { it != MeasureKind.Leaves } ?: (data.bool("ownKindIsLength") ?: false)
            value?.let { EntryMeasure(entry, kind, own, if (own == null) null else data.webField("ownKindName").string.orEmpty(),
                length, MeasurementAmount.readStored(it).json) }
        }
    } catch (_: IllegalArgumentException) {
        null
    }

    fun ownKinds(rows: List<RawRecord>, danish: Boolean): List<OwnKindChoice> {
        val names = FieldNames(danish)
        return rows.mapNotNull { row ->
            val data = row.data
            val deleted = data.webField("deletedAt").let { it != null && it != JsonNull }
            val name = data.webField("name").string
            val length = (data.webField("isLength") as? JsonPrimitive)?.booleanOrNull == true
            if (deleted || name.isNullOrBlank()) null else OwnKindChoice(row.key.id, name, length)
        }.sortedWith { a, b -> names.compare(a.name, b.name) }
    }

    /** The built-in kinds, then the kinds of your own, then removed kinds that still have a value or something typed. */
    fun fields(own: List<OwnKindChoice>, stored: List<EntryMeasure>, draft: MeasureDraft): List<MeasureField> {
        val fields = MeasureKind.entries.map { MeasureField(it, null, null, it != MeasureKind.Leaves) } +
            own.map { MeasureField(null, it.id, it.name, it.length) } +
            stored.filter { it.ownKindId != null }.map { MeasureField(null, it.ownKindId, it.name, it.length) } +
            draft.kinds.map { (id, kind) -> MeasureField(null, id, kind.name, kind.length) }
        return fields.distinctBy { it.key }
    }

    /** What a box shows. Once something is typed, every box keeps the unit and language of that. */
    fun text(field: MeasureField, stored: List<EntryMeasure>, draft: MeasureDraft, inches: Boolean, danish: Boolean): String {
        draft.typed[field.key]?.let { return it }
        val unit = if (draft.typed.isEmpty()) inches else draft.inches
        val language = if (draft.typed.isEmpty()) danish else draft.danish
        return stored.find { it.key == field.key }?.let { shown(field.length, it.value, unit, language) }.orEmpty()
    }

    /** The draft after [text] was typed in a box. Typing what the box showed at first leaves the value as it is. */
    fun type(field: MeasureField, text: String, stored: List<EntryMeasure>, draft: MeasureDraft, inches: Boolean, danish: Boolean): MeasureDraft {
        // The boxes typed in earlier keep the unit they were typed in
        val unit = if (draft.typed.isEmpty()) inches else draft.inches
        val language = if (draft.typed.isEmpty()) danish else draft.danish
        val before = draft.before[field.key]
            ?: stored.find { it.key == field.key }?.let { shown(field.length, it.value, unit, language) }.orEmpty()
        val typed = if (text == before) draft.typed - field.key else draft.typed + (field.key to text)
        val shownFirst = if (field.key in typed) draft.before + (field.key to before) else draft.before - field.key
        val id = field.ownKindId
        val kinds = if (id == null) draft.kinds else if (field.key in typed && text.isNotBlank())
            draft.kinds + (id to TypedKind(field.name.orEmpty(), field.length)) else draft.kinds - id
        return draft.copy(typed = typed, inches = typed.isNotEmpty() && unit, danish = typed.isNotEmpty() && language,
            kinds = kinds, before = shownFirst)
    }

    /**
     * The values the entry holds after saving: what was typed, and for the other boxes what is stored now. A box that
     * can't be read is in [MeasureRead.errors].
     */
    fun read(own: List<OwnKindChoice>, stored: List<EntryMeasure>, draft: MeasureDraft): MeasureRead {
        val values = mutableListOf<MeasureValue>()
        val errors = linkedMapOf<String, MeasureError>()
        for (field in fields(own, stored, draft)) {
            val before = stored.find { it.key == field.key }
            val typed = draft.typed[field.key]
            if (typed == null) {
                if (before != null) values += MeasureValue(field.kind, field.ownKindId, before.value)
                continue
            }
            if (typed.isBlank()) continue
            val number = number(typed)
            if (number == null) {
                errors[field.key] = MeasureError.NotANumber
                continue
            }
            var amount = MeasurementAmount.readStored(JsonPrimitive(number))
            if (field.length && draft.inches) amount = centimetres(amount)
            val checked = try {
                amount.forUnit(field.length)
            } catch (_: IllegalArgumentException) {
                errors[field.key] = if (amount.negative) MeasureError.Negative else MeasureError.NotWhole
                continue
            }
            if (field.ownKindId != null && before == null && own.none { it.id == field.ownKindId }) {
                errors[field.key] = MeasureError.KindGone
                continue
            }
            values += MeasureValue(field.kind, field.ownKindId, checked.json)
        }
        return MeasureRead(values, errors)
    }

    // A box takes no thousands, unlike a price: one comma or point is the decimal sign in both languages
    private fun number(typed: String): String? =
        if (typed.count { it == ',' || it == '.' } > 1) null else PlantFormUnits(danish = false).inOwnMarks(typed.replace(',', '.'))

    /** A length in the box of its unit, or a count, with the language's decimal sign. */
    fun shown(length: Boolean, value: JsonPrimitive, inches: Boolean, danish: Boolean): String {
        val amount = MeasurementAmount.readStored(value)
        val text = when {
            !length || amount.negative -> amount.display
            inches -> inInches(amount)
            else -> amount.forUnit(true).display
        }
        return if (danish) text.replace('.', ',') else text
    }

    // MeasureText.ToInput: two decimals with halves to even, then one with halves away from zero
    private fun inInches(cm: MeasurementAmount): String {
        val fraction = cm.fraction.trimEnd('0')
        val digits = (cm.whole + fraction).trimStart('0').ifEmpty { "0" }
        if (digits.length > 14 || fraction.length > 10) return cm.display
        var scale = 254L
        repeat(fraction.length) { scale *= 10 }
        val numerator = digits.toLong() * 10_000
        var hundredths = numerator / scale
        val twice = numerator % scale * 2
        if (twice > scale || twice == scale && hundredths % 2 == 1L) hundredths++
        val tenths = (hundredths + 5) / 10
        return (tenths / 10).toString() + if (tenths % 10 == 0L) "" else ".${tenths % 10}"
    }

    // Exactly 2.54 times, with no binary floating point
    private fun centimetres(inches: MeasurementAmount): MeasurementAmount {
        var carry = 0
        var product = ""
        for (digit in (inches.whole + inches.fraction).reversed()) {
            val at = digit.digitToInt() * 254 + carry
            product = "${at % 10}$product"
            carry = at / 10
        }
        val decimals = inches.fraction.length + 2
        product = ((if (carry > 0) carry.toString() else "") + product).padStart(decimals + 1, '0')
        val whole = product.dropLast(decimals).trimStart('0').ifEmpty { "0" }
        val sign = if (inches.negative) "-" else ""
        return MeasurementAmount.readStored(JsonPrimitive("$sign$whole.${product.takeLast(decimals)}"))
    }
}
