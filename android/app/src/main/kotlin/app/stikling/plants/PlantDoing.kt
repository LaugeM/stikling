package app.stikling.plants

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import app.stikling.core.plantform.MoveStep
import app.stikling.core.plantform.PlantAction
import app.stikling.core.plantform.PlantFlag
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantOffers
import app.stikling.core.plantform.PlantVerdict
import app.stikling.core.plants.PlantPage
import app.stikling.today.SubjectNames
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What is filled in on the sheet that is open. It starts over each time one opens, and is saved with the screen, so it
 * holds what the plant had when the sheet opened too. An action changes only what differs from that.
 */
@Serializable
internal data class ActionDraft(
    /** Null is today, also when midnight passes while the sheet is open. */
    val day: LocalDate? = null,
    /** A number as it is typed. Null until it is touched. */
    val number: String? = null,
    val text: String = "",
    /** The plant, the pot or the medium that is picked. */
    val pick: String? = null,
    val wasVerdict: PlantVerdict = PlantVerdict(),
    val verdict: PlantVerdict = PlantVerdict(),
    val wasFlag: PlantFlag? = null,
    /** Another device changed it while the sheet was open, so saving replaces what is said on the sheet. */
    val replaces: Boolean = false,
    /** The day the flag was raised, which tells it from one another device raised since. */
    val flagSince: LocalDate? = null,
    val later: Boolean = false,
    /** The month or the day a flag waits for. Null for the first one offered. */
    val from: String? = null,
    /** "A day…" was picked, so the calendar is shown. */
    val pickDay: Boolean = false,
    val step: MoveStep? = null,
    val move: LocalDate? = null,
    val was: LocalDate? = null,
    /** How many the plant stood for. */
    val wasCount: Int? = null,
    /** The plant's form, for the sheets that change it the same way. Null until it is read. */
    val form: PlantFormDraft? = null,
    /** What the sheet opened with. */
    val opened: ActionDraft? = null,
    /** The sheet it is for. */
    val sheet: String? = null,
) {
    /** True when something was typed or picked that isn't saved. What comes from another device doesn't count. */
    val isChanged get() = opened != null && (day != opened.day || number != opened.number || text != opened.text || pick != opened.pick ||
        verdict != opened.verdict || later != opened.later || from != opened.from || pickDay != opened.pickDay || form?.changed == true)
}

@Composable
internal fun rememberActionDraft(): MutableState<ActionDraft> = rememberSaveable(stateSaver = Saver(
    { Json.encodeToString(it) }, { Json.decodeFromString<ActionDraft>(it) })) { mutableStateOf(ActionDraft()) }

/** The plant as it stands and what can be done with it, for the menu, the sheets and the marks on the page. */
internal class PlantDoing(
    val page: PlantPage, val state: PlantPageState, val text: DiaryText, val names: SubjectNames, val danish: Boolean,
    val links: PlantLinks, val actions: PlantPageActions, saved: MutableState<ActionDraft>,
    /** What was sent and isn't saved yet. It is shown again if that fails after the sheet was closed. */
    unsaved: MutableState<ActionDraft>,
    private val show: (String) -> Unit, private val sending: (() -> Unit) -> Unit, val close: () -> Unit,
    /** Closes a sheet that no longer fits the plant. How the last save went is still said on the page. */
    val leave: () -> Unit,
) {
    var draft by saved
    private var unsaved by unsaved
    val standing = state.standing
    val today = state.today
    val busy = state.busy
    val canEdit = links.edit != null
    val name = names.plant(page.row.plant).text
    val offers: PlantOffers? = (state.offers as? OffersState.Ready)?.offers
    val day get() = draft.day ?: today

    fun open(sheet: String, start: ActionDraft = ActionDraft()) {
        draft = unsaved.takeIf { it.sheet == sheet && it.step == start.step } ?: start.copy(opened = start, sheet = sheet)
        show(sheet)
    }

    fun change(change: (ActionDraft) -> ActionDraft) { draft = change(draft) }

    /** Saves what the open sheet has. The sheet closes when it went through. */
    fun send(action: PlantAction) {
        unsaved = draft
        sending { actions.act(action) }
    }

    /** Does it straight away. How it went is said at the bottom of the page. */
    fun now(action: PlantAction) {
        close()
        actions.act(action)
    }

    /** The flag's sheet starts from the flag as it is shown. */
    fun openFlag() {
        val flag = standing?.flag
        val waits = standing?.waitsFor(today)
        open("act:flag", ActionDraft(text = flag?.reason.orEmpty(), wasFlag = flag?.let { PlantFlag(it.reason, waits) }, flagSince = standing?.flagSince, later = waits != null, from = waits))
    }

    fun openStep(step: MoveStep, on: LocalDate) =
        open("act:step", ActionDraft(day = on, step = step, move = standing?.move?.since, was = on))
}

/** True when the sheet or the menu is one of the actions'. */
internal fun isAction(sheet: String) = sheet == "menu" || sheet.startsWith("menu:") || sheet.startsWith("act:")

/** Passing on a plant leads on to how it left, as on the web. */
internal fun PlantAction.leadsToGone() = this is PlantAction.Verdict && now.verdict == "Pass" && was.verdict != "Pass"

/** The first new leaf of the move was ticked just now, which is worth a word of its own. */
internal fun PlantAction.isFirstLeaf() = this is PlantAction.SetStep && step == MoveStep.FirstNewLeaf && was == null && on != null
