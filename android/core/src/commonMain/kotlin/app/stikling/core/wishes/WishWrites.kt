package app.stikling.core.wishes

import app.stikling.core.sync.nextUpdatedPast
import app.stikling.core.care.SubjectType
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.model.NameQualifier
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Instant

/** How much a wish is wanted, as Core stores it. Null on a wish means Want. */
enum class WishPriority { MustHave, Want, Maybe }

/** The ten fields the wish form fills in, as the page's wish has them when it is saved. */
data class WishForm(
    val genus: String? = null,
    val species: String? = null,
    val cultivar: String? = null,
    val nameQualifier: String? = null,
    val priority: String? = null,
    val nameNote: String? = null,
    val name: String? = null,
    val foundAt: String? = null,
    val notes: String? = null,
    val mostToPay: JsonElement? = null,
)

/** The writes of one delete, with the ids of the photos it soft-deleted, in the order it deleted them. */
data class WishDelete(val writes: List<RecordWrite>, val photoIds: List<String>)

/** The writes of one markGot, with whether the wish moved to Got. */
data class WishGot(val writes: List<RecordWrite>, val marked: Boolean)

/**
 * The records a wish action writes, as the web app writes them, so a collection can be used on both.
 * The caller supplies the raw records the action reads and does no database work here. New records
 * have the fields and the field order System.Text.Json gives the Wish entity. An edit sets only the
 * fields the save changes, so fields and values this version doesn't know stay in the record.
 *
 * The page stores what was typed and trims only when it shows a name, so the form's text goes into
 * the record as it is. What Wish.Validate refuses is refused here too.
 */
object WishWrites {
    private fun blank(text: String?) = text == null || DotNetText.trim(text).isEmpty()

    private fun JsonObject.text(key: String) = webField(key).string

    private fun JsonObject.has(key: String) = webField(key).let { it != null && it !== JsonNull }

    // The tolerant reading Core gives an enum stored as text: a name it knows, else null.
    private fun decodeQualifier(text: String?): String? =
        text?.let { DotNetEnum.parse(it, NameQualifier.entries) }?.name

    private fun decodePriority(text: String?): String? =
        text?.let { DotNetEnum.parse(it, WishPriority.entries) }?.name

    private fun JsonObject.qualifier(): String? {
        val primitive = webField("nameQualifier") as? JsonPrimitive ?: return null
        return if (primitive.isString) decodeQualifier(primitive.content) else null
    }

    /** The web keeps only the nonzero part of a DateTimeOffset fraction in JSON. */
    private fun stamp(at: Instant): String {
        val full = RecordStamp.text(at)
        return full.take(19) + full.substring(19, 27).trimEnd('0').trimEnd('.') + full.substring(27)
    }

    private fun String?.json(): JsonElement = this?.let(::JsonPrimitive) ?: JsonNull

    // PlantNames.Genus: "monstera " becomes "Monstera". Null when nothing was typed.
    private fun genusName(genus: String?): String? {
        if (blank(genus)) return null
        val g = DotNetText.trim(genus!!)
        return g[0].uppercaseChar() + DotNetText.lower(g.substring(1))
    }

    // PlantNames.Species: " Deliciosa" becomes "deliciosa". Null when nothing was typed.
    private fun speciesName(species: String?): String? =
        if (blank(species)) null else DotNetText.lower(DotNetText.trim(species!!))

    // PlantNames.Cultivar: the cultivar without the quotes around it. Null when nothing was typed.
    private fun cultivarName(cultivar: String?): String? {
        if (blank(cultivar)) return null
        return DotNetText.trim(cultivar!!).trim('\'', '"').ifEmpty { null }
    }

    // PlantNames.Note: the locality or collector code, trimmed. Null when nothing was typed.
    private fun noteName(note: String?): String? = if (blank(note)) null else DotNetText.trim(note!!)

    // PlantNames.Botanical with the qualifier and the note: "Hoya cf. carnosa 'Krimson Queen'".
    private fun botanicalName(genus: String?, species: String?, cultivar: String?, qualifier: String?, note: String?): String? {
        val g = genusName(genus)
        val s = if (qualifier == "Sp" || qualifier == "Unknown") null else speciesName(species)
        val parts = mutableListOf<String>()
        if (g != null) parts.add(g)
        if (qualifier == "Cf" && s != null) parts.add("cf.")
        else if (qualifier == "Aff" && s != null) parts.add("aff.")
        else if (qualifier == "Sp" && g != null) parts.add("sp.")
        if (s != null) parts.add(s)
        cultivarName(cultivar)?.let { parts.add("'$it'") }
        noteName(note)?.let { parts.add(it) }
        return if (parts.isEmpty()) null else parts.joinToString(" ")
    }

    fun botanicalName(data: JsonObject): String? =
        botanicalName(data.text("genus"), data.text("species"), data.text("cultivar"),
            data.qualifier(), data.text("nameNote"))

    private fun botanicalName(form: WishForm, qualifier: String?): String? =
        botanicalName(form.genus, form.species, form.cultivar, qualifier, form.nameNote)

    /**
     * Wish.DisplayName: the botanical name, else the name typed in, trimmed. Null where Core takes
     * the text from a resource, so the app can show its own text.
     */
    fun displayName(wish: JsonObject): String? {
        val botanical = botanicalName(wish)
        if (botanical != null) return botanical
        val name = wish.text("name")
        return if (blank(name)) null else DotNetText.trim(name!!)
    }

    private fun displayName(form: WishForm, qualifier: String?): String? {
        val botanical = botanicalName(form, qualifier)
        if (botanical != null) return botanical
        return if (blank(form.name)) null else DotNetText.trim(form.name!!)
    }

    /** Wish.IsGot: the day it was got is set. */
    fun isGot(wish: JsonObject): Boolean = wish.has("gotOn")

    private fun checkRole(wish: RawRecord, context: WriteContext, role: CollectionRole) {
        require(wish.key.space == context.space && context.space.owner == RecordOwner.Collection) {
            "A wish belongs to the collection it is read from."
        }
        require(wish.key.kind == RecordKinds.wishes.name) { "The record is not a wish." }
        require(HelperSync.maySend(RecordKinds.wishes.name, wish.json, context.createdBy.orEmpty(), role)) {
            "This role cannot change a wish."
        }
    }

    // Wish.Validate, on the form's values as the page's wish has them.
    private fun validate(form: WishForm, qualifier: String?) {
        require(!(blank(form.genus) && blank(form.name) && qualifier != "Unknown")) {
            "A wish needs a genus or a name of its own."
        }
        require(qualifier != "Cf" && qualifier != "Aff" || !blank(form.species)) {
            "cf. and aff. go with a species name."
        }
        require(qualifier != "Sp" || !blank(form.genus)) { "sp. goes with a genus." }
        val price = form.mostToPay?.let { (it as? JsonPrimitive)?.content?.toDoubleOrNull() }
        require(price == null || price >= 0) { "The most to pay cannot be negative." }
    }

    // Entity.TouchUpdatedAt: one tick past the stored text when the clock is behind it, the clock when it is more than a day ahead.
    private fun updatedAt(data: JsonObject, now: Instant, zone: TimeZone): String {
        data.text("updatedAt")?.let { requireNotNull(timestamp(it, zone)) { "The record's updatedAt cannot be read." } }
        return stamp(nextUpdatedPast(data, now, zone))
    }

    private fun MutableList<JsonEdit>.set(key: String, value: JsonElement) {
        add(JsonEdit.Set(listOf(JsonStep.Field(key)), value))
    }

    private fun MutableList<JsonEdit>.putUpdatedAt(data: JsonObject, now: Instant, zone: TimeZone) {
        set("updatedAt", JsonPrimitive(updatedAt(data, now, zone)))
    }

    // IndexedDbEntityRepository.SaveAsync gives a record with no creation time the clock's.
    private fun MutableList<JsonEdit>.putCreatedAt(data: JsonObject, now: Instant, zone: TimeZone) {
        val raw = data.text("createdAt") ?: run {
            set("createdAt", JsonPrimitive(stamp(now)))
            return
        }
        val parsed = requireNotNull(timestamp(raw, zone)) { "The record's createdAt cannot be read." }
        if (parsed == MIN_INSTANT) set("createdAt", JsonPrimitive(stamp(now)))
    }

    /** WishService.SaveAsync for a new wish, as the page saves it. */
    fun create(form: WishForm, context: WriteContext, role: CollectionRole): RecordWrite.New {
        require(context.space.owner == RecordOwner.Collection) { "A wish belongs to a collection." }
        val qualifier = decodeQualifier(form.nameQualifier)
        val priority = decodePriority(form.priority)
        validate(form, qualifier)
        val fields = buildJsonObject {
            put("genus", form.genus.json())
            put("species", form.species.json())
            put("cultivar", form.cultivar.json())
            put("nameQualifier", qualifier.json())
            put("priority", priority.json())
            put("nameNote", form.nameNote.json())
            put("name", form.name.json())
            put("foundAt", form.foundAt.json())
            put("notes", form.notes.json())
            put("mostToPay", form.mostToPay ?: JsonNull)
            put("gotOn", JsonNull)
            put("plantId", JsonNull)
            put("propagationId", JsonNull)
            put("isGot", JsonPrimitive(false))
            put("botanicalName", botanicalName(form, qualifier).json())
            put("displayName", displayName(form, qualifier).json())
        }
        require(HelperSync.maySend(RecordKinds.wishes.name, fields.toString(), context.createdBy.orEmpty(), role)) {
            "This role cannot change a wish."
        }
        val moment = stamp(context.now)
        val data = buildJsonObject {
            fields.forEach { (k, v) -> put(k, v) }
            put("id", JsonPrimitive(requireNotNull(guid(context.newId())) { "A new record needs a GUID." }))
            put("createdAt", JsonPrimitive(moment))
            put("updatedAt", JsonPrimitive(moment))
            put("deletedAt", JsonNull)
        }
        return RecordWrite.New(RawRecord.read(context.space, RecordKinds.wishes.name, data.toString()))
    }

    /** WishService.SaveAsync for the form's edit of a stored wish. Writes only what changed. */
    fun edit(wish: RawRecord, form: WishForm, context: WriteContext, role: CollectionRole): RecordWrite.Edit {
        checkRole(wish, context, role)
        val data = wish.data
        val qualifier = decodeQualifier(form.nameQualifier)
        val priority = decodePriority(form.priority)
        validate(form, qualifier)
        val edits = mutableListOf<JsonEdit>()
        textField(data, "genus", form.genus, edits)
        textField(data, "species", form.species, edits)
        textField(data, "cultivar", form.cultivar, edits)
        enumField(data, "nameQualifier", qualifier, ::decodeQualifier, edits)
        enumField(data, "priority", priority, ::decodePriority, edits)
        textField(data, "nameNote", form.nameNote, edits)
        textField(data, "name", form.name, edits)
        textField(data, "foundAt", form.foundAt, edits)
        textField(data, "notes", form.notes, edits)
        priceField(data, form.mostToPay, edits)
        // The computed names are stored too, so they are written when the name fields move them.
        val afterBotanical = botanicalName(form, qualifier)
        if (botanicalName(data) != afterBotanical) edits.set("botanicalName", afterBotanical.json())
        val afterDisplay = displayName(form, qualifier)
        if (displayName(data) != afterDisplay) edits.set("displayName", afterDisplay.json())
        edits.putCreatedAt(data, context.now, context.zone)
        edits.putUpdatedAt(data, context.now, context.zone)
        return RecordWrite.Edit(wish.key, edits)
    }

    private fun textField(data: JsonObject, key: String, value: String?, edits: MutableList<JsonEdit>) {
        if (data.text(key) != value) edits.set(key, value.json())
    }

    private fun enumField(data: JsonObject, key: String, value: String?, decode: (String?) -> String?,
                          edits: MutableList<JsonEdit>) {
        val primitive = data.webField(key) as? JsonPrimitive
        val stored = if (primitive?.isString == true) decode(primitive.content) else null
        if (stored != value) edits.set(key, value.json())
    }

    private fun priceField(data: JsonObject, value: JsonElement?, edits: MutableList<JsonEdit>) {
        val stored = data.webField("mostToPay")?.takeIf { it !is JsonNull }
        if (stored != value) edits.set("mostToPay", value ?: JsonNull)
    }

    // The wish's live photos, newest first, as IPhotoRepository.GetForAsync lists them.
    /** Subject ids alone are not unique across record kinds (for example after an import). */
    fun belongsToWish(photo: RawRecord, wishId: String): Boolean = photo.key.kind == RecordKinds.photos.name &&
        guid(photo.data.text("subjectId")) == wishId && isWishPhoto(photo.data)

    internal fun isWishPhoto(data: JsonObject): Boolean {
        val raw = data.webField("subjectType") as? JsonPrimitive ?: return false
        return DotNetEnum.parse(raw.content, SubjectType.entries, true) == SubjectType.Wish
    }

    /** Missing or unreadable dates sort last; viewing or moving a photo never repairs its metadata. */
    internal fun photoTakenAt(data: JsonObject, zone: TimeZone): Instant? = timestamp(data.text("takenAt"), zone)

    private fun livePhotos(wish: RawRecord, photos: List<RawRecord>, zone: TimeZone): List<RawRecord> =
        photos.filter { photo ->
            photo.key.space == wish.key.space && belongsToWish(photo, wish.key.id) && !photo.data.has("deletedAt")
        }.sortedByDescending { photoTakenAt(it.data, zone) }

    // IndexedDbEntityRepository.DeleteAsync and IndexedDbPhotoRepository.DeleteAsync: one stamp for both dates.
    private fun softDelete(data: JsonObject, now: Instant, zone: TimeZone): List<JsonEdit> {
        val moment = JsonPrimitive(updatedAt(data, now, zone))
        return listOf(
            JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), moment),
            JsonEdit.Set(listOf(JsonStep.Field("deletedAt")), moment))
    }

    /** WishService.DeleteAsync: the photos are soft-deleted first, then the wish. */
    fun delete(wish: RawRecord, photos: List<RawRecord>, context: WriteContext, role: CollectionRole): WishDelete {
        checkRole(wish, context, role)
        val own = livePhotos(wish, photos, context.zone)
        val writes = mutableListOf<RecordWrite>()
        for (photo in own)
            writes.add(RecordWrite.Edit(photo.key, softDelete(photo.data, context.now, context.zone)))
        if (!wish.data.has("deletedAt"))
            writes.add(RecordWrite.Edit(wish.key, softDelete(wish.data, context.now, context.zone)))
        return WishDelete(writes, own.map { it.key.id })
    }

    /**
     * The soft delete of one stored photo removed in the wish form, written only by Save. It is the same soft delete
     * [delete] uses for the wish's photos, so the rule is not written a second time.
     */
    fun removePhoto(photo: RawRecord, context: WriteContext, role: CollectionRole): RecordWrite.Edit {
        require(photo.key.space == context.space && context.space.owner == RecordOwner.Collection) {
            "A photo belongs to the collection it is read from."
        }
        require(photo.key.kind == RecordKinds.photos.name) { "The record is not a photo." }
        require(!photo.data.has("deletedAt")) { "The photo is already deleted." }
        require(HelperSync.maySend(RecordKinds.photos.name, photo.json, context.createdBy.orEmpty(), role)) {
            "This role cannot change a photo."
        }
        return RecordWrite.Edit(photo.key, softDelete(photo.data, context.now, context.zone))
    }

    /** The plant or propagation a got wish's photos went to, as [markGot] picks it, or null. */
    fun became(wish: RawRecord): RecordKey? {
        val data = wish.data
        if (!data.has("gotOn")) return null
        val plant = guid(data.text("plantId"))
        val id = plant ?: guid(data.text("propagationId")) ?: return null
        return RecordKey(wish.key.space, if (plant != null) RecordKinds.plants.name else RecordKinds.propagations.name, id)
    }

    /** WishService.MarkGotAsync. A wish that is deleted or already got gives no writes. */
    fun markGot(wish: RawRecord, photos: List<RawRecord>, plantId: String?, propagationId: String?,
                context: WriteContext, role: CollectionRole): WishGot {
        checkRole(wish, context, role)
        val data = wish.data
        if (data.has("deletedAt") || data.has("gotOn")) return WishGot(emptyList(), false)
        val plant = plantId?.let { requireNotNull(guid(it)) { "The plant id must be a GUID." } }
        val propagation = propagationId?.let { requireNotNull(guid(it)) { "The propagation id must be a GUID." } }
        val edits = mutableListOf<JsonEdit>()
        edits.set("gotOn", JsonPrimitive(context.now.toLocalDateTime(context.zone).date.toString()))
        if (guid(data.text("plantId")) != plant) edits.set("plantId", plant.json())
        if (guid(data.text("propagationId")) != propagation) edits.set("propagationId", propagation.json())
        edits.set("isGot", JsonPrimitive(true))
        edits.putCreatedAt(data, context.now, context.zone)
        edits.putUpdatedAt(data, context.now, context.zone)
        val writes = mutableListOf<RecordWrite>(RecordWrite.Edit(wish.key, edits))
        // The photos were of the plant before it was bought, so they go with it as reference photos.
        val subject = plant ?: propagation
        if (subject != null) {
            val type = if (plant != null) "Plant" else "Propagation"
            for (photo in livePhotos(wish, photos, context.zone))
                writes.add(movePhoto(photo, type, subject, context.now, context.zone))
        }
        return WishGot(writes, true)
    }

    private fun movePhoto(photo: RawRecord, type: String, subject: String, now: Instant, zone: TimeZone): RecordWrite.Edit {
        val data = photo.data
        val edits = mutableListOf<JsonEdit>()
        if (data.text("subjectType") != type) edits.set("subjectType", JsonPrimitive(type))
        if (guid(data.text("subjectId")) != subject) edits.set("subjectId", JsonPrimitive(subject))
        if ((data.webField("isReference") as? JsonPrimitive)?.booleanOrNull != true) edits.set("isReference", JsonPrimitive(true))
        edits.putUpdatedAt(data, now, zone)
        return RecordWrite.Edit(photo.key, edits)
    }

    /** WishService.PutBackAsync. What the wish became is not touched, and its photos stay where they are. */
    fun putBack(wish: RawRecord, context: WriteContext, role: CollectionRole): List<RecordWrite> {
        checkRole(wish, context, role)
        val data = wish.data
        if (data.has("deletedAt") || !data.has("gotOn")) return emptyList()
        val edits = mutableListOf<JsonEdit>()
        edits.set("gotOn", JsonNull)
        if (guid(data.text("plantId")) != null) edits.set("plantId", JsonNull)
        if (guid(data.text("propagationId")) != null) edits.set("propagationId", JsonNull)
        edits.set("isGot", JsonPrimitive(false))
        edits.putCreatedAt(data, context.now, context.zone)
        edits.putUpdatedAt(data, context.now, context.zone)
        return listOf(RecordWrite.Edit(wish.key, edits))
    }
}
