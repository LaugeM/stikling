package app.stikling.plants

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import app.stikling.core.plantform.MoveOver
import app.stikling.core.plantform.MoveStep
import app.stikling.core.plantform.PlantAction
import app.stikling.core.plantform.PlantFlag
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantOffers
import app.stikling.core.plantform.PlantStanding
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
    /** The refused save this has followed already, so it follows each of them once. */
    val caughtUp: String? = null,
    /** Another device took away what the sheet showed, so saving puts it back. */
    val removed: Boolean = false,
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
    /** The length that quarantine had. */
    val wasDays: Int? = null,
    /** How many the plant stood for. */
    val wasCount: Int? = null,
    /** Another device changed that number, and not only how many are left. */
    val countChanged: Boolean = false,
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

    fun isFor(sheet: String?, step: MoveStep?) = this.sheet == sheet && this.step == step

    /** Saving again is about what is [stored] now. What the person left alone follows it, so an old value isn't put over a new one. */
    fun after(stored: StoredMarks, today: LocalDate): ActionDraft {
        val steppedOn = step?.let { stored.move?.steps?.get(it) }
        fun follow(draft: ActionDraft): ActionDraft {
            var next = draft
            val flag = stored.flag
            if (flag != null && wasFlag != null && stored.flagSince == flagSince) {
                if (text == wasFlag.reason) next = next.copy(text = flag.reason)
                if (later == (wasFlag.from != null) && (!later || from == wasFlag.from)) next = next.copy(later = flag.from != null, from = flag.from, pickDay = false)
            }
            // A reason belongs to the answer it was written for, so the three of them follow together or not at all
            if (verdict == wasVerdict) next = next.copy(verdict = stored.verdict)
            val shownDay = day ?: today
            if (step != null && shownDay == was) next = next.copy(day = steppedOn)
            if (sheet == "act:dormant" && shownDay == wasResting) next = next.copy(day = stored.restingSince)
            if (sheet == "act:quarantine" && shownDay == wasQuarantined) next = next.copy(day = stored.quarantinedSince)
            return next
        }
        val gone = when (sheet) {
            "act:flag" -> wasFlag != null && stored.flag == null
            "act:verdict" -> wasVerdict.verdict != null && stored.verdict.verdict == null
            "act:step" -> was != null && steppedOn == null
            "act:dormant" -> wasResting != null && stored.restingSince == null
            "act:quarantine" -> wasQuarantined != null && stored.quarantinedSince == null
            else -> false
        }
        return follow(this).copy(opened = opened?.let(::follow)?.copy(verdict = stored.verdict), removed = gone,
            wasVerdict = stored.verdict, wasFlag = stored.flag, flagSince = stored.flagSince,
            wasResting = stored.restingSince, wasQuarantined = stored.quarantinedSince, wasDays = stored.quarantineDays,
            move = stored.move?.since, was = steppedOn, wasCount = stored.count, countChanged = stored.count != wasCount, replaces = true)
    }
}

/** What is stored now of what a sheet shows, for a plant or a propagation. */
internal class StoredMarks(
    /** Its day is null once it has come. */
    val flag: PlantFlag? = null, val flagSince: LocalDate? = null, val verdict: PlantVerdict = PlantVerdict(), val restingSince: LocalDate? = null,
    val count: Int? = null, val quarantinedSince: LocalDate? = null, val move: MoveOver? = null,
    val quarantineDays: Int? = null,
)

internal fun PlantStanding.marks(today: LocalDate) =
    StoredMarks(flag?.let { PlantFlag(it.reason, waitsFor(today)) }, flagSince, verdict, dormantSince, count, quarantinedSince, move, quarantineDays)

@Composable
internal fun rememberUnsaved(): MutableState<List<ActionDraft>> = rememberSaveable(stateSaver = Saver(
    { Json.encodeToString(it) }, { Json.decodeFromString<List<ActionDraft>>(it) })) { mutableStateOf(emptyList()) }

@Composable
internal fun rememberActionDraft(): MutableState<ActionDraft> = rememberSaveable(stateSaver = Saver(
    { Json.encodeToString(it) }, { Json.decodeFromString<ActionDraft>(it) })) { mutableStateOf(ActionDraft()) }

/** The plant as it stands and what can be done with it, for the menu, the sheets and the marks on the page. */
internal class PlantDoing(
    val page: PlantPage, val state: PlantPageState, text: DiaryText, val names: SubjectNames, val danish: Boolean,
    val links: PlantLinks, val actions: PlantPageActions, saved: MutableState<ActionDraft>, unsaved: MutableState<List<ActionDraft>>,
    show: (String) -> Unit, sending: (() -> Unit) -> Unit, close: () -> Unit, leave: () -> Unit,
) : PageDoing<PlantAction>(state.today, state.busy, state.problem, state.refusal, text, links.edit != null, saved, unsaved, actions::act, show, sending, close, leave) {
    val standing = state.standing
    val name = names.plant(page.row.plant).text
    val offers: PlantOffers? = (state.offers as? OffersState.Ready)?.offers
    override val marks: StoredMarks = standing?.marks(state.today) ?: StoredMarks()

    fun openStep(step: MoveStep, on: LocalDate) =
        open("act:step", ActionDraft(day = on, step = step, move = standing?.move?.since, was = on))
}

/** True when the sheet or the menu is one of the actions'. */
internal fun isAction(sheet: String) = sheet == "menu" || sheet.startsWith("menu:") || sheet.startsWith("act:")

/** Passing on a plant leads on to how it left, as on the web. */
internal fun PlantAction.leadsToGone() = this is PlantAction.Verdict && now.verdict == "Pass" && was.verdict != "Pass"

/** The first new leaf of the move was ticked just now, which is worth a word of its own. */
internal fun PlantAction.isFirstLeaf() = this is PlantAction.SetStep && step == MoveStep.FirstNewLeaf && was == null && on != null
