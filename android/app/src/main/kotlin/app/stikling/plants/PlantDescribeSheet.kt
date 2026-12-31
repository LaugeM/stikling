package app.stikling.plants

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.Announced
import app.stikling.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.StiklingApplication
import app.stikling.core.names.PlantNames
import app.stikling.core.plants.DescribePart
import app.stikling.core.plants.PlantDescription
import app.stikling.core.plants.PlantDescribeFacts
import app.stikling.core.plants.PlantPage
import app.stikling.rooms.windowsLine
import app.stikling.settings.LocalUnits
import app.stikling.story.StoryDates
import kotlinx.coroutines.CancellationException
import app.stikling.problems.SecondaryButton
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.MainButton
import app.stikling.today.SubjectNames
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate

/** What the sheet says after Share or Copy, shown for three seconds as on the web. */
private enum class DescribeStatus { Copied, Failed }

/** The parts this page has words for, with the web's label for each. */
private val partLabels = mapOf(
    DescribePart.Name to R.string.plant_describe_part_name,
    DescribePart.Room to R.string.plant_describe_part_room,
    DescribePart.Pot to R.string.plant_describe_part_pot,
    DescribePart.Light to R.string.plant_describe_part_light,
    DescribePart.Likes to R.string.plant_describe_part_likes,
    DescribePart.Care to R.string.plant_describe_part_care,
    DescribePart.Lately to R.string.plant_describe_part_lately,
    DescribePart.Problems to R.string.plant_describe_part_problems,
    DescribePart.CameFrom to R.string.plant_describe_part_came_from,
    DescribePart.Price to R.string.plant_describe_part_price,
    DescribePart.Tags to R.string.plant_describe_part_tags,
)

private sealed interface ReadDescription {
    data object Loading : ReadDescription
    data object Missing : ReadDescription
    data object Failed : ReadDescription
    data class Ready(val facts: PlantDescribeFacts, val everyday: String?) : ReadDescription
}

/** A part of the text, ticked or not. The row is 48 dp and TalkBack reads it with its label. */
@Composable
private fun TickRow(label: String, on: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(on, role = Role.Checkbox) { change(it) },
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on, onCheckedChange = null)
        Text(label, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
    }
}

/**
 * "Describe my plant": a short text about the plant to send when asking a friend or a forum about it.
 * The ticks live only in this sheet, so they start over each time it opens, and nothing is stored.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlantDescribeSheet(
    page: PlantPage,
    today: LocalDate,
    text: DiaryText,
    names: SubjectNames,
    language: String,
    spaceId: String?,
    load: suspend () -> PlantDescribeFacts?,
    back: () -> Unit,
    close: () -> Unit,
) {
    val resources = LocalResources.current
    val context = LocalContext.current
    val app = context.applicationContext as StiklingApplication
    val look by app.look.state.collectAsStateWithLifecycle()
    val units = LocalUnits.current.copy(danish = language == "da")
    val plant = page.row.plant
    var attempt by remember { mutableStateOf(0) }
    // Never leave an earlier plant's payload available while the new records are being read.
    var read by remember(spaceId, page, language, look.everydayNames, attempt) { mutableStateOf<ReadDescription>(ReadDescription.Loading) }
    LaunchedEffect(spaceId, page, language, look.everydayNames, attempt) {
        read = try {
            val facts = load()
            if (facts == null) ReadDescription.Missing else {
                val everyday = if (plant.genus.isNullOrBlank()) null else app.names.everyday(language).of(
                    plant.genus, PlantNames.speciesToLookUp(plant.species, plant.nameQualifier?.name), plant.cultivar)
                ReadDescription.Ready(facts, everyday)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ReadDescription.Failed
        }
    }
    val ready = read as? ReadDescription.Ready
    val windows = ready?.facts?.windows?.takeIf { it.isNotEmpty() }?.let { windowsLine(it) }
    val sections = remember(ready, windows, page, today, look, units, text, names, resources, language) {
        ready?.let { describeSections(page, today, it.facts, it.everyday, windows, look.recentChangesDays,
            units, StoryDates(language, look.dates), text, names, resources) }.orEmpty()
    }
    // Store just checkbox names for this visit. A new opening never inherits the private ticks.
    var ticked by rememberSaveable(spaceId, plant.id) {
        mutableStateOf(DescribePart.entries.filter(PlantDescription::onAtFirst).map { it.name })
    }
    val chosen = ticked.mapNotNullTo(mutableSetOf<DescribePart>()) { name ->
        DescribePart.entries.firstOrNull { it.name == name }
    }
    val described = PlantDescription.write(sections, chosen)
    var status by remember { mutableStateOf<DescribeStatus?>(null) }
    val previewLabel = stringResource(R.string.plant_describe_preview_label)

    fun copy() {
        status = try {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText(null, described))
            if (clipboard == null) DescribeStatus.Failed else DescribeStatus.Copied
        } catch (_: RuntimeException) {
            DescribeStatus.Failed
        }
    }

    fun share() {
        // As on the web, a share that cannot open falls back to copying the text
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, described)
        }
        try {
            context.startActivity(Intent.createChooser(send, null))
            status = null
        } catch (_: ActivityNotFoundException) {
            copy()
        }
    }

    LaunchedEffect(status) {
        if (status != null) {
            delay(3000)
            status = null
        }
    }

    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.plant_describe_menu), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            if (read == ReadDescription.Loading) {
                CircularProgressIndicator()
            } else if (read == ReadDescription.Failed) {
                Announced { Text(stringResource(R.string.plant_page_failed)) }
                SecondaryButton(stringResource(R.string.plants_retry), true, { attempt++ })
            } else if (read == ReadDescription.Missing) {
                Text(stringResource(R.string.plants_missing))
            } else if (sections.isEmpty()) {
                Text(stringResource(R.string.plant_describe_nothing))
            } else {
                Text(previewLabel, style = MaterialTheme.typography.labelLarge)
                SelectionContainer {
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()) {
                        Text(if (described.isEmpty()) stringResource(R.string.plant_describe_none_ticked) else described,
                            Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Text(stringResource(R.string.plant_describe_what_goes_in), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium)
                for (section in sections.sortedBy { it.part }) {
                    TickRow(stringResource(partLabels.getValue(section.part)), section.part in chosen) { on ->
                        ticked = if (on) (ticked + section.part.name).distinct() else ticked - section.part.name
                    }
                }
                Hint(stringResource(R.string.plant_describe_photo_hint))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MainButton(stringResource(R.string.plant_describe_share), ::share, enabled = described.isNotEmpty())
                    SecondaryButton(stringResource(R.string.plant_describe_copy), described.isNotEmpty(), ::copy)
                }
            }
            LinkButton(stringResource(R.string.plant_actions_back), back)
            val shown = status
            Announced {
                if (shown != null) {
                    Text(stringResource(when (shown) {
                        DescribeStatus.Copied -> R.string.plant_describe_copied
                        DescribeStatus.Failed -> R.string.plant_describe_copy_failed
                    }), color = if (shown == DescribeStatus.Failed) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}
