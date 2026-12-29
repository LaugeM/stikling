package app.stikling.core.crosses

import app.stikling.core.edits.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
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
fun breedingFields(kind: SeedRecordKind, obj: JsonObject) = buildJsonObject {
    fieldNames.getValue(kind).forEach { put(it,obj.webField(it) ?: JsonNull) }
}
class InvalidBreedingFields(val keys: List<String>): Exception()

/** The grouped three-way form merge used by the web RecordGroups. The caller holds the pull lock.
 * Unedited fields and unknown extensions belong to the newest stored record, not to the form. */
object BreedingEditRules {
    /** Compare a changed tombstone with the actual prior opening, not just its collection id. */
    fun previousLotJson(start: BreedingForms.LotStart?) = start?.derived?.stored?.json

    fun save(kind: SeedRecordKind, before: RawRecord?, stored: RawRecord?, id: String, fields: JsonObject,
             pages: BreedingPages, start: BreedingForms.LotStart?, context: WriteContext, today: LocalDate,
             role: CollectionRole, answers: EditAnswers): List<RecordWrite> {
        require(role == CollectionRole.Editor && pages.space == context.space)
        val base = before?.let { EditBase.of(stored, it, answers, context) }
        val latest = base?.row
        val normalized = breedingFields(kind, fields)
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
