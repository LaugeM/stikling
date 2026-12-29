package app.stikling.core.fields

import app.stikling.core.plantform.plantAsRead
import app.stikling.core.plantform.updatedPast
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.sellers.sellerPlantEnumView
import app.stikling.core.plantform.PlantRecordRules
import app.stikling.core.plantform.formStamp
import app.stikling.core.plantform.PlantRow
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.time.Instant

data class FieldAddition(val id: String, val writes: List<RecordWrite>)
data class ChangedPlants(val count: Int, val writes: List<RecordWrite>)

/** A rule about choices that was broken. The web has its own message for each, with the limit in it. */
sealed class FieldChoiceRefused(val max: Int) : IllegalArgumentException() {
    class TooLong(max: Int) : FieldChoiceRefused(max)
    class TooMany(max: Int) : FieldChoiceRefused(max)
    class RenameTooLong(max: Int) : FieldChoiceRefused(max)
}

/** A snapshot for one action. Supply all field rows, including tombstones, and the relevant plants. */
class OwnFieldWrites(fields: List<RawRecord>, plants: List<RawRecord>, private val context: WriteContext,
                     private val role: CollectionRole, private val danish: Boolean = false) {
    private val fields = fields.sortedBy { it.key.id }
    private val plants = plants.sortedBy { it.key.id }
    private val names = FieldNames(danish)

    init {
        require(context.space.owner == RecordOwner.Collection)
        for ((rows, kind) in listOf(fields to "ownFields", plants to "plants")) {
            require(rows.all { it.key.space == context.space && it.key.kind == kind })
            require(rows.map { it.key.id }.distinct().size == rows.size)
        }
    }

    private fun allowed(kind: String) {
        require(HelperSync.maySend(kind, "{}", context.createdBy.orEmpty(), role)) { "This role cannot change the collection." }
    }

    private fun JsonObject.text(name: String): String? {
        val x = webField(name) ?: return null
        if (x == JsonNull) return null
        return requireNotNull((x as? JsonPrimitive)?.takeIf { it.isString }?.content) { "Invalid field: " + name }
    }

    private fun JsonObject.flag(name: String): Boolean {
        val x = webField(name) ?: return false
        return requireNotNull((x as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull)
    }

    private fun JsonObject.strings(name: String): List<String> {
        val x = webField(name) ?: return emptyList()
        return requireNotNull(x as? JsonArray).map { v -> requireNotNull((v as? JsonPrimitive)?.takeIf { it.isString }?.content) }
    }

    private data class Definition(val name: String, val kind: FieldKind, val choices: List<String>, val link: Boolean, val several: Boolean)

    private fun RawRecord.definition(): Definition {
        val d = data
        val kind = (d.webField("kind") as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { DotNetEnum.parse(it, FieldKind.entries) }
        return Definition(d.text("name").orEmpty(), kind ?: FieldKind.Text, d.strings("choices"), d.flag("isLink"), d.flag("severalPicks"))
    }

    private fun validate(d: Definition) {
        require(DotNetText.trim(d.name).length in 1..40)
        if (d.choices.any { DotNetText.trim(it).length > 40 }) throw FieldChoiceRefused.TooLong(40)
        require(d.choices.all { DotNetText.trim(it).isNotEmpty() })
        if (d.choices.size > 50) throw FieldChoiceRefused.TooMany(50)
        require(names.distinct(d.choices).size == d.choices.size)
    }

    private fun instant(data: JsonObject, key: String): Instant {
        if (data.webField(key) == null) return MIN_INSTANT
        return requireNotNull(timestamp(data.text(key), context.zone)) { "Invalid timestamp: " + key }
    }

    private fun RawRecord.deleted(): Boolean {
        if (!isDeleted()) return false
        instant(data, "deletedAt")
        return true
    }

    private fun edit(row: RawRecord, updates: Map<String, JsonElement>, deleting: Boolean = false): RecordWrite.Edit {
        val data = row.data
        val pairs = updates.toMutableMap()
        if (!deleting && instant(data, "createdAt") == MIN_INSTANT) pairs["createdAt"] = JsonPrimitive(formStamp(context.now))
        instant(data, "updatedAt")
        val now = JsonPrimitive(updatedPast(data, context))
        pairs["updatedAt"] = now
        if (deleting) pairs["deletedAt"] = now
        return RecordWrite.Edit(row.key, pairs.map { (k, v) -> JsonEdit.Set(listOf(JsonStep.Field(k)), v) })
    }

    private fun changes(before: Definition, after: Definition): Map<String, JsonElement> = buildMap {
        if (before.name != after.name) put("name", JsonPrimitive(after.name))
        if (before.kind != after.kind) put("kind", JsonPrimitive(after.kind.name))
        if (before.choices != after.choices) put("choices", JsonArray(after.choices.map(::JsonPrimitive)))
        if (before.link != after.link) put("isLink", JsonPrimitive(after.link))
        if (before.several != after.several) put("severalPicks", JsonPrimitive(after.several))
    }

    private fun live(id: String): RawRecord {
        val key = requireNotNull(guid(id))
        return requireNotNull(fields.find { it.key.id == key && !it.deleted() }) { "The field is gone." }
    }

    fun add(name: String, kind: FieldKind, choices: List<String> = emptyList(), isLink: Boolean = false,
            several: Boolean = false): FieldAddition {
        allowed("ownFields")
        val fresh = Definition(DotNetText.trim(name), kind,
            names.distinct(choices.map(DotNetText::trim).filter(String::isNotEmpty)), isLink, several)
        validate(fresh)
        fields.firstOrNull { !it.deleted() && names.equal(it.data.text("name").orEmpty(), fresh.name) }
            ?.let { return FieldAddition(it.key.id, emptyList()) }
        val derived = fieldId(fresh.name)
        val holder = fields.find { it.key.id == derived }
        val removed = fields.firstOrNull { it.deleted() && names.equal(it.data.text("name").orEmpty(), fresh.name) }
            ?: holder?.takeIf { it.deleted() && it.data.text("name").isNullOrEmpty() }
        if (removed != null) {
            val updates = changes(removed.definition(), fresh) + ("deletedAt" to JsonNull)
            return FieldAddition(removed.key.id, listOf(edit(removed, updates)))
        }
        val id = if (holder == null) derived else requireNotNull(guid(context.newId())).also { id -> require(fields.none { it.key.id == id }) }
        val data = buildJsonObject {
            put("name", fresh.name); put("kind", kind.name); put("choices", JsonArray(fresh.choices.map(::JsonPrimitive)))
            put("for", "Plants"); put("isLink", isLink); put("severalPicks", several)
            put("id", id); put("createdAt", JsonPrimitive(formStamp(context.now))); put("updatedAt", JsonPrimitive(formStamp(context.now))); put("deletedAt", JsonNull)
        }
        return FieldAddition(id, listOf(RecordWrite.New(RawRecord.read(context.space, "ownFields", data.toString()))))
    }

    private fun update(id: String, change: (Definition) -> Definition?): List<RecordWrite> {
        allowed("ownFields")
        val row = live(id)
        val before = row.definition()
        val after = change(before) ?: return emptyList()
        validate(after)
        return listOf(edit(row, changes(before, after)))
    }

    fun rename(id: String, name: String): List<RecordWrite> = update(id) { field ->
        val trimmed = DotNetText.trim(name)
        if (field.name == trimmed) null else {
            require(fields.none { it.key.id != guid(id) && !it.deleted() && names.equal(it.data.text("name").orEmpty(), trimmed) })
            field.copy(name = trimmed)
        }
    }

    fun setKind(id: String, kind: FieldKind): List<RecordWrite> = update(id) { field ->
        if (field.kind == kind) null else {
            val choices = if (kind == FieldKind.Choice && field.choices.isEmpty()) {
                val picks = plants.filterNot { it.deleted() }.flatMap { row -> valueOf(row, id)?.let(FieldValues::picks).orEmpty() }
                names.sorted(names.distinct(picks.filter { it.length <= 40 })).take(50)
            } else field.choices
            field.copy(kind = kind, choices = choices)
        }
    }

    fun setLink(id: String, link: Boolean) = update(id) { if (it.link == link) null else it.copy(link = link) }
    fun setSeveralPicks(id: String, several: Boolean) = update(id) { if (it.several == several) null else it.copy(several = several) }
    fun addChoice(id: String, value: String) = update(id) { field ->
        val pick = DotNetText.trim(value)
        if (field.choices.any { names.equal(it, pick) }) null else field.copy(choices = field.choices + pick)
    }
    fun removeChoice(id: String, value: String) = update(id) { field ->
        val kept = field.choices.filterNot { names.equal(it, value) }
        if (kept == field.choices) null else field.copy(choices = kept)
    }

    fun remove(id: String): List<RecordWrite> {
        allowed("ownFields")
        val key = requireNotNull(guid(id))
        val row = fields.find { it.key.id == key && !it.deleted() } ?: return emptyList()
        return listOf(edit(row, emptyMap(), deleting = true))
    }

    private fun own(row: RawRecord): JsonObject {
        val values = row.data.webField("ownFields") ?: return JsonObject(emptyMap())
        val o = requireNotNull(values as? JsonObject) { "The plant's field values cannot be read." }
        require(o.all { (key, v) -> guid(key) != null && v is JsonPrimitive && v.isString })
        require(o.keys.map { guid(it) }.distinct().size == o.size)
        return o
    }

    private fun valueOf(row: RawRecord, id: String): String? =
        own(row).entries.firstOrNull { guid(it.key) == guid(id) }?.value?.jsonPrimitive?.content

    private fun plantWrite(row: RawRecord, id: String, value: String?): RecordWrite.Edit {
        // Decode into a validation-only view. A quoted count or differently cased status keeps its
        // original raw representation when the edit is applied to the stored plant.
        val typed = plantAsRead(row).data.toMutableMap()
        for (key in listOf("count", "waterAt", "quarantineDays", "transitionCheckWeeks", "dryWeightGrams",
                "wateredWeightGrams", "wateringFeedEvery", "verdictRating")) {
            val value = typed[key] ?: continue
            if (value == JsonNull) continue
            val integer = requireNotNull((value as? JsonPrimitive)?.content?.toIntOrNull()) { "Invalid integer: " + key }
            typed[key] = JsonPrimitive(integer)
        }
        for (key in listOf("pricePaid", "soldPrice", "reservoirFillCm", "lowestTemperature")) {
            val value = typed[key] ?: continue
            if (value == JsonNull) continue
            val canonical = FieldValues.storedDecimal(requireNotNull(value as? JsonPrimitive).content)
            val negative = canonical.startsWith('-')
            when (key) {
                "pricePaid", "soldPrice" -> require(!negative)
                "reservoirFillCm" -> require(!negative && canonical != "0")
                "lowestTemperature" -> require(FieldValues.magnitudeAtMost(canonical, if (negative) 60 else 40))
            }
            typed[key] = JsonPrimitive(canonical.toDouble())
        }
        val data = JsonObject(typed.mapValues { (key, value) -> sellerPlantEnumView(key, value) })
        val checked = listOf("nickname", "genus", "species", "collectionNumber", "count", "waterAt", "quarantineDays",
            "transitionCheckWeeks", "pricePaid", "soldPrice", "reservoirFillCm", "lowestTemperature", "dryWeightGrams",
            "wateredWeightGrams", "quarantinedSince", "dormantSince", "transitionSince", "rootsWashedOn",
            "firstWaterRootOn", "firstNewLeafOn", "acquiredOn")
        require(checked.all { key -> data[key]?.let { PlantRecordRules.fits(key, it) } ?: true }) {
            "A field used to validate the plant cannot be read."
        }
        for (key in listOf("innerPotId", "outerPotId", "parentPlantId", "pottedWithPlantId"))
            require(data.text(key)?.let { guid(it) != null } ?: true)
        require(PlantRecordRules.readable(data) && PlantRecordRules.valid(PlantRow(data), row.key.id,
            context.now.toLocalDateTime(context.zone).date)) { "The plant cannot be saved." }
        val values = own(row).toMutableMap()
        val key = values.keys.singleOrNull { guid(it) == guid(id) } ?: requireNotNull(guid(id))
        if (value == null) values.remove(key) else values[key] = JsonPrimitive(value)
        return edit(row, mapOf("ownFields" to JsonObject(values)))
    }

    // Bulk changes are intentionally atomic: unlike the C# loop, return no earlier writes if a later row fails.
    fun setValue(id: String, selected: Collection<String>, input: String?): ChangedPlants {
        allowed("plants")
        val d = live(id).definition()
        val next = FieldValues.normalize(d.kind, d.choices, d.link, d.several, input, danish)
        val ids = selected.map { requireNotNull(guid(it)) }.toSet()
        val writes = plants.filter { it.key.id in ids && !it.deleted() && valueOf(it, id) != next }
            .map { plantWrite(it, id, next) }
        return ChangedPlants(writes.size, writes)
    }

    // Validate the full rewrite before returning either the definition or any plant changes.
    fun renameChoice(id: String, from: String, to: String): ChangedPlants {
        allowed("ownFields")
        val row = live(id)
        val field = row.definition()
        val target = DotNetText.trim(to)
        if (target.length > 40) throw FieldChoiceRefused.TooLong(40)
        require(target.isNotEmpty())
        val index = field.choices.indexOfFirst { names.equal(it, from) }
        val other = field.choices.indexOfFirst { names.equal(it, target) }
        val merge = other >= 0 && other != index
        val choices = field.choices.toMutableList()
        if (index >= 0) {
            if (merge) choices.removeAt(index) else choices[index] = target
        }
        val spelling = if (merge) field.choices[other] else target
        val rewrites = plants.filterNot { it.deleted() }.mapNotNull { plant ->
            val old = valueOf(plant, id) ?: return@mapNotNull null
            val lines = FieldValues.picks(old)
            if (lines.none { names.equal(it, from) }) return@mapNotNull null
            val next = names.join(lines.map { if (names.equal(it, from)) spelling else it }, choices)
            if (next == null || next == old) return@mapNotNull null
            if (next.length > 200) throw FieldChoiceRefused.RenameTooLong(200)
            plantWrite(plant, id, next)
        }
        val definition = if (index >= 0) {
            val after = field.copy(choices = choices)
            validate(after)
            listOf(edit(row, changes(field, after)))
        } else emptyList()
        return ChangedPlants(rewrites.size, definition + rewrites)
    }
}
