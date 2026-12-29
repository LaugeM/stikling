package app.stikling.core.feeds

import app.stikling.core.storage.isWebField
import app.stikling.core.storage.webField
import app.stikling.core.measurements.*
import app.stikling.core.stock.compareDecimal
import app.stikling.core.stock.storedDecimal
import app.stikling.core.model.DotNetText
import app.stikling.core.plantform.formText
import app.stikling.core.sync.wireJson
import app.stikling.core.storage.RawRecord
import kotlinx.datetime.TimeZone
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

internal val meta = setOf("id", "createdAt", "updatedAt", "deletedAt")
internal fun JsonObject.except(names: Set<String>) = filterKeys { name -> names.none { it.isWebField(name) } }
internal fun String?.j(): JsonElement = this?.let(::JsonPrimitive) ?: JsonNull

private val doseUnits = listOf("Millilitres","Grams","Drops")
private val waterUnits = listOf("Litres","Millilitres")
private val productKinds = listOf("Fertiliser","Stimulant","Silica","CalMag","Ph","Other")
private val nutrients = listOf("Nitrogen","Phosphorus","Potassium","Calcium","Magnesium","Sulphur","Silicon","Iron","Manganese","Zinc","Boron","Copper","Molybdenum")

/**
 * Convert the ordered nutrient text boxes just before saving, as the product page does.
 * A nutrient that was stored before keeps the fields this version doesn't know.
 */
internal fun nutrientRows(fields: List<Pair<String,String>>, stored: JsonObject? = null): JsonArray = JsonArray(fields.mapNotNull { (nutrient, input) ->
    require(nutrient in nutrients)
    val token = DotNetText.trim(input).replace(',', '.')
    if (token.isEmpty()) return@mapNotNull null
    // NumberStyles.Number accepts a single leading or trailing sign, but not scientific notation.
    val suffix = token.last().takeIf { it == '+' || it == '-' }
    val decimal = if (suffix == null) token else {
        val unsigned = token.dropLast(1).trimEnd { it == ' ' || it in '\t'..'\r' }
        require(unsigned.isNotEmpty() && unsigned.first() !in "+-")
        suffix + unsigned
    }
    require(Regex("""[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)""").matches(decimal))
    val known = buildJsonObject { put("nutrient",nutrient); put("percent",number(JsonPrimitive(decimal))) }
    val before = stored?.objects("nutrients",true)?.firstOrNull { it.enumValue("nutrient",nutrients) == JsonPrimitive(nutrient) }
    JsonObject(known + before?.except(known.keys).orEmpty())
})

private fun JsonObject.enumValue(key: String, allowed: List<String>): JsonElement {
    val value = webField(key) ?: return JsonPrimitive(allowed.first())
    val p = value as? JsonPrimitive ?: throw IllegalArgumentException(key)
    require(p != JsonNull)
    val text = DotNetText.trim(p.content)
    val index = text.toIntOrNull() ?: run {
        // JsonStringEnumConverter combines named values even for enums without Flags.
        // One trailing separator ends the list, but an empty or numeric member is not a name.
        val parts = text.removeSuffix(",").split(',')
        parts.fold(0) { bits,name ->
            val ordinal = allowed.indexOfFirst { it.equals(DotNetText.trim(name),ignoreCase = true) }
            require(ordinal >= 0) { "Cannot read $key." }
            bits or ordinal
        }
    }
    return allowed.getOrNull(index)?.let(::JsonPrimitive) ?: JsonPrimitive(index)
}

private fun JsonObject.integer(key: String): Int? =
    webField(key)?.takeUnless { it == JsonNull }?.let { requireNotNull((it as? JsonPrimitive)?.content?.toIntOrNull()) }

internal fun number(raw: JsonElement?, fallback: Int? = null): JsonElement {
    if (raw == null && fallback != null) return JsonPrimitive(fallback)
    val canonical = storedDecimal(raw) ?: return JsonNull
    require(raw is JsonPrimitive)
    // Keep the source scale, including quoted +01.2500. When .NET rounds the coefficient,
    // StockDecimals supplies the rounded value without a trip through binary floating point.
    return try { MeasurementAmount.readStored(raw).json } catch (_: IllegalArgumentException) {
        wireJson.parseToJsonElement(canonical)
    }
}
private fun JsonElement.dec() = storedDecimal(this)
internal fun positive(number: JsonElement) = storedDecimal(number)?.let { !it.startsWith('-') && it != "0" } == true
// A C# decimal keeps its value when only the scale changes. An unchanged field keeps its raw spelling.
internal fun sameTyped(a: JsonElement?, b: JsonElement?): Boolean = when {
    a == b -> true
    a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { sameTyped(a[it], b[it]) }
    a is JsonObject && b is JsonObject -> a.keys == b.keys && a.keys.all { sameTyped(a[it], b[it]) }
    a is JsonPrimitive && b is JsonPrimitive && !a.isString && !b.isString &&
        a != JsonNull && b != JsonNull && a.booleanOrNull == null && b.booleanOrNull == null ->
        runCatching { storedDecimal(a) == storedDecimal(b) }.getOrDefault(false)
    else -> false
}
/** StoredJson.WithoutNulls restores a missing/null list to its default and skips only null entries.
 * A non-null value of the wrong shape must still be rejected. */
internal fun JsonObject.storedObjectList(key: String): List<JsonObject> =
    webField(key)?.takeUnless { it == JsonNull }?.jsonArray?.mapNotNull {
        if (it == JsonNull) null else it.jsonObject
    }.orEmpty()

private fun JsonObject.objects(key: String, nullAsEmpty: Boolean = false): List<JsonObject> {
    val a = webField(key) ?: return emptyList()
    if (a == JsonNull && nullAsEmpty) return emptyList()
    return requireNotNull(a as? JsonArray).map { requireNotNull(it as? JsonObject) }
}
private fun String?.clean() = formText(this)

private fun dose(row: JsonObject, product: Boolean, rename: Map<String,String>, trim: Boolean): JsonObject {
    val known = buildJsonObject {
        if (product) put("productId",row.idAt("productId").j())
        val typedName = if (row.webField("name") == null) "" else row.text("name")
        val n = if (product) row.idAt("productId")?.let(rename::get) ?: typedName else if (trim) DotNetText.trim(requireNotNull(typedName)) else typedName
        put("name",n.j())
        put("amount",number(row.webField("amount")))
        put("unit",row.enumValue("unit",doseUnits))
        put("per",number(row.webField("per"),1).also { require(it != JsonNull) })
        put("perUnit",row.enumValue("perUnit",waterUnits))
    }
    return JsonObject(known + row.except(known.keys))
}
internal fun feedDoses(feed: JsonObject, rename: Map<String,String>): List<JsonObject> =
    feed.objects("products").map { dose(it,true,rename,false) }

private fun checkDoses(doses: List<JsonObject>) {
    require(doses.none { formText(it.text("name")) == null || it["amount"]!!.dec()?.startsWith('-') == true ||
        !positive(it["per"]!!) })
}
private fun day(value: String): String = LocalDate.parse(value).also { require(it.year in 1..9999 && it.toString() == value) }.toString()

/** Turn a full editor draft into the ordered wire fields. Reading an old row does not run form cleanup. */
internal fun feedForm(kind: String, row: JsonObject, rename: Map<String,String>, save: Boolean): JsonObject = buildJsonObject {
    val n = row.text("name")
    if (save) require(formText(n) != null)
    put("name", (if (save && kind != "soilMixes") n?.let(DotNetText::trim) else n).j())
    fun notes(k: String) = (if (save) row.text(k).clean() else row.text(k)).j()
    fun keeps() = row.integer("keepsMonths").also { if (save) require(it == null || it in 1..120) }
    when (kind) {
        "feeds" -> {
            put("notes",notes("notes")); put("keepsMonths",JsonPrimitive(keeps()))
            val rows = feedDoses(row, if (save) rename else emptyMap())
            if (save) { require(rows.isNotEmpty()); checkDoses(rows) }
            put("products",JsonArray(rows))
        }
        "products" -> {
            put("kind",row.enumValue("kind",productKinds))
            val amount = number(row.webField("defaultDose")); val per = number(row.webField("per"),1)
            require(per != JsonNull)
            if (save) require(amount.dec()?.startsWith('-') != true && positive(per))
            put("defaultDose",amount); put("unit",row.enumValue("unit",doseUnits)); put("per",per)
            put("perUnit",row.enumValue("perUnit",waterUnits)); put("notes",notes("notes"))
            val rows = row.objects("nutrients",true).map {
                val key = it.enumValue("nutrient",nutrients)
                val pct = number(it.webField("percent"),0)
                val v = requireNotNull(pct.dec())
                if (save) require(!v.startsWith('-') && compareDecimal(v,"100") <= 0)
                val known = buildJsonObject { put("nutrient",key); put("percent",pct) }
                JsonObject(known + it.except(known.keys))
            }
            if (save) require(rows.distinctBy { it["nutrient"] }.size == rows.size)
            put("nutrients",JsonArray(rows))
        }
        "treatmentRecipes" -> {
            val rows = row.storedObjectList("ingredients").map { dose(it,false,emptyMap(),save) }.filterNot {
                save && it.text("name").isNullOrEmpty() && it["amount"] == JsonNull
            }
            if (save) checkDoses(rows)
            put("ingredients",JsonArray(rows)); put("method",notes("method")); put("keepsMonths",JsonPrimitive(keeps()))
            put("daysBeforeEating",JsonPrimitive(row.integer("daysBeforeEating").also { if (save) require(it == null || it in 0..365) }))
        }
        "soilMixes" -> {
            put("notes",row.text("notes").j()); val u = row.enumValue("unit",listOf("None","Parts","Percent")); put("unit",u)
            val rows = row.objects("ingredients").mapNotNull { i ->
                val nm = if (i.webField("name") == null) "" else i.text("name")
                if (save && formText(nm) == null) return@mapNotNull null
                val rawAmount = number(i.webField("amount"))
                val amount = if (save && u == JsonPrimitive("None")) JsonNull else rawAmount
                if (save) require(amount.dec()?.startsWith('-') != true)
                val known = buildJsonObject { put("name",(if (save) nm?.let(DotNetText::trim) else nm).j()); put("amount",amount); put("supplyId",i.idAt("supplyId").j()) }
                JsonObject(known + i.except(known.keys))
            }
            if (save) require(rows.isNotEmpty())
            put("ingredients",JsonArray(rows)); put("retiredOn",row.text("retiredOn")?.let(::day).j())
        }
        "treatmentPlans" -> {
            put("notes",notes("notes"))
            val rows = row.storedObjectList("steps").mapIndexed { index,i ->
                val days = if (i.webField("daysAfter") == null) 0 else requireNotNull(i.integer("daysAfter")) {
                    "A supplied day offset must be an integer."
                }
                val what = i.text("what"); val recipe = i.idAt("recipeId")
                if (save) require((if (index == 0) days == 0 else days >= 1) && (formText(what) != null || recipe != null))
                val known = buildJsonObject {
                    put("id",requireNotNull(i.idAt("id")) { "A draft step needs a stable id." })
                    put("daysAfter",days); put("what",(if (save) what.clean() else what).j()); put("recipeId",recipe.j())
                    put("notes",(if (save) i.text("notes").clean() else i.text("notes")).j())
                }
                JsonObject(known + i.except(known.keys))
            }
            if (save) require(rows.isNotEmpty())
            put("steps",JsonArray(rows))
            put("repeatAfterDays",JsonPrimitive(row.integer("repeatAfterDays").also { if (save) require(it == null || it >= 1) }))
        }
        else -> throw IllegalArgumentException("Unknown catalogue.")
    }
}

/**
 * Tidy up binds the same product and mix JSON as the web repositories, even when it only displays
 * their names. Check input types, not form rules: a future enum number, an old negative amount or
 * an unknown member do not make a record unreadable. Never serialize this view back into storage.
 */
internal fun RawRecord.checkTidyCatalogue(zone: TimeZone) {
    // Includes Entity fields and, for soil mixes, every ingredient, retired date and mix unit.
    checkSoilInput(zone)
    fun checkEnum(v: JsonElement, allowed: List<String>) {
        val token = requireNotNull(v as? JsonPrimitive)
        // Kotlin's integer parser accepts other scripts' digits; the web enum reader does not.
        require(token.content.none { it.isDigit() && it !in '0'..'9' })
        JsonObject(mapOf("value" to token)).enumValue("value", allowed)
    }
    fun text(v: JsonElement) { if (v != JsonNull) require(v is JsonPrimitive && v.isString) }
    if (key.kind == "soilMixes") {
        for ((name,v) in data) if (name.isWebField("unit")) checkEnum(v,listOf("None","Parts","Percent"))
        return
    }
    require(key.kind == "products")
    // Each binding is checked, not just the final case variant: an invalid earlier value also
    // stops the web reader. Nullable arrays and nullable reference elements can be deserialized.
    for ((name,v) in data) when (DotNetText.ignoreCaseKey(name)) {
        "NAME","NOTES" -> text(v)
        "DEFAULTDOSE" -> storedDecimal(v)
        "PER" -> requireNotNull(storedDecimal(v))
        "KIND" -> checkEnum(v,productKinds)
        "UNIT" -> checkEnum(v,doseUnits)
        "PERUNIT" -> checkEnum(v,waterUnits)
        "NUTRIENTS" -> if (v != JsonNull) {
            for (entry in requireNotNull(v as? JsonArray)) {
                if (entry == JsonNull) continue
                for ((field,amount) in requireNotNull(entry as? JsonObject)) when (DotNetText.ignoreCaseKey(field)) {
                    "NUTRIENT" -> checkEnum(amount,nutrients)
                    "PERCENT" -> requireNotNull(storedDecimal(amount))
                }
            }
        }
    }
}
