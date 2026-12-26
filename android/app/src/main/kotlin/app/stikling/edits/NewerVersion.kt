package app.stikling.edits

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditConflict
import app.stikling.core.edits.EditQuestion
import app.stikling.core.edits.EditUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

/** How a form says what [NewerVersion] asks about, in the words the form itself uses. */
internal interface EditWords {
    fun heading(unit: EditUnit): String

    /** What [values] of a unit are, or null when there is nothing in it. */
    fun value(unit: EditUnit, values: JsonObject): String?

    fun reason(reason: Any): String

    /** What goes away with a choice, for a form where a choice can take more with it than what it shows. */
    fun loses(what: List<String>): String = ""
}

private val CardShape = RoundedCornerShape(12.dp)
private val ChoiceShape = RoundedCornerShape(10.dp)

/**
 * Shown on a form when saving found that its record was changed or deleted somewhere else meanwhile. It asks which version
 * of a field to keep, or whether to bring the record back. It goes right above the form's Save button. It is a question
 * and not an error, so its edge is green.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NewerVersion(
    state: FormQuestion, words: EditWords, enabled: Boolean,
    /** Saves again, now that the record may come back. */
    onBringBack: () -> Unit,
    /** Closes the form without saving. */
    onLeave: () -> Unit,
    modifier: Modifier = Modifier,
    /** Added when bringing the record back doesn't bring everything back. */
    goneNote: String? = null,
) {
    // Before the question is there, because the height reads as 0 until the first time it is reported
    val underKeyboard = WindowInsets.ime
    val question = state.question ?: return
    val colors = MaterialTheme.colorScheme
    val card = remember { BringIntoViewRequester() }
    val title = remember { BringIntoViewRequester() }
    val missing = remember { BringIntoViewRequester() }
    val focusTitle = remember { FocusRequester() }
    val focusMissing = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val window = LocalView.current
    LaunchedEffect(state.times) {
        // A scroll is cancelled when the person scrolls meanwhile, and that must not stop the focus from moving
        suspend fun show() = launch {
            if (state.skipped.isNotEmpty()) return@launch missing.bringIntoView()
            card.bringIntoView()
            // On a short screen the whole card may not fit, and then the top of it is what matters
            title.bringIntoView()
        }.join()
        if (!state.wantsFocus) return@LaunchedEffect show()

        // Without the focus a screen reader stays on the Save button. It looks for a new place itself while the keyboard
        // closes and the form moves, and it isn't told about focus on something it hasn't seen yet. So the focus comes last.
        val before = window.focusedNode()
        keyboard?.hide()
        // Someone who taps a box meanwhile is writing in it, also when it is the box that had the focus already. That is
        // seen on the keyboard coming up again.
        var reopened = false
        val watch = launch {
            var lowest = Int.MAX_VALUE
            snapshotFlow { underKeyboard.getBottom(density) }.collect {
                if (it > lowest) reopened = true else lowest = it
            }
        }
        fun moved() = reopened || window.focusedNode().let { it != null && it != before }
        show()
        withTimeoutOrNull(1_000) { snapshotFlow { underKeyboard.getBottom(density) }.first { it == 0 } }
        if (!moved()) show()
        delay(300)
        if (!moved())
            try { (if (state.skipped.isEmpty()) focusTitle else focusMissing).requestFocus() } catch (_: IllegalStateException) { }
        watch.cancel()
        state.tookFocus()
    }
    Column(
        modifier.fillMaxWidth().bringIntoViewRequester(card).clip(CardShape).background(colors.surface)
            .border(1.dp, colors.primary, CardShape).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            Modifier.bringIntoViewRequester(title).semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val asks = question is EditQuestion.Newer
            Text(
                stringResource(if (asks) R.string.newer_title else R.string.newer_gone_title),
                Modifier.focusRequester(focusTitle).focusable().semantics { heading() },
                style = MaterialTheme.typography.titleMedium, color = colors.onSurface,
            )
            Text(
                if (asks) stringResource(R.string.newer_text)
                else listOfNotNull(stringResource(R.string.newer_gone_text), goneNote).joinToString(" "),
                style = MaterialTheme.typography.bodyLarge, color = colors.onSurface,
            )
        }
        when (question) {
            is EditQuestion.Newer -> {
                if (question.reasons.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.newer_reasons), style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                        for (reason in question.reasons)
                            Text("• ${words.reason(reason)}", style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                    }
                }
                val firstMissing = question.conflicts.firstOrNull { it.unit.name in state.skipped }
                for (conflict in question.conflicts) {
                    Conflict(state, conflict, words, enabled,
                        if (conflict === firstMissing) Modifier.bringIntoViewRequester(missing) else Modifier,
                        if (conflict === firstMissing) Modifier.focusRequester(focusMissing).focusable() else Modifier)
                }
            }
            // Only a merged place gives this. The form for a seller is saved onto the seller it was merged into
            is EditQuestion.Merged -> TextButton(onLeave, Modifier.heightIn(min = 48.dp), enabled) { Text(stringResource(R.string.newer_leave_deleted)) }
            EditQuestion.Deleted -> FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlineButton(stringResource(R.string.newer_bring_back), {
                    state.bringBack()
                    onBringBack()
                }, enabled = enabled)
                TextButton(onLeave, Modifier.heightIn(min = 48.dp), enabled) { Text(stringResource(R.string.newer_leave_deleted)) }
            }
        }
    }
}

/** What has the focus in this window, which only the semantics tell from outside of it. */
private fun View.focusedNode(): Int? {
    fun SemanticsNode.focused(): SemanticsNode? =
        if (config.getOrNull(SemanticsProperties.Focused) == true) this else children.firstNotNullOfOrNull { it.focused() }
    return (this as? RootForTest)?.semanticsOwner?.unmergedRootSemanticsNode?.focused()?.id
}

@Composable
private fun Conflict(
    state: FormQuestion, conflict: EditConflict, words: EditWords, enabled: Boolean, modifier: Modifier, headingModifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val heading = words.heading(conflict.unit)
    val picked = state.choice(conflict)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(heading, headingModifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
        if (picked == null && conflict.unit.name in state.skipped) {
            Text(
                stringResource(R.string.newer_missing), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium, color = colors.error,
            )
        }
        Column(
            Modifier.selectableGroup().semantics { contentDescription = heading },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (choice in EditChoice.entries) {
                val caption = when {
                    choice == EditChoice.Newer -> R.string.newer_theirs
                    conflict.wasTyped -> R.string.newer_mine
                    else -> R.string.newer_as_opened
                }
                Choice(
                    stringResource(caption), words.value(conflict.unit, conflict.of(choice))?.ifBlank { null } ?: stringResource(R.string.newer_empty),
                    conflict.loses[choice]?.ifEmpty { null }?.let(words::loses), picked == choice, enabled,
                ) { state.pick(conflict, choice) }
            }
        }
    }
}

@Composable
private fun Choice(caption: String, value: String, loses: String?, picked: Boolean, enabled: Boolean, onPick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(ChoiceShape)
            .background(if (picked) colors.primaryContainer else colors.surface)
            .border(1.dp, if (picked) colors.primary else colors.outlineVariant, ChoiceShape)
            .selectable(picked, enabled, Role.RadioButton, onClick = onPick)
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(picked, onClick = null, enabled = enabled)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(caption, style = MaterialTheme.typography.bodySmall,
                color = if (picked) colors.onPrimaryContainer else colors.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyLarge, color = if (picked) colors.onPrimaryContainer else colors.onSurface)
            if (loses != null) Text(loses, style = MaterialTheme.typography.bodyMedium,
                color = if (picked) colors.onPrimaryContainer else colors.onSurface)
        }
    }
}
