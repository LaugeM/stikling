package app.stikling.plants

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Resources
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.Announced
import app.stikling.R
import app.stikling.core.care.CareKind
import app.stikling.core.care.WateringForm
import app.stikling.core.model.Pest
import app.stikling.core.model.ProblemSign
import app.stikling.core.plants.DescribePart
import app.stikling.core.plants.DescribeProblem
import app.stikling.core.plants.DescribeSection
import app.stikling.core.plants.DescribeWords
import app.stikling.core.plants.DiaryCare
import app.stikling.core.plants.PlantDescription
import app.stikling.core.plants.PlantPage
import app.stikling.core.today.UpdateAction
import app.stikling.core.today.UpdateTrend
import app.stikling.problems.ProblemWords
import app.stikling.problems.SecondaryButton
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.MainButton
import app.stikling.today.SubjectNames
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate

/** What the sheet says after Share or Copy, shown for three seconds as on the web. */
private enum class DescribeStatus { Copied, Failed }

/** The parts this page has words for, with the web's label for each. */
private val partLabels = mapOf(
    DescribePart.Name to R.string.plant_describe_part_name,
    DescribePart.Room to R.string.plant_describe_part_room,
    DescribePart.Pot to R.string.plant_describe_part_pot,
    DescribePart.Care to R.string.plant_describe_part_care,
    DescribePart.Problems to R.string.plant_describe_part_problems,
    DescribePart.Tags to R.string.plant_describe_part_tags,
)

/** The words the problem lines need, taken from the wording the plant's page already has. */
private class PageDescribeWords(
    private val resources: Resources,
    private val text: DiaryText,
    private val problems: ProblemWords,
    private val today: LocalDate,
) : DescribeWords {
    override fun title(signs: List<ProblemSign>) = problems.signs(signs)
    override fun shortDay(day: LocalDate) = text.date(day, today)
    override fun duration(days: Int) = problems.duration(days)
    override fun trend(trend: UpdateTrend) = problems.trend(trend)
    override fun actions(did: List<UpdateAction>) = problems.actions(did.map { it.name })
    override fun problem(title: String, since: String, lasted: String) =
        resources.getString(R.string.plant_describe_problem, title, since, lasted)
    override fun update(day: String, what: String) =
        resources.getString(R.string.plant_describe_problem_update, day, what)
}

/** The parts of the text this page has words for, each with its lines, in the web's order. */
private fun describeSections(
    page: PlantPage, today: LocalDate, text: DiaryText, names: SubjectNames,
    words: DescribeWords, problems: ProblemWords, resources: Resources, locale: Locale,
): List<DescribeSection> {
    val plant = page.row.plant
    val sections = mutableListOf<DescribeSection>()
    fun add(part: DescribePart, vararg lines: String?) {
        val kept = lines.filterNotNull().filter { it.isNotEmpty() }
        if (kept.isNotEmpty()) sections += DescribeSection(part, kept)
    }

    // The botanical name, or the nickname when there is none, as on the web
    add(DescribePart.Name, names.botanicalName(plant) ?: plant.nickname?.trim()?.takeIf { it.isNotEmpty() })
    page.row.location?.let { add(DescribePart.Room, resources.getString(R.string.plant_describe_room, it)) }
    // The medium is always there; the pot and mix names are not on this page
    add(DescribePart.Pot, resources.getString(R.string.plant_describe_grows_in, text.medium(page.row.medium ?: plant.medium)))

    val care = mutableListOf<String>()
    page.lastWatering?.let { last ->
        care += resources.getString(when {
            last.kind == CareKind.Watered -> R.string.plant_page_watered
            page.form == WateringForm.Reservoir -> R.string.plant_page_refilled
            else -> R.string.plant_page_topped_up
        }, text.ago(last.day, today))
    }
    // The last fed, on the newest day that has one, as the diary is kept
    val fed = page.diary.firstNotNullOfOrNull { day ->
        day.entries.asSequence().filterIsInstance<DiaryCare>()
            .filter { it.kind == CareKind.Fertilised }
            .maxWithOrNull(compareBy { it.createdAt })
    }
    if (fed != null) care += resources.getString(R.string.plant_describe_fed, text.ago(fed.day, today))
    if (care.isNotEmpty()) add(DescribePart.Care, care.joinToString(", ").replaceFirstChar { it.uppercase(locale) })

    val lines = PlantDescription.problemLines(page.problems.map {
        DescribeProblem(startedOn = it.startedOn, closedOn = it.closedOn, signs = it.knownSigns, isDeleted = it.isDeleted)
    }, today, words).toMutableList()
    for (case in page.pests) {
        if (case.isDeleted) continue
        val pest = if (case.pest == Pest.Other) resources.getString(R.string.prop_tl_kind_pest) else text.pest(case.pest)
        lines += resources.getString(R.string.plant_describe_pests, pest,
            resources.getString(R.string.plant_describe_pest_since,
                problems.status(case.status).lowercase(locale), problems.date(case.startedOn)))
    }
    add(DescribePart.Problems, *lines.toTypedArray())

    if (plant.tags.isNotEmpty()) {
        add(DescribePart.Tags, resources.getString(R.string.plant_describe_tags, plant.tags.joinToString(", ")))
    }
    return sections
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
    danish: Boolean,
    close: () -> Unit,
) {
    val resources = LocalResources.current
    val context = LocalContext.current
    val locale = remember(danish) { Locale.forLanguageTag(if (danish) "da" else "en") }
    val problemWords = remember(resources) { ProblemWords(resources) }
    val words = remember(resources, text, problemWords, today) {
        PageDescribeWords(resources, text, problemWords, today)
    }
    val sections = remember(page, today, text, names, words, problemWords, resources, locale) {
        describeSections(page, today, text, names, words, problemWords, resources, locale)
    }
    // The ticks start as the web starts them and are kept through a turn of the phone
    var ticked by rememberSaveable {
        mutableStateOf(sections.filter { PlantDescription.onAtFirst(it.part) }.map { it.part.name })
    }
    val chosen = ticked.mapNotNullTo(mutableSetOf<DescribePart>()) { name ->
        DescribePart.entries.firstOrNull { it.name == name }
    }
    val described = PlantDescription.write(sections, chosen)
    var status by rememberSaveable { mutableStateOf<DescribeStatus?>(null) }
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
            if (sections.isEmpty()) {
                Text(stringResource(R.string.plant_describe_nothing))
            } else {
                SelectionContainer {
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = previewLabel }) {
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
            LinkButton(stringResource(R.string.plant_actions_back), close)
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
