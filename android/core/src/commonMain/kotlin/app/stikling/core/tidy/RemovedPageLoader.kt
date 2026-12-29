package app.stikling.core.tidy

import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineKind
import app.stikling.core.care.enumCode
import app.stikling.core.storage.webField
import app.stikling.core.media.MediaStore
import app.stikling.core.model.EMPTY_ID
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.nextUpdatedPast
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.RecordWrite
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.time.Instant

/** Reads tombstones too. The screen never needs to retrieve or decode an image to build its rows. */
class RemovedPageLoader internal constructor(
    private val space: RecordSpace,
    private val read: suspend (String) -> List<RawRecord>,
    private val hasOriginalPhoto: suspend (String) -> Boolean,
) {
    constructor(store: RecordStore, media: MediaStore, space: RecordSpace) :
        this(space, { store.list(space, it) }, { media.hasPhoto(space, it, PhotoSize.Full) })

    init { require(space.owner == RecordOwner.Collection) }

    suspend fun load(role: CollectionRole, now: Instant, zone: TimeZone, labels: RemovedPageLabels): RemovedPage {
        require(RemovedPageRules.mayOpen(role)) { "This page needs edit access." }
        val s = snapshot(zone)
        val withImages = mutableSetOf<String>()
        for (photo in s.views(RecordKinds.photos.name)) {
            val at = photo.data.webField("deletedAt")?.takeUnless { it == JsonNull } ?: continue
            if (!RecentlyRemoved.isRecent(requireNotNull(timestamp(requireNotNull(at.string), zone)), now)) continue
            val owner = photo.data.webField("subjectId")?.string?.let { requireNotNull(guid(it)) }
            if (owner != null && owner != EMPTY_ID && hasOriginalPhoto(photo.key.id)) withImages += photo.key.id
        }
        val report = RecentlyRemoved.list(s.plants, s.cuttings, s.photos, s.timeline, withImages, now, zone)
        return RemovedPageRules.show(report, role, now, zone, labels, s::spellings)
    }

    /** Prepare writes on the latest records inside the caller's media/pull locks, not the displayed snapshot. */
    suspend fun preparePutBack(item: RemovedItem, role: CollectionRole, personId: String?, now: Instant, zone: TimeZone): PutBackResult {
        require(RemovedPageRules.mayOpen(role)) { "This page needs edit access." }
        val s = snapshot(zone)
        val images = if (item.kind == RemovedKind.Photo && hasOriginalPhoto(item.id)) setOf(item.id) else emptySet()
        val answer = RecentlyRemoved.putBack(item.kind, item.id, s.plants, s.cuttings, s.photos, s.timeline,
            images, now, zone, personId, role)
        return answer.copy(writes = answer.writes.map { write ->
            require(write is RecordWrite.Edit)
            val original = s.originals.getValue(write.key).data
            // Sync reads exact names. Advance past every spelling in the stored row, including
            // timestamps hidden by the normalized view, and clear every deletion stamp.
            val stamp = JsonPrimitive(RecordStamp.text(nextUpdatedPast(original, now, zone)))
            RecordWrite.Edit(write.key, original.setEdits("deletedAt", JsonNull) +
                original.setEdits("updatedAt", stamp))
        })
    }

    private suspend fun snapshot(zone: TimeZone): RemovedSnapshot {
        val records = listOf(RecordKinds.plants, RecordKinds.propagations, RecordKinds.photos, RecordKinds.timeline)
            .associate { kind -> kind.name to read(kind.name).also { rows ->
                require(rows.all { it.key.space == space && it.key.kind == kind.name })
                require(rows.distinctBy { it.key }.size == rows.size)
            } }
        return RemovedSnapshot(space, records, zone)
    }
}

private class RemovedSnapshot(private val space: RecordSpace, records: Map<String, List<RawRecord>>, private val zone: TimeZone) {
    private val differingRemovals = mutableMapOf<RecordKey, RemovalSpellings>()

    fun spellings(kind: RemovedKind, id: String): RemovalSpellings? {
        val records = when (kind) {
            RemovedKind.Plant -> RecordKinds.plants
            RemovedKind.Propagation -> RecordKinds.propagations
            RemovedKind.Photo -> RecordKinds.photos
            RemovedKind.Note -> RecordKinds.timeline
        }
        return differingRemovals[RecordKey(space, records.name, id)]
    }

    val originals = records.values.flatten().associateBy { it.key }
    private val view = records.mapValues { (_, rows) -> rows.map(::readView) }
    fun views(kind: String): List<RawRecord> = view.getValue(kind)
    val plants get() = views(RecordKinds.plants.name)
    val cuttings get() = views(RecordKinds.propagations.name)
    val photos get() = views(RecordKinds.photos.name)
    val timeline get() = views(RecordKinds.timeline.name)

    /** The shared restore rules consume named enums and canonical field names. This is a read view only. */
    private fun readView(row: RawRecord): RawRecord {
        val data = row.data
        // The web reads the last spelling; sync reads exactly "deletedAt". A new deletion
        // may have replaced just one. Keep both versions for stale taps. When both say
        // removed, show the later event and match only its same-step timeline entries.
        // For plants and cuttings, an exact sync tombstone hidden by an explicit web null
        // is a real removal: offer it on its own and disclose it on each removed child.
        // Leave apparently live photos/entries alone; never infer a deletion from a malformed date.
        val webValue = data.webField("deletedAt")
        val syncValue = data["deletedAt"]
        var deleteValue = webValue
        if (webValue != syncValue) {
            val web = timestamp(webValue.string, zone)
            val sync = timestamp(syncValue.string, zone)
            if (web != sync) differingRemovals[row.key] = RemovalSpellings(web, sync)
            val subject = row.key.kind == RecordKinds.plants.name || row.key.kind == RecordKinds.propagations.name
            if (sync != null && ((web != null && sync > web) || (subject && webValue == JsonNull))) {
                deleteValue = syncValue
            }
        }
        val common = listOf("deletedAt", "updatedAt")
        val fields = when (row.key.kind) {
            RecordKinds.plants.name, RecordKinds.propagations.name -> common +
                listOf("genus", "species", "nameQualifier", "nameNote", "nickname", "cultivar", "coverPhotoId")
            RecordKinds.photos.name -> common + listOf("subjectType", "subjectId")
            else -> common + listOf("subjectType", "subjectId", "kind", "text", "photoIds")
        }
        val view = buildJsonObject {
            put("id", row.key.id)
            for (field in fields) (if (field == "deletedAt") deleteValue else data.webField(field))?.let { value ->
                put(field, when (field) {
                    "kind" -> enumName<TimelineKind>(data, field)
                    "subjectType" -> {
                        val code = data.enumCode<SubjectType>(field, nullable = false)!!
                        // All non-plant, non-propagation subjects skip owner restoration.
                        JsonPrimitive(SubjectType.entries.getOrNull(code)?.name ?: SubjectType.Place.name)
                    }
                    // Keep the JSON token type. The nullable web qualifier accepts only strings.
                    else -> value
                })
            }
        }
        return RawRecord.read(row.key.space, row.key.kind, view.toString(), view)
    }

    private inline fun <reified E : Enum<E>> enumName(data: JsonObject, field: String): JsonPrimitive {
        val code = data.enumCode<E>(field, nullable = false)!!
        return JsonPrimitive(enumValues<E>().getOrNull(code)?.name ?: code.toString())
    }
}
