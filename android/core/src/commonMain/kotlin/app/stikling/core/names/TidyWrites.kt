package app.stikling.core.names

import app.stikling.core.tidy.checkTidyReferences
import app.stikling.core.tidy.tidyDisputedDeletion
import app.stikling.core.tidy.tidyDoseIds
import app.stikling.core.tidy.tidyReferencedTags
import app.stikling.core.tidy.tidyTags
import app.stikling.core.storage.isWebField
import app.stikling.core.measurements.*
import app.stikling.core.feeds.checkTidyCatalogue
import app.stikling.core.model.*
import app.stikling.core.plantform.PlantRow
import app.stikling.core.plantform.PlantRecordRules
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.webField
import app.stikling.core.plantform.formStamp
import app.stikling.core.sync.CollectionRole
import app.stikling.core.stock.storedDecimal
import app.stikling.core.sellers.sellerValidationView
import app.stikling.core.sync.wireJson
import app.stikling.core.sync.guid
import app.stikling.core.today.*
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

data class TidyResult(val removed: Boolean, val writes: List<RecordWrite>)

object TidyWrites {
    fun notTheSame(rows: List<RawRecord>, first: String, second: String, c: WriteContext, role: CollectionRole): RecordWrite {
        authorize(c,role,"putOffs")
        val key="tidy:same:"+listOf(first,second).map{requireNotNull(guid(it))}.sorted().joinToString(":")
        val uid=PutOffs.id(key)
        val old = rows.scoped(c, "putOffs").singleOrNull { it.key.id == uid }
        if (old == null)
            return makeRecord("putOffs", { put("key", key); put("until", "9999-12-31") }, uid, c)
        if (old.live(c)) return edit(old, buildJsonObject { put("until", "9999-12-31") }, c)

        // The repository hides tombstones. C# recreates this pair with today's clock.
        // Apply its data to the existing wire row so that a newer client's extra fields survive.
        val stamp = JsonPrimitive(formStamp(c.now))
        val fresh = buildJsonObject {
            put("key", key); put("until", "9999-12-31"); put("createdAt", stamp)
            put("updatedAt", stamp); put("deletedAt", JsonNull)
        }
        return RecordWrite.Edit(old.key, buildList {
            for ((field, value) in fresh) {
                val same = if (field == "createdAt" || field == "updatedAt")
                    old.data.instant(field, c) == app.stikling.core.sync.timestamp(stamp.content,c.zone)
                else old.data.webField(field) == value
                if (same) continue
                val keys = old.data.keys.filter { it.isWebField(field) }
                keys.dropLast(1).forEach { add(JsonEdit.Remove(listOf(JsonStep.Field(it)))) }
                add(JsonEdit.Set(listOf(JsonStep.Field(keys.lastOrNull() ?: field)), value))
            }
        })
    }

    private fun RawRecord.mayRefer(c: WriteContext) = live(c) || tidyDisputedDeletion(c.zone)

    fun removeTag(plants: List<RawRecord>, views: List<RawRecord>, intervals: List<RawRecord>, tag: String?, c: WriteContext, role: CollectionRole): TidyResult {
        authorize(c,role,"plants")
        val key=cleanTag(tag)?.let(DotNetText::ignoreCaseKey)
        val savedTags = tidyReferencedTags(views.scoped(c,"savedViews").onEach(RawRecord::checkTidyReferences).filter { it.mayRefer(c) },
            intervals.scoped(c,"careIntervals").onEach(RawRecord::checkTidyReferences).filter { it.mayRefer(c) })
        if (savedTags == null || key in savedTags) return TidyResult(false,emptyList())
        val changes=mutableListOf<Pair<RawRecord,List<String>>>()
        for(row in plants.scoped(c,"plants").onEach(RawRecord::checkTidyReferences).filter{it.mayRefer(c)}) {
            val tags=row.data.tidyTags()
            if(key==null || tags.none{DotNetText.ignoreCaseKey(it)==key}) continue
            if (row.tidyDisputedDeletion(c.zone)) return TidyResult(false,emptyList())
            val status=row.data.webField("status")?.let { v ->
                val p=requireNotNull(v as? JsonPrimitive)
                if (p.isString) requireNotNull(DotNetEnum.parse(p.content,PlantStatus.entries,true)).ordinal else requireNotNull(p.intOrNull)
            } ?: PlantStatus.Active.ordinal
            // A plant that lives elsewhere or is potted in with another still keeps its tags in use.
            if (status==PlantStatus.Active.ordinal)
                return TidyResult(false,emptyList())
            changes.add(row to tags.filterNot{DotNetText.ignoreCaseKey(it)==key}.distinctBy(DotNetText::ignoreCaseKey))
        }
        return TidyResult(true,changes.map { (row,tags) ->
            val field=buildJsonObject{put("tags",JsonArray(tags.map(::JsonPrimitive)))}
            val canonical = validationPlant(row, field)
            val read = RecordReader(c.zone)
            requireNotNull(read.decode<Plant>(canonical))
            require(PlantRecordRules.readable(canonical) &&
                PlantRecordRules.valid(PlantRow(canonical),row.key.id,c.now.toLocalDateTime(c.zone).date))
            edit(row,field,c)
        })
    }

    // Web JSON accepts quoted numbers. Normalize only the validation view; never rewrite them on disk.
    internal fun validationPlant(row: RawRecord, fields: JsonObject): JsonObject {
        val known = PlantRecordRules.changeable + PlantRow.defaults.keys
        val normalized = row.data.toMutableMap()
        for (key in known) row.data.webField(key)?.let { normalized[key] = it }
        for (key in listOf("count","waterAt","quarantineDays","transitionCheckWeeks","dryWeightGrams","wateredWeightGrams")) {
            normalized[key]?.takeUnless { it == JsonNull }?.let {
                val n = requireNotNull((it as? JsonPrimitive)?.content?.toIntOrNull()) { "Invalid "+key }
                normalized[key] = JsonPrimitive(n)
            }
        }
        for (key in listOf("pricePaid","soldPrice","reservoirFillCm","lowestTemperature")) {
            normalized[key]?.takeUnless { it == JsonNull }?.let {
                normalized[key] = wireJson.parseToJsonElement(requireNotNull(storedDecimal(it)))
            }
        }
        for (key in listOf("innerPotId", "outerPotId", "parentPlantId", "pottedWithPlantId"))
            normalized[key]?.takeUnless { it == JsonNull }?.let {
                val text = requireNotNull((it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content)
                normalized[key] = JsonPrimitive(requireNotNull(guid(text)))
            }
        for (key in listOf("acquiredOn","rootsWashedOn","firstWaterRootOn","firstNewLeafOn","transitionSince","dormantSince","quarantinedSince","parentPlantId","pottedWithPlantId","collectionNumber","genus","species","nickname"))
            normalized[key]?.let { require(PlantRecordRules.fits(key,it)) { "Invalid "+key } }
        return sellerValidationView(JsonObject(normalized+fields),true)
    }

    fun removeProduct(products: List<RawRecord>, careLogs: List<RawRecord>, propagationCareLogs: List<RawRecord>,
                      feeds: List<RawRecord>, supplies: List<RawRecord>, mixings: List<RawRecord>, productId: String,
                      c: WriteContext, role: CollectionRole): TidyResult {
        authorize(c,role,"products")
        val key=requireNotNull(guid(productId))
        val target=products.scoped(c,"products").onEach { it.checkTidyCatalogue(c.zone) }
            .singleOrNull { it.key.id == key && it.live(c) }
        val doses=careLogs.scoped(c,"careLogs") + propagationCareLogs.scoped(c,"propagationCareLogs") +
            feeds.scoped(c,"feeds") + mixings.scoped(c,"feedMixings")
        val doseIds=doses.onEach(RawRecord::checkTidyReferences).filter { it.mayRefer(c) }.flatMap { it.tidyDoseIds() }
        val supplyIds=supplies.scoped(c,"supplies").onEach(RawRecord::checkTidyReferences).filter{it.mayRefer(c)}.map { it.data.idAt("productId") }
        val unused=target!=null && key !in doseIds && key !in supplyIds
        return TidyResult(unused, if(unused) listOf(remove(target,c)) else emptyList())
    }

    fun removeMix(mixes: List<RawRecord>, plants: List<RawRecord>, propagations: List<RawRecord>, batches: List<RawRecord>, mixId: String,
                  c: WriteContext, role: CollectionRole): TidyResult {
        authorize(c,role,"soilMixes")
        val key=requireNotNull(guid(mixId))
        val target=mixes.scoped(c,"soilMixes").onEach { it.checkTidyCatalogue(c.zone) }
            .singleOrNull { it.key.id == key && it.live(c) }
        val references=(plants.scoped(c,"plants")+propagations.scoped(c,"propagations")+batches.scoped(c,"soilBatches")).onEach(RawRecord::checkTidyReferences).filter{it.mayRefer(c)}.map{it.data.idAt("soilMixId")}
        val unused=target!=null && key !in references
        return TidyResult(unused,if(unused) listOf(remove(target,c)) else emptyList())
    }
}
