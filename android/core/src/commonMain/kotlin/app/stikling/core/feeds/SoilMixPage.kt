package app.stikling.core.feeds

import app.stikling.core.care.enumCode
import app.stikling.core.care.flag
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.model.displayNameOrder
import app.stikling.core.stock.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeletedByNameOnly
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.text.shownNumber
import app.stikling.core.today.displayName
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*


data class SoilSupply(val id: String, val name: String?, val kind: StockKind?, val unit: StockUnit?)
data class SoilPlant(val id: String, val name: String)
data class SoilMixingLine(val record: RawRecord, val day: LocalDate, val litres: String)
data class SoilBatchLine(val record: RawRecord, val day: LocalDate, val usedUp: Boolean, val mixings: List<SoilMixingLine>) {
    val litres = mixings.fold("0") { sum, line -> SoilNumbers.sum(sum, line.litres) }
}
data class SoilIngredient(val name: String?, val amount: String?, val supplyId: String?)
data class SoilStockLine(val supply: SoilSupply, val what: String, val amount: String?, val showWhat: Boolean)

/** An edit draft keeps the raw record for saving fields from newer versions. The displayed values read the web spellings. */
class SoilMixDraft(val raw: JsonObject = JsonObject(emptyMap())) {
    private val fields = feedForm("soilMixes", raw, emptyMap(), false)
    val name = fields.text("name")
    val notes = fields.text("notes")
    val unit = fields.getValue("unit").jsonPrimitive.content
    val retiredOn = fields.text("retiredOn")?.let(LocalDate::parse)
    val ingredients = fields.getValue("ingredients").jsonArray.map { it.jsonObject.let { o ->
        SoilIngredient(o.text("name"), storedDecimal(o.webField("amount")), o.idAt("supplyId"))
    } }
    internal val named = ingredients.filter { DotNetText.trim(it.name.orEmpty()).isNotEmpty() }
    val total get() = ingredients.fold("0") { sum, i -> SoilNumbers.sum(sum, i.amount ?: "0") }
    val percentAddsUp get() = unit != "Percent" || total == "100"
    /** What is in it in one line, with the amounts as [language] writes them. */
    fun recipe(language: String) = named.joinToString(", ") {
        val n = DotNetText.trim(it.name.orEmpty())
        val a = it.amount?.let { amount -> shownNumber(SoilNumbers.round(amount, 2), language) }
        when { a == null -> n; unit == "Parts" -> a + " × " + n; unit == "Percent" -> n + " " + a + "%"; else -> n }
    }
    fun shares(litres: String): List<String>? {
        val vol = requireNotNull(storedDecimal(JsonPrimitive(litres)))
        if (vol == "0" || vol.startsWith("-") || unit == "None" || named.isEmpty() || named.any { it.amount == null }) return null
        val sum = named.fold("0") { acc, i -> SoilNumbers.sum(acc, i.amount!!) }
        if (sum == "0" || sum.startsWith("-")) return null
        return named.map { SoilNumbers.divide(SoilNumbers.times(vol, it.amount!!), sum) }
    }
    val canMeasure get() = shares("1") != null
}
data class SoilUse(val record: RawRecord, val mix: SoilMixDraft, val plantCount: Int, val plants: List<SoilPlant>,
                   val cuttings: Int, val batches: List<SoilBatchLine>) {
    val affected get() = plantCount + cuttings
    val showCopy get() = affected > 0
}

class SoilMixPage(val mixes: List<SoilUse>, val suggestions: List<String>, private val allSupplies: List<SoilSupply>,
                  private val order: Comparator<String>) {
    val supplies = allSupplies.filter { DotNetText.trim(it.name.orEmpty()).isNotEmpty() }.sortedWith { a,b -> order.compare(a.name!!, b.name!!) }
    fun suggested(name: String?): String? {
        val text = DotNetText.trim(name.orEmpty())
        if (text.isEmpty()) return null
        return supplies.filter { order.compare(DotNetText.trim(it.name.orEmpty()), text) == 0 }
            .minWithOrNull(compareBy<SoilSupply>({ it.kind != StockKind.Mixing }, { it.id }))?.id
    }
    fun links(mix: SoilMixDraft) = mix.ingredients.map { i -> i.supplyId?.takeIf { id -> supplies.any { it.id == id } } ?: suggested(i.name) }
    fun stockCheck(mix: SoilMixDraft, litres: String): List<SoilStockLine> {
        val shares = mix.shares(litres)
        return mix.named.mapIndexedNotNull { n, i ->
            val s = allSupplies.firstOrNull { it.id == i.supplyId } ?: return@mapIndexedNotNull null
            val amount = shares?.get(n)?.let {
                when (s.unit) {
                    StockUnit.Litres -> SoilNumbers.round(it, 3)
                    StockUnit.Millilitres -> SoilNumbers.round(SoilNumbers.times(it, "1000"), 3)
                    else -> null
                }
            }
            val what = DotNetText.trim(i.name.orEmpty())
            val display = DotNetText.trim(s.name.orEmpty())
            SoilStockLine(s.copy(name = display),what,amount,order.compare(what, display) != 0)
        }
    }
}

object SoilMixPageLoader {
    private val kinds = listOf("soilMixes", "plants", "propagations", "soilBatches", "batchMixings", "supplies")
    suspend fun load(store: RecordStore, space: RecordSpace, role: CollectionRole, language: String, zone: TimeZone,
                     commonIngredients: List<String>): SoilMixPage {
        require(space.owner == RecordOwner.Collection && role == CollectionRole.Editor)
        return read(kinds.associateWith { store.list(space, it) }, role, language, zone, commonIngredients)
    }
    internal fun read(rows: Map<String,List<RawRecord>>, role: CollectionRole, language: String, zone: TimeZone,
                      commonIngredients: List<String>): SoilMixPage {
        require(role == CollectionRole.Editor)
        val order = displayNameOrder(language.substringBefore('-').equals("da", true))
        fun live(k: String) = rows[k].orEmpty().filter {
            if (k in setOf("soilMixes", "soilBatches", "batchMixings")) it.checkSoilInput(zone)
            it.data.text("deletedAt") == null && !it.data.isDeletedByNameOnly()
        }
        fun day(d: JsonObject) = d.text("mixedOn")?.let(LocalDate::parse) ?: MIN_DAY
        val mixRows = live("soilMixes").map { it to SoilMixDraft(it.data) }
        val suggestions = (commonIngredients + mixRows.flatMap { (_,m) -> m.named.map { DotNetText.trim(it.name.orEmpty()) } })
            .distinctBy(DotNetText::ignoreCaseKey)
        val supplies = live("supplies").map {
            SoilSupply(it.key.id, it.data.text("name"), it.data.enumOrNull<StockKind>("kind"), it.data.enumOrNull<StockUnit>("unit"))
        }
        val livePlants = live("plants")
        val statuses = livePlants.associate { row ->
            row.key.id to (row.data.enumCode<PlantStatus>("status", nullable = false) ?: PlantStatus.Active.ordinal)
        }
        val plants = livePlants.filter { !it.data.flag("livesElsewhere") }.groupBy { it.data.idAt("soilMixId") }
        val cuttings = live("propagations").filter { row ->
            val stage = row.data.enumCode<PropagationStage>("stage", nullable = false) ?: PropagationStage.Started.ordinal
            stage != PropagationStage.Done.ordinal && stage != PropagationStage.Failed.ordinal
        }.groupingBy { it.data.idAt("soilMixId") }.eachCount()
        val byBatch = live("batchMixings").sortedWith(compareBy<RawRecord>({ day(it.data) }, { it.time("createdAt", zone) }, { it.key.id }))
            .groupBy { it.data.idAt("batchId") }
        val byMix = live("soilBatches").distinctBy { it.key.id }
            .sortedWith(compareByDescending<RawRecord> { day(it.data) }.thenByDescending { it.time("createdAt",zone) }.thenBy { it.key.id })
            .groupBy { it.data.idAt("soilMixId") }
        val mixes = mixRows.map { (row,mix) ->
            val using = plants[row.key.id].orEmpty()
            val listed = using.filter { statuses[it.key.id] == PlantStatus.Active.ordinal && it.data.idAt("pottedWithPlantId") == null }
                .map { p -> val d = p.data
                    SoilPlant(p.key.id,Plant(id=p.key.id, nickname=d.text("nickname"), genus=d.text("genus"), species=d.text("species"),
                        cultivar=d.text("cultivar"), nameQualifier=d.enumOrNull<NameQualifier>("nameQualifier"), nameNote=d.text("nameNote")).displayName(language))
                }.sortedWith { a,b -> order.compare(a.name,b.name) }
            val batches = byMix[row.key.id].orEmpty().map { b -> SoilBatchLine(b, day(b.data), b.data.text("usedUpOn") != null,
                byBatch[b.key.id].orEmpty().map { SoilMixingLine(it, day(it.data), storedDecimal(it.data.webField("litres")) ?: "0") }) }
            SoilUse(row,mix,using.size,listed,cuttings[row.key.id] ?: 0,batches)
        }.sortedWith { a,b ->
            val retired = (a.mix.retiredOn != null).compareTo(b.mix.retiredOn != null)
            when {
                retired != 0 -> retired
                a.mix.name == null -> if (b.mix.name == null) 0 else -1
                b.mix.name == null -> 1
                else -> order.compare(a.mix.name,b.mix.name)
            }
        }
        return SoilMixPage(mixes, suggestions, supplies, order)
    }
}
