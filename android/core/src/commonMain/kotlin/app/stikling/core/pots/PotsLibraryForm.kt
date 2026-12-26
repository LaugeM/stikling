package app.stikling.core.pots

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.EditShape
import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.plantform.formEpoch
import app.stikling.core.plantform.formStamp
import app.stikling.core.plantform.madeFrom
import app.stikling.core.stock.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*

enum class LibraryKind { Inner, Outer, Standalone, Propagation }
enum class LibraryGroup { Inner, Outer, Standalone }
enum class LibraryMaterial { Plastic, Ceramic, Terracotta, Glass, Metal, Other }
enum class LibraryColour { White, Black, Grey, Clear, Beige, Brown, Green, Blue, Pink, Patterned }
enum class LibraryWatering { Wick, Submerged }

internal inline fun <reified E : Enum<E>> JsonObject.option(name: String, default: E? = null): E? {
    val value = webField(name) ?: return default
    if (value == JsonNull && default == null) return null
    require(value is JsonPrimitive && value != JsonNull)
    val known = DotNetEnum.parse(value.content, enumValues<E>().toList(), ignoreCase = true)
    // JsonStringEnumConverter accepts undefined Int32 values, but not unrecognised words.
    if (known == null) require(value.content.trim().toIntOrNull() != null) { "Unreadable $name." }
    return known
}

/** Measurements are exact centimetres, except the rim which is in millimetres. */
data class LibraryPot(
    val kind: LibraryKind = LibraryKind.Inner, val name: String? = null,
    val material: LibraryMaterial = LibraryMaterial.Plastic, val colour: LibraryColour? = null,
    val topCm: String? = null, val bottomCm: String? = null, val heightCm: String? = null, val rimMm: String? = null,
    val owned: Int = 1, val watering: LibraryWatering? = null, val notes: String? = null,
    /** Values written by a newer version are preserved until the user actually chooses that field. */
    val unknownOptions: Map<String,JsonPrimitive> = emptyMap(),
) {
    val isContainer get() = kind == LibraryKind.Propagation
    val hasDetails get() = bottomCm != null || heightCm != null || rimMm != null || watering != null ||
        notes?.let(DotNetText::trim).orEmpty().isNotEmpty()
    val showWateringOptions get() = !isContainer && watering != null

    fun pickKind(picked: LibraryKind, editing: Boolean, materialPicked: Boolean): LibraryPot {
        require(picked in PotsLibraryForm.kinds(if (editing) kind else null))
        return copy(kind = picked, unknownOptions = unknownOptions - "group", rimMm = rimMm.takeUnless { picked == LibraryKind.Propagation },
            material = if (editing || materialPicked) material else if (picked == LibraryKind.Outer) LibraryMaterial.Ceramic else LibraryMaterial.Plastic)
    }

    fun pickMaterial(picked: LibraryMaterial) = copy(material = picked, unknownOptions = unknownOptions - "material")
    fun toggleColour(picked: LibraryColour) = copy(colour = picked.takeUnless { it == colour && "colour" !in unknownOptions }, unknownOptions = unknownOptions - "colour")
    fun pickWatering(picked: LibraryWatering) = copy(watering = picked, unknownOptions = unknownOptions - "selfWatering")
    fun selfWatering(enabled: Boolean) = copy(watering = LibraryWatering.Wick.takeIf { enabled }, unknownOptions = unknownOptions - "selfWatering")
    fun anotherSize() = copy(topCm = null, bottomCm = null, heightCm = null)

    internal fun fields(coverId: String?) = buildJsonObject {
        fun textField(name: String, text: String?) = put(name, text?.let(::JsonPrimitive) ?: JsonNull)
        fun size(name: String, text: String?) = put(name, storedDecimal(text?.let(::JsonPrimitive))?.let { Json.parseToJsonElement(it) } ?: JsonNull)
        fun choice(key: String, displayed: String?, fallback: Boolean) {
            val unknown = unknownOptions[key]?.takeIf { fallback }
            if (unknown != null) put(key,unknown) else textField(key,displayed)
        }
        choice("group", if (isContainer) "Standalone" else kind.name, kind == LibraryKind.Standalone || isContainer)
        put("forPropagation", isContainer)
        textField("name", name); choice("material", material.name, material == LibraryMaterial.Plastic)
        choice("colour", colour?.name, colour == LibraryColour.Patterned)
        size("topCm", topCm); size("bottomCm", bottomCm); size("heightCm", heightCm); size("rimMm", rimMm)
        put("owned", owned); choice("selfWatering", watering?.name, watering == LibraryWatering.Submerged); textField("notes", notes); textField("coverPhotoId", coverId)
    }

    companion object {
        fun from(data: JsonObject): LibraryPot {
            val unknown = mutableMapOf<String,JsonPrimitive>()
            fun <E: Enum<E>> presented(field: String, known: E?, unknownDisplay: E): E? {
                if (known != null) return known
                val raw = data.webField(field) as? JsonPrimitive ?: return null
                if (raw == JsonNull) return null
                unknown[field] = raw
                return unknownDisplay
            }
            val group = presented("group",data.option("group", LibraryGroup.Inner),LibraryGroup.Standalone)!!
            val material = presented("material",data.option("material",LibraryMaterial.Plastic),LibraryMaterial.Plastic)!!
            val colour = presented("colour",data.option<LibraryColour>("colour"),LibraryColour.Patterned)
            val watering = presented("selfWatering",data.option<LibraryWatering>("selfWatering"),LibraryWatering.Submerged)
            val container = data.bool("forPropagation") ?: false
            return LibraryPot(if (container) LibraryKind.Propagation else LibraryKind.valueOf(group.name), data.text("name"),
                material, colour,
                storedDecimal(data.webField("topCm")), storedDecimal(data.webField("bottomCm")),
                storedDecimal(data.webField("heightCm")), storedDecimal(data.webField("rimMm")),
                data.webField("owned")?.let { requireNotNull((it as? JsonPrimitive)?.intOrNull) } ?: 1,
                watering, data.text("notes"),unknown.toMap())
        }
    }
}

/** A pot the screen was going to change is not stored any more. */
class PotGoneException : Exception()

/** Form actions for the library; photos added in a form are already saved before its pot. */
object PotsLibraryForm {
    /** What only means something together, as in the web's `RecordGroups`. */
    private val shape = EditShape(groups = listOf(listOf("group", "forPropagation")))

    fun kinds(editingKind: LibraryKind?) = LibraryKind.entries.filter {
        editingKind == null || (it == LibraryKind.Propagation) == (editingKind == LibraryKind.Propagation)
    }
    fun newPot(tab: LibraryKind) = LibraryPot().pickKind(tab, editing = false, materialPicked = false)
    fun sameName(a: String?, b: String?) = a?.let(DotNetText::trim)?.let(DotNetText::ignoreCaseKey) ==
        b?.let(DotNetText::trim)?.let(DotNetText::ignoreCaseKey)

    /** Return all validation messages in web order, keyed to Supplies.resx. */
    fun errors(pot: LibraryPot): List<String> {
        val fields = pot.fields(null)
        fun canonical(k: String) = storedDecimal(fields[k])
        val top = canonical("topCm"); val bottom = canonical("bottomCm"); val rim = canonical("rimMm")
        fun positive(v: String?) = v != null && !v.startsWith('-') && v != "0"
        fun signedCompare(a: String, b: String): Int = when {
            a.startsWith('-') && !b.startsWith('-') -> -1
            !a.startsWith('-') && b.startsWith('-') -> 1
            a.startsWith('-') -> -compareDecimal(a.drop(1), b.drop(1))
            else -> compareDecimal(a,b)
        }
        return buildList {
            if (pot.isContainer && pot.name?.let(DotNetText::trim).isNullOrEmpty()) add("PotNeedsNameContainer")
            if (pot.owned < 1) add("PotNeedsOne")
            if (listOf(top,bottom,rim,canonical("heightCm")).any { it != null && !positive(it) }) add("PotMeasurement")
            if (top != null && bottom != null && signedCompare(bottom,top) > 0) add("PotBottomWider")
            if (positive(top) && positive(rim) && runCatching { validateSizes(buildJsonObject {
                    put("topCm", fields.getValue("topCm")); put("rimMm", fields.getValue("rimMm"))
                }) }.isFailure) add("PotRimTooWide")
        }
    }

    /**
     * Save only changed form fields. The latest stored cover wins unless the form removed it. [attempted] is what
     * earlier tries of a new pot's form set out to store. One can be stored and still be reported as failed. It stops
     * to ask with AskFirst when the pot was changed in the same place or deleted meanwhile and [answers] don't settle it.
     */
    fun save(potId: String, pot: LibraryPot, original: RawRecord?, latest: RawRecord?, removedPhotos: Set<String>,
             context: WriteContext, role: CollectionRole, attempted: Collection<RawRecord> = emptyList(), answers: EditAnswers = EditAnswers()): RecordWrite {
        val kind = RecordKinds.pots.name
        authorize(context, role, kind)
        val id = requireNotNull(guid(potId))
        listOfNotNull(original, latest).forEach { listOf(it).scoped(context, kind); require(it.key.id == id) }
        require(errors(pot).isEmpty()) { "The pot form is invalid." }
        if (original == null && latest == null) {
            return makeRecord(kind, { pot.fields(null).forEach { (k,v) -> put(k,v) } }, id, context)
        }
        // One that was never seen in the library is only said to be gone, as nothing was opened that could come back
        if (original == null && (latest == null || !latest.live(context))) throw PotGoneException()
        val base = EditBase.of(latest, checkNotNull(original ?: latest), answers, context)
        val now = base.row
        val cover = now.data.idAt("coverPhotoId")?.takeUnless { chosen -> removedPhotos.any { guid(it) == chosen } }
        val stored = LibraryPot.from(now.data).fields(null)
        val typed = pot.fields(null)
        var opened = original
        var start = original?.let { LibraryPot.from(it.data).fields(null) }
        if (original == null) {
            // A retry has no opening copy to merge with a second device's edit.
            val changedSinceCreation = now.data.instant("updatedAt", context) != now.data.instant("createdAt", context)
            val sameForm = stored == typed
            // A successful retry must leave the first save's timestamp alone: a newer offline count still wins.
            if (sameForm && cover == now.data.idAt("coverPhotoId"))
                return RecordWrite.Edit(now.key, emptyList())
            // What an earlier try stored is the form's own, so the form goes on from it
            if (attempted.any { it.data == now.data }) {
                opened = now
                start = stored
            } else if (!sameForm && changedSinceCreation)
                start = shape.madeFrom(stored, typed, attempted.lastOrNull()?.let { LibraryPot.from(it.data).fields(null) })
        }
        val old = LibraryPot.from((opened ?: now).data)
        // A form that still makes the pot can still give it any kind
        require(pot.kind in kinds(old.kind.takeIf { opened === original && (original != null || start == null) }))
        // The pot has to hold by the same rules as the form when it is put together with what another device changed
        val merged = start?.let { shape.merge(it, typed, stored, answers) { fields -> errors(LibraryPot.from(fields)) } } ?: typed
        // Everything newer was kept on a retry, so there is nothing left to save
        if (original == null && merged == stored && cover == now.data.idAt("coverPhotoId"))
            return RecordWrite.Edit(now.key, emptyList())
        // Keep unknown members and the spelling of untouched numbers, even when they were quoted.
        val formFields = buildJsonObject {
            merged.forEach { (k,v) ->
                if (k == "coverPhotoId") put(k, cover?.let(::JsonPrimitive) ?: JsonNull)
                else if (start == null || stored[k] != v) put(k,v)
            }
        }
        val creation = when {
            opened != null && opened.data.instant("createdAt",context) != formEpoch ->
                opened.data.webField("createdAt")!!
            opened == null ->
                now.data.webField("createdAt") ?: JsonPrimitive(formStamp(context.now))
            else -> JsonPrimitive(formStamp(context.now))
        }
        val changed = buildJsonObject {
            formFields.forEach { (k,v) -> put(k,v) }
            put("createdAt",creation)
        }
        return base.writes(listOf(edit(now, changed, context, firstSave = false)), context).single()
    }

    fun addToShopping(pot: RawRecord, shopping: List<RawRecord>, family: (RawRecord) -> String, c: WriteContext, role: CollectionRole) =
        StockWrites(c,role).addPot(pot,shopping,family)
    fun setCover(pot: RawRecord, photo: RawRecord, c: WriteContext, role: CollectionRole) = PotWrites.setCover(pot,photo,c,role)
    fun remove(id: String, pot: RawRecord?, photos: List<RawRecord>, c: WriteContext, role: CollectionRole) = PotWrites.delete(id,pot,photos,c,role)
}
