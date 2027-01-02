package app.stikling.core.today

import app.stikling.core.care.CareKind
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import kotlinx.datetime.*
import kotlinx.serialization.json.*

/** HistoryText.CareLine stores eight arguments and an English fallback for older readers. */
internal fun careHistory(
    context: WriteContext, plant: String, entry: PlantCareEntry, own: JsonObject?,
): RecordWrite.New? {
    if (entry.kind !in listOf(CareKind.Repotted, CareKind.Pruned, CareKind.Flushed) &&
        own?.webField("onHistory") != JsonPrimitive(true)) return null

    val ownName = cleanCareText(own?.webField("name").string) ?: entry.ownKindId?.let { cleanCareText(entry.ownKindName) }
    val feed = cleanCareText(entry.feedName)
    val products = products(entry)
    val notes = cleanCareText(entry.notes)
    val text = buildString {
        append(ownName ?: entry.kind.name)
        if (feed != null) append(" with $feed")
        entry.waterLitres?.let { append(" (${water(it)})") }
        if (products != null) append(": $products")
        if (notes != null) append(if (products == null) ": $notes" else " · $notes")
        entry.ec?.let { append(" · EC ${rounded(it, reading = true)}") }
        entry.ph?.let { append(" · pH ${rounded(it, reading = true)}") }
    }
    val line = careLine(entry, ownName)

    val at = if (entry.occurredOn == context.now.toLocalDateTime(context.zone).date) context.now
        else entry.occurredOn.atTime(12, 0).toInstant(context.zone, TransitionHandler.USE_OFFSET_BEFORE)
    val stamp = PlantLogMoment(context.now).wire()
    val fields = buildJsonObject {
        put("createdBy", JsonPrimitive(guid(context.createdBy)))
        put("subjectType", "Plant")
        put("subjectId", plant)
        put("occurredAt", PlantLogMoment(at, context.zone.offsetAt(at)).wire())
        put("kind", "Change")
        put("text", text)
        put("lines", JsonArray(listOf(line)))
        for (key in listOf("event", "failReason", "count", "price")) put(key, JsonNull)
        put("photoIds", JsonArray(emptyList()))
        for (key in listOf("relatedType", "relatedId", "pestCaseId", "pestTreatmentId", "comesBackOn", "cameBackDoneOn", "mentions"))
            put(key, JsonNull)
        put("edits", JsonArray(emptyList()))
        put("id", requireNotNull(guid(context.newId())))
        put("createdAt", stamp)
        put("updatedAt", stamp)
        put("deletedAt", JsonNull)
    }
    return RecordWrite.New(RawRecord.read(context.space, "timeline", fields.toString()))
}

/** The history line of a care entry, under [ownName] when it is one of the person's own kinds. The meter's number is not in it. */
internal fun careLine(entry: PlantCareEntry, ownName: String?) = buildJsonObject {
    put("key", "Care")
    put("args", JsonArray(listOf(
        if (ownName == null) arg(enumName = "CareKind.${entry.kind.name}") else arg(ownName),
        arg(), arg(cleanCareText(entry.feedName)), arg(number = entry.waterLitres), arg(products(entry)),
        arg(cleanCareText(entry.notes)), arg(number = entry.ec), arg(number = entry.ph),
    )))
}

private fun products(entry: PlantCareEntry) =
    entry.products.takeIf { it.isNotEmpty() }?.joinToString(" + ", transform = ::describeDose)

private fun arg(text: String? = null, enumName: String? = null, number: String? = null) = buildJsonObject {
    put("text", JsonPrimitive(text))
    put("enum", JsonPrimitive(enumName))
    put("enums", JsonNull)
    put("number", number.number())
    put("day", JsonNull)
}

private fun describeDose(dose: JsonObject): String {
    val name = requireNotNull(cleanCareText(dose["name"].string))
    val amount = dose.decimal("amount") ?: return name
    val per = dose.decimal("per") ?: "1"
    val waterUnit = if (dose["perUnit"].string == "Millilitres") "ml" else "L"
    val unit = when (dose["unit"].string) {
        "Grams" -> "g"
        "Drops" -> if (amount.isOne()) "drop" else "drops"
        else -> "ml"
    }
    val start = "$name, ${rounded(amount)}"
    if (per.isOne() && waterUnit == "L") return "$start $unit/L"
    return "$start $unit per ${rounded(per)} $waterUnit"
}

private fun String.isOne() = substringBefore('.') == "1" && substringAfter('.', "").all { it == '0' }

private fun water(litres: String): String {
    if (litres.substringBefore('.') != "0") return "${rounded(litres)} L"
    val digits = litres.substringAfter('.', "").padEnd(3, '0')
    val ml = digits.take(3).toInt().toString() + "." + digits.drop(3)
    return "${rounded(ml)} ml"
}

// The saved decimal formats are 0.## for doses and 0.0# for meter values. Round ties up.
private fun rounded(value: String, reading: Boolean = false): String {
    val fraction = value.substringAfter('.', "").padEnd(3, '0')
    var digits = value.substringBefore('.') + fraction.take(2)
    if (fraction[2] >= '5') {
        val last = digits.indexOfLast { it != '9' }
        digits = if (last == -1) "1" + "0".repeat(digits.length)
            else digits.take(last) + (digits[last] + 1) + "0".repeat(digits.length - last - 1)
    }
    val tail = digits.takeLast(2).trimEnd('0').ifEmpty { if (reading) "0" else "" }
    return digits.dropLast(2) + if (tail.isEmpty()) "" else ".$tail"
}
