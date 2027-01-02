package app.stikling.core.care

import app.stikling.core.model.VisitPattern
import app.stikling.core.storage.isWebField
import app.stikling.core.storage.webField
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** The value shown when the editor opened, and the whole row in case sync leaves only a tombstone. */
@Serializable
data class SitterSource(val row: String?, val value: String?)

/** Only the local draft uses this format. A null watering method is a choice, not a missing entry. */
@Serializable
data class SitterPick(val field: String, val before: SitterSource, val value: String?) {
    val plantId: String? get() = this.field.takeIf { it.startsWith("water:") }?.substringAfter(':')
}

/** Named options that a newer app added still differ from the other unnamed option it might send. */
fun SitterChoices.storedValue(field: String, raw: JsonObject?): String? = when {
    field == "layout" && layout == null -> raw?.enumNumber("layout", SitterLayout.entries, null, false)?.toString()
    field == "visits" && visits == null -> raw?.enumNumber("visits", VisitPattern.entries, null, false)?.toString()
    else -> this.field(field)
}

fun SitterData.sourceFor(field: String): SitterSource? {
    if (!field.startsWith("water:")) return SitterSource(sheetRecord?.json, choices.storedValue(field, sheetRecord?.data))
    val plant = extra[SitterSubjectId(SubjectType.Plant, field.substringAfter(':'))] ?: return null
    return SitterSource(plant.toString(), plant.webField("waterBy")?.jsonPrimitive?.contentOrNull)
}

/** The order of distinct controls is stable. A later tap on one remembers the first tap's opening. */
@Serializable
data class SitterPicks(val items: List<SitterPick> = emptyList()) {
    fun choose(field: String, opened: SitterSource, value: String?): SitterPicks {
        val old = items.find { it.field == field }
        val pick = SitterPick(field, old?.before ?: opened, value)
        return SitterPicks(if (old == null) items + pick else items.map { if (it === old) pick else it })
    }

    fun without(field: String) = SitterPicks(items.filterNot { it.field == field })

    /** A slow save acknowledges only its own choice. The next tap compares against what we actually wrote. */
    fun saved(tried: SitterPick, written: SitterSource): SitterPicks = SitterPicks(items.mapNotNull { pick ->
        when {
            pick.field == tried.field ->
                if (pick === tried || pick.value == written.value) null else pick.copy(before = written)
            // Other controls on the singleton still compare their own opening values. If an
            // intervening deletion strips the row, don't lose a change we just committed ourselves.
            pick.plantId == tried.plantId && written.row != null -> pick.copy(before = pick.before.copy(row = written.row))
            else -> pick
        }
    })
}

/** Only the paper sees these overrides. Never replace a stored copy with this projection. */
fun SitterData.showingChoices(values: Map<String, String?>): SitterData {
    if (values.isEmpty()) return this
    var sheet = choices
    var plants: MutableMap<SitterSubjectId, JsonObject>? = null
    for ((field, value) in values) {
        if (field.startsWith("water:")) {
            val id = SitterSubjectId(SubjectType.Plant, field.substringAfter(':'))
            val raw = extra[id] ?: continue
            if (plants == null) plants = extra.toMutableMap()
            plants[id] = JsonObject(raw.filterKeys { !it.isWebField("waterBy") } + ("waterBy" to JsonPrimitive(value)))
        } else {
            // A newer, unknown enum can win a conflict. That control then has no selected chip.
            sheet = when {
                field == "layout" && (value == null || value.toIntOrNull() != null) -> sheet.copy(layout = null)
                field == "visits" && (value == null || value.toIntOrNull() != null) -> sheet.copy(visits = null)
                field == "method" && value?.toIntOrNull() != null ->
                    sheet.copy(method = null, useOwnWords = false, unknownDefaultMethod = value.toInt())
                else -> sheet.withField(field, value)
            }
        }
    }
    return copy(choices = sheet, extra = plants ?: extra)
}
