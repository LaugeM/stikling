package app.stikling.core.propagations

import app.stikling.core.care.TimelineKind
import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.*
import app.stikling.core.measurements.text as webText
import app.stikling.core.model.*
import app.stikling.core.plantform.PlantLine
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.HelperSync
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.wireJson
import app.stikling.core.tidy.deletedTogether
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.serialization.json.*

private enum class SplitAid { RootingPowder, RootingGel, Cinnamon, WillowWater, HumidityDome, HeatMat }

internal fun splitBatch(b:OutcomeBatch,count:Int,stage:PropagationStage,on:LocalDate?,newId:String,language:String):List<RecordWrite> {
    val day = b.date(on); val id = id(newId)
    require(id != b.raw.key.id && b.active && count >= 1 && count < b.remaining &&
        stage in setOf(PropagationStage.Started,PropagationStage.Rooting,PropagationStage.Rooted))
    val source = b.start
    // New rows use the web property order and defaults; do not copy source flags, outcomes or extension fields.
    val copied = ("nickname collectionNumber genus species cultivar nameQualifier nameNote parentPlantId seedLotId source sellerId " +
        "verdict verdictReason verdictRating soilMixId soilBatchId container containerPotId placeId experiment firstLeafOn driedForHours waterChangeDays").split(" ").toSet()
    val child = makeRecord("propagations",{
        for (k in batchFields) put(k, when(k) {
            in copied -> source[k] ?: JsonNull
            "type","medium" -> source.getValue(k).jsonPrimitive.content.let { it.toIntOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(it) }
            "cormSizeMm" -> outcomeDecimal(source[k]) ?: JsonNull
            "parentIsGuess" -> source[k] ?: JsonPrimitive(false)
            "startedOn" -> JsonPrimitive(b.started.toString())
            "initialCount" -> JsonPrimitive(count)
            "splitFromId" -> JsonPrimitive(b.raw.key.id)
            "stage" -> JsonPrimitive(stage.name)
            "firstRootOn","firstGerminatedOn" -> {
                val root = if (b.str("type") == "Seed") "firstGerminatedOn" else "firstRootOn"
                when { stage == PropagationStage.Started -> JsonNull; b.str(k) != null -> source.getValue(k)
                    stage == PropagationStage.Rooting && root == k -> JsonPrimitive(day.toString()); else -> JsonNull }
            }
            "rootedOn" -> if (stage == PropagationStage.Rooted) JsonPrimitive(b.str(k) ?: day.toString()) else JsonNull
            "pottedUpCount","failedCount","givenAwayCount","splitOffCount" -> JsonPrimitive(0)
            "arrivalProblems","traits" -> JsonArray(emptyList())
            "rootingAids" -> JsonArray((source[k] ?: JsonArray(emptyList())).jsonArray.map { item ->
                val name = requireNotNull(outcomeEnum<SplitAid>(item)); name.toIntOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(name)
            })
            "hiddenFromPublicPage" -> JsonPrimitive(false)
            else -> JsonNull
        })
        put("inPlantMedium", b.str("medium") in setOf("Soil","OrchidBark","Leca","Pon"))
    },id,b.ctx)
    b.set("splitOffCount",JsonPrimitive(b.num("splitOffCount")+count))
    val name = sourceNameForSplit(source,language)
    return listOf(child,b.edited(),b.history(listOf(PlantLine("SplitOff","Split $count off into its own propagation",historyNumber(count))),day),
        b.history(listOf(PlantLine("SplitOffFrom","Split off from $name",historyText(name))),day,id))
}

data class RemovedBatchEntry(val cleared:List<PropagationMilestone>,val writes:List<RecordWrite>)

internal fun removeBatchEntry(row:RawRecord?,entry:RawRecord,stored:List<RawRecord>,role:CollectionRole,c:WriteContext):RemovedBatchEntry {
    require(c.space.owner == RecordOwner.Collection && HelperSync.maySend("timeline",entry.json,c.createdBy.orEmpty(),role)); listOf(entry).scoped(c,"timeline")
    if (row != null) listOf(row).scoped(c,"propagations")
    val e = entry.data; require(e.idAt("id") == entry.key.id)
    validateRemovalEntry(e, c)
    val isBatch = e.webField("subjectType")?.let {
        outcomeEnum<SubjectType>(it)
    } == SubjectType.Propagation.name
    val b = row?.takeIf { isBatch && it.live(c) && e.idAt("subjectId") == it.key.id }?.let { OutcomeBatch(it,CollectionRole.Editor,c) }
    val cleared = linkedSetOf<PropagationMilestone>()
    // A note, photo or measurement can come back through a correction. Even stray lines on
    // those entries can't own the batch's dates.
    if (b != null && entry.live(c) && outcomeEnum<TimelineKind>(e.webField("kind")) == TimelineKind.Change.name &&
        outcomeEnum<TimelineEvent>(e.webField("event"), tolerant = true) != TimelineEvent.Measured.name &&
        !TimelineEvent.Measured.name.equals(e.text("event"), ignoreCase = true)) {
        val rawLines = e.webField("lines")
        val observations = if (rawLines != null && rawLines != JsonNull) {
            require(rawLines is JsonArray)
            rawLines.mapNotNull { item ->
                if (item == JsonNull) return@mapNotNull null
                val line = item.jsonObject; val key = line.webText("key") ?: return@mapNotNull null
                val args = line.webField("args")?.takeUnless { it == JsonNull } ?: return@mapNotNull null
                require(args is JsonArray)
                for (member in args) require(member == JsonNull || member is JsonObject)
                val number = (args.singleOrNull() as? JsonObject)?.webField("number")
                storedDecimal(number)?.let { key to it }
            }
        } else {
            e.webText("text").orEmpty().split('\n').mapNotNull { text ->
                val m = Regex("""First (root|leaf) on day (-?[0-9]+(?:\.[0-9]+)?)""").matchEntire(text) ?: return@mapNotNull null
                val n = runCatching { storedDecimal(JsonPrimitive(m.groupValues[2].trim())) }.getOrNull() ?: return@mapNotNull null
                (if(m.groupValues[1]=="leaf") "FirstLeafOnDay" else "FirstRootOnDay") to n
            }
        }
        for ((key,n) in observations) {
            val m = when(key) { "FirstLeafOnDay" -> PropagationMilestone.FirstLeaf; "FirstRootOnDay" -> PropagationMilestone.FirstRoot; else -> continue }
            val field = if(m == PropagationMilestone.FirstRoot) "firstRootOn" else "firstLeafOn"
            val date = b.str(field)?.let(LocalDate::parse) ?: continue
            if (maxOf(0,b.started.daysUntil(date)).toString() == n) cleared += m
        }
        if (cleared.isNotEmpty()) authorize(c,role,"propagations")
        for (m in cleared) b.setDay(if(m == PropagationMilestone.FirstRoot) "firstRootOn" else "firstLeafOn",null)
    }
    val photos = photosOf(e,stored,role,c)
    val losesCover = b != null && role == CollectionRole.Editor && photos.any { it.key.id == b.data.idAt("coverPhotoId") }
    return RemovedBatchEntry(cleared.toList(),buildList {
        val going = photos.map { remove(it,c) } + listOfNotNull(entry.takeIf { it.live(c) }?.let { remove(it,c) })
        val deleted = if (photos.isEmpty()) going else deletedTogether(going,c)
        addAll(deleted.take(photos.size))
        if (losesCover) b.set("coverPhotoId",JsonNull)
        // Losing only its cover doesn't have the batch checked, so one with an older fault can still lose the entry
        if (cleared.isNotEmpty()) add(b!!.edited())
        else if (losesCover) add(edit(b.raw,JsonObject(b.fields),c))
        addAll(deleted.drop(photos.size))
        if (role == CollectionRole.Editor)
            addAll(MeasurementWrites(c,role).removeForEntry(entry.key.id,stored.filter { it.key.kind == "measurements" }))
    })
}

private fun photosOf(entry:JsonObject,stored:List<RawRecord>,role:CollectionRole,c:WriteContext):List<RawRecord> {
    val ids = (entry.webField("photoIds") as? JsonArray).orEmpty().mapNotNull { guid(it.string) }.distinct()
    val rows = stored.filter { it.key.kind == "photos" }.scoped(c,"photos").associateBy { it.key.id }
    return ids.mapNotNull(rows::get).filter { it.live(c) && HelperSync.maySend("photos",it.json,c.createdBy.orEmpty(),role) }
}
