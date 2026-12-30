package app.stikling.core.receiving

import app.stikling.core.model.DotNetText
import app.stikling.core.model.NameQualifier
import app.stikling.core.plantform.*
import app.stikling.core.propagations.PropagationFormRow
import app.stikling.core.storage.*
import app.stikling.core.today.WriteContext
import kotlinx.datetime.*
import kotlinx.serialization.json.*

data class ReceiveRequest(val nickname: String?, val givenBy: String?, val placeId: String?, val count: Int = 1)

/** A new copy and a retry have different writes. A retry never rebuilds the subject or its diary. */
class ReceivedRecords(private val copy: ShareCopy, private val ctx: WriteContext) {
    private val today = ctx.now.toLocalDateTime(ctx.zone).date
    private val stamp = formStamp(ctx.now)

    private fun record(kind: String, id: String, fields: JsonObjectBuilder.() -> Unit): RawRecord {
        val body = buildJsonObject {
            fields()
            put("id", id)
            put("createdAt", stamp)
            put("updatedAt", stamp)
            put("deletedAt", JsonNull)
        }
        return RawRecord.read(ctx.space, kind, body.toString())
    }

    private fun JsonObjectBuilder.owner() {
        put("subjectType", copy.subjectType)
        put("subjectId", copy.localId)
    }

    fun initial(request: ReceiveRequest, fetched: Set<String>): List<RawRecord> {
        val source = formText(request.givenBy)
        val genus = formText(copy.genus)
        val subject = record(copy.kind, copy.localId) {
            val fields = buildJsonObject {
                put("nickname", formText(request.nickname) ?: formText(copy.name).takeIf { genus == null })
                put("genus", genus)
                put("species", formText(copy.species))
                put("cultivar", formText(copy.cultivar))
                put("nameQualifier", NameQualifier.entries.find { it.name == copy.nameQualifier }?.name)
                put("nameNote", formText(copy.nameNote))
                put("source", source)
                put("placeId", request.placeId)
                put("coverPhotoId", cover(fetched))
                if (copy.plant) {
                    put("origin", "Gift")
                    put("acquiredOn", today.toString())
                } else {
                    val dates = copy.propagation
                    fun cap(day: String?) = day?.let { minOf(LocalDate.parse(it), today).toString() }
                    put("startedOn", cap(dates?.startedOn) ?: today.toString())
                    put("initialCount", request.count.coerceAtLeast(1))
                    if (dates != null) {
                        put("type", dates.type)
                        put("medium", dates.medium)
                        put("firstRootOn", cap(dates.firstRootOn))
                        put("firstLeafOn", cap(dates.firstLeafOn))
                        put("firstGerminatedOn", cap(dates.firstGerminatedOn))
                        put("rootedOn", cap(dates.rootedOn))
                    }
                    put("stage", when {
                        dates?.rootedOn != null -> "Rooted"
                        dates?.firstRootOn != null || dates?.firstGerminatedOn != null -> "Rooting"
                        else -> "Started"
                    })
                }
            }
            val row = if (copy.plant) newPlantFormDefaults() + fields
                else PropagationFormRow.read(fields, null, copy.localId, today, original = true)
            row.forEach { (key, value) -> put(key, value) }
            if (!copy.plant) put("inPlantMedium", copy.propagation?.medium in setOf("Soil", "OrchidBark", "Leca", "Pon"))
        }
        val arrival = record("timeline", copy.arrivalId) {
            put("createdBy", ctx.createdBy)
            owner()
            put("occurredAt", formStamp(ctx.now, ctx.zone.offsetAt(ctx.now)))
            put("kind", "Created")
            put("text", source?.let { "From $it" })
            put("lines", if (source == null) JsonNull else buildJsonArray {
                val arg = buildJsonObject {
                    put("text", source)
                    for (key in listOf("enum", "enums", "number", "day")) put(key, JsonNull)
                }
                add(PlantLine("ReceivedFrom", "From $source", arg).json())
            })
            put("event", "Arrived")
            for (key in listOf("failReason", "count", "price")) put(key, JsonNull)
            put("photoIds", JsonArray(emptyList()))
            for (key in listOf("relatedType", "relatedId", "pestCaseId", "pestTreatmentId", "comesBackOn", "cameBackDoneOn", "mentions"))
                put(key, JsonNull)
            put("edits", JsonArray(emptyList()))
        }
        val history = record("receivedHistories", copy.historyId) {
            owner()
            put("name", copy.name)
            put("arrivedOn", today.toString())
            put("items", buildJsonArray {
                for (item in copy.items) addJsonObject {
                    put("day", item.day)
                    put("dayCount", item.dayCount)
                    put("kind", item.kind)
                    put("text", item.text)
                    put("photoIds", JsonArray(item.photos.map { JsonPrimitive(copy.ids.getValue(it.id)) }))
                }
            })
        }
        return listOf(subject, arrival, history) + photos(fetched)
    }

    private fun cover(fetched: Set<String>) = copy.coverPhotoId?.takeIf { it in fetched }?.let(copy.ids::get)

    fun retry(subject: RawRecord, fetched: Set<String>): List<RawRecord> {
        require(subject.key == RecordKey(ctx.space, copy.kind, copy.localId) && subject.isLiveForLinks())
        val cover = cover(fetched)
        val records = photos(fetched)
        if (cover == null || (subject.data.webField("coverPhotoId") ?: JsonNull) != JsonNull) return records
        return records + merge(subject, buildJsonObject { put("coverPhotoId", cover) })
    }

    /** Preserve extension fields and move past the tombstone even if the device clock went back. */
    fun merge(old: RawRecord, fields: JsonObject): RawRecord {
        val values = fields.filterKeys { !it.isWebField("id") } + ("updatedAt" to JsonPrimitive(updatedPast(old.data, ctx)))
        return old.editToSave(values.map { (key, value) -> JsonEdit.Set(listOf(JsonStep.Field(key)), value) })
    }

    private fun photos(fetched: Set<String>) = copy.ordered.filter { it.id in fetched }.map { photo ->
        record("photos", copy.ids.getValue(photo.id)) {
            put("createdBy", ctx.createdBy)
            owner()
            put("takenAt", photo.takenAt)
            put("width", photo.width)
            put("height", photo.height)
            put("frame", photo.frame?.let { Json.encodeToJsonElement(it) } ?: JsonNull)
            put("description", formText(photo.description)?.let { text ->
                buildString {
                    for (c in text) if (!DotNetText.isWhiteSpace(c)) append(c) else if (lastOrNull() != ' ') append(' ')
                }.take(200).trimEnd()
            })
            put("receivedHistoryId", copy.historyId)
            put("isReference", false)
            put("hiddenFromPublicPage", false)
        }
    }
}
