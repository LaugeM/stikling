package app.stikling.round

import androidx.compose.runtime.Immutable

/** Which cards to load when starting or reopening a round. */
@Immutable
sealed interface RoundRequest {
    data object Due : RoundRequest
    data object Next : RoundRequest
    data object Back : RoundRequest

    /** [daily] is set when it was started from Today's round row, so finishing it puts that row off for the day. */
    data class Room(val placeId: String, val daily: Boolean = false) : RoundRequest

    /** A plain string, so the open round survives the activity being recreated. */
    fun save(): String = when (this) {
        Due -> "due"
        Next -> "next"
        Back -> "back"
        is Room -> "room:$placeId:$daily"
    }

    companion object {
        fun restore(text: String?): RoundRequest? = when {
            text == null -> null
            text == "due" -> Due
            text == "next" -> Next
            text == "back" -> Back
            text.startsWith("room:") -> text.split(':').let { Room(it[1], it.getOrNull(2) == "true") }
            else -> null
        }
    }
}

/**
 * What the round screen shows, with every text already worked out. The view model builds it
 * off the main thread after each load and each answer; the screen only lays it out.
 */
@Immutable
sealed interface RoundUi {
    data object Loading : RoundUi

    /** The records could not be read. [detail] is for the log, never shown. */
    data class Failed(val title: String, val detail: String) : RoundUi

    /** Nothing to go round, like "Nothing is due for water right now." */
    data class Empty(val title: String, val message: String) : RoundUi

    data class Going(
        /** "Due for water", "Next round" or the room's name. */
        val title: String,
        /** "3 of 12". */
        val position: String,
        /** Zero-based place in the queue, and its length, for the progress bar. */
        val step: Int,
        val total: Int,
        val canGoBack: Boolean,
        /** The spot or room the card is in, when it differs from the card before. */
        val heading: String?,
        val card: RoundCardUi,
        /** An answer is being saved: every control is off until it is. */
        val busy: Boolean,
        /** Says the last answer wasn't saved, or null. */
        val status: String?,
        val leaveOutHand: Boolean?,
        /** At the start of a round: a way out for a day with little energy, as the web's round start. */
        val onePlant: Boolean = false,
    ) : RoundUi

    data class Done(
        /** "All done" or "Kitchen done". */
        val title: String,
        /** Watered and Looked over when above 0, then Skipped always, as on the web. */
        val tiles: List<RoundTile>,
        /** "2 readings", or null. */
        val meta: String?,
        /** "Go through the 3 skipped", or null when none were skipped. */
        val goThroughSkipped: String?,
        val leaveOutHand: Boolean?,
        val busy: Boolean,
        val status: String?,
        /** Set when nobody is left in the round, so the way out is offered here too. */
        val onePlant: Boolean = false,
    ) : RoundUi
}

@Immutable
data class RoundCardUi(
    /** The record id: the screen keys its slide on it. */
    val key: String,
    val name: String,
    /** True when [name] is a botanical name and is set in italic. */
    val italicName: Boolean,
    /** The botanical name under a nickname, or null. */
    val species: String?,
    val isPropagation: Boolean,
    /** Quiet lines under the name, in order: needs a hand, "watered 9 days ago · reads 4", the due line. */
    val lines: List<String>,
    val dormant: Boolean,
    /** "Dormant" badge text, set when [dormant]. */
    val dormantLabel: String?,
    /** The 0 to 10 meter row shows for a top watered plant only. */
    val showReadings: Boolean,
    /** Today's reading, picked in the row. */
    val reading: Int?,
    /** "Watered", "Topped up" or "Refilled"; null for a propagation, which has no watering here. */
    val waterLabel: String?,
    val watered: Boolean,
    val lookedOver: Boolean,
    /** The whole card as one sentence for a screen reader. */
    val description: String,
    /** The photo it is shown by, or null when it has none. */
    val photoId: String? = null,
)

@Immutable
data class RoundTile(val count: Int, val label: String)

/** What the screen can ask the view model to do. */
interface RoundActions {
    fun reading(value: Int)
    fun water()
    fun lookedOver()
    fun skip()
    fun back()
    fun leaveOutHand(on: Boolean)
    fun goThroughSkipped()
}
