package app.stikling.round

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.stikling.core.timeline.BringBackChoice
import app.stikling.photos.PhotoResult
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/**
 * A note being written about [plantId]. [id] becomes the id of its history entry, so the same note sent twice is only
 * saved once, also when Android stopped the app right after the first save.
 */
@Serializable
internal data class OnePlantNote(
    val plantId: String,
    /** Null is today, also when midnight passes while the note is written. */
    val day: LocalDate? = null,
    val text: String = "",
    val id: String = Uuid.random().toString(),
    val bringBack: BringBackChoice = BringBackChoice(),
)

/**
 * The ids the answers for the plant on screen get when they are saved. A tap sent again, after Android stopped the app
 * between the save and the screen, finds its own entry and not one made elsewhere.
 */
@Serializable
internal data class OnePlantAnswers(
    val lookedOver: String = Uuid.random().toString(),
    val watered: String = Uuid.random().toString(),
)

/** What a visit has to remember when Android stops the app, for example while the camera is open. */
@Serializable
internal data class OnePlantVisit(
    val plantId: String?,
    val seen: Set<String>,
    val lookedOver: Boolean,
    val watered: Boolean,
    /** The day it was saved. Looked over and Watered only hold for that day. */
    val day: LocalDate,
    val answers: OnePlantAnswers = OnePlantAnswers(),
)

/**
 * The note on screen and what is typed in it. The view model keeps it, so it stays when the sheet is closed, the phone
 * is turned or another page covers this one, until it is saved or another plant is shown.
 */
@Stable
internal class OnePlantDraft {
    var note by mutableStateOf<OnePlantNote?>(null)
    var open by mutableStateOf(false)

    /** Text typed about plants that were replaced by another before it was saved. */
    var left by mutableStateOf<String?>(null)

    fun of(plantId: String) = note?.takeIf { it.plantId == plantId }

    /** What was typed and not saved about a plant other than [plantId], so it can still be read and copied. */
    fun leftBehind(plantId: String?): String? = listOfNotNull(left, note?.takeIf { it.plantId != plantId }?.text)
        .filter { it.isNotBlank() }.joinToString("\n\n").ifEmpty { null }

    fun start(plantId: String) {
        if (of(plantId) == null) {
            left = leftBehind(plantId)
            note = OnePlantNote(plantId)
        }
        open = true
    }

    fun saved(id: String) {
        if (note?.id != id) return
        note = null
        open = false
    }
}

/** The Photo button: [busy] while photos are being added to the plant, and then how it went. */
internal class OnePlantPhoto(val busy: Boolean, val result: PhotoResult?, val onTake: () -> Unit, val onChoose: () -> Unit)
