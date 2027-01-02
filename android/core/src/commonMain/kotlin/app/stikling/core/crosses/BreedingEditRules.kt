package app.stikling.core.crosses

import app.stikling.core.edits.*
import app.stikling.core.plantform.madeFrom
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.storage.isDeletedByNameOnly
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.storage.setEdits
import app.stikling.core.sync.updatedToPass
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

private val fieldNames = mapOf(
    SeedRecordKind.Cross to "name podParentPlantId podParentName pollenParentPlantId pollenParentName pollinatedOn method pollenIsStored pollenId bagged flowersPollinated note outcome podsSet seedRipeOn seedAmount seedAmountUnit seedAmountIsAbout",
    SeedRecordKind.Lot to "genus species cultivar crossId source sellerId collectedOn sowBy amount amountUnit amountIsAbout note usedUpOn",
    SeedRecordKind.Pollen to "fromPlantId fromName genus species collectedOn keptIn amount note usedUpOn",
    SeedRecordKind.Test to "seedLotId testedOn sown cameUp note",
).mapValues { it.value.split(' ') }

private fun shape(kind: SeedRecordKind) = EditShape(groups = when(kind) {
    SeedRecordKind.Cross -> listOf(listOf("podParentPlantId","podParentName"),listOf("pollenIsStored","pollenId","pollenParentPlantId","pollenParentName"),listOf("seedAmount","seedAmountUnit","seedAmountIsAbout"))
    SeedRecordKind.Lot -> listOf(listOf("genus","species","cultivar"),listOf("source","sellerId"),listOf("amount","amountUnit","amountIsAbout"))
    SeedRecordKind.Pollen -> listOf(listOf("fromPlantId","fromName","genus","species"))
    SeedRecordKind.Test -> emptyList()
})
/** The same field groups the user reviews after a destructive confirmation went stale. */
fun breedingReviewUnits(kind: SeedRecordKind): List<EditUnit> {
    val groups = shape(kind).groups
    return fieldNames.getValue(kind).map { field -> EditUnit(groups.firstOrNull { field in it } ?: listOf(field)) }.distinct()
}

fun breedingFields(kind: SeedRecordKind, obj: JsonObject) = buildJsonObject {
    fieldNames.getValue(kind).forEach { put(it,obj.webField(it) ?: JsonNull) }
}
fun SeedRecordKind.quantityField(): String? = when (this) {
    SeedRecordKind.Cross -> "seedAmount"
    SeedRecordKind.Lot -> "amount"
    else -> null // A pollen amount is text (for example "one tube").
}

class InvalidBreedingFields(val keys: List<String>): Exception()

/** The grouped three-way form merge used by the web RecordGroups. The caller holds the pull lock.
 * Unedited fields and unknown extensions belong to the newest stored record, not to the form. */
object BreedingEditRules {
    /** Compare a changed tombstone with the actual prior opening, not just its collection id. */
    fun previousLotJson(start: BreedingForms.LotStart?) = start?.derived?.stored?.json

    /** Text like 12.000 or 12,000, which may be meant as twelve thousand. The web form refuses it the same way. */
    private val looksGrouped = Regex("[+-]?[1-9][0-9]{0,2}([.,][0-9]{3})+")

    /** TypedNumber.TryRead accepts a leading sign and either decimal point, not an exponent or grouping. */
    private val typedDecimal = Regex("[+-]?(?:[0-9]+(?:[.,][0-9]*)?|[.,][0-9]+)")
    fun isDecimalInput(text: String): Boolean = text.isBlank() || typedDecimal.matches(text.trim())

    /** Check grouping before parsing: "1.000.000" must give the web grouping message, not a decimal error. */
    fun quantityInputProblem(text: String, openedText: String?, unit: JsonElement?): String? = when {
        !seedAmountInGrams(unit) && text != openedText && looksGrouped.matches(text.trim()) -> "amount_grouped"
        !isDecimalInput(text) -> "amount"
        else -> null
    }

    private fun enteredCounts(kind: SeedRecordKind, fields: JsonObject, before: RawRecord?, latest: RawRecord?): JsonObject {
        if (kind != SeedRecordKind.Cross) return fields
        val parsed = fields.toMutableMap()
        for (key in listOf("flowersPollinated", "podsSet")) {
            val value = fields[key]?.takeUnless { it == JsonNull } ?: continue
            val text = (value as? JsonPrimitive)?.content?.trim()
            val n = text?.takeIf { it.matches(Regex("[+-]?[0-9]+")) }?.toIntOrNull()
                ?: throw InvalidBreedingFields(listOf(key))
            // Retyping a count does not replace a concurrent change when only its spelling differed.
            parsed[key] = listOfNotNull(before?.data?.webField(key), latest?.data?.webField(key))
                .firstOrNull { (it as? JsonPrimitive)?.intOrNull == n } ?: JsonPrimitive(n)
        }
        return JsonObject(parsed)
    }

    private fun enteredQuantity(kind: SeedRecordKind, fields: JsonObject, opening: JsonObject?, latest: RawRecord?, language: String): JsonObject {
        val key = kind.quantityField() ?: return fields
        val input = fields[key] as? JsonPrimitive ?: return fields
        val original = opening?.webField(key)
        if (!input.isString || input == original) return fields
        val shown = opening?.let { BreedingForms.displayedAmount(it, key, language) }
        quantityInputProblem(input.content, shown, fields[key + "Unit"])?.let { throw InvalidBreedingFields(listOf(it)) }
        val token = JsonPrimitive(input.content.trim().replace(',', '.'))
        if (!BreedingForms.validAmount(token)) throw InvalidBreedingFields(listOf("amount"))
        val number = requireNotNull(breedingAmountNumber(token))
        // Retyping the same number does not create a conflict with a newer change to the group.
        val equivalent = listOfNotNull(original, latest?.data?.webField(key)).firstOrNull {
            BreedingForms.validAmount(it) && breedingAmountNumber(it) == number
        }
        return JsonObject(fields + (key to (equivalent ?: Json.parseToJsonElement(number))))
    }

    /** A process can stop after the transaction but before the new form is closed. A repeat with
     * the same values acknowledges its result; a different draft or a remote edit needs a choice.
     * The preview is never written, not even a seller it might have created. */
    fun resumeCreation(kind: SeedRecordKind, stored: RawRecord, fields: JsonObject, pages: BreedingPages,
                       start: BreedingForms.LotStart?, context: WriteContext, today: LocalDate,
                       role: CollectionRole, answers: EditAnswers): List<RecordWrite> {
        require(role == CollectionRole.Editor && pages.space == context.space)
        if (!stored.isLiveForLinks() && !answers.bringBack) throw AskFirst(EditQuestion.Deleted)
        val id = stored.key.id
        val preview = save(kind, null, null, id, fields, pages, start, context, today, role, EditAnswers())
        val news = preview.filterIsInstance<RecordWrite.New>()
        val proposed = news.single { it.record.key == stored.key }.record
        val seller = news.singleOrNull { it.record.key.kind == "sellers" }
        // A provisional seller ID is not an answer (and can change between attempts). Ask about the
        // typed source without it. Materialize exactly this proposed seller only if its group wins.
        val mine = if (seller == null) proposed else proposed.edit(proposed.data.setEdits("sellerId", JsonNull))
        val made = stored.data.webField("createdAt")?.takeUnless { it == JsonNull }
        val opening = if (made == null) mine else mine.edit(mine.data.setEdits("createdAt", made))
        val base = EditBase.of(deletionView(stored, context), opening, answers, context)
        val typed = breedingFields(kind, mine.data)
        val latest = breedingFields(kind, base.row.data)
        val edit = shape(kind)
        val merged = edit.merge(edit.madeFrom(latest, typed, null), typed, latest, answers) {
            BreedingForms.errors(kind, null, it, today)
        }
        if (merged == latest && !base.comesBack) return emptyList()
        val chosen = seller?.takeIf { merged["sellerId"] == JsonNull && merged["source"] == typed["source"] }
        val ready = if (chosen == null) merged else JsonObject(merged + ("sellerId" to JsonPrimitive(chosen.record.key.id)))
        val writes = save(kind, base.row, base.row, id, ready, pages, null, context, today, role, answers)
        return listOfNotNull(chosen) + base.writes(writes, context)
    }

    /** A conflicting exact-wire deletion is only normalized in memory, after an explicit restore. */
    private fun deletionView(stored: RawRecord?, context: WriteContext): RawRecord? {
        if (stored == null || !stored.data.isDeletedByNameOnly()) return stored
        val deletion = stored.data.getValue("deletedAt")
        val previous = updatedToPass(stored.data, JsonObject(mapOf("updatedAt" to deletion)), now = context.now, zone = context.zone)
        return stored.edit(stored.data.setEdits("deletedAt", deletion) + previous?.let {
            stored.data.setEdits("updatedAt", JsonPrimitive(it))
        }.orEmpty())
    }

    fun save(kind: SeedRecordKind, before: RawRecord?, stored: RawRecord?, id: String, fields: JsonObject,
             pages: BreedingPages, start: BreedingForms.LotStart?, context: WriteContext, today: LocalDate,
             role: CollectionRole, answers: EditAnswers, sourceAtOpen: String? = before?.word("source")): List<RecordWrite> {
        require(role == CollectionRole.Editor && pages.space == context.space)
        // A web alias can look live while the exact wire stamp still says deleted. Use a
        // read-only view for the shared deletion question; do not repair storage until answered.
        if (stored?.data?.isDeletedByNameOnly() == true && (!answers.bringBack || before == null)) throw AskFirst(EditQuestion.Deleted)
        val base = before?.let { EditBase.of(deletionView(stored, context), it, answers, context) }
        val latest = base?.row
        val draft = breedingFields(kind, fields)
        // TypedSeller.FindAsync: returning to the opening text is not a new identity. Merge the
        // original pair so a concurrent seller change remains newer, even if names coincide.
        val sellerFields = if (kind == SeedRecordKind.Lot && before != null && draft["sellerId"] == JsonNull &&
            pages.cleanSeller(draft["source"]?.jsonPrimitive?.contentOrNull) == pages.cleanSeller(sourceAtOpen)) {
            JsonObject(draft + listOf("source", "sellerId").associateWith { before.data.webField(it) ?: JsonNull })
        } else draft
        val normalized = enteredQuantity(kind, enteredCounts(kind, sellerFields, before, latest), before?.data ?: start?.fields, latest, pages.language)
        fun errors(v: JsonObject) = BreedingForms.errors(kind,null,v,today)
        val mine = if (before == null) normalized else shape(kind).merge(
            breedingFields(kind,before.data),normalized,breedingFields(kind,requireNotNull(latest).data),answers,errors=::errors)
        val problems = errors(mine)
        if (problems.isNotEmpty()) throw InvalidBreedingFields(problems)
        val changes = if (latest == null) JsonObject(mine.filter { (k,v) -> v != JsonNull || start?.fields?.get(k)?.let { it != JsonNull } == true }) else
            JsonObject(mine.filter { (k,v) -> v != (latest.data.webField(k) ?: JsonNull) })
        if (changes.isEmpty() && base != null && !base.comesBack) return emptyList()
        val writes = if (kind == SeedRecordKind.Lot) {
            // A new seller and a new lot may be created in this one write. Re-key only the new lot.
            val source = if (latest != null && changes.keys.none { it in setOf("source","sellerId") }) pages.lotSource(latest) else mine["source"]?.jsonPrimitive?.contentOrNull
            val planned = BreedingForms.saveLot(pages,latest,start,changes,source,context,role)
            planned.map { w -> if (latest == null && start?.derived == null && w is RecordWrite.New && w.record.key.kind == kind.wire)
                RecordWrite.New(RawRecord.read(context.space,kind.wire,JsonObject(w.record.data + ("id" to JsonPrimitive(id))).toString())) else w }
        } else listOf(BreedingForms.save(kind,latest,changes,context.copy { id },role))
        return base?.writes(writes,context) ?: writes
    }
}
