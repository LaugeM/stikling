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
        val body = if (raw.data.keys.none { (names[it.lowercase()] ?: it) != it }) raw.data else JsonObject(buildMap {
            for ((field, value) in raw.data) put(names[field.lowercase()] ?: field, value)
        })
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
    // The sheet keeps raw fields alongside its own projections, so it cannot share Today's cache.
    private val kept = ReadRecords(skipUnreadable = false)

    /** Read each relevant kind once. Viewer and helper cannot open the editor page. */
    suspend fun load(space: RecordSpace, role: CollectionRole, zone: TimeZone): SitterData {
        require(space.owner == RecordOwner.Collection && role == CollectionRole.Editor)
        val reader = SitterReader(zone)
        suspend fun <T : Any> rows(kind: RecordKind, decode: (RawRecord) -> T?) =
            kept.read(store, space, zone, kind.name, decode).values

        val plants = rows(RecordKinds.plants) { it to reader.readSitter<Plant>(it) }
        val props = rows(RecordKinds.propagations) { it to reader.readSitter<Propagation>(it) }
        val sheet = store.find(RecordKey(space, RecordKinds.sitterSheets.name, SITTER_SHEET_ID))
        val settings = sheet?.takeIf { it.data.text("deletedAt") == null }?.let { SitterChoices.read(it.data) } ?: SitterChoices()
        val collection = TodayData(
            plants = plants.mapNotNull { it.second },
            propagations = props.mapNotNull { it.second },
            stretches = rows(RecordKinds.awayStretches) { reader.readSitter<AwayStretch>(it) },
            careLogs = rows(RecordKinds.careLogs) { reader.readSitter<CareLog>(it) },
            plantChanges = rows(RecordKinds.timeline) { raw ->
                reader.readSitter<TimelineEntry>(raw)?.takeIf {
                    it.kind == TimelineKind.Change && it.subjectType == SubjectType.Plant &&
                        it.event != TimelineEvent.LookedOver && it.event != TimelineEvent.Measured
                }
            },
            potsById = rows(RecordKinds.pots) { reader.readSitter<Pot>(it) }.associateBy { it.id },
            places = Places(rows(RecordKinds.places) { reader.readSitter<Place>(it, keepMerges = true) }),
            lights = rows(RecordKinds.growLights) { reader.readSitter<GrowLight>(it) },
        )
        val extra = buildMap {
            for ((raw, _) in plants) put(SitterSubjectId(SubjectType.Plant, raw.key.id), raw.data)
            for ((raw, _) in props) put(SitterSubjectId(SubjectType.Propagation, raw.key.id), raw.data)
        }
        val hidden = rows(RecordKinds.photos) { raw ->
            // A tombstone still hides a stored cover, even after its other fields have gone.
            if (raw.data.text("deletedAt") != null) raw.key.id else reader.readSitter<Photo>(raw)?.takeIf {
                it.isReference && (it.subjectType == SubjectType.Plant || it.subjectType == SubjectType.Propagation)
            }?.id
        }
        return SitterData(settings, sheet, collection, extra, hidden.toSet())
    }
}
