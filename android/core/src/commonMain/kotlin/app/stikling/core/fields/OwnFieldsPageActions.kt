package app.stikling.core.fields

import app.stikling.core.storage.webField
import app.stikling.core.model.DotNetText
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*

/** Construct from fresh raw rows before each action, including deleted rows for name reuse. */
class OwnFieldsPageActions(
    fields: List<RawRecord>, plants: List<RawRecord>, context: WriteContext, role: CollectionRole, danish: Boolean,
) {
    init { require(OwnFieldsPageRules.mayOpen(role)) }
    private val originals = (fields + plants).associateBy { it.key }
    private val writes = OwnFieldWrites(fields.map { it.forService(definitionNames) },
        plants.map { it.forService(plantNames) }, context, role, danish)

    fun add(name: String, kind: FieldKind = FieldKind.Text, choices: String = "",
            isLink: Boolean = false, several: Boolean = false): FieldAddition {
        val added = writes.add(name, kind,
            if (kind == FieldKind.Choice) choices.split('\n').map(DotNetText::trim) else emptyList(),
            kind == FieldKind.Text && isLink, kind == FieldKind.Choice && several)
        return added.copy(writes = originalSpelling(added.writes))
    }

    fun rename(id: String, name: String) = originalSpelling(writes.rename(id, name))
    fun changeKind(id: String, kind: FieldKind) = originalSpelling(writes.setKind(id, kind))
    fun setLink(id: String, enabled: Boolean) = originalSpelling(writes.setLink(id, enabled))
    fun setSeveral(id: String, enabled: Boolean) = originalSpelling(writes.setSeveralPicks(id, enabled))
    fun addChoice(id: String, choice: String) = originalSpelling(writes.addChoice(id, choice))
    fun removeChoice(id: String, choice: String) = originalSpelling(writes.removeChoice(id, choice))
    fun renameChoice(id: String, choice: String, to: String): ChangedPlants {
        val result = writes.renameChoice(id, choice, to)
        return result.copy(writes = originalSpelling(result.writes))
    }
    fun remove(id: String) = originalSpelling(writes.remove(id))

    // The existing writer expects camel case. Bind the last spelling on read, but apply only
    // its actual edits to the real record. The normalized snapshot is never stored.
    private fun RawRecord.forService(names: List<String>): RawRecord {
        if (data.keys.none { stored -> names.any { it != stored && it.equals(stored, true) } }) return this
        val normalized = data.toMutableMap()
        for (name in names) data.webField(name)?.let { normalized[name] = it }
        return RawRecord.read(key.space, key.kind, JsonObject(normalized).toString())
    }

    private fun originalSpelling(batch: List<RecordWrite>): List<RecordWrite> = batch.map { write ->
        if (write !is RecordWrite.Edit) return@map write
        val data = originals.getValue(write.key).data
        write.copy(edits = write.edits.map { edit ->
            val field = (edit.path.first() as JsonStep.Field).name
            val actual = data.keys.lastOrNull { it.equals(field, true) } ?: field
            val path = listOf(JsonStep.Field(actual)) + edit.path.drop(1)
            when (edit) {
                is JsonEdit.Set -> edit.copy(path = path)
                is JsonEdit.Remove -> edit.copy(path = path)
            }
        })
    }

    private companion object {
        val common = listOf("createdAt", "updatedAt", "deletedAt")
        val definitionNames = common + listOf("name", "kind", "isLink", "severalPicks", "choices")
        val plantNames = common + listOf("ownFields", "nickname", "genus", "species", "collectionNumber", "count", "waterAt",
            "quarantineDays", "transitionCheckWeeks", "pricePaid", "soldPrice", "reservoirFillCm", "lowestTemperature",
            "dryWeightGrams", "wateredWeightGrams", "quarantinedSince", "dormantSince", "transitionSince", "rootsWashedOn",
            "firstWaterRootOn", "firstNewLeafOn", "acquiredOn", "innerPotId", "outerPotId", "parentPlantId",
            "pottedWithPlantId", "medium", "origin", "status", "wateringFeedEvery", "verdictRating")
    }
}
