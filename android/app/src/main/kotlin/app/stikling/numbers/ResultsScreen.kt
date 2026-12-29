package app.stikling.numbers

import android.content.res.Resources
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.CollectionView
import app.stikling.FormSheet
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.batchform.BatchFormText
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.PropagationType
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.propagations.OutcomeFailure
import app.stikling.core.stats.*
import app.stikling.plants.DayField
import app.stikling.plants.DiaryText
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import kotlinx.datetime.*

private val reasons = mapOf(OutcomeFailure.Rotted to R.string.plant_stats_lost_to_rotted,
    OutcomeFailure.DriedOut to R.string.plant_stats_lost_to_dried_out, OutcomeFailure.Pests to R.string.prop_fail_reason_pests,
    OutcomeFailure.Mould to R.string.prop_fail_reason_mould, OutcomeFailure.NeverRooted to R.string.prop_fail_reason_never_rooted,
    OutcomeFailure.DontKnow to R.string.prop_fail_reason_dont_know)
private val compare = mapOf("Medium" to R.string.plant_stats_thing_medium, "Type" to R.string.plant_stats_thing_type,
    "Plant" to R.string.plant_stats_thing_plant, "StartMonth" to R.string.plant_stats_thing_start_month,
    "RootingAids" to R.string.plant_stats_thing_rooting_aids, "Drying" to R.string.plant_stats_thing_drying,
    "Place" to R.string.plant_stats_thing_place)
private val aidNames = listOf("RootingPowder", "RootingGel", "Cinnamon", "WillowWater", "HumidityDome", "HeatMat")
private val dry = listOf(R.string.plant_stats_not_dried, R.string.plant_stats_dried_under_day, R.string.plant_stats_dried_day_or_more)
private val water = listOf(R.string.plant_stats_water_every_few_days, R.string.plant_stats_water_every_week, R.string.plant_stats_water_more_than_week)

/** Entry for More > Numbers > propagation results; the year link stays in this screen's back stack. */
@Composable
internal fun NumbersResultsScreen(view: CollectionView, onBack: () -> Unit, onPropagate: (() -> Unit)? = null,
    onToday: (() -> Unit)? = null, onAddPlant: () -> Unit, onAddBatch: () -> Unit) {
    NumbersRoute(view, NumbersPage.Results, { if (it == NumbersPage.Year) onToday?.invoke() else onPropagate?.invoke() },
        onBack, onAddPlant, onAddBatch, namedParent = { page ->
            if (page == NumbersPage.Year) onToday?.let { R.string.today } else onPropagate?.let { R.string.propagate }
        })
}

@Composable
internal fun ResultsBody(page: ResultsPage, today: LocalDate, language: String, dates: DiaryText,
    back: () -> Unit, year: () -> Unit, start: (() -> Unit)?, checkDay: () -> Unit = {}, backLabel: Int = R.string.propagate) {
    val res = LocalContext.current.resources
    val batch = remember(language, res) { BatchFormText(res, language == "da", PlantFormUnits(danish = language == "da"), dates) }
    var explanation by rememberSaveable { mutableStateOf(false) }
    var ready by rememberSaveable { mutableStateOf(false) }
    NumbersBody(backLabel, back, stringResource(R.string.plant_stats_stats_title)) {
        Muted(stringResource(R.string.plant_stats_stats_hint))
        val canStart = page.overall == null && start != null
        if (canStart) OutlineButton(stringResource(R.string.plant_stats_stats_year_link), year)
        else PrimaryButton(stringResource(R.string.plant_stats_stats_year_link), true, year)
        OutlineButton(stringResource(R.string.plant_stats_stats_how_title), { explanation = !explanation })
        if (explanation) Text(stringResource(R.string.plant_stats_stats_how, 5))
        val overall = page.overall
        if (overall == null) {
            Panel {
                Text(stringResource(R.string.plant_stats_stats_empty_title))
                Muted(stringResource(R.string.plant_stats_stats_empty_how))
                if (start != null) PrimaryButton(stringResource(R.string.batch_form_start), true, start)
            }
        } else {
            Section(stringResource(R.string.plant_stats_stats_all_heading))
            StatRow(stringResource(R.string.prop_list_progress_all), overall, language, loss = page.loss)
            Section(stringResource(R.string.plant_stats_stats_by_medium))
            Fair(page, "Medium", R.string.plant_stats_stats_fair_medium)
            page.medium.forEach { row ->
                StatRow(GrowingMedium.entries.getOrNull(row.code)?.let { batch.medium(it) } ?: row.code.toString(),
                    row.row, language, loss = page.lossByMedium[row.code])
            }
            Section(stringResource(R.string.plant_stats_stats_by_type))
            page.type.forEach { row ->
                val type = PropagationType.entries.getOrNull(row.code)
                StatRow(type?.let { batch.type(it.name) } ?: row.code.toString(), row.row, language, seed = type == PropagationType.Seed)
            }
            Section(stringResource(R.string.batch_form_aids))
            Text(stringResource(if (page.aids.isEmpty()) R.string.plant_stats_stats_aids_none else R.string.plant_stats_stats_aids_how))
            if (page.aids.isNotEmpty()) Fair(page, "RootingAids", R.string.plant_stats_stats_fair_aids)
            page.aids.forEach {
                Text(aidNames.getOrNull(it.code)?.let(batch::aid) ?: it.code.toString(), style = MaterialTheme.typography.titleMedium)
                StatRow(stringResource(R.string.plant_stats_stats_with), it.with, language)
                if (it.without.batches == 0) Text(stringResource(R.string.plant_stats_stats_aids_all_used))
                else StatRow(stringResource(R.string.plant_stats_stats_without), it.without, language)
            }
            if (page.drying.isNotEmpty()) {
                Section(stringResource(R.string.plant_stats_stats_drying_heading))
                Text(stringResource(R.string.plant_stats_stats_drying_how))
                Fair(page, "Drying", R.string.plant_stats_stats_fair_drying)
                page.drying.forEach { StatRow(stringResource(dry[it.code]), it.row, language) }
            }
            if (page.water.isNotEmpty()) {
                Section(stringResource(R.string.plant_stats_stats_water_heading))
                Text(stringResource(R.string.plant_stats_stats_water_how))
                Fair(page, "WaterChanges", R.string.plant_stats_stats_fair_water)
                page.water.forEach { StatRow(stringResource(water[it.code]), it.row, language) }
            }
            OutlineButton(stringResource(R.string.batch_form_ready_link), { checkDay(); ready = true })
        }
    }
    if (ready && page.overall != null) ReadyBy(page, today, batch, dates, checkDay) { ready = false }
}

@Composable
private fun Fair(page: ResultsPage, key: String, label: Int) {
    val res = LocalContext.current.resources
    val words = page.differences[key].orEmpty().mapNotNull { compare[it]?.let { id -> res.getString(id) } }
    if (words.isNotEmpty()) Text(stringResource(label, if (words.size == 1) words.single()
        else stringResource(R.string.rooms_list_and, words.dropLast(1).joinToString(", "), words.last())))
}

@Composable
private fun StatRow(name: String, row: ResultsRow, language: String, seed: Boolean = false, loss: FailureText? = null) {
    val res = LocalContext.current.resources
    NumberCard {
        Text(name, style = MaterialTheme.typography.titleMedium)
        Text(res.getQuantityString(R.plurals.plant_stats_list_batches, row.batches, row.batches))
        val percent = row.percent?.let { it.toString() + if (language == "da") " %" else "%" }
        if (row.showBar && percent != null) {
            val label = stringResource(R.string.plant_stats_stats_bar_label, percent)
            LinearProgressIndicator(progress = { row.rate!!.toFloat() }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = label })
        }
        val count = if (row.decided == 0) stringResource(R.string.plant_stats_stats_nothing_yet, row.growing)
            else (if (row.showBar) stringResource(R.string.plant_stats_stats_made_it_percent, percent.orEmpty(), row.succeeded, row.decided)
                else stringResource(R.string.plant_stats_stats_made_it_small, row.succeeded, row.decided)) +
                if (row.growing > 0) " · " + stringResource(R.string.plant_stats_stats_still_going, row.growing) else ""
        Text(count.replace("<strong>", "").replace("</strong>", ""))
        val n = row.roundedDays
        if (n == null) Text(stringResource(if (seed) R.string.plant_stats_stats_no_sprout_dates else R.string.plant_stats_stats_no_root_dates))
        else {
            val plural = if (row.days.size == 1) {
                if (seed) R.plurals.plant_stats_stats_sprouted else R.plurals.plant_stats_stats_rooted
            } else if (seed) R.plurals.plant_stats_stats_sprouted_avg else R.plurals.plant_stats_stats_rooted_avg
            Text(res.getQuantityString(plural, n, n) + if (row.days.size > 1)
                " · " + stringResource(R.string.plant_stats_stats_range, row.days.first(), row.days.last(), row.days.size) else "")
        }
        if (loss != null) Text(lossWords(res, loss, language))
    }
}

private fun lossWords(res: Resources, lost: FailureText, language: String): String {
    val words = lost.reasons.joinToString(", ") { (reason, count) ->
        val word = res.getString(reasons[reason] ?: R.string.plant_stats_stats_not_recorded)
        word.replaceFirstChar { it.lowercase(java.util.Locale.forLanguageTag(language)) } + " " + count
    }
    return res.getString(when (lost.mostlyAt) {
        "BeforeRooting" -> R.string.plant_stats_stats_lost_before
        "WhileRooting" -> R.string.plant_stats_stats_lost_while
        "AfterRooting" -> R.string.plant_stats_stats_lost_after
        else -> R.string.plant_stats_stats_lost
    }, words)
}

@Composable
private fun ReadyBy(page: ResultsPage, today: LocalDate, words: BatchFormText, dates: DiaryText, checkDay: () -> Unit, close: () -> Unit) {
    var type by rememberSaveable { mutableIntStateOf(page.readyStartType ?: 0) }
    var medium by rememberSaveable { mutableIntStateOf(page.readyStartMedium ?: 0) }
    var date by rememberSaveable { mutableStateOf<String?>(null) }
    val tomorrow = today.plus(1, DateTimeUnit.DAY)
    FormSheet(close) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Section(stringResource(R.string.batch_form_ready_link))
            Muted(stringResource(R.string.batch_form_ready_hint))
            NumbersPicker(stringResource(R.string.batch_form_type), type, PropagationType.entries.indices.toList(),
                { n -> PropagationType.entries.getOrNull(n)?.let { words.type(it.name) } ?: n.toString() }) { type = it }
            NumbersPicker(stringResource(R.string.act_potup_grows_in), medium, GrowingMedium.entries.indices.toList(),
                { n -> GrowingMedium.entries.getOrNull(n)?.let { words.medium(it) } ?: n.toString() }) { medium = it }
            val day = date?.let(LocalDate::parse)
            // The picker remembers its allowed dates. A new day must not keep yesterday's minimum.
            key(today) {
                DayField(stringResource(R.string.batch_form_ready_date), day?.let { dates.date(it, today) }
                    ?: stringResource(R.string.plant_form_no_day), day?.coerceAtLeast(tomorrow) ?: tomorrow,
                    today, latest = null, earliest = tomorrow) { checkDay(); date = it.toString() }
            }
            if (day != null) OutlineButton(stringResource(R.string.numbers_clear_date), { date = null })
            val answer = page.readyBy(type, medium, date, today)
            if (answer != null) Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                words.readyBy(answer, PropagationType.entries.getOrNull(type)?.name ?: type.toString(),
                    GrowingMedium.entries.getOrNull(medium)?.name ?: medium.toString(), today).forEach { Text(it) }
            }
            PrimaryButton(stringResource(R.string.back), true, close)
        }
    }
}
