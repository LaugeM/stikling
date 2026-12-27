package app.stikling.core.wishes

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditShape
import app.stikling.core.edits.changedSinceMade
import app.stikling.core.measurements.bool
import app.stikling.core.measurements.idAt
import app.stikling.core.measurements.text
import app.stikling.core.model.*
import app.stikling.core.plantform.formText
import app.stikling.core.plantform.madeFrom
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.displayName
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.orders.OrderRows
import app.stikling.core.orders.OrderWrites
import app.stikling.core.pots.nameBasedRecordId
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.time.Instant
import kotlin.uuid.Uuid

data class WishEditData(val form: WishForm, val isNew: Boolean, val got: Boolean, val photos: List<String>,
    val reminderCandidates: List<WishSubject>)
data class WishScreenData(val wishes: List<WishEntry>, val plants: List<WishSubject>, val batches: List<WishSubject>,
    val orders: List<WishOrderChoice>) {
    fun edit(role: CollectionRole, id: String?, genus: String? = null, species: String? = null, cultivar: String? = null): WishEditData? {
        if (role != CollectionRole.Editor) return null
        if (id == null) return WishEditData(WishScreenRules.initial(genus,species,cultivar),true,false,emptyList(),plants)
        val wish = wishes.firstOrNull { it.id == guid(id) } ?: return null
        return WishEditData(wish.form,false,wish.gotOn != null,wish.photoIds,emptyList())
    }
    fun list(language: String, role: CollectionRole, query: String = "", level: WishPriority? = null, names: WishNames = WishNames.None) =
        WishScreenRules.listing(wishes,plants,batches,orders,language,role,query,level,names)
}

data class WishFallbacks(val unnamed: String, val unknown: String)

/** Read each relevant store once. Rebuild on sync on the list, but never refresh a form while typing. */
class WishScreenLoader(private val store: RecordStore, private val space: RecordSpace, private val zone: TimeZone) {
    suspend fun load(language: String, labels: WishFallbacks): WishScreenData {
        require(space.owner == RecordOwner.Collection)
        val rows = listOf("wishes","plants","propagations","photos","orders","orderItems","sellers")
            .associateWith { kind -> store.list(space,kind).map { it.data } }
        return read(rows,zone,language,labels)
    }

    companion object {
        internal fun read(rows: Map<String,List<JsonObject>>, zone: TimeZone, language: String, labels: WishFallbacks): WishScreenData {
            fun live(kind: String) = rows[kind].orEmpty().filter { it.text("deletedAt") == null }
            fun stamp(o: JsonObject, key: String) = o.text(key)?.let { requireNotNull(timestamp(it,zone)) } ?: MIN_INSTANT
            fun id(o: JsonObject) = requireNotNull(o.idAt("id"))
            fun subject(o: JsonObject, plant: Boolean): WishSubject {
                val f = form(o,true)
                val status = if (plant) strict(o,"status",PlantStatus.entries,PlantStatus.Active) else null
                val stage = if (!plant) strict(o,"stage",PropagationStage.entries,PropagationStage.Started) else null
                val type = if (!plant) strict(o,"type",PropagationType.entries,PropagationType.Cutting) else null
                val qualifier = f.nameQualifier?.let(NameQualifier::valueOf)
                val p: Subject = if (plant) Plant(id(o),f.name,f.genus,f.species,f.cultivar,qualifier,f.nameNote)
                else Propagation(id = id(o), nickname = f.name, genus = f.genus, species = f.species, cultivar = f.cultivar,
                    nameQualifier = qualifier, nameNote = f.nameNote, type = type ?: PropagationType.Other)
                return WishSubject(id(o),p.displayName(language),p.displayName(language,true),f,
                    if (plant) status == PlantStatus.Active && o.idAt("pottedWithPlantId") == null && o.bool("livesElsewhere") != true
                    else stage != PropagationStage.Done && stage != PropagationStage.Failed,
                    plant && status != PlantStatus.Active && nullableEnum(o.webField("getAgain"),GetAgainChoice.entries) == GetAgainChoice.No,
                    if (plant) formText(o.text("getAgainWhy")) else null, WishScreenRules.botanical(f))
            }
            val photos = live("photos").sortedByDescending { stamp(it,"takenAt") }.groupBy { it.idAt("subjectId") }
            val wishes = live("wishes").map { o ->
                val key = id(o); val f = form(o,false)
                val bot = WishScreenRules.botanical(f)
                val date = o.text("gotOn")?.let { LocalDate.parse(it).toString() }
                val attached = photos[key].orEmpty()
                WishEntry(key,f,stamp(o,"createdAt"),date,o.idAt("plantId"),o.idAt("propagationId"),
                    attached.map(::id),bot ?: formText(f.name) ?: if (f.nameQualifier == "Unknown") labels.unknown else labels.unnamed,bot,
                    attached.firstOrNull { strict(it,"subjectType",app.stikling.core.care.SubjectType.entries,app.stikling.core.care.SubjectType.Plant) ==
                        app.stikling.core.care.SubjectType.Wish }?.let(::id))
            }
            val items = live("orderItems").filter { it.idAt("plantId") == null && it.idAt("propagationId") == null && it.bool("didNotCome") != true }
                .groupBy { it.idAt("orderId") }
            val sellers = rows["sellers"].orEmpty().associateBy(::id)
            val links = MergeTargets(sellers.map { (id,o) ->
                val createdAt = stamp(o, "createdAt")
                MergeLink(id, createdAt, o.text("deletedAt") != null, o.idAt("mergedIntoId"), isInferredByCreatedAt(createdAt))
            })
            val liveSellers = authoredFirstByCreatedAt(sellers.values.filter { it.text("deletedAt") == null },
                { stamp(it, "createdAt") }, ::id)
            fun seller(o: JsonObject): String? {
                val name = cleanSeller(o.text("sellerName")); val sid = o.idAt("sellerId")
                val resolved = if (sid != null) links.find(sid) else name?.let { n -> liveSellers.firstOrNull {
                    cleanSeller(it.text("name"))?.let(DotNetText::ignoreCaseKey) == DotNetText.ignoreCaseKey(n)
                }?.let(::id) ?: links.find(sellerId(n)) }
                return resolved?.let(sellers::get)?.text("name")
                    ?: links.deletedEnd(sid)?.let { cleanSeller(sellers[it]?.text("name")) } ?: name
            }
            val orders = live("orders").sortedWith(compareByDescending<JsonObject> { it.text("orderedOn").orEmpty() }
                .thenByDescending { stamp(it,"createdAt") }.thenBy(::id)).mapNotNull { o ->
                val lines = items[id(o)] ?: return@mapNotNull null
                WishOrderChoice(id(o),seller(o),lines.mapNotNull { it.idAt("wishId") })
            }
            return WishScreenData(wishes,live("plants").map { subject(it,true) },live("propagations").map { subject(it,false) },orders)
        }
    }
}

/** The fields of the form as a wish has them, or with [subject] the names of a plant or propagation. */
private fun form(o: JsonObject, subject: Boolean): WishForm = WishForm(
    o.text("genus"),o.text("species"),o.text("cultivar"),nullableEnum(o.webField("nameQualifier"),NameQualifier.entries)?.name,
    if (subject) null else nullableEnum(o.webField("priority"),WishPriority.entries)?.name,o.text("nameNote"),
    o.text(if (subject) "nickname" else "name"),if (subject) null else o.text("foundAt"),if (subject) null else o.text("notes"),
    if (subject) null else o.webField("mostToPay")?.takeUnless { it == JsonNull }?.also { storedDecimal(it) })

private enum class GetAgainChoice { Yes, Maybe, No }
private fun <E: Enum<E>> nullableEnum(value: JsonElement?, choices: List<E>): E? =
    (value as? JsonPrimitive)?.takeIf { it.isString }?.let { DotNetEnum.parse(it.content,choices) }

private fun <E: Enum<E>> strict(data: JsonObject, field: String, choices: List<E>, default: E): E? {
    val value = data.webField(field) ?: return default
    require(value is JsonPrimitive && value != JsonNull)
    return DotNetEnum.parse(value.content,choices,true)
        ?: run { require(value.content.toIntOrNull() != null) { "Unreadable $field." }; null }
}

private fun cleanSeller(text: String?): String? = formText(text)?.split(Regex("\\s+"))?.joinToString(" ")

// SellerWrites keeps its read helpers private. This is its name id for lookup only, never a new seller.
private fun sellerId(name: String): String {
    val lower = name.split('\u0130').joinToString("\u0130") { DotNetText.lower(it) }
    return nameBasedRecordId(Uuid.parse("6f3c1f0e-8a52-4d6b-9b8e-2d4a7c1e5f93"), "seller:" + lower)
}

/** Writes stay with their existing owners. Only commit staged photo records after saving the wish succeeds. */
object WishScreenActions {
    /** The name is chosen as one, as on the web. The rest stands on its own. */
    private val shape = EditShape(groups = listOf(listOf("genus","species","cultivar","nameQualifier","nameNote")))

    /** Whether a new wish that turned out to be stored was changed after that, and so can hold more than the form saved. */
    fun changedSinceMade(wish: JsonObject) = wish.changedSinceMade()

    /** The form as [wish] has it. */
    fun opened(wish: JsonObject): WishForm = form(wish,false)

    /**
     * What was changed between how the form [opened] and the [typed] one, worked into the wish as it is [stored] now. Throws
     * AskFirst when the person has to choose between the two, and EditsDontFit with the errors when they can't be put together.
     * [opened] is null when nothing says what the form started from, and then everything that differs is asked about.
     */
    fun merged(stored: RawRecord, opened: WishForm?, typed: WishForm, answers: EditAnswers = EditAnswers()): WishForm {
        val now = form(stored.data,false)
        val newer = parts(now); val mine = parts(typed)
        fun form(values: JsonObject): WishForm {
            if (values === mine) return typed
            // What is as it is stored keeps the exact way it is written there
            fun <T> pick(name: String, field: (WishForm) -> T) = field(if (values[name] == newer[name]) now else typed)
            return WishForm(pick("genus") { it.genus },pick("species") { it.species },pick("cultivar") { it.cultivar },
                pick("nameQualifier") { it.nameQualifier },pick("priority") { it.priority },pick("nameNote") { it.nameNote },
                pick("name") { it.name },pick("foundAt") { it.foundAt },pick("notes") { it.notes },pick("mostToPay") { it.mostToPay })
        }
        val start = opened?.let(::parts) ?: shape.madeFrom(newer,mine,null)
        return form(shape.merge(start,mine,newer,answers) { WishScreenRules.errors(form(it)) })
    }

    /** A wish without a priority is one the person wants, and a price is compared as the number it is. */
    private fun parts(form: WishForm) = buildJsonObject {
        put("genus",form.genus); put("species",form.species); put("cultivar",form.cultivar)
        put("nameQualifier",form.nameQualifier); put("nameNote",form.nameNote)
        put("priority",form.priority ?: WishPriority.Want.name)
        put("name",form.name); put("foundAt",form.foundAt); put("notes",form.notes)
        put("mostToPay",storedDecimal(form.mostToPay)?.let(wireJson::parseToJsonElement) ?: JsonNull)
    }

    fun save(existing: RawRecord?, form: WishForm, ctx: WriteContext, role: CollectionRole): RecordWrite {
        require(WishScreenRules.errors(form).isEmpty())
        val number = storedDecimal(form.mostToPay)
        // Keep a legacy quoted decimal verbatim when unchanged; newly entered amounts are JSON numbers.
        val oldPrice = existing?.data?.webField("mostToPay")?.takeUnless { it == JsonNull }
        val value = if (oldPrice != null && storedDecimal(oldPrice) == number) oldPrice
            else number?.let { wireJson.parseToJsonElement(it) }
        val f = form.copy(mostToPay=value)
        return if (existing == null) WishWrites.create(f,ctx,role)
            else rebind(WishWrites.edit(view(existing),f,ctx,role),existing)
    }

    private val bound = ("id name genus species cultivar nameQualifier priority nameNote foundAt notes mostToPay gotOn " +
        "plantId propagationId isGot displayName botanicalName createdAt updatedAt deletedAt takenAt subjectId subjectType").split(' ')

    // The existing write rule reads its canonical field names. Patch only the winning original spelling.
    private fun view(row: RawRecord): RawRecord {
        val fields = row.data
        val values = buildJsonObject { for (name in bound) fields.webField(name)?.let { put(name,it) } }
        return RawRecord.read(row.key.space,row.key.kind,values.toString()).also { require(it.key == row.key) }
    }
    private fun rebind(edit: RecordWrite.Edit, original: RawRecord): RecordWrite.Edit {
        val keys = original.data.keys
        return edit.copy(edits=edit.edits.map { e ->
            val field = (e.path.first() as JsonStep.Field).name
            val name = keys.lastOrNull { it.isWebField(field) } ?: field
            val path = listOf(JsonStep.Field(name)) + e.path.drop(1)
            when(e) { is JsonEdit.Set -> e.copy(path=path); is JsonEdit.Remove -> e.copy(path=path) }
        })
    }

    fun putBack(wish: RawRecord, ctx: WriteContext, role: CollectionRole) =
        WishWrites.putBack(view(wish),ctx,role).map { rebind(it as RecordWrite.Edit,wish) }

    fun delete(wish: RawRecord, photos: List<RawRecord>, ctx: WriteContext, role: CollectionRole): WishDelete {
        require(photos.all { it.key.space == wish.key.space && it.key.kind == "photos" })
        val originals = (photos + wish).associateBy { it.key }
        val result = WishWrites.delete(view(wish),photos.map(::view),ctx,role)
        return result.copy(writes=result.writes.map { w -> val e = w as RecordWrite.Edit; rebind(e,originals.getValue(e.key)) })
    }
    fun addToOrder(wishId: String, orderId: String, rows: OrderRows, ctx: WriteContext, role: CollectionRole) =
        OrderWrites.addWish(orderId,wishId,rows,ctx,role)
}
