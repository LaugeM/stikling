package app.stikling.pots

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.pots.LibraryKind
import app.stikling.core.pots.NurserySize
import app.stikling.core.pots.PotFitKind
import app.stikling.core.pots.PotFitResult
import app.stikling.core.pots.PotFitWidth
import app.stikling.core.pots.PotFits
import app.stikling.core.pots.PotsLibrary
import app.stikling.plants.Meta
import app.stikling.plantform.TextBox
import app.stikling.problems.ErrorLine
import app.stikling.rooms.PickChip

/**
 * Which of the free outer pots a nursery pot would go in, from the pots in the library or from a
 * width typed in a shop. It only compares the sizes already entered and stores nothing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PotFitSheet(library: PotsLibrary, startPotId: String?, onDismiss: () -> Unit) {
    val resources = LocalResources.current
    val danish = stringResource(R.string.today_language).startsWith("da")
    val text = remember(resources, danish, library.inches) { PotsText(resources, danish, library.inches) }
    val rows = remember(library) { library.families.values.flatten().flatMap { family -> family.rows } }
    val nurseryPots = remember(rows) { rows.filter { row -> row.offersFit } }

    // Each time the sheet opens it starts on the pot that was asked for, and a typed width starts empty
    var picked by rememberSaveable { mutableStateOf(startPotId) }
    var typing by rememberSaveable { mutableStateOf(false) }
    var typedCm by rememberSaveable { mutableStateOf<String?>(null) }
    // A unit change reformats the accepted width rather than reinterpreting its digits.
    var typed by rememberSaveable(library.inches) { mutableStateOf(text.cmToInput(typedCm)) }
    var widthProblem by rememberSaveable(library.inches) { mutableStateOf<PotFitWidth.Problem?>(null) }

    val typingWidth = nurseryPots.isEmpty() || typing
    // The nursery pot picked, or the first when the picked one is gone. Null when typing a width.
    val selected = if (typingWidth) null
        else nurseryPots.firstOrNull { row -> row.potId == picked } ?: nurseryPots.firstOrNull()
    val nursery = selected?.let { row -> NurserySize.of(row.pot) }
        ?: typedCm?.let { width -> NurserySize.width(width) }

    val anyFree = rows.any { row -> row.pot.kind == LibraryKind.Outer && row.free > 0 }
    val results = nursery?.let { size -> PotFits.list(size, rows) }.orEmpty()
    val withoutSize = PotFits.countWithoutSize(rows)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.pot_fit_title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge)

            if (nurseryPots.isNotEmpty()) {
                Text(stringResource(R.string.pot_fit_nursery), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (row in nurseryPots) {
                        PickChip(text.displayName(row), !typingWidth && selected?.potId == row.potId,
                            onClick = { picked = row.potId; typing = false })
                    }
                    PickChip(stringResource(R.string.pot_fit_type_width), typingWidth,
                        onClick = { typing = true })
                }
            }
            if (typingWidth) {
                val error = when (widthProblem) {
                    PotFitWidth.Problem.NotNumber -> stringResource(R.string.pot_fit_enter_number)
                    PotFitWidth.Problem.BelowZero -> stringResource(R.string.pot_fit_minimum_width, 0)
                    null -> null
                }
                TextBox(typed, { value ->
                    val width = PotFitWidth(typedCm).change(value, library.inches)
                    typed = value
                    typedCm = width.cm
                    widthProblem = width.problem
                }, stringResource(R.string.pots_across_top, text.lengthUnit),
                    keyboard = KeyboardType.Decimal, error = error, showsError = false)
                if (error != null) ErrorLine(error)
            }

            if (!anyFree) {
                Text(stringResource(R.string.pot_fit_none_free), style = MaterialTheme.typography.bodyMedium)
            } else if (nursery != null) {
                for ((kind, label) in listOf(
                    PotFitKind.GoesIn to R.string.pot_fit_goes_in,
                    PotFitKind.HangsOnRim to R.string.pot_fit_hangs,
                    PotFitKind.TooNarrow to R.string.pot_fit_too_narrow,
                )) {
                    val ofKind = results.filter { result -> result.kind == kind }
                    if (ofKind.isEmpty()) continue
                    Text(stringResource(label), Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium)
                    for (result in ofKind) {
                        Column {
                            Text(text.displayName(result.outer), style = MaterialTheme.typography.titleMedium)
                            val detail = result.detail(text)
                            if (detail.isNotEmpty()) Meta(detail)
                        }
                    }
                }
                if (withoutSize > 0) {
                    Text(resources.getQuantityString(R.plurals.pot_fit_no_size, withoutSize, withoutSize),
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

/** The words beside a pot that fits: the spare width or a tight fit, and the warnings. */
private fun PotFitResult.detail(text: PotsText): String {
    if (kind == PotFitKind.TooNarrow) return ""
    val parts = mutableListOf(
        if (tight) text.string(R.string.pot_fit_tight)
        else text.string(R.string.pot_fit_spare, text.cm(spareCm)))
    if (openingIsOutside) parts.add(text.string(R.string.pot_fit_outside))
    if (bottomTighter) parts.add(text.string(R.string.pot_fit_bottom_tighter))
    tallerByCm?.let { taller -> parts.add(text.string(R.string.pot_fit_taller, text.cm(taller))) }
    return parts.joinToString(" ")
}
