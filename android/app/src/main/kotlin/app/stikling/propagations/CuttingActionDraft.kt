package app.stikling.propagations

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.propagations.PropagationSheetData
import app.stikling.core.propagations.PotUpSheetRules
import app.stikling.core.model.GrowingMedium
import app.stikling.pots.PotsText
import kotlinx.datetime.TimeZone
import app.stikling.core.model.PropagationStage
import app.stikling.core.propagations.BatchUnitAction
import app.stikling.core.propagations.OutcomeFailure
import app.stikling.core.propagations.PropagationDate
import app.stikling.rooms.PlaceEntry
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** Drafts are keyed by user, role, collection, propagation and page visit. Restoring never submits a write. */
@Serializable
internal data class CuttingActionDraft(
    val kind: SheetKind,
    val editing: PropagationDate? = null, val begun: LocalDate? = null, val observed: SeenCuttingDate? = null, val day: LocalDate? = null,
    val feedId: String? = null, val earlier: Boolean = false, val careDay: LocalDate? = null,
    val pot: CuttingUpDraft? = null, val end: CuttingEndDraft? = null, val changedDay: Boolean = false,
    val names: Map<String, String> = emptyMap(), val inches: Boolean = false, val seed: Boolean = false,
    val removalConflict: Boolean = false, val countConflict: Int? = null,
) {
    /** Snapshot only the selected, typed references, not any directory of plants, people, feeds or photos. */
    fun withNames(data: PropagationSheetData?, resources: Resources): CuttingActionDraft {
        if (data == null) return this
        val picked = buildMap<String, String> {
            fun keep(kind: String, id: String?, label: String?) {
                if (id == null) return
                val k = "$kind:$id"
                (label?.takeIf { it.isNotBlank() } ?: names[k])?.let { put(k, it) }
            }
            keep("feed", feedId, data.feeds.firstOrNull { it.id == feedId }?.name)
            pot?.let { up ->
                keep("pot", up.potId, data.pots.firstOrNull { it.id == up.potId }?.let { potName(it, data.inches, resources) })
                keep("plant", up.intoPlantId, data.plants.firstOrNull { it.id == up.intoPlantId }?.name)
                keep("mix", up.soilMixId, data.mixes.firstOrNull { it.id == up.soilMixId }?.name)
                val part = if (up.soilBatchId == null) null else runCatching { up.soilMixId?.let { mix ->
                    PotUpSheetRules.soilBatches(mix, up.soilBatchId, data.soilBatches, data.mixings, TimeZone.currentSystemDefault())
                        .firstOrNull { it.id == up.soilBatchId }
                } }.getOrNull()
                keep("soil-batch", up.soilBatchId, part?.let {
                    val day = it.mixedOn?.let(PropagationText(resources)::date)
                    val litres = java.text.NumberFormat.getNumberInstance(resources.configuration.locales[0]).format(it.litres)
                    listOfNotNull(day, resources.getString(R.string.act_potup_litres, litres)).joinToString(", ")
                })
            }
        }
        return copy(names = picked, inches = data.inches, seed = data.batch.type == app.stikling.core.model.PropagationType.Seed)
    }

    /** A read-only, selectable rendering. It needs neither the collection nor a session with write access. */
    fun lines(r: Resources): List<String> = buildList {
        val text = PropagationText(r, inches)
        val pots = PotsText(r, r.getString(R.string.today_language).startsWith("da"), inches)
        fun line(label: Int, v: String?) {
            if (!v.isNullOrBlank()) add("${r.getString(label)}: $v")
        }
        fun chosen(label: Int, kind: String, id: String?) {
            if (id != null) line(label, names["$kind:$id"] ?: r.getString(R.string.cutting_unspecified))
        }
        if (editing != null && day != null) line(when (editing) {
            PropagationDate.FirstRoot -> R.string.prop_first_root
            PropagationDate.FirstLeaf -> R.string.prop_first_leaf
            PropagationDate.FirstGerminated -> R.string.prop_det_first_seedling_up
        }, text.date(day))
        chosen(R.string.act_care_feed, "feed", feedId)
        if (earlier && careDay == null) add(r.getString(R.string.act_care_another_day))
        careDay?.let { line(R.string.act_date, text.date(it)) }
        pot?.let { up ->
            add(r.getString(when (up.mode) {
                PotMode.Each -> R.string.act_potup_mode_each
                PotMode.OnePot -> R.string.act_potup_mode_one
                PotMode.Into -> R.string.act_potup_mode_into
            }))
            line(R.string.cutting_draft_count, up.count); line(R.string.act_potup_nickname, up.nickname)
            line(R.string.act_date, text.date(up.date))
            if (up.mode == PotMode.Into) chosen(R.string.act_potup_plant_pot, "plant", up.intoPlantId)
            else {
                line(R.string.act_potup_grows_in, text.medium(up.medium))
                if (up.medium == GrowingMedium.Soil) {
                    chosen(R.string.act_potup_mix, "mix", up.soilMixId); chosen(R.string.act_potup_batch, "soil-batch", up.soilBatchId)
                }
                chosen(R.string.act_potup_pot, "pot", up.potId)
                line(R.string.act_potup_where, up.room.place); line(R.string.act_potup_where, up.room.draft)
            }
            up.newPot?.let { draft ->
                add(r.getString(R.string.cutting_pot_new)); line(R.string.cutting_pot_name_label, draft.name)
                draft.colour?.let { line(R.string.cutting_pot_colour_label, pots.colourLabel(it)) }
                if (draft.top.isNotEmpty()) add("${r.getString(R.string.pots_across_top, pots.lengthUnit)}: ${draft.top}")
            }
        }
        end?.let { d ->
            add(r.getString(when (d.action) {
                BatchUnitAction.Failed -> R.string.batch_end_propagations_det_mark_failed
                BatchUnitAction.GiveAway -> R.string.batch_end_propagations_det_gave_some
                BatchUnitAction.Split -> R.string.batch_end_propagations_det_move_some
            }))
            line(R.string.cutting_draft_count, d.count); line(R.string.act_date, text.date(d.day))
            d.reason?.let { line(R.string.batch_end_propagations_det_why, r.getString(it.endReasonLabel())) }
            line(R.string.prop_tl_kind_note, d.note); line(R.string.batch_end_propagations_det_who_got, d.recipient)
            if (d.sold) { add(r.getString(R.string.batch_end_propagations_det_sold)); line(R.string.batch_end_propagations_det_sold_price, d.price) }
            if (d.action == BatchUnitAction.Split) line(R.string.batch_end_propagations_det_split_stage, text.stage(d.stage, seed))
        }
    }
}

@Serializable
internal data class SeenCuttingDate(val day: LocalDate?)

@Serializable
internal data class CuttingUpDraft(
    val mode: PotMode, val count: String, val nickname: String, val changeMedium: Boolean, val medium: GrowingMedium,
    val mediumChosen: Boolean, val soilMixId: String?, val soilBatchId: String?, val potId: String?,
    val date: LocalDate, val room: PlaceEntry, val intoPlantId: String?, val remaining: Int?,
    val newPot: CuttingPotDraft?,
)

@Serializable
internal data class CuttingEndDraft(
    val action: BatchUnitAction, val newId: String, val count: String, val reason: OutcomeFailure?, val note: String,
    val recipient: String, val sold: Boolean, val price: String, val stage: PropagationStage, val day: LocalDate, val remaining: Int,
)
