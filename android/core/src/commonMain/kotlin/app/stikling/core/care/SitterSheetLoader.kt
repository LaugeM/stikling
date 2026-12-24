package app.stikling.core.care

import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.serializer
import kotlinx.serialization.descriptors.elementNames
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** Subject ids are scoped to their kind; an imported cutting can have the same id as a plant. */
data class SitterSubjectId(val kind: SubjectType, val id: String)

@OptIn(ExperimentalSerializationApi::class)
private class SitterReader(zone: TimeZone) {
    private val reader = RecordReader(zone)
    private val fieldNames = mutableMapOf<String, Map<String,String>>()

    inline fun <reified T> readSitter(raw: RawRecord, keepMerges: Boolean = false): T? {
        val shape = serializer<T>().descriptor
        val names = fieldNames.getOrPut(shape.serialName) { shape.elementNames.associateBy { it.lowercase() } }
        // System.Text.Json matches typed properties case-insensitively and uses the last occurrence.
        val body = JsonObject(buildMap { for ((field, value) in raw.data) put(names[field.lowercase()] ?: field, value) })
        // Only active plants take part in the picker and in the watering estimates.
        // Leave the wire row intact. A future status is not Active; a future medium takes the
        // ordinary medium branch (explicit outer water and watering pots still take precedence).
        if (T::class == Plant::class && body.text("deletedAt") == null) {
            if (body.enumNumber("status", PlantStatus.entries, PlantStatus.Active.ordinal, false) != PlantStatus.Active.ordinal) return null
            val medium = body.enumNumber("medium", GrowingMedium.entries, GrowingMedium.Soil.ordinal, false)
            return reader.decode<T>(JsonObject(body + mapOf(
                "status" to JsonPrimitive(PlantStatus.Active.name),
                "medium" to JsonPrimitive((medium?.let(GrowingMedium.entries::getOrNull) ?: GrowingMedium.Other).name)
            )), keepMerges)
        }
        return reader.decode<T>(body, keepMerges)
    }
}

/** Only explicitly chosen covers can appear on the sheet. No photo bytes are loaded. */
data class SitterData(
    val choices: SitterChoices, val sheetRecord: RawRecord?, val collection: TodayData,
    val extra: Map<SitterSubjectId, JsonObject>, val hiddenCoverIds: Set<String>,
)

class SitterSheetLoader(private val store: RecordStore) {
    /** Read each relevant kind once. Viewer and helper cannot open the editor page. */
    suspend fun load(space: RecordSpace, role: CollectionRole, zone: TimeZone): SitterData {
        require(space.owner == RecordOwner.Collection && role == CollectionRole.Editor)
        val reader = SitterReader(zone)
        suspend fun rows(kind: RecordKind) = store.list(space, kind.name)
        val plants = rows(RecordKinds.plants)
        val props = rows(RecordKinds.propagations)
        val sheet = store.find(RecordKey(space, RecordKinds.sitterSheets.name, SITTER_SHEET_ID))
        val settings = sheet?.takeIf { it.data.text("deletedAt") == null }?.let { SitterChoices.read(it.data) } ?: SitterChoices()
        return SitterData(settings, sheet, TodayData(
            plants = plants.mapNotNull { reader.readSitter<Plant>(it) }, propagations = props.mapNotNull { reader.readSitter<Propagation>(it) },
            stretches = rows(RecordKinds.awayStretches).mapNotNull { reader.readSitter<AwayStretch>(it) },
            careLogs = rows(RecordKinds.careLogs).mapNotNull { reader.readSitter<CareLog>(it) },
            plantChanges = rows(RecordKinds.timeline).mapNotNull { reader.readSitter<TimelineEntry>(it) }
                .filter { it.kind == TimelineKind.Change && it.subjectType == SubjectType.Plant && it.event != TimelineEvent.LookedOver && it.event != TimelineEvent.Measured },
            potsById = rows(RecordKinds.pots).mapNotNull { reader.readSitter<Pot>(it) }.associateBy { it.id },
            places = Places(rows(RecordKinds.places).mapNotNull { reader.readSitter<Place>(it, keepMerges = true) }),
            lights = rows(RecordKinds.growLights).mapNotNull { reader.readSitter<GrowLight>(it) },
        ), plants.associate { SitterSubjectId(SubjectType.Plant, it.key.id) to it.data } +
            props.associate { SitterSubjectId(SubjectType.Propagation, it.key.id) to it.data },
            rows(RecordKinds.photos).mapNotNull { raw ->
                // A tombstone still hides a stored cover, even after its other fields have gone.
                if (raw.data.text("deletedAt") != null) raw.key.id else reader.readSitter<Photo>(raw)?.takeIf {
                    it.isReference && it.subjectType in listOf(SubjectType.Plant, SubjectType.Propagation)
                }?.id
            }.toSet())
    }
}
