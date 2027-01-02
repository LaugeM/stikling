package app.stikling.core.care

import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.plantform.FullPlantFormWrites
import app.stikling.core.plantform.PlantLookups
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.today.*
import kotlinx.serialization.json.*

enum class SitterLayout { Labels, Visits, Chart }
enum class SitterMethod { Bottom, Top, Soak }

/** A future enum number has no selected button. It is not replaced when a different choice is saved. */
internal fun <T : Enum<T>> JsonObject.choice(name: String, values: List<T>, default: T?): T? {
    val n = enumNumber(name, values, default?.ordinal, nullable = default == null)
    return n?.let(values::getOrNull)
}

/** The usual JsonStringEnumConverter also keeps unrecognised signed numbers. */
internal fun <T : Enum<T>> JsonObject.enumNumber(name: String, values: List<T>, default: Int?, nullable: Boolean): Int? {
    val e = webField(name) ?: return default
    if (e == JsonNull) { require(nullable); return null }
    val raw = (e as? JsonPrimitive)?.content?.trim() ?: throw IllegalArgumentException("Invalid enum: " + name)
    raw.toIntOrNull()?.let { return it }
    require((e as JsonPrimitive).isString)
    return raw.split(',').fold(0) { n, part ->
        n or requireNotNull(values.firstOrNull { it.name.equals(part.trim(), true) }) { "Invalid choice: " + name }.ordinal
    }
}

/** WaterType's property converter accepts only a string yielding a defined, case-sensitive enum. */
internal fun <T : Enum<T>> JsonObject.tolerantValue(name: String, values: List<T>): T? {
    val p = webField(name) as? JsonPrimitive ?: return null
    if (!p.isString) return null
    val raw = p.content.trim()
    val n = raw.toIntOrNull() ?: raw.split(',').fold(0) { n, part ->
        n or (values.firstOrNull { it.name == part.trim() }?.ordinal ?: return null)
    }
    return values.getOrNull(n)
}

/** The one sheet for the collection. Unset Hide fields mean shown, including for old records. */
data class SitterChoices(
    val layout: SitterLayout? = SitterLayout.Labels, val visits: VisitPattern? = VisitPattern.TwiceAWeek,
    val method: SitterMethod? = SitterMethod.Bottom, val useOwnWords: Boolean = false, val ownWords: String? = null,
    val hasMeter: Boolean = false, val meterWhere: String? = null, val generalNote: String? = null,
    val hidePhotos: Boolean = false, val hidePlaces: Boolean = false, val hideHowWatered: Boolean = false,
    val hidePace: Boolean = false, val hideNotes: Boolean = false, val leftOff: List<String> = emptyList(),
    val unknownDefaultMethod: Int? = null,
) {
    companion object {
        val layouts = SitterLayout.entries
        val visitChoices = listOf(VisitPattern.EveryDay, VisitPattern.EveryTwoDays, VisitPattern.EveryThreeDays,
            VisitPattern.TwiceAWeek, VisitPattern.Weekly, VisitPattern.None)
        val methods = SitterMethod.entries

        fun read(row: JsonObject): SitterChoices = with(row) {
            SitterChoices(choice("layout", layouts, SitterLayout.Labels), choice("visits", VisitPattern.entries, VisitPattern.TwiceAWeek),
                choice("defaultMethod", methods, SitterMethod.Bottom), bool("useOwnWords") ?: false, text("ownWords"),
                bool("hasMeter") ?: false, text("meterWhere"), text("generalNote"), bool("hidePhotos") ?: false,
                bool("hidePlaces") ?: false, bool("hideHowWatered") ?: false, bool("hidePace") ?: false, bool("hideNotes") ?: false,
                webField("leftOff")?.jsonArray?.map { requireNotNull(guid(it.jsonPrimitive.content)) }.orEmpty(),
                enumNumber("defaultMethod", methods, SitterMethod.Bottom.ordinal, false)?.takeUnless { it in methods.indices })
        }
    }

    /**
     * An opaque scalar snapshot of just the displayed control. Never round-trip the whole record as the
     * edit.
     */
    fun field(k: String): String? =
        when (k) {
            "layout" -> layout?.name
            "visits" -> visits?.name
            "method" -> if (useOwnWords) "own" else method?.name ?: unknownDefaultMethod?.toString()
            "ownWords" -> ownWords
            "meterWhere" -> meterWhere
            "generalNote" -> generalNote
            "hasMeter" -> hasMeter.toString()
            "photos" -> (!hidePhotos).toString()
            "places" -> (!hidePlaces).toString()
            "how" -> (!hideHowWatered).toString()
            "pace" -> (!hidePace).toString()
            "notes" -> (!hideNotes).toString()
            else -> {
                require(k.startsWith("include:"))
                (k.removePrefix("include:") !in leftOff).toString()
            }
        }

    fun withField(k: String, v: String?): SitterChoices =
        when (k) {
            "layout" -> copy(layout = SitterLayout.valueOf(checkNotNull(v)))
            "visits" -> copy(visits = VisitPattern.valueOf(checkNotNull(v)))
            "method" ->
                if (v == "own") copy(useOwnWords = true)
                else
                    copy(
                        method = SitterMethod.valueOf(checkNotNull(v)),
                        useOwnWords = false,
                        unknownDefaultMethod = null,
                    )
            "ownWords" -> copy(ownWords = v)
            "meterWhere" -> copy(meterWhere = v)
            "generalNote" -> copy(generalNote = v)
            "hasMeter" -> copy(hasMeter = v.toBoolean())
            "photos" -> copy(hidePhotos = !v.toBoolean())
            "places" -> copy(hidePlaces = !v.toBoolean())
            "how" -> copy(hideHowWatered = !v.toBoolean())
            "pace" -> copy(hidePace = !v.toBoolean())
            "notes" -> copy(hideNotes = !v.toBoolean())
            else -> {
                require(k.startsWith("include:"))
                withSubject(k.removePrefix("include:"), v.toBoolean())
            }
        }

    /** The web removes just the first matching id, then adds it at the end if the switch is off. */
    fun withSubject(id: String, on: Boolean): SitterChoices {
        val normalized = requireNotNull(guid(id))
        return copy(leftOff = leftOff.toMutableList().apply { remove(normalized); if (!on) add(normalized) })
    }

    private fun wire() = buildJsonObject {
        put("layout", layout?.name); put("visits", visits?.name); put("defaultMethod", method?.let { JsonPrimitive(it.name) } ?: unknownDefaultMethod?.let(::JsonPrimitive) ?: JsonNull)
        put("useOwnWords", useOwnWords); put("ownWords", ownWords); put("hasMeter", hasMeter)
        put("meterWhere", meterWhere); put("generalNote", generalNote); put("hidePhotos", hidePhotos)
        put("hidePlaces", hidePlaces); put("hideHowWatered", hideHowWatered); put("hidePace", hidePace)
        put("hideNotes", hideNotes); put("leftOff", JsonArray(leftOff.map { JsonPrimitive(requireNotNull(guid(it))) }))
    }

    /** Save just the edited choices. Preserve unknown fields, wire casing and unrelated enum numbers. */
    fun save(opened: RawRecord?, context: WriteContext, role: CollectionRole): RecordWrite {
        val kind = RecordKinds.sitterSheets.name
        require(role == CollectionRole.Editor)
        authorize(context, role, kind)
        val next = wire()
        if (opened == null) return makeRecord(kind, { next.forEach { (k, v) -> put(k, v) } }, SITTER_SHEET_ID, context)
        listOf(opened).scoped(context, kind)
        require(opened.key.id == SITTER_SHEET_ID)
        val old = if (opened.live(context)) read(opened.data).wire() else SitterChoices().wire()
        val patch = if (opened.live(context)) JsonObject(next.filter { (k,v) -> old[k] != v })
            else JsonObject(next + ("deletedAt" to JsonNull))
        return edit(opened, patch, context)
    }

    /** Changing how one plant is watered is a plant edit, not a second sitter-sheet record. */
    fun setPlantMethod(plant: RawRecord, value: SitterMethod?, lookups: PlantLookups, role: CollectionRole,
                       context: WriteContext): List<RecordWrite> =
        FullPlantFormWrites.edit(plant, buildJsonObject { put("waterBy", value?.name) }, lookups, role, context)
}
