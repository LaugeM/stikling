package app.stikling.guides

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.problems.BackButton
import app.stikling.core.model.GrowingMedium
import app.stikling.problems.Body
import kotlinx.datetime.LocalDate

/** The plant a guide was opened from, when the end of the guide is about that plant. */
internal data class TrackedPlant(
    val name: String,
    /** The day the move began, or null when the plant isn't moving. */
    val since: LocalDate? = null,
    /** The move is over, so the guide says nothing about following it. */
    val settled: Boolean = false,
    /** Opens the plant's own sheet that starts the move. Null when the guide was not opened from a plant's page. */
    val start: (() -> Unit)? = null,
    /** Goes to the plant's page, where the move is shown as it goes. */
    val page: (() -> Unit)? = null,
)

/** A quiet link that opens a [guide] in a sheet, from the place it is about. The page or form stays under it. */
@Composable
internal fun GuideLink(guide: String, text: String) = GuideLink(guide, text, null)

@Composable
internal fun GuideLink(guide: String, text: String, backToSource: String?, medium: GrowingMedium? = null, tracked: TrackedPlant? = null) {
    // The guides opened from each other, with the one that is shown last. Empty while the sheet is closed.
    var guides by rememberSaveable(guide) { mutableStateOf(emptyList<String>()) }
    val focus = LocalFocusManager.current
    GuideBookButton(text, onClick = {
        focus.clearFocus(force = true)
        guides = listOf(guide)
    })
    if (guides.isNotEmpty()) {
        // The actions at the end of a guide only happen on the page under it, so the guide closes for them
        val closeGuide = { guides = emptyList<String>() }
        val under = tracked?.let { plant ->
            fun act(use: () -> Unit): () -> Unit = { use(); closeGuide() }
            plant.copy(start = plant.start?.let(::act), page = plant.page?.let(::act))
        }
        GuideSheet(guides, backToSource, medium, under) { guides = it }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GuideSheet(guides: List<String>, backToSource: String?, medium: GrowingMedium?, tracked: TrackedPlant?, show: (List<String>) -> Unit) {
    // Keeps the place in a guide and the way that was picked while another guide is open on top of it
    val kept = rememberSaveableStateHolder()
    ModalBottomSheet(
        onDismissRequest = { show(emptyList()) },
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        val back = {
            kept.removeState(guides.key())
            show(guides.dropLast(1))
        }
        // Back closes the sheet from the first guide, and goes to the guide before from the others
        BackHandler(enabled = guides.size > 1, onBack = back)
        val label = backToSource?.takeIf { guides.size == 1 } ?: stringResource(R.string.back)
        WhenRead(AppText.Guides, { state -> SheetColumn { BackButton(label, back); state() } }) { shelf ->
            kept.SaveableStateProvider(guides.key()) {
                SheetColumn {
                    BackButton(label, back)
                    val guide = shelf.guide(guides.last())
                    if (guide == null) Body(stringResource(R.string.guides_help_gone))
                    else GuideText(guide, shelf, medium, tracked) { show(guides + it) }
                }
            }
        }
    }
}

private fun List<String>.key() = "$size|${last()}"

@Composable
private fun SheetColumn(content: @Composable () -> Unit) = Column(
    Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState())
        .padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
) { content() }
