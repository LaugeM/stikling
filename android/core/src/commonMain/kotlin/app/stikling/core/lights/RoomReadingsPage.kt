package app.stikling.core.lights

import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetText
import app.stikling.core.model.Place
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.plantform.formText
import app.stikling.core.settings.personalUnits
import app.stikling.core.stock.compareDecimal
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.sync.wireJson
import app.stikling.core.today.Places
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.*
import kotlinx.serialization.json.*
import kotlin.time.Instant

data class RoomMeterRow(
    val id: String, val placeId: String, val day: LocalDate, val time: LocalTime?,
    val created: Instant, val values: RoomReadingValues, val window: String?, val notes: String?,
) {
    val lightGuess get() = values.lux?.let(::roomLightGuess)
    val detailWindow get() = formText(window)
    val shownNotes get() = notes?.takeIf { formText(it) != null }
}

data class RoomMeterForm(
    val day: LocalDate, val time: String? = null, val light: String? = null,
    val temperature: String? = null, val humidity: String? = null, val window: String? = null, val notes: String? = null,
)

// The private clockTime in PlaceMeterWrites follows the JSON converter, which allows leading
// zeroes but not surrounding spaces. Keep the loader's parsing consistent with that wire format.
private val clockPattern = Regex("""([0-9]+):([0-9]+)(?::([0-9]+)(?:[.]([0-9]{1,7}))?)?""")
private fun meterTime(input: String): LocalTime? {
    val (h,m,s,fraction) = clockPattern.matchEntire(input)?.destructured ?: return null
    fun part(value: String) = value.trimStart('0').ifEmpty { "0" }.toIntOrNull()
    val hour = part(h) ?: return null
    val minute = part(m) ?: return null
    val second = part(s) ?: return null
    if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
    return LocalTime(hour, minute, second, fraction.padEnd(9,'0').toInt())
}

// The sheet uses invariant TimeOnly.TryParse rather than the stricter JSON converter.
// Its native fields normally return HH:mm, but manually typed times can use these forms too.
private val formClockPattern = Regex(
    """(?:(AM|PM) *)?([0-9]{1,2})(?: *: *([0-9]{1,2})(?: *: *([0-9]{1,2})(?:[.,]([0-9]*))?)?)? *(AM|PM)?""",
    RegexOption.IGNORE_CASE,
)
private fun formTime(input: String): LocalTime? {
    val text = DotNetText.trim(input.trimEnd('\u0000')).map { if (DotNetText.isWhiteSpace(it)) ' ' else it }.joinToString("")
    val (before,h,m,s,fraction,after) = formClockPattern.matchEntire(text)?.destructured ?: return null
    if (before.isNotEmpty() && after.isNotEmpty()) return null
    if (m.isEmpty() && after.isEmpty()) return null
    var hour = h.toInt()
    val minute = m.ifEmpty { "0" }.toInt()
    val second = s.ifEmpty { "0" }.toInt()
    if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
    when ((before + after).uppercase()) {
        "AM" -> { if (hour > 12) return null; if (hour == 12) hour = 0 }
        "PM" -> if (hour < 12) hour += 12
    }
    // TimeOnly has 100 ns precision. A fractional tick rounds at the midpoint,
    // including the carry into the next second (and midnight).
    val ticks = fraction.take(7).padEnd(7,'0').toInt() + if ((fraction.getOrNull(7) ?: '0') >= '5') 1 else 0
    val seconds = ((hour * 60 + minute) * 60 + second + ticks / 10_000_000) % 86_400
    return LocalTime(seconds / 3600, seconds / 60 % 60, seconds % 60, ticks % 10_000_000 * 100)
}
private fun LocalTime.hoursMinutes() = hour.toString().padStart(2, '0') + ":" + minute.toString().padStart(2, '0')
/** A blank clock field clears the time. A non-blank invalid entry must not be mistaken for clearing it. */
fun RoomMeterForm.validTime(): Boolean = time.isNullOrEmpty() || formTime(time) != null

private val firstDay = LocalDate(1,1,1)

enum class RoomReadingProblem { NeedsPlace, NeedsValue, Future, LuxRange, TemperatureRange, HumidityRange }

/** The messages a rejected save shows, in the order of PlaceReading.Validate. */
fun readingProblems(placeId: String, day: LocalDate, today: LocalDate, values: RoomReadingValues): List<RoomReadingProblem> = buildList {
    if (guid(placeId) == null || guid(placeId) == EMPTY) add(RoomReadingProblem.NeedsPlace)
    if (!values.hasValue) add(RoomReadingProblem.NeedsValue)
    if (day > today) add(RoomReadingProblem.Future)
    if (values.lux != null && values.lux !in 0..200000) add(RoomReadingProblem.LuxRange)
    values.temperatureC?.let { c ->
        if (compareDecimal(c.removePrefix("-"), if (c.startsWith('-')) "50" else "60") > 0) add(RoomReadingProblem.TemperatureRange)
    }
    if (values.humidity != null && values.humidity !in 0..100) add(RoomReadingProblem.HumidityRange)
}

data class RoomReadingsPage(
    val placeId: String, val placeName: String, val rows: List<RoomMeterRow>,
    val windows: List<String>, val units: PlantFormUnits, val mayEdit: Boolean,
) {
    /** Open from the selected row, or from the current local day and minute for a new one. */
    fun open(now: LocalDateTime, row: RoomMeterRow? = null): RoomMeterForm {
        require(mayEdit)
        if (row == null) return RoomMeterForm(now.date, now.time.hoursMinutes())
        require(row in rows)
        return RoomMeterForm(row.day, row.time?.hoursMinutes(), row.values.lux?.let(units::boxLux),
            row.values.temperatureC?.let(units::boxTemperature), row.values.humidity?.toString(), row.window, row.notes)
    }

    fun canSave(form: RoomMeterForm, today: LocalDate, busy: Boolean): Boolean =
        mayEdit && !busy && form.day != firstDay && form.day <= today && units.readRoomValues(form.light,form.temperature,form.humidity).hasValue

    fun save(ctx: WriteContext, role: CollectionRole, form: RoomMeterForm, edited: RoomMeterRow?, latest: List<RawRecord>): List<RecordWrite> {
        require(role == CollectionRole.Editor && canSave(form, ctx.now.toLocalDateTime(ctx.zone).date, false))
        require(edited == null || edited in rows)
        val v = units.readRoomValues(form.light, form.temperature, form.humidity)
        val fields = buildJsonObject {
            put("placeId", edited?.placeId ?: placeId); put("day", form.day.toString())
            put("time", JsonPrimitive(form.time?.let(::formTime)?.let {
                // A zero second must be explicit for the web wire format.
                it.hoursMinutes() + ":" + it.second.toString().padStart(2,'0') +
                    if (it.nanosecond == 0) "" else "." + it.nanosecond.toString().padStart(9,'0').take(7)
            }))
            put("lux", JsonPrimitive(v.lux)); put("temperatureC", v.temperatureC?.let(wireJson::parseToJsonElement) ?: JsonNull)
            put("humidityPercent", JsonPrimitive(v.humidity)); put("window", JsonPrimitive(form.window)); put("notes", JsonPrimitive(form.notes))
        }
        return PlaceMeterWrites(ctx, role).save(edited?.id ?: ctx.newId(), fields, latest)
    }

    /** Android's text field has no native HTML time validation. Guard the inputs before making any proposed write.
     * Keep the lower-level save parser consistent with the C# sheet and its historical golden vectors. */
    fun screenFields(ctx: WriteContext, role: CollectionRole, form: RoomMeterForm): JsonObject {
        require(form.validTime())
        require(readingProblems(placeId, form.day, ctx.now.toLocalDateTime(ctx.zone).date,
            units.readRoomValues(form.light,form.temperature,form.humidity)).isEmpty())
        val proposed = save(ctx,role,form,null,emptyList()).single() as RecordWrite.New
        return RoomScreenEdits.fields(proposed.record.data,RoomScreenEdits.reading)
    }

    fun remove(ctx: WriteContext, role: CollectionRole, row: RoomMeterRow, confirmed: Boolean, latest: List<RawRecord>): List<RecordWrite> {
        require(mayEdit && role == CollectionRole.Editor && confirmed && row in rows)
        return PlaceMeterWrites(ctx, role).delete(row.id, latest)
    }
}

internal val newestReading = compareByDescending<RoomMeterRow> { it.day }
    .thenByDescending { it.time }.thenByDescending { it.created }

private fun RawRecord.meterRow(zone: TimeZone): RoomMeterRow? {
    if (!live(zone)) return null
    val o = data
    val where = o.idAt("placeId") ?: EMPTY
    val values = RoomReadingValues(intValue(o, "lux"), storedDecimal(o.webField("temperatureC")), intValue(o, "humidityPercent"))
    val day = o.text("day")?.let { LocalDate.parse(it).also { x -> require(x.year in 1..9999) } } ?: firstDay
    require(o.webField("placeId") != JsonNull && o.webField("day") != JsonNull)
    val time = o.text("time")?.let { requireNotNull(meterTime(it)) }
    return RoomMeterRow(key.id, where, day, time, o.instant("createdAt", zone), values, o.text("window"), o.text("notes"))
        .takeIf { values.hasValue }
}

data class RoomCondition(val row: RoomMeterRow, val fromRoom: Boolean)

/** PlaceReadingService.Conditions: each measure prefers its own place, even over a newer reading in the parent. */
internal fun roomClimate(
    places: Places, place: Place, raw: List<RawRecord>, zone: TimeZone, levels: List<Int>,
): RoomClimate {
    val own = mutableListOf<RoomMeterRow>()
    val parent = places.find(place.roomId)?.id?.takeUnless { it == place.id }
    val chosen = mutableMapOf<RoomMeasure, RoomCondition>()
    for (record in raw) {
        val at = places.find(guid(record.data.webField("placeId").string))?.id ?: continue
        if (at != place.id && at != parent) continue
        // Like the room's other read-only projections, one unreadable record doesn't hide the rest of the page.
        val row = try { record.meterRow(zone) } catch (_: IllegalArgumentException) { null } ?: continue
        if (at == place.id) own += row
        val candidate = RoomCondition(row, fromRoom = at != place.id)
        fun pick(measure: RoomMeasure) {
            val old = chosen[measure]
            if (old == null || (old.fromRoom && !candidate.fromRoom) ||
                (old.fromRoom == candidate.fromRoom && newestReading.compare(row, old.row) < 0)) chosen[measure] = candidate
        }
        if (row.values.lux != null) pick(RoomMeasure.Light)
        if (row.values.temperatureC != null) pick(RoomMeasure.Temperature)
        if (row.values.humidity != null) pick(RoomMeasure.Humidity)
    }
    return RoomClimate(chosen, readingCurves(own, levels))
}

/** A missing place is different from a live place without readings. No measurements from a parent room are mixed in. */
class RoomReadingsLoader(private val store: RecordStore, private val ctx: WriteContext, private val person: RecordSpace) {
    suspend fun load(id: String, role: CollectionRole, danish: Boolean): RoomReadingsPage? {
        val places = knownPlaces(store.list(ctx.space, "places"), ctx)
        val target = places.find(guid(id)) ?: return null
        return page(places, target, store.list(ctx.space, "placeReadings"), ctx,
            store.personalUnits(person, ctx.zone).copy(danish = danish), role)
    }

    companion object {
        internal fun knownPlaces(raw: List<RawRecord>, ctx: WriteContext) = Places(raw.scoped(ctx, "places").map { rec ->
            val o = rec.data
            Place(rec.key.id, o.text("name").orEmpty(), o.idAt("roomId"), o.idAt("mergedIntoId"),
                createdAt=o.instant("createdAt", ctx), deletedAt=o.text("deletedAt")?.let { requireNotNull(timestamp(it,ctx.zone)) })
        })

        internal fun page(places: Places, target: Place, raw: List<RawRecord>, ctx: WriteContext, units: PlantFormUnits, role: CollectionRole): RoomReadingsPage {
            val readings = raw.scoped(ctx, "placeReadings").mapNotNull { it.meterRow(ctx.zone) }
                .filter { places.find(it.placeId)?.id == target.id }.sortedWith(newestReading)
            val windows = readings.mapNotNull { it.detailWindow }.distinctBy(DotNetText::ignoreCaseKey)
            return RoomReadingsPage(target.id, target.name, readings, windows, units, role == CollectionRole.Editor)
        }
    }
}
