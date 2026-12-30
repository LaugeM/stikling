package app.stikling.pots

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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.guides.GuideText
import app.stikling.guides.rememberGuides
import app.stikling.problems.BackButton
import app.stikling.rooms.LinkButton

private const val WICK = "wick-watering"

/** A quiet link that opens the guide to wick watering in a sheet. The pot form stays under it. */
@Composable
internal fun WickGuideLink() {
    // The guides opened from each other, with the one that is shown last. Empty while the sheet is closed.
    var guides by rememberSaveable { mutableStateOf(emptyList<String>()) }
    LinkButton(stringResource(R.string.wick_guide_link), onClick = { guides = listOf(WICK) })
    if (guides.isNotEmpty()) GuideSheet(guides.last(), { guides = guides.dropLast(1) }, { guides = guides + it }) { guides = emptyList() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GuideSheet(id: String, back: () -> Unit, open: (String) -> Unit, close: () -> Unit) {
    val shelf = rememberGuides()
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        key(id) {
            Column(
                Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BackButton(stringResource(R.string.back), back)
                shelf?.guide(id)?.let { GuideText(it, shelf, open) }
            }
        }
    }
}
