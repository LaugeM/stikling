package app.stikling.round

import android.content.res.Resources
import androidx.compose.runtime.Immutable
import app.stikling.R
import app.stikling.core.care.WateringForm
import app.stikling.plants.SaveProblem
import app.stikling.today.SubjectNames
import kotlinx.datetime.LocalDate

/** What the Just one plant screen shows, with every text already worked out. */
@Immutable
internal sealed interface OnePlantUi {
    data object Loading : OnePlantUi

    /** The records could not be read. [detail] is for the log, never shown. */
    data class Failed(val detail: String) : OnePlantUi

    /** Nothing to look at: away, no plants, or every plant seen. */
    data class Empty(val message: String) : OnePlantUi

    data class Showing(
        /** The record id: the screen keys the card on it. */
        val key: String,
        val name: String,
        /** True when [name] is a botanical name and is set in italic. */
        val italicName: Boolean,
        /** The botanical name under a nickname, or null. */
        val species: String?,
        val place: String?,
        /** The reason of a Needs attention flag ("" when it has none), or null when the plant has no flag. */
        val flag: String?,
        /** Looked over is offered. */
        val canLookOver: Boolean,
        val lookedOver: Boolean,
        val watered: Boolean,
        /** "Watered", "Topped up" or "Refilled". */
        val waterLabel: String,
        /** An answer is being saved: every control is off until it is. */
        val busy: Boolean,
        /** "Couldn't save that: …", or null. */
        val status: String?,
        /** The whole card as one sentence for a screen reader. */
        val description: String,
        val today: LocalDate,
        /** The photo the plant is shown by, or null when it has none. */
        val photoId: String? = null,
        /** A note on this plant was saved in this visit. */
        val noted: Boolean = false,
        /** Why the note wasn't saved. */
        val noteProblem: SaveProblem? = null,
    ) : OnePlantUi
}

/** What the screen can ask the view model to do. */
internal interface OnePlantActions {
    fun addNote(note: OnePlantNote)
    fun lookedOver()
    fun water()
    fun oneMore()
}

/** Turns what an [OnePlantSession] holds into what the screen shows, in the web page's words. */
internal class OnePlantUiBuilder(private val resources: Resources) {
    private val names = SubjectNames(resources)

    fun build(snapshot: OnePlantSnapshot): OnePlantUi {
        val plant = snapshot.plant
        return when (snapshot.phase) {
            OnePlantPhase.Loading -> OnePlantUi.Loading
            OnePlantPhase.Failed -> OnePlantUi.Failed(snapshot.failure.orEmpty())
            OnePlantPhase.Away -> OnePlantUi.Empty(resources.getString(R.string.one_plant_away))
            OnePlantPhase.None -> OnePlantUi.Empty(resources.getString(R.string.round_no_plant))
            OnePlantPhase.All -> OnePlantUi.Empty(resources.getString(R.string.one_plant_all))
            OnePlantPhase.Plant -> {
                if (plant == null) return OnePlantUi.Loading
                val name = names.plant(plant)
                val flag = plant.attention?.let { it.reason?.trim().orEmpty() }
                val label = when (snapshot.form) {
                    WateringForm.Reservoir -> R.string.round_done_refilled
                    WateringForm.InWater -> R.string.round_done_topped_up
                    else -> R.string.round_done_watered
                }
                OnePlantUi.Showing(
                    key = plant.id,
                    name = name.text,
                    italicName = name.italic,
                    species = names.botanicalUnderNickname(plant),
                    place = snapshot.place,
                    flag = flag,
                    canLookOver = snapshot.canLookOver,
                    lookedOver = snapshot.lookedOver,
                    watered = snapshot.watered,
                    waterLabel = resources.getString(label),
                    busy = snapshot.busy,
                    // The note has its own line, which says what became of the text
                    status = if (snapshot.failure == null || snapshot.noteProblem != null) null
                             else resources.getString(R.string.round_save_failed),
                    today = snapshot.today,
                    photoId = snapshot.photoId,
                    noted = snapshot.noted,
                    noteProblem = snapshot.noteProblem,
                    description = listOfNotNull(
                        name.text, names.botanicalUnderNickname(plant), snapshot.place,
                        flag?.let { "${resources.getString(R.string.today_needs_attention)} $it".trim() },
                    ).joinToString(", "),
                )
            }
        }
    }
}
