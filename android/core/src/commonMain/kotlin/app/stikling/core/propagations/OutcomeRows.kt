package app.stikling.core.propagations

import app.stikling.core.measurements.*
import app.stikling.core.measurements.text as webText
import app.stikling.core.model.*
import app.stikling.core.plantform.formText
import app.stikling.core.stock.compareDecimal
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

internal val batchFields = ("nickname collectionNumber genus species cultivar nameQualifier nameNote parentPlantId seedLotId parentIsGuess " +
    "source sellerId arrivedIn verdict verdictReason verdictRating arrivalProblems arrivalNote type medium soilMixId soilBatchId container " +
    "containerPotId placeId experiment startedOn rootedOn finishedOn firstRootOn firstLeafOn seedsGerminated firstGerminatedOn cormSizeMm " +
    "rootingAids driedForHours waterChangeDays initialCount pottedUpCount failedCount givenAwayCount splitOffCount splitFromId stage notes " +
    "traits sitterNote coverPhotoId hiddenFromPublicPage dormantSince attention attentionLater spareCount").split(" ")
private val batchRowNames = (batchFields + listOf("createdAt", "updatedAt", "deletedAt")).toSet()

/** A stored batch under the names the writes use, the way the web reads it. Write it with `setEdits`. */
internal fun JsonObject.asBatchRead(): JsonObject = inAnyCase(batchRowNames)

/** The shared row edit drops older spellings of a field. Sync reads two by their exact names, so those stay. */
internal fun RecordWrite.Edit.keepingSyncNames(): RecordWrite.Edit {
    val sets = edits.filterIsInstance<JsonEdit.Set>()
    return RecordWrite.Edit(key, edits.map { change ->
        val name = (change.path.single() as JsonStep.Field).name
        if (change !is JsonEdit.Remove || (name != "updatedAt" && name != "deletedAt")) change
        else JsonEdit.Set(change.path,
            sets.first { (it.path.single() as JsonStep.Field).name.equals(name, ignoreCase = true) }.value)
    })
}

private val nullableCounts = setOf("seedsGerminated","verdictRating","driedForHours","waterChangeDays","spareCount")
private val usedCounts = listOf("pottedUpCount","failedCount","givenAwayCount","splitOffCount")
private enum class VerdictName { Keep, Pass, Undecided }

// Unknown integer enum values survive a web read; only the validation view substitutes a known value.
internal inline fun <reified E:Enum<E>> outcomeEnum(value:JsonElement?, default:String?=null, tolerant:Boolean=false):String? {
    if(value == null) return default
    if(tolerant && (value !is JsonPrimitive || !value.isString)) return null
    require(value is JsonPrimitive && value != JsonNull)
    val raw = DotNetText.trim(value.content)
    val parsed = DotNetEnum.parse(raw,enumValues<E>().toList(),ignoreCase = !tolerant)
    if(parsed != null) return parsed.name
    if(tolerant) return null
    raw.toIntOrNull()?.let { return it.toString() }
    val entries = enumValues<E>()
    return raw.split(',').fold(0) { bits,piece ->
        bits or requireNotNull(entries.firstOrNull { it.name.equals(DotNetText.trim(piece),true) }).ordinal
    }.toString()
}
private fun JsonElement?.intValue(): Int? = this?.takeUnless { it == JsonNull }?.let {
    require(it is JsonPrimitive)
    requireNotNull(it.content.toIntOrNull())
}
private fun fieldsAt(original: JsonObject, names: List<String>) = JsonObject(buildMap {
    for (name in names) original.webField(name)?.let { put(name,it) }
})
// A projection only: edits below are always relative to the original unnormalised row.
internal fun outcomeView(original: JsonObject): JsonObject {
    val data = fieldsAt(original, batchFields + listOf("id","createdAt","updatedAt","deletedAt")).toMutableMap()
    for (key in nullableCounts + usedCounts + "initialCount") if (key in data) {
        require(key in nullableCounts || data[key] != JsonNull)
        data[key] = JsonPrimitive(data[key].intValue())
    }
    data["stage"]=JsonPrimitive(outcomeEnum<PropagationStage>(data["stage"],"Started"))
    data["type"]=JsonPrimitive(outcomeEnum<PropagationType>(data["type"],"Cutting"))
    data["medium"]=JsonPrimitive(outcomeEnum<GrowingMedium>(data["medium"],"Water"))
    if ("nameQualifier" in data) data["nameQualifier"]=JsonPrimitive(outcomeEnum<NameQualifier>(data["nameQualifier"],tolerant=true))
    if ("verdict" in data) data["verdict"]=JsonPrimitive(outcomeEnum<VerdictName>(data["verdict"],tolerant=true))
    for (k in batchFields.filter { it.endsWith("Id") }) if (k in data) data[k] = JsonPrimitive(original.idAt(k))
    for (k in listOf("hiddenFromPublicPage","parentIsGuess")) if (k in data) data[k] = JsonPrimitive(requireNotNull(original.bool(k)))
    for (k in listOf("nickname","collectionNumber","genus","species","cultivar","nameNote","container","source","verdictReason"))
        if (k in data) original.webText(k)
    for (k in listOf("rootedOn","finishedOn","firstRootOn","firstGerminatedOn","firstLeafOn","dormantSince","startedOn"))
        if (k in data) original.webText(k)?.let(LocalDate::parse)
    (data["attention"]?.takeUnless { it == JsonNull })?.let {
        require(it is JsonObject); data["attention"] = fieldsAt(it,listOf("reason","since"))
    }
    (data["attentionLater"]?.takeUnless { it == JsonNull })?.let {
        require(it is JsonObject); data["attentionLater"] = fieldsAt(it,listOf("flagSince","from"))
    }
    return JsonObject(data)
}

internal class OutcomeBatch(val raw: RawRecord, role: CollectionRole, val ctx: WriteContext) {
    val today = ctx.now.toLocalDateTime(ctx.zone).date
    init { authorize(ctx,role,"propagations"); listOf(raw).scoped(ctx,"propagations"); require(raw.live(ctx) && raw.data.idAt("id") == raw.key.id) }
    val start = outcomeView(raw.data)
    val fields = mutableMapOf<String, JsonElement>()
    val data get() = JsonObject(start + fields)
    fun num(key:String, default:Int = 0) = data[key].intValue() ?: default
    fun str(key:String) = data.webText(key)
    val started get() = str("startedOn")?.let(LocalDate::parse) ?: LocalDate(1,1,1)
    val remaining get() = num("initialCount",1).toLong() - usedCounts.sumOf { num(it).toLong() }
    val active get() = str("stage") !in setOf("Done","Failed")
    fun set(key:String,value:JsonElement) { if ((data[key] ?: JsonNull) != value) fields[key] = value }
    fun setText(key:String,s:String?) = set(key,JsonPrimitive(s))
    fun setDay(key:String,day:LocalDate?) = setText(key,day?.toString())
    fun syncCounts(day: LocalDate) {
        if (remaining <= 0) {
            setText("stage", if (num("givenAwayCount") > 0 || num("pottedUpCount") > 0) "Done" else "Failed")
            if (str("finishedOn") == null) setDay("finishedOn",day)
            for (key in listOf("dormantSince","attention","attentionLater")) set(key,JsonNull)
        } else if (!active) {
            setText("stage", when { str("rootedOn") != null -> "Rooted"; str("firstRootOn") != null || str("firstGerminatedOn") != null -> "Rooting"; else -> "Started" })
            setDay("finishedOn",null)
        }
    }
    fun edited(): RecordWrite.Edit {
        val d = outcomeView(data)
        require(usedCounts.all { num(it) >= 0 } && num("initialCount",1) > 0 && remaining >= 0)
        val corm = storedDecimal(d["cormSizeMm"])
        if (corm != null) require(!corm.startsWith('-') && corm != "0" && compareDecimal(corm,"200") <= 0)
        val enums = JsonObject(d.filterKeys { it in setOf("stage","medium","type") })
        val view = JsonObject(d + app.stikling.core.sellers.sellerValidationView(enums,plant=false))
        val p = requireNotNull(RecordReader(ctx.zone).decode<Propagation>(view))
        validateBatch(JsonObject(d - "cormSizeMm"), p, false, today)
        return edit(raw,JsonObject(fields),ctx).keepingSyncNames()
    }
    fun date(day:LocalDate?) = (day ?: today).also { require(it in started..today) }
}

internal fun rewordFlag(raw:JsonObject, value:String):JsonObject = JsonObject(buildMap {
    // Preserve extension fields even inside the reminder object. In a duplicate use the last property.
    val actual = raw.keys.lastOrNull { it.equals("reason",true) }
    for ((k,v) in raw) if (!k.equals("reason",true) || k == actual) put(k, if (k == actual) JsonPrimitive(value) else v)
    if (actual == null) put("reason",JsonPrimitive(value))
})
