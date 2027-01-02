package app.stikling.core.shelves

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.measurements.idAt
import app.stikling.core.model.PlantStatus
import app.stikling.core.plantform.FullPlantFormWrites
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.plantform.PlantStanding
import app.stikling.core.plantform.PlantRow
import app.stikling.core.plantform.plantAsRead
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*

/** A pot, other plant or associated care field changed while the sheet was open.
 * It cannot silently go along on the strength of the old sheet. No write has been made. */
open class StocktakeChanged : Exception()

data class StocktakeDepartureResult(val writes: List<RecordWrite>, val left: Boolean)

/** Stocktake.razor's SheetEdit and SetStatusAsync. Call under the same lock as the transaction. */
object StocktakeDepartureEdit {
    /** Reject conflicting spellings of a record's own id before showing any link or planning a write. */
    fun checked(row: RawRecord): RawRecord = row.also {
        if (row.data.any { (key, value) -> key.isWebField("id") &&
            guid((value as? JsonPrimitive)?.takeIf { it.isString }?.content) != row.key.id }) throw StocktakeChanged()
    }
    /** What FullPlantFormWrites.setStatus gives a companion from the main plant. */
    private val followed = listOf("status", "statusSince", "potsTaken", "leftTo", "leftFor", "leftBecause",
        "causeOfDeath", "getAgain", "getAgainWhy")

    fun plan(opened: RawRecord, pottedAtOpening: List<RawRecord>, draft: PlantDeparture,
             current: List<RawRecord>, answers: EditAnswers, role: CollectionRole, ctx: WriteContext,
             reviewedPosition: StocktakePosition? = null): StocktakeDepartureResult {
        require(StocktakePageRules.mayOpen(role) && opened.key.space == ctx.space && opened.key.kind == "plants")
        require(current.all { it.key.space == ctx.space && it.key.kind == "plants" })
        require(draft.status in StocktakePageRules.departures && draft.priceProblem == null)
        val rows = current.associateBy { it.key }
        val stored = rows[opened.key]
        // A last, null alias can hide the server's deletion from the web reader. Give
        // EditBase the tombstone for its normal question; CAS still uses the original bytes.
        val source = if (stored != null && stored.data.isDeletedByNameOnly()) {
            stored.edit(stored.data.keys.filter { it != "deletedAt" && it.isWebField("deletedAt") }
                .map { JsonEdit.Remove(listOf(JsonStep.Field(it))) })
        } else stored
        val base = EditBase.of(source, opened, answers, ctx)
        val now = base.row
        // The user can retry a reviewed room/answer. Every field of the form still compares against the original plant.
        val expectedPlace = if (reviewedPosition == null) opened.data.idAt("placeId") else reviewedPosition.assignedId
        if (expectedPlace != now.data.idAt("placeId")) throw StocktakeChanged()
        val standing = PlantStanding.read(plantAsRead(now), emptyList(), ctx.zone) ?: throw StocktakeChanged()
        if (!standing.isGone && !standing.inCollection) throw StocktakeChanged()
        val latest = PlantDeparture.read(plantAsRead(now).data) ?: throw StocktakeChanged()
        val changes = draft.changesOnto(latest, answers)
        val actual = latest.copy(values = JsonObject(latest.opened + changes))

        // choices name a concrete pot, not any pot that later occupies that slot.
        if (actual.status == PlantStatus.Sold || actual.status == PlantStatus.GivenAway) {
            fun pot(row: RawRecord, name: String): String? {
                val value = row.data.webField(name) ?: return null
                if (value == JsonNull) return null
                return guid((value as? JsonPrimitive)?.takeIf { it.isString }?.content) ?: throw StocktakeChanged()
            }
            if (draft.hasPot != latest.hasPot || draft.hasOuterPot != latest.hasOuterPot) throw StocktakeChanged()
            val affected = when (actual.potsTaken) {
                "All" -> listOf("innerPotId", "outerPotId")
                "Inner" -> listOf("innerPotId")
                else -> emptyList()
            }
            if (affected.any { pot(opened, it) != pot(now, it) }) throw StocktakeChanged()
        }
        val left = actual.status in StocktakePageRules.departures
        if (!base.comesBack && actual.values == latest.opened) return StocktakeDepartureResult(emptyList(), left)
        val writes = FullPlantFormWrites.setStatus(now, changes,
            current.filterNot { it.data.isDeletedByNameOnly() }, role, ctx)
        val previously = pottedAtOpening.associateBy { it.key } + (opened.key to opened)
        // statusSince is only the day the status last changed. A status stored differently from the one the
        // sheet opened on has been asked about by now, so its day raises no question of its own.
        val statusAnswered = PlantRow(plantAsRead(now).data).statusNumber != PlantRow(plantAsRead(opened).data).statusNumber
        // The shared writer handles relatives and normalises other fields when a plant leaves.
        // Do not lose changes to any such field, or mark a newly attached plant without seeing it first.
        for (w in writes.filterIsInstance<RecordWrite.Edit>()) {
            val main = w.key == opened.key
            val old = previously[w.key] ?: throw StocktakeChanged()
            val stored = if (main) now else rows.getValue(w.key)
            // A companion must actually have been eligible to follow at opening, not merely
            // have had the same pot link. This also protects a draft saved before the loader
            // excluded deleted companions, and a companion brought back to the host's status.
            if (!main && (old.isDeleted() || old.data.isDeletedByNameOnly() ||
                    PlantRow(plantAsRead(old).data).id("pottedWithPlantId") != opened.key.id ||
                    PlantRow(plantAsRead(old).data).statusNumber != PlantRow(plantAsRead(opened).data).statusNumber)) {
                throw StocktakeChanged()
            }
            val after = stored.editToSave(w.edits)
            for (edit in w.edits) {
                val name = (edit.path.first() as JsonStep.Field).name
                if (listOf("createdAt", "updatedAt").any { name.isWebField(it) }) continue
                if (main && draft.opened.keys.any { name.isWebField(it) }) continue // already resolved by EditShape
                if (main && statusAnswered && name.isWebField("statusSince")) continue
                val was = old.data.webField(name) ?: JsonNull
                val found = stored.data.webField(name) ?: JsonNull
                // A companion that went along with the status the person has just answered about holds the main
                // plant's own words, so they are part of that answer. A value of its own still stops the write.
                if (!main && statusAnswered && followed.any { name.isWebField(it) } &&
                    found == (now.data.webField(name) ?: JsonNull)) continue
                if (was != found && found != (after.data.webField(name) ?: JsonNull)) throw StocktakeChanged()
            }
        }
        return StocktakeDepartureResult(base.writes(writes, ctx), left)
    }
}
