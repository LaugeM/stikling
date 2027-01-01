package app.stikling.core.plants

import app.stikling.core.care.*
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.model.TimelineEvent
import app.stikling.core.settings.SettingsReader
import app.stikling.core.storage.*
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.latestSettings
import app.stikling.core.today.Places
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

/** The plant list omits these periods. The profile shows them even without a watering reminder. */
internal fun RecordReader.profilePeriods(fields: JsonObject): List<NotLoggedStretch> =
    optional<Plant>(fields.only("id", "notLogged"))?.notLogged.orEmpty()

/** The optional line below the last watering. Uses the diary's two indexed reads, never the full collection's history. */
internal suspend fun PlantReader.previousWatering(
    row: PlantRow, places: Places, person: String?, today: LocalDate, careRows: List<RawRecord>, changes: List<RawRecord>,
): WateringSeasons? {
    if (!row.active || careRows.size < 2 * WateringGuess.GAPS_NEEDED + 1) return null
    val owner = person?.let { RecordSpace(RecordOwner.Person, it) } ?: MainSpaces.person
    if (SettingsReader(store.latestSettings(owner, zone)?.data).flag("wateringReminder") != true) return null

    // The lightweight list row doesn't carry the start date or gaps not logged. Read these from the record,
    // without depending on unrelated fields (an older plant can still have a number as its status).
    val read = RecordReader(zone)
    val plant = read.optional<Plant>(row.data.only("id", "wateringReminder", "wateringSince", "notLogged", "dormantSince")) ?: return null
    if (!plant.wateringReminder) return null

    val lit = live(RecordKinds.growLights) { _, light -> guid(light.text("placeId")) }
        .any { places.isIn(row.plant.placeId, it) }

    val logs = careRows.mapNotNull { raw ->
        if (guid(raw.data.text("plantId")) != plant.id) null else
            read.optional<CareLog>(raw.data.only("id", "plantId", "occurredOn", "kind", "ownKindId", "deletedAt"))
    }
    val timeline = changes.mapNotNull { raw ->
        if (raw.data.plantId() != plant.id) return@mapNotNull null
        // TimelineViews.PlantChanges doesn't treat a visit or a measurement as a change in dormancy,
        // even if its own note contains the words the app writes for the start or end of a rest.
        read.optional<TimelineEntry>(raw.data.only("id", "subjectId", "subjectType", "kind", "event", "text", "occurredAt", "deletedAt"))
            ?.takeIf { it.kind == TimelineKind.Change && it.event != TimelineEvent.LookedOver && it.event != TimelineEvent.Measured }
    }
    val away = store.list(space, RecordKinds.awayStretches.name).mapNotNull { read.optional<AwayStretch>(it.data) }
    return WateringSeasons.of(plant.care(), logs, timeline, lit, Seasons.hemisphereOf(zone, today.year), away, zone)
}

private fun JsonObject.only(vararg names: String) = buildJsonObject {
    for (name in names) this@only.webField(name)?.let { put(name, it) }
}

private inline fun <reified T> RecordReader.optional(fields: JsonObject): T? =
    try { decode<T>(fields) } catch (_: IllegalArgumentException) { null }
