package app.stikling.core.crosses

import app.stikling.core.model.DotNetText
import app.stikling.core.model.DotNetEnum
import app.stikling.core.sellers.SellerChoice
import app.stikling.core.sellers.SellerKind
import app.stikling.core.sellers.SellerWrites
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.daysUntil
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

/** Defaults do not write records. The screen keeps the draft until its route changes or the user saves. */
object BreedingForms {
    private enum class Method { Brush, ByHand, Other }

    /** Display values shared by dropdowns and the read-only snapshot in a confirmation.
     * They never change the draft or rewrite the stored record. */
    fun displayedAmount(fields: JsonObject, field: String, language: String): String? =
        breedingAmountNumber(fields.webField(field))?.let { if (language.startsWith("da")) it.replace('.', ',') else it }

    /** Compare references as GUIDs, without recasing the saved field or the editing draft. */
    fun referenceId(fields: JsonObject, field: String): String? = guid(fields.webField(field).string)

    data class LotStart(val fields: JsonObject, val derived: CrossLotDraft? = null, val redirect: String? = null)

    fun newCross(pages: BreedingPages, today: LocalDate, pod: String?, donor: String?, stored: String?): JsonObject {
        var fields = buildJsonObject {
            put("pollinatedOn", today.toString())
            listOf("podParent" to pod,"pollenParent" to donor).forEach { (field,id) ->
                pages.plantOptions.firstOrNull { it.key.id == guid(id) }?.let {
                    put(field + "PlantId", it.key.id); put(field + "Name", pages.plantName(it))
                }
            }
        }
        pages.storedPollen(null).firstOrNull { it.raw.key.id == guid(stored) }?.let {
            fields = JsonObject(fields + pickPollen(it) + ("pollenIsStored" to JsonPrimitive(true)))
        }
        return fields
    }

    /** Clearing the stored sample does not erase the parents the user already typed. */
    fun pickPollen(sample: BreedingPollen?) = buildJsonObject {
        put("pollenId", sample?.raw?.key?.id)
        val r = sample?.raw ?: return@buildJsonObject
        if (r.ref("fromPlantId") != null || r.word("fromName").clean() != null) {
            put("pollenParentPlantId", r.ref("fromPlantId")); put("pollenParentName", r.word("fromName"))
        }
    }

    fun setStored(stored: Boolean) = buildJsonObject {
        put("pollenIsStored", stored); if (!stored) put("pollenId",JsonNull)
    }

    /** The three ParentPicker fields share one ID/name choice, including the saved label when the plant is gone. */
    fun parentNameField(idField: String): String = when (idField) {
        "podParentPlantId" -> "podParentName"
        "pollenParentPlantId" -> "pollenParentName"
        "fromPlantId" -> "fromName"
        else -> error("Not a parent field")
    }

    fun parentOptions(pages: BreedingPages, fields: JsonObject, idField: String, missing: String,
                      elsewhere: (String, String?) -> String = { name, _ -> name }): List<Pair<String, String>> {
        val options = pages.plantOptions.map { plant ->
            val name = pages.plantName(plant)
            val label = if (plant.data.seedField("livesElsewhere") == JsonPrimitive(true))
                elsewhere(name, plant.data.seedField("livesWith").string.clean()) else name
            plant.key.id to label
        }
        val id = guid(fields.seedField(idField).string) ?: return options
        return if (options.any { it.first == id }) options else
            listOf(id to (fields.seedField(parentNameField(idField)).string.clean() ?: missing)) + options
    }

    fun chooseParent(pages: BreedingPages, fields: JsonObject, idField: String, chosen: String?): JsonObject {
        val name = parentNameField(idField)
        val newId = guid(chosen)
        val plant = pages.plantOptions.firstOrNull { it.key.id == newId }
        // The missing plant stays selected until explicitly replaced or cleared.
        if (plant == null && newId != null && newId == guid(fields.seedField(idField).string)) return JsonObject(emptyMap())
        return buildJsonObject {
            put(idField, plant?.key?.id)
            put(name, plant?.let(pages::plantName))
            if (idField == "fromPlantId" && plant != null) {
                put("genus", plant.word("genus")); put("species", pages.knownSpecies(plant))
            }
        }
    }

    fun canTypeParent(fields: JsonObject, idField: String) = fields.seedField(idField).string == null

    fun pollenPlantChanged(pages: BreedingPages, id: String?) = buildJsonObject {
        put("fromPlantId", guid(id))
        pages.plantOptions.firstOrNull { it.key.id == guid(id) }?.let {
            put("genus", it.word("genus")); put("species", pages.knownSpecies(it))
        }
    }

    fun newPollen(pages: BreedingPages, today: LocalDate, plant: String?) = buildJsonObject {
        put("collectedOn", today.toString())
        pages.plantOptions.firstOrNull { it.key.id == guid(plant) }?.let {
            pollenPlantChanged(pages, it.key.id).forEach { (key,value) -> put(key,value) }
            put("fromName", pages.plantName(it))
        }
    }

    fun newLot(pages: BreedingPages, today: LocalDate, crossId: String?, another: Boolean): LotStart {
        val cross = pages.crosses.firstOrNull { it.raw.key.id == guid(crossId) }
            ?: return LotStart(buildJsonObject { put("collectedOn",today.toString()) })
        val made = CrossWrites.lotFromCross(cross.raw, pages.all("seedLots"), pages.all("plants"))
        if (!another && pages.lots.any { it.raw.key.id == made.id }) return LotStart(made.fields, redirect = made.id)
        return if (!another) LotStart(made.fields, made)
            else LotStart(JsonObject(made.fields + ("usedUpOn" to JsonNull)))
    }

    /** Rebuild the original, deterministic lot opening, not today's defaults from a possibly different book. */
    fun reopenFirstLot(id: String, crossId: String, opening: JsonObject, stored: RawRecord?, space: RecordSpace): LotStart {
        val parent = requireNotNull(referenceId(opening, "crossId"))
        require(parent == guid(crossId) && id == CrossWrites.firstLotId(parent))
        require(stored == null || stored.key == RecordKey(space, SeedRecordKind.Lot.wire, id))
        return LotStart(opening, CrossLotDraft(id, opening, stored, space))
    }

    fun more(kind: SeedRecordKind, fields: JsonObject): Boolean {
        fun present(name: String) = fields.seedField(name)?.takeUnless { it == JsonNull } != null
        fun words(name: String) = fields.seedField(name).string.clean() != null
        return when (kind) {
            SeedRecordKind.Cross -> fields.seedField("method").string?.let { DotNetEnum.parse(it,Method.entries) } != null || fields.seedField("pollenIsStored") == JsonPrimitive(true) ||
                present("bagged") || present("flowersPollinated") || words("note")
            SeedRecordKind.Pollen -> words("amount") || present("usedUpOn") || words("note")
            else -> false
        }
    }

    fun save(kind: SeedRecordKind, prior: RawRecord?, edited: JsonObject, context: WriteContext, role: CollectionRole): RecordWrite {
        require(kind != SeedRecordKind.Lot) { "Use the lot action to resolve its seller." }
        val clean = cleaned(kind, prior, edited)
        return CrossWrites.save(kind, prior, clean, context, role)
    }

    /** Returns the displayed model errors in order; CrossWrites still verifies the actual write. */
    fun errors(kind: SeedRecordKind, record: RawRecord?, changes: JsonObject, today: LocalDate): List<String> {
        require(record == null || record.key.kind == kind.wire)
        return errorKeys(kind,record,changes,today.toString())
    }

    private fun errorKeys(kind: SeedRecordKind, record: RawRecord?, edited: JsonObject, today: String): List<String> = buildList {
        fun value(k: String) = edited.seedField(k) ?: record?.data?.seedField(k)
        fun text(k: String) = value(k).string
        fun blank(k: String) = text(k)?.let(DotNetText::trim).isNullOrEmpty()
        fun count(k: String): Int? {
            val raw = value(k)?.takeUnless { it == JsonNull } ?: return null
            return (raw as? JsonPrimitive)?.intOrNull ?: run { add(if (k == "flowersPollinated" || k == "podsSet") k else "count"); null }
        }
        fun future(k: String) { if (text(k)?.let { it > today } == true) add("future") }
        fun ordered(first: String, last: String, key: String) {
            val a = text(first); val b = text(last)
            if (a != null && b != null && b < a) add(key)
        }
        fun amount(k: String) { if (!validAmount(value(k))) add("amount") }
        when (kind) {
            SeedRecordKind.Cross -> {
                if (blank("podParentName") && text("podParentPlantId") == null) add("need_pod_parent")
                if (blank("pollenParentName") && text("pollenParentPlantId") == null) add("need_pollen_parent")
                future("pollinatedOn"); ordered("pollinatedOn", "seedRipeOn", "ripe_before_pollinated")
                if (count("flowersPollinated")?.let { it !in 1..100000 } == true ||
                    count("podsSet")?.let { it !in 0..100000 } == true) add("count")
                amount("seedAmount")
            }
            SeedRecordKind.Lot -> {
                if (blank("genus") && blank("source") && text("crossId") == null && text("sellerId") == null) add("lot_needs_name")
                future("collectedOn"); amount("amount")
            }
            SeedRecordKind.Test -> {
                if (text("seedLotId").let { it == null || it == "00000000-0000-0000-0000-000000000000" }) add("test_needs_lot")
                future("testedOn")
                val sown = count("sown") ?: 0; val up = count("cameUp") ?: 0
                if (sown < 1) add("test_sown")
                if (up < 0 || up > sown) add("test_came_up")
            }
            SeedRecordKind.Pollen -> {
                if (blank("fromName") && text("fromPlantId") == null) add("pollen_needs_plant")
                future("collectedOn"); ordered("collectedOn", "usedUpOn", "used_before_collected")
                if ((text("amount")?.length ?: 0) > 80) add("amount_too_long")
            }
        }
    }

    /** Validate the entered token before rounding it for storage or comparing two versions. */
    internal fun validAmount(value: JsonElement?): Boolean {
        if (value == null || value == JsonNull) return true
        val n = breedingAmountNumber(value) ?: return false
        val whole = n.substringBefore('.')
        val raw = (value as JsonPrimitive).content
        // At the upper boundary Utf8JsonReader rounds 1000000 + 5e-23 upwards, while
        // the stored-decimal helper can keep the exact midpoint at one million.
        val digits = raw.substringBefore('e',raw).substringBefore('E').removePrefix("+").replace(".","").trimStart('0')
        val upperMidpoint = n == "1000000" && digits.startsWith("1000000") &&
            digits.drop(7).take(23).padEnd(23,'0') >= "00000000000000000000005"
        return !n.startsWith('-') && n != "0" && !upperMidpoint &&
            (whole.length < 7 || whole == "1000000" && '.' !in n)
    }

    private fun cleaned(kind: SeedRecordKind, prior: RawRecord?, edited: JsonObject): JsonObject {
        fun value(key: String) = edited[key] ?: prior?.data?.seedField(key)
        val texts = when (kind) {
            SeedRecordKind.Cross -> listOf("name","podParentName","pollenParentName","note")
            SeedRecordKind.Lot -> listOf("genus","species","cultivar","note")
            SeedRecordKind.Pollen -> listOf("fromName","genus","species","amount","note")
            SeedRecordKind.Test -> listOf("note")
        }
        return buildJsonObject {
            edited.forEach { (k,v) -> put(k,v) }
            for (k in texts) value(k)?.let {
                put(k, if (it == JsonNull) null else requireNotNull(it.string) { "Invalid text in " + k }.clean())
            }
            val amount = if (kind == SeedRecordKind.Cross) "seedAmount" else "amount"
            if (kind == SeedRecordKind.Cross || kind == SeedRecordKind.Lot) {
                val unit = amount + "Unit"
                if (value(amount)?.takeUnless { it == JsonNull } != null && value(unit)?.takeUnless { it == JsonNull } == null) put(unit,"Seeds")
            }
        }
    }

    /** Caller applies the returned writes in order in the same collection. */
    fun saveLot(pages: BreedingPages, prior: RawRecord?, start: LotStart?, edited: JsonObject, source: String?,
                context: WriteContext, role: CollectionRole): List<RecordWrite> {
        require(context.space == pages.space && start?.redirect == null)
        val f = cleaned(SeedRecordKind.Lot, prior, JsonObject(start?.fields.orEmpty() + edited))
        val cross = (f["crossId"] ?: prior?.data?.seedField("crossId")).string
        val sellerId = (f["sellerId"] ?: prior?.data?.seedField("sellerId")).string
        // TypedSeller.StoreAsync: an explicit id survives duplicate names and out-of-order sync.
        // Only a new text choice (the picker clears sellerId when typing) is resolved by name.
        val choice = when {
            sellerId != null -> {
                val seller = pages.seller(sellerId)
                SellerChoice(seller?.key?.id ?: sellerId, seller?.word("name") ?: source.clean(), emptyList())
            }
            cross != null -> SellerChoice(pages.knownSeller(source)?.key?.id, source.clean(), emptyList())
            else -> SellerWrites(pages.all("sellers"), context, role).choose(source, SellerKind.Shop)
        }
        val fields = buildJsonObject {
            f.forEach { (k,v) -> put(k,v) }
            put("sellerId", choice.sellerId)
            put("source", choice.source)
        }
        val write = start?.derived?.let { CrossWrites.saveLotFromCross(it,fields,context,role) }
            ?: CrossWrites.save(SeedRecordKind.Lot,prior,fields,context,role)
        return choice.writes + write
    }

    private fun requireLive(row: RawRecord) = require(row.isLiveForLinks())
    fun setOutcome(cross: RawRecord, took: Boolean, context: WriteContext, role: CollectionRole): RecordWrite {
        requireLive(cross)
        return CrossWrites.save(SeedRecordKind.Cross,cross,buildJsonObject { put("outcome",if (took) "Took" else "DidNotTake") },context,role)
    }
    fun setUsedUp(lot: RawRecord, used: Boolean, today: LocalDate, context: WriteContext, role: CollectionRole): RecordWrite {
        requireLive(lot)
        return CrossWrites.save(SeedRecordKind.Lot,lot,buildJsonObject { put("usedUpOn",if (used) today.toString() else null) },context,role)
    }
    fun addTest(lot: RawRecord, day: LocalDate, sown: Int?, cameUp: Int?, note: String?, context: WriteContext, role: CollectionRole): RecordWrite {
        require(lot.key.kind == "seedLots" && lot.key.space == context.space)
        requireLive(lot)
        return CrossWrites.save(SeedRecordKind.Test,null,buildJsonObject {
            put("seedLotId",lot.key.id); put("testedOn",day.toString()); put("sown",sown ?: 0); put("cameUp",cameUp ?: -1); put("note",note.clean())
        },context,role)
    }
    fun delete(kind: SeedRecordKind, row: RawRecord?, confirmed: String?, context: WriteContext, role: CollectionRole): List<RecordWrite> =
        if (row != null && guid(confirmed) == row.key.id) CrossWrites.delete(kind,row,context,role) else emptyList()

    /** The quantity determines the resource; unlike currency, a month in this label is 30.4 days. */
    data class PollenAge(val unit: String, val count: Int)
    fun pollenAge(collected: LocalDate, today: LocalDate): PollenAge {
        val days = maxOf(0,collected.daysUntil(today))
        if (days == 0) return PollenAge("today",0)
        if (days <= 14) return PollenAge("days",days)
        if (days < 60) return PollenAge("weeks",days/7)
        val months = maxOf(2,kotlin.math.round(days/30.4).toInt())
        return if (months >= 24) PollenAge("years",months/12) else PollenAge("months",months)
    }

    fun testPercent(test: RawRecord): Int {
        val sown = test.number("sown"); val up = test.number("cameUp").toLong()
        if (sown <= 0) return 0
        return ((200L * up + if (up >= 0) sown else -sown) / (2L * sown)).toInt()
    }
}
