package app.stikling.core.crosses

import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.NameQualifier
import app.stikling.core.pots.nameBasedRecordId
import app.stikling.core.storage.RecordSpace
import kotlin.uuid.Uuid
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

/** Only draft fields are accepted. Identity, timestamps and extensions stay with the stored record. */
enum class SeedRecordKind(val wire: String) {
    Cross("crosses"), Lot("seedLots"), Test("germinationTests"), Pollen("pollen")
}

class CrossLotDraft internal constructor(
    val id: String, val fields: JsonObject, internal val stored: RawRecord?, internal val space: RecordSpace,
)

object CrossWrites {
    private const val zeroId = "00000000-0000-0000-0000-000000000000"
    private const val firstDay = "0001-01-01"
    private enum class Method { Brush, ByHand, Other }
    private enum class Outcome { Took, DidNotTake }
    private enum class Unit { Seeds, Grams }
    private enum class Storage { Freezer, Fridge, Room }

    // Order matches System.Text.Json's declaration order on a newly saved entity.
    private val fields = mapOf(
        SeedRecordKind.Cross to "name podParentPlantId podParentName pollenParentPlantId pollenParentName pollinatedOn method pollenIsStored pollenId bagged flowersPollinated note outcome podsSet seedRipeOn seedAmount seedAmountUnit seedAmountIsAbout",
        SeedRecordKind.Lot to "genus species cultivar crossId source sellerId collectedOn sowBy amount amountUnit amountIsAbout note usedUpOn",
        SeedRecordKind.Test to "seedLotId testedOn sown cameUp note",
        SeedRecordKind.Pollen to "fromPlantId fromName genus species collectedOn keptIn amount note usedUpOn"
    ).mapValues { it.value.split(' ') }

    private fun default(kind: SeedRecordKind, field: String): JsonElement = when (field) {
        "seedLotId" -> JsonPrimitive(zeroId)
        "sown", "cameUp" -> JsonPrimitive(0)
        "pollenIsStored", "amountIsAbout", "seedAmountIsAbout" -> JsonPrimitive(false)
        "testedOn", "pollinatedOn" -> JsonPrimitive(firstDay)
        "collectedOn" -> if (kind == SeedRecordKind.Pollen) JsonPrimitive(firstDay) else JsonNull
        else -> JsonNull
    }

    private val quotedDecimal = Regex("""([+-]?)([0-9]*)(?:\.([0-9]*))?(?:[eE]([+-]?[0-9]+))?""")
    private val jsonDecimal = Regex("""(-?)(0|[1-9][0-9]*)(?:\.([0-9]+))?(?:[eE]([+-]?[0-9]+))?""")

    /** Read a .NET decimal without converting it to a binary floating-point number. */
    private fun decimal(value: JsonPrimitive): JsonElement {
        // A quoted decimal uses Utf8Parser, not the grammar of a JSON number.
        // It accepts a leading plus, extra integer zeros, or a point at either end.
        val n = (if (value.isString) quotedDecimal else jsonDecimal).matchEntire(value.content)
        require(n != null && (n.groupValues[2].isNotEmpty() || n.groupValues[3].isNotEmpty()))
        val digits = (n.groupValues[2] + n.groupValues[3]).trimStart('0')
        val exp = requireNotNull(n.groupValues[4].ifEmpty { "0" }.toIntOrNull()) { "Decimal exponent is too large." }
        val scale = n.groupValues[3].length.toLong() - exp.toLong()
        if (digits.isEmpty()) return wireJson.parseToJsonElement(if (scale > 0) "0." + "0".repeat(scale.coerceAtMost(28).toInt()) else "0")
        require(digits.length.toLong() - scale <= 29) { "Decimal is too large." }
        // Keep the most scale possible, rounding discarded digits once (ties to even).
        var storedScale = scale.coerceIn(0, 28).toInt()
        while (storedScale >= 0) {
            val remove = scale - storedScale
            val keep = digits.length.toLong() - remove
            val coeff = when {
                remove <= 0 -> digits + "0".repeat((-remove).toInt())
                keep < 0 -> "0"
                else -> {
                    val i = keep.toInt()
                    val prefix = digits.take(i)
                    val roundUp = digits[i] > '5' || (digits[i] == '5' &&
                        (digits.substring(i + 1).any { it != '0' } || ((prefix.lastOrNull()?.digitToInt() ?: 0) % 2 == 1)))
                    if (roundUp) {
                        val a = ("0" + prefix).toCharArray()
                        var j = a.lastIndex
                        while (a[j] == '9') { a[j] = '0'; j-- }
                        a[j] = a[j] + 1
                        a.concatToString().trimStart('0')
                    } else prefix.ifEmpty { "0" }
                }
            }
            if (coeff.length < 29 || (coeff.length == 29 && coeff <= "79228162514264337593543950335")) {
                val padded = coeff.padStart(storedScale + 1, '0')
                val number = if (storedScale == 0) padded else padded.dropLast(storedScale) + "." + padded.takeLast(storedScale)
                return wireJson.parseToJsonElement((if (coeff != "0" && n.groupValues[1] == "-") "-" else "") + number)
            }
            storedScale--
        }
        throw IllegalArgumentException("Decimal is too large.")
    }

    private fun decode(kind: SeedRecordKind, key: String, raw: JsonElement?): JsonElement {
        val d = default(kind, key)
        if (raw == null) return d
        if (raw == JsonNull) { require(d == JsonNull); return JsonNull }
        if (key in setOf("method", "outcome", "seedAmountUnit", "amountUnit", "keptIn")) {
            val text = raw.string ?: return JsonNull
            val name = when (key) {
                "method" -> DotNetEnum.parse(text, Method.entries)?.name
                "outcome" -> DotNetEnum.parse(text, Outcome.entries)?.name
                "keptIn" -> DotNetEnum.parse(text, Storage.entries)?.name
                else -> DotNetEnum.parse(text, Unit.entries)?.name
            }
            return name?.let(::JsonPrimitive) ?: JsonNull
        }
        require(raw is JsonPrimitive)
        return when {
            key.endsWith("Id") -> JsonPrimitive(requireNotNull(guid(raw.string)))
            key.endsWith("On") || key == "sowBy" -> {
                val date = LocalDate.parse(requireNotNull(raw.string))
                require(date.year in 1..9999)
                JsonPrimitive(date.toString())
            }
            key in setOf("pollenIsStored", "amountIsAbout", "seedAmountIsAbout", "bagged") -> {
                require(!raw.isString); JsonPrimitive(requireNotNull(raw.booleanOrNull))
            }
            key in setOf("flowersPollinated", "podsSet", "sown", "cameUp") -> JsonPrimitive(requireNotNull(raw.content.toIntOrNull()))
            key == "seedAmount" || (key == "amount" && kind == SeedRecordKind.Lot) -> decimal(raw)
            else -> JsonPrimitive(requireNotNull(raw.string))
        }
    }

    private fun validate(kind: SeedRecordKind, data: JsonObject, today: String) {
        fun text(k: String) = data[k].string
        fun blank(k: String) = text(k)?.let(DotNetText::trim).isNullOrEmpty()
        fun count(k: String) = (data[k] as? JsonPrimitive)?.intOrNull
        fun past(k: String) { text(k)?.let { require(it <= today) } }
        fun ordered(first: String, last: String) {
            val a = text(first); val b = text(last)
            require(a == null || b == null || a <= b)
        }
        fun amount(k: String) {
            val n = (data[k] as? JsonPrimitive)?.contentOrNull ?: return
            val integral = n.substringBefore('.')
            require(!n.startsWith('-') && n.any { it in '1'..'9' } &&
                (integral.length < 7 || integral == "1000000" && n.substringAfter('.', "").all { it == '0' }))
        }
        when (kind) {
            SeedRecordKind.Cross -> {
                require(!blank("podParentName") || text("podParentPlantId") != null)
                require(!blank("pollenParentName") || text("pollenParentPlantId") != null)
                past("pollinatedOn"); ordered("pollinatedOn", "seedRipeOn")
                count("flowersPollinated")?.let { require(it in 1..100000) }
                count("podsSet")?.let { require(it in 0..100000) }
                amount("seedAmount")
            }
            SeedRecordKind.Lot -> {
                require(!blank("genus") || !blank("source") || text("crossId") != null || text("sellerId") != null)
                past("collectedOn"); amount("amount")
            }
            SeedRecordKind.Test -> {
                require(text("seedLotId") != zeroId)
                past("testedOn")
                val sown = requireNotNull(count("sown"))
                require(sown > 0 && requireNotNull(count("cameUp")) in 0..sown)
            }
            SeedRecordKind.Pollen -> {
                require(!blank("fromName") || text("fromPlantId") != null)
                past("collectedOn"); ordered("collectedOn", "usedUpOn")
                require((text("amount")?.length ?: 0) <= 80)
            }
        }
    }

    /** A null record creates one. Otherwise, omitted fields are left alone, including future fields. */
    fun save(kind: SeedRecordKind, record: RawRecord?, changes: JsonObject,
             context: WriteContext, role: CollectionRole): RecordWrite {
        val writes = SeedRecordEdits(context, role)
        writes.check(kind.wire, record)
        val keys = fields.getValue(kind)
        require(changes.keys.all { it in keys })
        val before = record?.data
        val after = buildJsonObject {
            for (key in keys) put(key, decode(kind, key, changes[key] ?: before?.seedField(key)))
        }
        validate(kind, after, context.now.toLocalDateTime(context.zone).date.toString())
        if (record == null) return writes.new(kind.wire, after)
        return writes.edit(record, changes.keys.mapNotNull { key ->
            val prior = record.data.seedField(key)
            // All of the new fields have already passed decode and validate. A malformed old
            // number cannot equal the valid replacement, including an explicit JSON null.
            val repairable = kind == SeedRecordKind.Cross && (key in setOf("seedAmount", "podsSet", "flowersPollinated")) ||
                kind == SeedRecordKind.Lot && key == "amount"
            val old = if (repairable) try { decode(kind, key, prior) } catch (_: IllegalArgumentException) { null }
                else decode(kind, key, prior)
            val updated = after.getValue(key)
            if (old == updated) null else SeedRecordEdits.set(record.data.seedFieldName(key), updated)
        })
    }

    private val lotNamespace = Uuid.parse("5b1e8c7a-3d24-4f69-8a0b-c2e94d716f35")

    internal fun firstLotId(crossId: String) = nameBasedRecordId(lotNamespace, crossId.replace("-", ""))

    /** Builds an unsaved draft. An existing live lot wins, including the owner's edits. */
    fun lotFromCross(cross: RawRecord, lots: List<RawRecord>, plants: List<RawRecord>): CrossLotDraft {
        val space = cross.key.space
        require(cross.key.kind == "crosses" && plants.all { it.key.kind == "plants" && it.key.space == space } &&
            lots.all { it.key.kind == "seedLots" && it.key.space == space })
        val id = firstLotId(cross.key.id)
        val matches = lots.filter { it.key.id == id }
        require(matches.size <= 1)
        val prior = matches.singleOrNull()
        fun live(row: RawRecord) = row.data.seedField("deletedAt").let { it == null || it == JsonNull }
        if (prior != null && prior.isLiveForLinks()) {
            val current = buildJsonObject {
                for (key in fields.getValue(SeedRecordKind.Lot)) prior.data.seedField(key)?.let { put(key, it) }
            }
            return CrossLotDraft(id, current, prior, space)
        }
        val podId = cross.data.seedField("podParentPlantId")?.takeUnless { it == JsonNull }
            ?.let { requireNotNull(guid(it.string)) }
        val pod = plants.firstOrNull { it.key.id == podId && live(it) }?.data
        // Plant uses TolerantNullableEnumConverter: names are case-sensitive, only strings are parsed.
        val qualifier = pod?.seedField("nameQualifier").string?.let { DotNetEnum.parse(it, NameQualifier.entries) }
        val draft = buildJsonObject {
            put("crossId", cross.key.id)
            put("genus", pod?.seedField("genus") ?: JsonNull)
            put("species", if (qualifier in setOf(NameQualifier.Sp, NameQualifier.Unknown)) JsonNull
                else pod?.seedField("species") ?: JsonNull)
            put("collectedOn", cross.data.seedField("seedRipeOn") ?: JsonNull)
            put("amount", cross.data.seedField("seedAmount") ?: JsonNull)
            put("amountUnit", cross.data.seedField("seedAmountUnit") ?: JsonNull)
            put("amountIsAbout", cross.data.seedField("seedAmountIsAbout") ?: JsonPrimitive(false))
        }
        return CrossLotDraft(id, draft, prior, space)
    }

    /** Save the user's edited draft under the cross-derived ID, never allocating a random ID. */
    fun saveLotFromCross(draft: CrossLotDraft, changes: JsonObject, context: WriteContext,
                         role: CollectionRole): RecordWrite {
        require(context.space == draft.space)
        val kind = SeedRecordKind.Lot
        val prior = draft.stored
        if (prior == null) return save(kind, null, JsonObject(draft.fields + changes), context.copy { draft.id }, role)
        val tombstone = prior.data.seedField("deletedAt")
        if (tombstone == null || tombstone == JsonNull) return save(kind, prior, changes, context, role)

        // The stored identity exists, but C# opens a fresh form for a deleted lot.
        // Reset its known columns as C# does and patch the original so extensions survive. The edit's own
        // stamp is past the deletion, also when that came from a clock that is ahead.
        val defaults = fields.getValue(kind).associateWith { default(kind, it) }
        val edit = save(kind, prior, JsonObject(defaults + draft.fields + changes), context, role) as RecordWrite.Edit
        val now = JsonPrimitive(SeedRecordEdits.stamp(context.now))
        return RecordWrite.Edit(prior.key, edit.edits + listOf(
            SeedRecordEdits.set(prior.data.seedFieldName("createdAt"), now),
            SeedRecordEdits.set(prior.data.seedFieldName("deletedAt"), JsonNull),
        ))
    }

    /** Soft-delete just this record. A missing or already deleted one writes nothing. */
    fun delete(kind: SeedRecordKind, record: RawRecord?, context: WriteContext, role: CollectionRole): List<RecordWrite> =
        SeedRecordEdits(context, role).delete(kind.wire, record)
}
