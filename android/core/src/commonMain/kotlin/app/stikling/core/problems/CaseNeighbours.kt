package app.stikling.core.problems

import app.stikling.core.model.PestCase
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.model.PestScope
import app.stikling.core.model.PestTreatment
import app.stikling.core.model.PestTreatmentKind
import app.stikling.core.model.Plant
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.CaseWrites
import app.stikling.core.today.PestService
import app.stikling.core.today.Places
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.today.sortName
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

data class CaseNeighbour(val plant: Plant, val lastChecked: LocalDate?)

/** PestService.Neighbours: a shelf is part of its room. Only active picked-plant cases have
 * neighbours. A plant check need not belong to any case. Keep one most recent day per case so
 * opening a large room does not scan every inspection once for every plant. */
class CaseNeighbourhood(
    private val plants: List<Plant>, private val places: Places,
    cases: List<PestCase>, treatments: List<PestTreatment>, private val language: String,
) {
    private val plantDays = mutableMapOf<String, LocalDate>()
    private val caseDays: List<Pair<PestCase, LocalDate>>

    init {
        val byCase = mutableMapOf<String, LocalDate>()
        fun MutableMap<String, LocalDate>.keep(id: String, on: LocalDate) {
            if (get(id)?.let { it >= on } != true) put(id, on)
        }
        for (t in treatments) if (!t.isDeleted) {
            val check = t.kind == PestTreatmentKind.Checked
            if (check) t.plantId?.let { plantDays.keep(it, t.occurredOn) }
            if (check || (t.kind == PestTreatmentKind.TrapCount && t.onTrap != null)) {
                byCase.keep(t.caseId, t.occurredOn)
            }
        }
        caseDays = cases.filterNot { it.isDeleted }.mapNotNull { c -> byCase[c.id]?.let { c to it } }
    }

    fun of(case: PestCase): List<CaseNeighbour> {
        if (case.isDeleted || case.scope != PestScope.PickedPlants || case.status != PestCaseStatus.Active) return emptyList()
        val picked = case.plantIds.toSet()
        val live = plants.filter { !it.isDeleted && it.inCollection }
        val rooms = live.filter { it.id in picked }.mapNotNull { places.roomOf(it.placeId)?.id }.toSet()
        if (rooms.isEmpty()) return emptyList()
        return live.filter { it.id !in picked && rooms.any { room -> places.isIn(it.placeId, room) } }.map { p ->
            val caseDay = caseDays.filter { (c, _) -> PestService.covers(c, p, places) }.maxOfOrNull { it.second }
            CaseNeighbour(p, listOfNotNull(plantDays[p.id], caseDay).maxOrNull())
        }.sortedWith(compareBy<CaseNeighbour> { it.lastChecked }.thenBy { it.plant.sortName(language) })
    }
}

/** Adds scope only; unlike “Seen here”, this never asserts an infestation or creates a history
 * entry. Change only the current plantIds field (under the caller’s write lock). */
fun addCaseNeighbour(
    row: RawRecord, context: WriteContext, role: CollectionRole, fresh: List<CaseNeighbour>, plantId: String,
): List<RecordWrite> {
    require(role == CollectionRole.Editor && row.key.space == context.space && context.space.owner == RecordOwner.Collection)
    require(row.key.kind == RecordKinds.pestCases.name)
    if (fresh.none { it.plant.id == plantId }) return emptyList()
    val originals = row.data.webField("plantIds") as? JsonArray ?: return emptyList()
    if (originals.any { (it as? JsonPrimitive)?.content.equals(plantId, ignoreCase = true) }) return emptyList()
    return listOf(CaseWrites.edit(row, context, listOf("plantIds" to JsonArray(originals + JsonPrimitive(plantId)))))
}
