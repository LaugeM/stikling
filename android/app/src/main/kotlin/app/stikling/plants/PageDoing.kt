package app.stikling.plants

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.core.plantform.PlantFlag
import app.stikling.core.plantform.PlantVerdict
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate

/** What a plant's page and a propagation's page share for the menu behind the three dots: the sheet that is open and how it is saved. */
internal abstract class PageDoing<A>(
    val today: LocalDate, val busy: Boolean, val problem: SaveProblem?, val text: DiaryText, val canEdit: Boolean, saved: MutableState<ActionDraft>,
    /** What was sent and isn't saved yet. It is shown again if that fails after the sheet was closed. */
    unsaved: MutableState<ActionDraft>,
    /** Saves something without closing what is open. */
    val act: (A) -> Unit,
    private val show: (String) -> Unit, private val sending: (() -> Unit) -> Unit, val close: () -> Unit,
    /** Closes a sheet that no longer fits. How the last save went is still said on the page. */
    val leave: () -> Unit,
) {
    var draft by saved
    private var unsaved by unsaved
    val day get() = draft.day ?: today

    abstract val flag: PlantFlag?
    abstract val flagSince: LocalDate?
    /** The month or the day the flag waits for, or null when it counts already. */
    abstract val flagWaits: String?
    abstract val restingSince: LocalDate?
    abstract val verdict: PlantVerdict

    /** The flag as the sheet shows it. One that no longer waits has no day. */
    private val shownFlag get() = flag?.let { PlantFlag(it.reason, flagWaits) }

    fun open(sheet: String, start: ActionDraft = ActionDraft()) {
        draft = unsaved.takeIf { it.sheet == sheet && it.step == start.step } ?: start.copy(opened = start, sheet = sheet)
        show(sheet)
    }

    fun change(change: (ActionDraft) -> ActionDraft) { draft = change(draft) }

    /** Saves what the open sheet has. The sheet closes when it went through. */
    fun send(action: A) {
        unsaved = draft
        sending { act(action) }
    }

    /** Does it straight away. How it went is said at the bottom of the page. */
    fun now(action: A) {
        close()
        act(action)
    }

    /** The flag's sheet starts from the flag as it is shown. */
    fun openFlag() = open("act:flag", ActionDraft(text = flag?.reason.orEmpty(), wasFlag = shownFlag, flagSince = flagSince, later = flagWaits != null, from = flagWaits))

    fun openVerdict() = open("act:verdict", ActionDraft(wasVerdict = verdict, verdict = verdict))

    /** After a change that came in the meantime, saving again is about what is there now. */
    fun after(draft: ActionDraft) = draft.copy(wasVerdict = verdict, wasFlag = shownFlag, flagSince = flagSince, wasResting = restingSince, replaces = true)
}

/** How the last save went, with something to do about it. That it is saved goes away by itself, and what went wrong stays. */
@Composable
internal fun SavedLine(problem: SaveProblem?, said: String, last: Any?, seen: () -> Unit, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    val timeouts = LocalAccessibilityManager.current
    if (problem == null) LaunchedEffect(last) {
        delay(timeouts?.calculateRecommendedTimeoutMillis(10_000, containsText = true, containsControls = action != null) ?: 10_000)
        seen()
    }
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        if (problem != null) {
            ProblemLine(stringResource(problem.inMenu), Modifier.weight(1f).padding(vertical = 8.dp))
            return@Row
        }
        Text(said, Modifier.weight(1f).padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
        action?.invoke()
    }
}
