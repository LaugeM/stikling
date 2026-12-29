package app.stikling.catalogue

import app.stikling.core.feeds.FeedCatalogue
import app.stikling.core.feeds.SoilMixPageRules
import java.math.BigDecimal
import java.util.UUID
import java.util.Locale
import java.time.format.DateTimeFormatter
import app.stikling.core.settings.DateStyle
import kotlin.time.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

internal val emptyForm = JsonObject(emptyMap())
internal fun dayNow() = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date

internal fun formFor(op: String, src: JsonObject = emptyForm, draft: JsonObject = emptyForm) = buildJsonObject {
    put("op",op);put("request",UUID.randomUUID().toString());put("source",src);put("start",draft);put("draft",draft)
}

/** Reject a half-typed or out-of-range field instead of substituting zero; retain the text in the editor. */
internal fun numeric(input:String,integer:Boolean=false): JsonElement {
    val s=input.trim().replace(',','.')
    if(s.isEmpty()) return JsonNull
    if(integer) return JsonPrimitive(requireNotNull(s.toIntOrNull()))
    require(s.matches(Regex("[+-]?(?:[0-9]+(?:[.][0-9]*)?|[.][0-9]+)")) && s.length<=64)
    return Json.parseToJsonElement(BigDecimal(s).toPlainString())
}

/** Only parse inputs shown by this editor. For example, "per" on a soil ingredient is
 * extension data, not a dose field: its value and JSON type must survive a copy. */
internal fun tidyFields(page: FeedCatalogue, data: JsonObject): JsonObject = when (page) {
    FeedCatalogue.SoilMix -> data.editRows("ingredients") { it.typed("amount") }
    FeedCatalogue.Product -> data.typed("defaultDose").typed("per")
    FeedCatalogue.Feed -> data.typed("keepsMonths",integer=true).editRows("products") { it.typed("amount").typed("per") }
    FeedCatalogue.TreatmentRecipe -> data.typed("keepsMonths",integer=true).typed("daysBeforeEating",integer=true)
        .editRows("ingredients") { it.typed("amount").typed("per") }
    FeedCatalogue.TreatmentPlan -> error("Not a catalogue form")
}

private fun JsonObject.typed(key: String, integer: Boolean = false): JsonObject {
    val raw = this[key] as? JsonPrimitive ?: return this
    return if (raw.isString) with(key,numeric(raw.content,integer)) else this
}

private fun JsonObject.editRows(key: String, tidy: (JsonObject) -> JsonObject): JsonObject {
    val rows = this[key] as? JsonArray ?: return this
    return with(key,JsonArray(rows.map { if (it is JsonObject) tidy(it) else it }))
}

/** A stored number is shown in the editor's language. Never rewrite a partially typed string. */
internal fun JsonObject.numberField(key: String, language: String): String {
    val value = value(key) as? JsonPrimitive ?: return ""
    val text = value.contentOrNull.orEmpty()
    return if (!value.isString && language.substringBefore('-') == "da") text.replace('.', ',') else text
}

internal fun volumeForm()=buildJsonObject { put("volume","");put("day",dayNow().toString());put("unit","Litres") }

internal fun volume(draft:JsonObject)=runCatching {
    SoilMixPageRules.litres(draft.txt("volume").replace(',','.'),draft.txt("unit")=="Millilitres")
}.getOrNull()?.takeIf { it.toBigDecimalOrNull()?.signum()==1 }

/** Doses.Symbol has two distinct fallback units. Never relabel an unknown water unit
 * as millilitres: the shared calculation interprets only Millilitres as a 1:1000 dilution. */
internal fun displayWaterUnit(raw: String) = if (raw == "Millilitres") raw else "Litres"
internal fun displayDoseUnit(raw: String) = if (raw == "Grams" || raw == "Drops") raw else "Millilitres"
internal fun measuredNumber(value: String): String =
    value.toBigDecimal().setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

/** Row origins live only in the saveable edit envelope, never in the wire record. */
internal fun ingredientOrigins(draft: JsonObject, source: JsonObject): List<Int?>? {
    val rows = draft.rows("ingredients")
    val saved = draft["_origins"] as? JsonArray ?: return null
    if (saved.size != rows.size) return null
    val known = source.rows("ingredients").indices
    val positions = saved.map { element ->
        if (element == JsonNull) null
        else (element as? JsonPrimitive)?.intOrNull?.takeIf { it in known } ?: return null
    }
    val used = positions.filterNotNull()
    // Absence/invalidity is a legacy draft, not an array of intentionally new ingredients.
    return positions.takeIf { used.size == used.distinct().size }
}

/** More editing of a restored legacy form must not manufacture origins that were never saved. */
internal fun withIngredientRows(draft: JsonObject, source: JsonObject, rows: List<JsonObject>,
                                oldPositions: List<Int?>): JsonObject {
    val next = draft.with("ingredients", JsonArray(rows))
    val origins = ingredientOrigins(draft, source) ?: return JsonObject(next - "_origins")
    return next.with("_origins", JsonArray(oldPositions.map { pos -> JsonPrimitive(pos?.let(origins::getOrNull)) }))
}

internal fun stockLine(id:String,name:String,what:String,amount:String?,unit:String?)=buildJsonObject {
    put("id",id);put("name",name);put("what",what);put("amount",amount.orEmpty());put("unit",unit.orEmpty());put("selected",true)
}
internal fun stockOffer(kind: String, record: JsonObject, lines: List<JsonObject>): JsonObject? {
    if (lines.isEmpty()) return null
    return formFor("stock",buildJsonObject {
        put("id",record.txt("id")); put("kind",kind); put("day",record.txt("mixedOn")); put("mixing",record)
    },buildJsonObject { put("lines",JsonArray(lines)) })
}


/** Labels.Date: match the web's selected date order, using ISO only for YearFirst.
 * English uses invariant short months rather than en-GB's longer September abbreviation. */
internal fun dayText(value: String, language: String, style: DateStyle): String = runCatching {
    val day=java.time.LocalDate.parse(value)
    val danish=language.substringBefore('-').equals("da",true)
    val pattern=when(style) {
        DateStyle.DayFirst -> if(danish) "d. MMM yyyy" else "d MMM yyyy"
        DateStyle.MonthFirst -> "MMM d, yyyy"
        DateStyle.YearFirst -> "yyyy-MM-dd"
    }
    day.format(DateTimeFormatter.ofPattern(pattern,if(danish) Locale.forLanguageTag("da-DK") else Locale.ROOT))
}.getOrDefault(value)
