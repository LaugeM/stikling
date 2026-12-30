package app.stikling.pots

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
import app.stikling.guides.AppText
import app.stikling.guides.GuideText
import app.stikling.guides.WhenRead
import app.stikling.problems.BackButton
import app.stikling.rooms.LinkButton

private const val WICK = "wick-watering"

/** A quiet link that opens the guide to wick watering in a sheet. The pot form stays under it. */
@Composable
internal fun WickGuideLink() {
    // The guides opened from each other, with the one that is shown last. Empty while the sheet is closed.
    var guides by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val focus = LocalFocusManager.current
    LinkButton(stringResource(R.string.wick_guide_link), onClick = {
        focus.clearFocus(force = true)
        guides = listOf(WICK)
    })
    if (guides.isNotEmpty()) GuideSheet(guides, { guides = it })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GuideSheet(guides: List<String>, show: (List<String>) -> Unit) {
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
        WhenRead(AppText.Guides, { state -> SheetColumn { BackButton(stringResource(R.string.back), back); state() } }) { shelf ->
            kept.SaveableStateProvider(guides.key()) {
                SheetColumn {
                    BackButton(stringResource(R.string.back), back)
                    shelf.guide(guides.last())?.let { guide -> GuideText(guide, shelf) { show(guides + it) } }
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
