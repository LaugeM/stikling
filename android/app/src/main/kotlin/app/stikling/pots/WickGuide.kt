package app.stikling.pots

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.stikling.R
import app.stikling.plantform.ChipLabel
import app.stikling.rooms.LinkButton
import app.stikling.rooms.PickChip

private const val PavlisUrl = "https://www.gardenmyths.com/wick-watering-how-it-works-common-myths/"
private const val CostaUrl = "https://help.costafarms.com/en/knowledge/wick-grow"
private const val CornellUrl = "https://s3.amazonaws.com/assets.cce.cornell.edu/attachments/75540/Propagation_Of_Houseplants.pdf"

/** The web guide the semi-hydro method's See link opens. The web app picks the language itself. */
private const val SemiHydroGuideUrl = "https://stikling.app/guides/semi-hydro"

private fun openInBrowser(context: android.content.Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
        return
    } catch (_: ActivityNotFoundException) {
        // The source is still listed offline.
    } catch (_: SecurityException) {
        // The device may block opening links.
    }
    Toast.makeText(context, context.getString(R.string.more_no_browser, url), Toast.LENGTH_LONG).show()
}

/** A quiet link that opens the offline wick guide in a sheet. The pot form stays under it. */
@Composable
internal fun WickGuideLink() {
    var open by rememberSaveable { mutableStateOf(false) }
    var method by rememberSaveable { mutableStateOf("soil") }

    LinkButton(stringResource(R.string.wick_guide_link), onClick = { open = true })

    if (open) {
        WickGuideSheet(method = method, onMethod = { method = it }, onClose = { open = false })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WickGuideSheet(method: String, onMethod: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current

    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetMaxWidth = 1240.dp,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val wide = maxWidth >= 720.dp
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .widthIn(max = if (wide) 1240.dp else 660.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LinkButton(stringResource(R.string.back), onClick = onClose)
                Text(stringResource(R.string.wick_guide_title), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.wick_guide_lead), style = MaterialTheme.typography.bodyMedium)

                Text(stringResource(R.string.wick_guide_where_title), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.wick_guide_where),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)

                Text(stringResource(R.string.wick_guide_wet_title), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.wick_guide_wet), style = MaterialTheme.typography.bodyMedium)

                Text(stringResource(R.string.wick_guide_youll_need), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium)
                Bullet(stringResource(R.string.wick_guide_need1))
                Bullet(stringResource(R.string.wick_guide_need2))

                Text(stringResource(R.string.wick_guide_steps), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium)
                Numbered(1, stringResource(R.string.wick_guide_step1))
                Numbered(2, stringResource(R.string.wick_guide_step2))
                Numbered(3, stringResource(R.string.wick_guide_step3))
                Numbered(4, stringResource(R.string.wick_guide_step4))
                Numbered(5, stringResource(R.string.wick_guide_step5))

                Text(stringResource(R.string.wick_guide_grows_in), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium)
                if (wide) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Column(Modifier.weight(1f).widthIn(min = 320.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ChipLabel(stringResource(R.string.wick_guide_soil))
                            SoilMethod()
                        }
                        Column(Modifier.weight(1f).widthIn(min = 320.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ChipLabel(stringResource(R.string.wick_guide_semi_hydro))
                            SemiHydroMethod { openInBrowser(context, SemiHydroGuideUrl) }
                        }
                    }
                } else {
                    val groupLabel = stringResource(R.string.wick_guide_grows_in)
                    FlowRow(Modifier.fillMaxWidth().selectableGroup()
                        .semantics { contentDescription = groupLabel },
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PickChip(stringResource(R.string.wick_guide_soil), method == "soil",
                            onClick = { onMethod("soil") })
                        PickChip(stringResource(R.string.wick_guide_semi_hydro), method == "semi-hydro",
                            onClick = { onMethod("semi-hydro") })
                    }
                    if (method == "soil") {
                        SoilMethod()
                    } else {
                        SemiHydroMethod { openInBrowser(context, SemiHydroGuideUrl) }
                    }
                }

                Text(stringResource(R.string.wick_guide_care_title), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium)
                Bullet(stringResource(R.string.wick_guide_care1))
                Bullet(stringResource(R.string.wick_guide_care2))
                Bullet(stringResource(R.string.wick_guide_care3))
                Bullet(stringResource(R.string.wick_guide_care4))
                Bullet(stringResource(R.string.wick_guide_care5))

                Text(stringResource(R.string.wick_guide_disagree_title), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium)
                Bullet(stringResource(R.string.wick_guide_disagree1))
                Bullet(stringResource(R.string.wick_guide_disagree2))

                Text(stringResource(R.string.wick_guide_in_stikling_title), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.wick_guide_in_stikling), style = MaterialTheme.typography.bodyMedium)

                Text(stringResource(R.string.wick_guide_written_from), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium)
                SourceLink(
                    title = stringResource(R.string.wick_guide_source_pavlis_title),
                    publisher = stringResource(R.string.wick_guide_source_pavlis_publisher),
                    url = PavlisUrl,
                )
                SourceLink(
                    title = stringResource(R.string.wick_guide_source_costa_title),
                    publisher = stringResource(R.string.wick_guide_source_costa_publisher),
                    url = CostaUrl,
                )
                SourceLink(
                    title = stringResource(R.string.wick_guide_source_cornell_title),
                    publisher = stringResource(R.string.wick_guide_source_cornell_publisher),
                    url = CornellUrl,
                )
            }
        }
    }
}

@Composable
private fun SoilMethod() {
    Field(stringResource(R.string.wick_guide_field_why), stringResource(R.string.wick_guide_soil_why))
    Field(stringResource(R.string.wick_guide_field_mix), stringResource(R.string.wick_guide_soil_mix))
    Field(stringResource(R.string.wick_guide_field_watch), stringResource(R.string.wick_guide_soil_watch))
}

@Composable
private fun SemiHydroMethod(onSeeAlso: () -> Unit) {
    Field(stringResource(R.string.wick_guide_field_why), stringResource(R.string.wick_guide_semi_why))
    Field(stringResource(R.string.wick_guide_field_mix), stringResource(R.string.wick_guide_semi_mix))
    Field(stringResource(R.string.wick_guide_field_watch), stringResource(R.string.wick_guide_semi_watch))
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.wick_guide_see_also), style = MaterialTheme.typography.bodyMedium)
        LinkButton(stringResource(R.string.wick_guide_see_semi_hydro), onClick = onSeeAlso)
    }
}

@Composable
private fun Field(label: String, text: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        ChipLabel(label)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Bullet(text: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("•", style = MaterialTheme.typography.bodyMedium)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Numbered(number: Int, text: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("$number.", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SourceLink(title: String, publisher: String, url: String) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        LinkButton(title, onClick = { openInBrowser(context, url) })
        Text(publisher, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
