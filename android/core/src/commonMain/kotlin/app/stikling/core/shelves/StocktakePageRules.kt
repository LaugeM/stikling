package app.stikling.core.shelves

import app.stikling.core.storage.isWebField
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.StocktakeAnswer
import app.stikling.core.plantform.FullPlantFormWrites
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.plantform.PlantRecordRules
import app.stikling.core.sellers.sellerPlantEnumView
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.setInOneSpelling
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Decisions made by Stocktake.razor. The page never opens for a helper or viewer. */
object StocktakePageRules {
    val answers = listOf(StocktakeAnswer.Here, StocktakeAnswer.NotFound, StocktakeAnswer.LabelLost)
    val departures = listOf(PlantStatus.Died, PlantStatus.GivenAway, PlantStatus.Sold)
    val reasons: List<String?> = listOf(null,"LostTrack","Culled","Pests")
    val getAgain = listOf("Yes","Maybe","No")
    fun mayOpen(role: CollectionRole) = role == CollectionRole.Editor

    /** Only contiguous equal names form a section, even when two names collate equally. */
    fun groups(room: WalkRoom, onlyUnchecked: Boolean): List<Pair<String?,List<StocktakeCard>>> {
        val sections = mutableListOf<Pair<String?,MutableList<StocktakeCard>>>()
        for (row in room.cards) {
            if (onlyUnchecked && row.mark?.answer != null) continue
            if (sections.isEmpty() || sections.last().first != row.spot) sections += row.spot to mutableListOf<StocktakeCard>()
            sections.last().second += row
        }
        return sections
    }

    /** Clearing today's mark can reveal an older mark. Re-read the overview after applying the writes. */
    fun clears(card: StocktakeCard, answer: StocktakeAnswer, today: LocalDate) =
        card.mark?.answer == answer && card.mark.on == today

    fun answer(card: StocktakeCard, choice: StocktakeAnswer, today: LocalDate, entries: List<RawRecord>,
        role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
        require(mayOpen(role) && card.raw.key.space == ctx.space)
        val writes = ShelfWrites(ctx, role)
        return if (clears(card, choice, today)) writes.clearToday(card.plant.id, entries)
        else listOf(writes.record(card.plant.id, choice, entries))
    }

    /** Open with empty answers, not the last stored reason or price. Only a Not found result suggests Lost track. */
    fun openGone(card: StocktakeCard, fromNotFound: Boolean): PlantDeparture? {
        val form = try {
            PlantDeparture.read(departureView(card.raw.data))
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        return form.to(PlantStatus.Died).pick("leftBecause", if (fromNotFound) "LostTrack" else null)
            .pick("causeOfDeath",null).pick("getAgain",null).pick("getAgainWhy",null)
            .pick("leftTo",null).pick("leftFor",null).pick("soldPrice",null).pick("potsTaken",form.potsTaken)
    }

    fun saveGone(card: StocktakeCard, form: PlantDeparture, currentPlants: List<RawRecord>, role: CollectionRole,
        ctx: WriteContext): List<RecordWrite> {
        require(mayOpen(role) && form.status in departures && form.priceProblem == null)
        val rows = (currentPlants + card.raw).associateBy { it.key }
        val writes = FullPlantFormWrites.setStatus(departureRecord(card.raw), form.changes,
            currentPlants.map(::departureRecord), role, ctx)
        return writes.map { write ->
            if (write is RecordWrite.Edit) keepStoredFieldNames(write, rows.getValue(write.key).data) else write
        }
    }
}

// The web reads known field names and strict enum values without regard to case, taking the last match.
// Give the existing departure rules a temporary view they can read, never a replacement for the stored row.
private val departureFields = PlantRecordRules.changeable + setOf("id", "createdAt", "updatedAt", "deletedAt")
private val departureNames = departureFields.associateBy { it.lowercase() }

private fun departureView(raw: JsonObject): JsonObject {
    val canonical = LinkedHashMap<String, JsonElement>()
    for ((name, value) in raw) canonical[departureNames[name.lowercase()] ?: name] = value
    return JsonObject(canonical.mapValues { (name, value) -> sellerPlantEnumView(name, value) })
}

private fun departureRecord(raw: RawRecord) = RawRecord.read(raw.key.space, raw.key.kind, departureView(raw.data).toString())
    .also { require(it.key == raw.key) }

// The shared writer computes differences against the temporary view. Apply only those differences to
// the original records, in one spelling of each changed field, so unrelated fields and enum spellings survive.
private fun keepStoredFieldNames(edit: RecordWrite.Edit, stored: JsonObject): RecordWrite.Edit = edit.copy(
    edits = buildList {
        for (change in edit.edits) {
            val name = (change.path.first() as JsonStep.Field).name
            if (change is JsonEdit.Set && change.path.size == 1) {
                addAll(stored.setInOneSpelling(name, change.value))
                continue
            }
            val matches = stored.keys.filter { it.isWebField(name) }
            for (shadowed in matches.dropLast(1)) add(JsonEdit.Remove(listOf(JsonStep.Field(shadowed))))
            val path = listOf(JsonStep.Field(matches.lastOrNull() ?: name)) + change.path.drop(1)
            add(when (change) {
                is JsonEdit.Set -> change.copy(path = path)
                is JsonEdit.Remove -> change.copy(path = path)
            })
        }
    })
