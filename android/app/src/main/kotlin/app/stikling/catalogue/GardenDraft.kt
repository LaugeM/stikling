package app.stikling.catalogue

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
internal fun tidyFields(data: JsonObject):JsonObject = JsonObject(data.mapValues { (k,v) ->
    when {
        k in listOf("amount","defaultDose","per","keepsMonths","daysBeforeEating") && v is JsonPrimitive && v.isString ->
            numeric(v.content,integer=k=="keepsMonths"||k=="daysBeforeEating")
        k in listOf("products","ingredients") && v is JsonArray ->
            JsonArray(v.map { tidyFields(it.jsonObject) })
        else -> v
    }
})


internal fun volumeForm()=buildJsonObject { put("volume","");put("day",dayNow().toString());put("unit","Litres") }

internal fun volume(draft:JsonObject)=runCatching {
    SoilMixPageRules.litres(draft.txt("volume").replace(',','.'),draft.txt("unit")=="Millilitres")
}.getOrNull()?.takeIf { it.toBigDecimalOrNull()?.signum()==1 }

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
