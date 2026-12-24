package app.stikling.core.pots

import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.plantform.formEpoch
import app.stikling.core.plantform.formStamp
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

/**
 * A change from another device and this form each held, but not together. [keys] are as from
 * [PotsLibraryForm.errors], and [latest] is the record the form has to be read together with.
 */
class PotMergeException(val keys: List<String>, val latest: RawRecord) : IllegalArgumentException("The pot would be invalid after the merge.")

/** Form actions for the library; photos added in a form are already saved before its pot. */
object PotsLibraryForm {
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

    /** Save only changed form fields. The latest stored cover wins unless the form removed it. */
    fun save(potId: String, pot: LibraryPot, original: RawRecord?, latest: RawRecord?, removedPhotos: Set<String>,
             context: WriteContext, role: CollectionRole): RecordWrite {
        val kind = RecordKinds.pots.name
        authorize(context, role, kind)
        val id = requireNotNull(guid(potId))
        listOfNotNull(original, latest).forEach { listOf(it).scoped(context, kind); require(it.key.id == id) }
        require(errors(pot).isEmpty()) { "The pot form is invalid." }
        val cover = latest?.takeIf { it.live(context) }?.data?.idAt("coverPhotoId")?.takeUnless { chosen -> removedPhotos.any { guid(it) == chosen } }
        if (original == null && latest == null) {
            return makeRecord(kind, { pot.fields(null).forEach { (k,v) -> put(k,v) } }, id, context)
        }
        val baseline = requireNotNull(original ?: latest)
        val old = LibraryPot.from(baseline.data)
        require(pot.kind in kinds(old.kind))
        // SaveAsync uses the copy made when the form opened; a missing latest row only clears its cover.
        val current = requireNotNull(latest ?: original)
        val tombstone = !current.live(context)
        // Only a field changed since the form opened is written over the newest record. A remote
        // delete has no fields left to compare, so the whole form is written to bring the pot back.
        val before = if (original == null || tombstone) null
        else LibraryPot.from(original.data).fields(original.data.idAt("coverPhotoId"))
        // Keep unknown members and the spelling of untouched numbers, even when they were quoted.
        val formFields = buildJsonObject {
            pot.fields(cover).forEach { (k,v) -> if (k == "coverPhotoId" || before?.get(k) != v) put(k,v) }
        }
        val creation = when {
            original != null && original.data.instant("createdAt",context) != formEpoch ->
                original.data.webField("createdAt")!!
            original == null && latest != null ->
                latest.data.webField("createdAt") ?: JsonPrimitive(formStamp(context.now))
            else -> JsonPrimitive(formStamp(context.now))
        }
        // A pot deleted elsewhere comes back with every field the opened record had, as the web
        // saves its whole copy, so a field this version doesn't know isn't lost.
        val changed = if (tombstone && original != null) {
            restored(original.data, formFields + ("createdAt" to creation))
        } else {
            buildJsonObject {
                formFields.forEach { (k,v) -> put(k,v) }
                if (tombstone || latest == null) put("deletedAt",JsonNull)
                put("createdAt",creation)
            }
        }
        val save = edit(current, changed, context, firstSave = false)
        // The merge with a change from another device must still hold by the same rules as the form.
        if (latest != null) {
            val merged = LibraryPot.from(current.edit(save.edits).data)
            val problems = errors(merged)
            if (problems.isNotEmpty()) throw PotMergeException(problems, latest)
        }
        return if (latest == null) RecordWrite.New(requireNotNull(original).editToSave(save.edits)) else save
    }

    fun addToShopping(pot: RawRecord, shopping: List<RawRecord>, family: (RawRecord) -> String, c: WriteContext, role: CollectionRole) =
        StockWrites(c,role).addPot(pot,shopping,family)
    fun setCover(pot: RawRecord, photo: RawRecord, c: WriteContext, role: CollectionRole) = PotWrites.setCover(pot,photo,c,role)
    fun remove(id: String, pot: RawRecord?, photos: List<RawRecord>, c: WriteContext, role: CollectionRole) = PotWrites.delete(id,pot,photos,c,role)
}
