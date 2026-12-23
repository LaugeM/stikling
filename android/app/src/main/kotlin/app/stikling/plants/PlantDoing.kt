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
    /** The day it was dormant since when the sheet opened. */
    val wasResting: LocalDate? = null,
    /** The day another device put it in quarantine, once that was shown. */
    val wasQuarantined: LocalDate? = null,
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
    val page: PlantPage, val state: PlantPageState, text: DiaryText, val names: SubjectNames, val danish: Boolean,
    val links: PlantLinks, val actions: PlantPageActions, saved: MutableState<ActionDraft>, unsaved: MutableState<ActionDraft>,
    show: (String) -> Unit, sending: (() -> Unit) -> Unit, close: () -> Unit, leave: () -> Unit,
) : PageDoing<PlantAction>(state.today, state.busy, state.problem, text, links.edit != null, saved, unsaved, actions::act, show, sending, close, leave) {
    val standing = state.standing
    val name = names.plant(page.row.plant).text
    val offers: PlantOffers? = (state.offers as? OffersState.Ready)?.offers
    override val flag get() = standing?.flag
    override val flagSince get() = standing?.flagSince
    override val flagWaits get() = standing?.waitsFor(today)
    override val restingSince get() = standing?.dormantSince
    override val verdict get() = standing?.verdict ?: PlantVerdict()

    fun openStep(step: MoveStep, on: LocalDate) =
        open("act:step", ActionDraft(day = on, step = step, move = standing?.move?.since, was = on))
}

/** True when the sheet or the menu is one of the actions'. */
internal fun isAction(sheet: String) = sheet == "menu" || sheet.startsWith("menu:") || sheet.startsWith("act:")

/** Passing on a plant leads on to how it left, as on the web. */
internal fun PlantAction.leadsToGone() = this is PlantAction.Verdict && now.verdict == "Pass" && was.verdict != "Pass"

/** The first new leaf of the move was ticked just now, which is worth a word of its own. */
internal fun PlantAction.isFirstLeaf() = this is PlantAction.SetStep && step == MoveStep.FirstNewLeaf && was == null && on != null
