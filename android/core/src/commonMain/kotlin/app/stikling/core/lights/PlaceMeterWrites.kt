package app.stikling.core.lights

import app.stikling.core.storage.isWebField
import app.stikling.core.measurements.*
import app.stikling.core.plantform.formText
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

private val integerSyntax = Regex("""[+-]?[0-9]+""")

internal fun intValue(o: JsonObject, key: String): Int? =
    o.webField(key)?.takeUnless { it == JsonNull }?.let {
        val token = requireNotNull(it as? JsonPrimitive)
        require(integerSyntax.matches(token.content)) { "Invalid integer: $key." }
        requireNotNull(token.content.toIntOrNull()) { "Invalid integer: $key." }
    }

// Keep the stored scale when possible. For an overprecise input the web converter rounds
// its coefficient to nearest-even, then the service may round the temperature a second time.
internal fun webAmount(token: JsonPrimitive): MeasurementAmount {
    try {
        return MeasurementAmount.readStored(token)
    } catch (_: IllegalArgumentException) {
        val canonical = requireNotNull(storedDecimal(token))
        val mantissa = token.content.substringBefore('e').substringBefore('E')
        val power = token.content.drop(mantissa.length).drop(1).ifEmpty { "0" }.toIntOrNull()
        require(power != null)
        var scale = (mantissa.substringAfter('.', "").length.toLong() - power).coerceIn(0L,28L).toInt()
        val unsigned = canonical.removePrefix("-")
        val whole = unsigned.substringBefore('.')
        val fraction = unsigned.substringAfter('.', "")
        fun fits(scale: Int): Boolean {
            val coefficient = (whole + fraction.padEnd(scale, '0')).trimStart('0')
            return coefficient.length < 29 || coefficient.length == 29 && coefficient <= "79228162514264337593543950335"
        }
        while (scale > fraction.length && !fits(scale)) scale--
        val text = canonical.substringBefore('.') + if (scale == 0) "" else "." + fraction.padEnd(scale, '0')
        return MeasurementAmount.readStored(JsonPrimitive(text))
    }
}

internal fun amount(o: JsonObject, key: String): MeasurementAmount? =
    o.webField(key)?.takeUnless { it == JsonNull }?.let { webAmount(requireNotNull(it as? JsonPrimitive)) }

// The web converter accepts short hour/minute fields as well as an optional second.
private val clock = Regex("""([0-9]+):([0-9]+)(?::([0-9]+)(?:[.]([0-9]{1,7}))?)?""")
private fun clockTime(s: String): String {
    val (h,m,sec,fraction) = requireNotNull(clock.matchEntire(s)).destructured
    fun two(value: String, max: Int): String {
        val n = requireNotNull(value.ifEmpty { "0" }.toIntOrNull())
        require(n in 0..max)
        return n.toString().padStart(2, '0')
    }
    val time = two(h,23) + ":" + two(m,59) + ":" + two(sec,59)
    return if (fraction.any { it != '0' }) time + "." + fraction.padEnd(7,'0') else time
}

private fun temperature(v: MeasurementAmount): MeasurementAmount {
    val absolute = v.json.content.removePrefix("-")
    val rounded = MeasurementAmount.readStored(JsonPrimitive(absolute)).forUnit(true)
    return if (!v.negative || rounded.display == "0") rounded
        else MeasurementAmount.read(wireJson.parseToJsonElement("-" + rounded.json.content).jsonPrimitive)
}

internal fun sameValue(before: JsonElement?, after: JsonElement?): Boolean {
    if (before == after) return true
    if (before is JsonPrimitive && after is JsonPrimitive && !before.isString && !after.isString &&
        before != JsonNull && after != JsonNull)
        return MeasurementAmount.read(before).display == MeasurementAmount.read(after).display
    return false
}

// A draft contains only editable fields. Keep untouched raw spellings, quoted numbers and extension fields.
internal fun draft(old: RawRecord?, fields: JsonObject, names: Set<String>): JsonObject {
    val result = old?.data.orEmpty().toMutableMap()
    for ((name, value) in fields) {
        require(names.any { it.isWebField(name) }) { "Not an editable field: $name." }
        result.keys.filter { it.isWebField(name) }.forEach { result.remove(it) }
        result[name] = value
    }
    return JsonObject(result)
}

internal fun storeForm(kind: String, key: String, old: RawRecord?, before: JsonObject?, after: JsonObject, c: WriteContext,
                       extra: JsonObject = JsonObject(emptyMap())): RecordWrite =
    if (old == null) makeRecord(kind, { after.forEach { (k,v) -> put(k,v) } }, key, c)
    else edit(old, buildJsonObject {
        after.forEach { (k,v) -> if (!sameValue(before?.get(k),v)) put(k,v) }
        extra.forEach { (k,v) -> put(k,v) }
    }, c)

private val meterFields = setOf("placeId","day","time","lux","temperatureC","humidityPercent","window","notes")

private fun reading(o: JsonObject, c: WriteContext, saving: Boolean): JsonObject {
    require(o.webField("placeId") != JsonNull && o.webField("day") != JsonNull)
    val place = o.idAt("placeId") ?: EMPTY
    val day = o.text("day")?.let {
        require(it.matches(Regex("""\d{4}-\d{2}-\d{2}""")))
        LocalDate.parse(it).also { x -> require(x.year in 1..9999) }
    } ?: LocalDate(1,1,1)
    val raw = amount(o,"temperatureC")
    val temp = if (saving && raw != null) temperature(raw) else raw
    val lux = intValue(o,"lux")
    val humidity = intValue(o,"humidityPercent")
    if (saving) {
        require(place != EMPTY && day <= c.now.toLocalDateTime(c.zone).date)
        require(temp != null || lux != null || humidity != null)
        require((lux == null || lux in 0..200000) && (humidity == null || humidity in 0..100))
        if (temp != null) {
            val max = if (temp.negative) 50 else 60
            val whole = temp.whole.toIntOrNull()
            require(whole != null && (whole < max || whole == max && temp.fraction.all { it == '0' }))
        }
    }
    return buildJsonObject {
        put("placeId",place); put("day",day.toString()); put("time",JsonPrimitive(o.text("time")?.let(::clockTime)))
        put("lux",JsonPrimitive(lux)); put("temperatureC",temp?.json ?: JsonNull); put("humidityPercent",JsonPrimitive(humidity))
        for (k in listOf("window","notes")) {
            val s = o.text(k)
            put(k,JsonPrimitive(if(saving) formText(s) else s))
        }
    }
}

/** Writes spot and room readings. Lux and humidity are whole, temperatures are stored in degrees Celsius. */
class PlaceMeterWrites(private val context: WriteContext, private val role: CollectionRole) {
    fun save(key: String, fields: JsonObject, readings: List<RawRecord>): List<RecordWrite> {
        val c = context
        authorize(c,role,"placeReadings")
        val id = id(key)
        val old = readings.scoped(c,"placeReadings").find { it.key.id == id }
        // Writing onto a reading that was deleted elsewhere would look saved and stay deleted.
        require(old == null || old.live(c))
        val before = old?.let { reading(it.data,c,false) }
        val after = reading(draft(old,fields,meterFields),c,true)
        return listOf(storeForm("placeReadings",id,old,before,after,c))
    }

    fun delete(key: String, readings: List<RawRecord>): List<RecordWrite> {
        val c = context
        authorize(c,role,"placeReadings")
        val id = id(key)
        val row = readings.scoped(c,"placeReadings").find { it.key.id == id } ?: return emptyList()
        reading(row.data,c,false)
        return if (row.live(c)) listOf(remove(row,c)) else emptyList()
    }
}
