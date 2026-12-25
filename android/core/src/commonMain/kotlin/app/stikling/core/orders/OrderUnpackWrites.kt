package app.stikling.core.orders

import app.stikling.core.plantform.updatedPast
import app.stikling.core.measurements.*
import app.stikling.core.model.NameQualifier
import app.stikling.core.model.DotNetEnum
import app.stikling.core.plantform.ArrivalName
import app.stikling.core.plantform.ArrivalProblemName
import app.stikling.core.model.DotNetText
import app.stikling.core.plantform.FullPlantFormWrites
import app.stikling.core.plantform.formStamp
import app.stikling.core.plantform.formText
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.*
import app.stikling.core.sync.*
import app.stikling.core.today.*
import app.stikling.core.wishes.WishWrites
import io.ktor.util.sha1
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*
import kotlin.uuid.Uuid

enum class UnpackAs { Plant, Cutting }

data class UnpackChoice(
    val itemId: String, val unpackAs: UnpackAs = UnpackAs.Plant, val rating: String? = null,
    val problems: List<String> = emptyList(), val arrivalNote: String? = null,
    val genus: String? = null, val species: String? = null, val cultivar: String? = null, val name: String? = null,
)

data class UnpackResult(val plantIds: List<String>, val propagationIds: List<String>, val writes: List<RecordWrite>)

/** Unpack the selected items. Apply the result together; a refused choice never returns a partial set of writes. */
object OrderUnpackWrites {
    fun unpack(orderId: String, arrivedOn: LocalDate, placeId: String?, choices: List<UnpackChoice>, rows: OrderRows,
               propagations: List<RawRecord>, photos: List<RawRecord>, ctx: WriteContext, role: CollectionRole): UnpackResult {
        require(ctx.space.owner == app.stikling.core.storage.RecordOwner.Collection && HelperSync.maySend("orderItems", "{}", ctx.createdBy.orEmpty(), role))
        require(arrivedOn.year in 1..9999)
        val place = placeId?.let { requireNotNull(guid(it)) }
        val state = listOf("orders" to rows.orders, "orderItems" to rows.items, "plants" to rows.plants,
            "sellers" to rows.sellers, "wishes" to rows.wishes, "propagations" to propagations, "photos" to photos)
            .flatMap { (kind, list) -> list.scoped(ctx, kind) }.associateBy { it.key }.toMutableMap()
        fun find(kind: String, id: String?) = id?.takeUnless { it == EMPTY }?.let { state[RecordKey(ctx.space, kind, it)] }?.takeIf { it.live(ctx) }
        val writes = mutableListOf<RecordWrite>()
        val plantIds = mutableListOf<String>()
        val propIds = mutableListOf<String>()
        fun store(write: RecordWrite) {
            val previous = (write as? RecordWrite.New)?.record?.let { state[it.key] }
            if (previous != null) {
                require(!previous.live(ctx)) { "Unpacking cannot overwrite a live record." }
                val old = previous.data
                val edits = write.record.data.filterKeys { it != "id" }.mapNotNull { (k, v) ->
                    val spelling = old.keys.lastOrNull { it.equals(k, ignoreCase = true) } ?: k
                    val value = if (k.equals("updatedAt", ignoreCase = true))
                        JsonPrimitive(updatedPast(old, ctx)) else v
                    if (old[spelling] == value) null else JsonEdit.Set(listOf(JsonStep.Field(spelling)), value)
                }
                state[previous.key] = previous.edit(edits)
                writes.add(RecordWrite.Edit(previous.key, edits))
                return
            }
            val row = when(write) {
                is RecordWrite.New -> write.record
                is RecordWrite.Edit -> state.getValue(write.key).edit(write.edits)
            }
            state[row.key] = row
            writes.add(write)
        }
        val order = find("orders", requireNotNull(guid(orderId))) ?: return UnpackResult(plantIds, propIds, writes)
        val seller = sellerFor(order, rows.sellers, ctx)
        for (choice in choices) {
            val item = find("orderItems", requireNotNull(guid(choice.itemId))) ?: continue
            val d = item.data
            if (d.idAt("orderId") != order.key.id) continue
            require(d.webField("didNotCome") != JsonNull) { "A stored didNotCome flag cannot be null." }
            if (d.idAt("plantId") != null || d.idAt("propagationId") != null || d.bool("didNotCome") == true) continue
            val names = mapOf("name" to choice.name, "genus" to choice.genus, "species" to choice.species, "cultivar" to choice.cultivar)
            val rename = names.values.any { formText(it) != null }
            fun name(k: String) = if (rename) formText(names[k]) else d.text(k)
            val plant = choice.unpackAs == UnpackAs.Plant
            val id = unpackId(item.key.id, plant)
            val priceToken = d.webField("price")
            val price = storedDecimal(priceToken)
            require(price?.startsWith("-") != true) { "A price must not be negative." }
            val wishId = d.idAt("wishId")
            d.text("arrivedOn")?.let { require(it.length == 10); LocalDate.parse(it) }
            d.instant("updatedAt", ctx); d.instant("createdAt", ctx)
            val target = find(if (plant) "plants" else "propagations", id)
            if (target != null) {
                readUnpackTarget(target, plant, ctx)
            } else {
                require(choice.rating == null || ArrivalName.entries.any { it.name == choice.rating })
                require(choice.problems.all { problem -> ArrivalProblemName.entries.any { it.name == problem } })
                val fields = buildJsonObject {
                    put("nickname", JsonPrimitive(if (formText(name("genus")) == null) name("name")?.let(DotNetText::trim) else null))
                    for (k in listOf("genus", "species", "cultivar")) put(k, JsonPrimitive(name(k)))
                    put("source", JsonPrimitive(seller.second)); put("sellerId", JsonPrimitive(seller.first))
                    put("placeId", JsonPrimitive(place)); put("arrivedIn", JsonPrimitive(choice.rating))
                    put("arrivalProblems", JsonArray(choice.problems.map(::JsonPrimitive))); put("arrivalNote", JsonPrimitive(formText(choice.arrivalNote)))
                    if (plant) {
                        put("origin", "Purchased"); put("acquiredOn", arrivedOn.toString())
                        put("pricePaid", unpackedPrice(priceToken, price))
                    } else put("startedOn", arrivedOn.toString())
                }
                if (plant) {
                    var first = true
                    val c = ctx.copy(newId = { if (first) { first = false; id } else ctx.newId() })
                    FullPlantFormWrites.create(fields, emptyList(), role, c).forEach(::store)
                    plantIds.add(id)
                } else {
                    unpackCutting(id, arrivedOn, fields, ctx).forEach(::store)
                    propIds.add(id)
                }
            }
            store(unpackEdit(item, buildJsonObject {
                if (rename) for (k in names.keys) put(k, JsonPrimitive(name(k)))
                put(if (plant) "plantId" else "propagationId", id); put("arrivedOn", arrivedOn.toString())
            }, ctx))
            val wish = find("wishes", wishId) ?: continue
            val wishView = view(wish, listOf("gotOn", "plantId", "propagationId", "deletedAt", "createdAt", "updatedAt"))
            val gotOn = wish.data.text("gotOn")
            if (gotOn != null) {
                require(gotOn.length == 10)
                LocalDate.parse(gotOn)
                continue
            }
            wish.data.idAt("plantId"); wish.data.idAt("propagationId")
            run {
                val qualifier = wish.data.webField("nameQualifier")?.let { token ->
                    if (token is JsonPrimitive && token.isString) DotNetEnum.parse(token.content, NameQualifier.entries) else null
                }
                val genus = formText(wish.data.text("genus"))
                require(genus != null || formText(wish.data.text("name")) != null || qualifier == NameQualifier.Unknown)
                require(qualifier !in listOf(NameQualifier.Cf, NameQualifier.Aff) || formText(wish.data.text("species")) != null)
                require(qualifier != NameQualifier.Sp || genus != null)
                require(storedDecimal(wish.data.webField("mostToPay"))?.startsWith("-") != true)
            }
            val photoViews = photos.map { state.getValue(it.key) }.filter { p ->
                p.live(ctx) && p.data.idAt("subjectId") == wish.key.id
            }.map { p ->
                val d = p.data
                val at = d.instant("takenAt", ctx)
                d.bool("isReference")
                val v = view(p, listOf("subjectId", "subjectType", "takenAt", "isReference", "deletedAt", "updatedAt"))
                if (d.webField("takenAt") != null) v else RawRecord.read(ctx.space, "photos",
                    JsonObject(v.data + ("takenAt" to JsonPrimitive(formStamp(at)))).toString())
            }
            for (write in WishWrites.markGot(wishView, photoViews, id.takeIf { plant }, id.takeUnless { plant }, ctx, role).writes) {
                require(write is RecordWrite.Edit)
                val old = state.getValue(write.key)
                val fields = buildJsonObject {
                    for (e in write.edits) if (e is JsonEdit.Set) {
                        val key = (e.path.single() as JsonStep.Field).name
                        if (key != "createdAt" && key != "updatedAt") put(key, e.value)
                    }
                }
                store(unpackEdit(old, fields, ctx, firstSave = old.key.kind == "wishes"))
            }
        }
        return UnpackResult(plantIds, propIds, writes)
    }
}

// WishWrites reads canonical web fields. Its edits are applied to the original spellings above.
private fun view(row: RawRecord, fields: List<String>): RawRecord {
    val data = row.data
    return RawRecord.read(row.key.space, row.key.kind, JsonObject(data + fields.mapNotNull { k -> data.webField(k)?.let { k to it } }.toMap()).toString())
}

private fun sellerFor(order: RawRecord, sellers: List<RawRecord>, c: WriteContext): Pair<String?, String?> {
    fun clean(s: String?) = s?.fold(StringBuilder()) { out, ch ->
        if (DotNetText.isWhiteSpace(ch)) { if (out.isNotEmpty() && out.last() != ' ') out.append(' ') } else out.append(ch)
        out
    }?.toString()?.trimEnd(' ')?.ifEmpty { null }
    val fallback = clean(order.data.text("sellerName"))
    val links = MergeTargets(sellers.map {
        val createdAt = it.data.instant("createdAt", c)
        MergeLink(it.key.id, createdAt, !it.live(c), it.data.idAt("mergedIntoId"), isInferredByCreatedAt(createdAt))
    })
    val id = order.data.idAt("sellerId")
    val resolved = if (id != null || fallback == null) links.find(id) else authoredFirstByCreatedAt(
        sellers.filter { it.live(c) &&
            clean(it.data.text("name"))?.let(DotNetText::ignoreCaseKey) == DotNetText.ignoreCaseKey(fallback) },
        { it.data.instant("createdAt", c) }, { it.key.id },
    ).firstOrNull()?.key?.id ?: links.find(sellerId(fallback))
    val last = links.deletedEnd(id)?.let { end -> sellers.firstOrNull { it.key.id == end }?.data?.text("name") }
    return resolved to (sellers.firstOrNull { it.key.id == resolved }?.data?.text("name") ?: clean(last) ?: fallback)
}

// NameBasedId.For uses the item's canonical GUID and the same UUID-v5 namespace on both devices.
private fun unpackId(id: String, plant: Boolean): String {
    val ns = Uuid.parse("6f3c1f0e-8a52-4d6b-9b8e-2d4a7c1e5f93").toByteArray()
    val key = (if (plant) "order-item-plant:" else "order-item-cutting:") + id
    val b = sha1(ns + key.encodeToByteArray()).copyOf(16)
    b[6] = (b[6].toInt() and 15 or 0x50).toByte(); b[8] = (b[8].toInt() and 63 or 0x80).toByte()
    return Uuid.fromByteArray(b).toString()
}

// Preserve the web decimal's trailing zeroes in the newly created plant. Normalization of the
// existing order item's price is unnecessary: its raw field is never rewritten.
private fun unpackedPrice(token: JsonElement?, normalized: String?): JsonElement {
    if (normalized == null || token !is JsonPrimitive) return JsonNull
    val parts = token.content.lowercase().split('e')
    val frac = parts[0].substringAfter('.', "").length
    val power = parts.getOrNull(1)?.toLongOrNull() ?: 0L
    val minimum = normalized.substringAfter('.', "").length
    var scale = (frac.toLong() - power.coerceIn(-1000L, 1000L)).coerceIn(minimum.toLong(), 28L).toInt()
    val unscaled = normalized.replace(".", "").removePrefix("-").trimStart('0')
    while (scale > minimum) {
        val n = (unscaled + "0".repeat(scale - minimum)).trimStart('0')
        if (n.length < 29 || n.length == 29 && n <= "79228162514264337593543950335") break
        scale--
    }
    val raw = normalized + (if (minimum == 0 && scale > 0) "." else "") + "0".repeat(scale - minimum)
    return wireJson.parseToJsonElement(raw)
}

// The last matching spelling is the web value. Leave shadowed spellings as stored.
private fun unpackEdit(row: RawRecord, fields: JsonObject, ctx: WriteContext, firstSave: Boolean = true): RecordWrite.Edit {
    val update = edit(row, fields, ctx, firstSave)
    return RecordWrite.Edit(update.key, update.edits.filterNot { it is JsonEdit.Remove })
}
