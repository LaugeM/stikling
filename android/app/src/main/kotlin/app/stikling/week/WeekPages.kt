package app.stikling.week

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.rotate
import androidx.lifecycle.compose.LifecycleStartEffect
import app.stikling.today.OnTimePassing
import kotlinx.datetime.TimeZone
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.*
import app.stikling.R
import app.stikling.careintervals.CareIntervalTexts
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import app.stikling.core.settings.DateStyle
import app.stikling.core.model.LooseDate
import app.stikling.core.plants.PlantPicture
import app.stikling.core.today.*
import app.stikling.plantform.GuardForm
import app.stikling.plants.LocalPhoto
import app.stikling.plants.OpenPages
import app.stikling.problems.BackButton
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import app.stikling.round.RoundUiBuilder
import app.stikling.round.RoundRequest
import app.stikling.today.SubjectNames
import app.stikling.today.TodayUiBuilder
import java.util.UUID
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class TickChoice(val plant: String, val interval: String?, val name: String, val heading: String,
    val label: String = "", val action: WeekAction? = null) {
    val key get() = plant + "|" + interval.orEmpty()
}
@Serializable
internal data class WeekDraft(val day: String, val token: String, val choices: List<TickChoice>,
    val initial: Set<String>, val checked: Set<String>) {
    fun actions() = choices.mapNotNull { c -> c.action?.let { WeekTick(c.plant, c.interval) to it } }.toMap()
    fun ticks() = choices.filter { it.key in checked }.mapTo(linkedSetOf()) { WeekTick(it.plant, it.interval) }
}
private val draftSaver = Saver<WeekDraft?, String>(
    save = { it?.let { d -> Json.encodeToString(WeekDraft.serializer(), d) } },
    restore = { Json.decodeFromString(WeekDraft.serializer(), it) },
)

/** A collection-scoped route. Plant links return to the same calendar and scroll position. */
@Composable
internal fun WeekRoute(view: CollectionView, active: ActiveRecords, flowers: Boolean, visit: String,
    back: () -> Unit, away: () -> Unit = {}, intervals: () -> Unit = {}, fromToday: Boolean = false) = RecordsPage(active) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val lang = stringResource(R.string.today_language)
    val ownerKey = listOf(active.login != null, active.personId, active.collectionId, active.role?.name, flowers).joinToString("|")
    val model: WeekModel = viewModel(key = "week|" + ownerKey, factory = WeekModel.Factory)
    val canOpen = flowers || active.canLog
    if (!canOpen) { LaunchedEffect(Unit) { back() }; return@RecordsPage }
    fun reload() = model.load(active, flowers, lang, visit)
    LifecycleStartEffect(active, view.revision, lang, flowers, visit) {
        reload()
        onStopOrDispose { }
    }
    OnTimePassing(active) {
        if (model.read?.needsReload(model.now.now(), TimeZone.currentSystemDefault()) != false) reload()
    }
    var pages by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    if (pages.isNotEmpty()) { OpenPages(app, view, pages, if (flowers) R.string.prop_tl_kind_flowering else R.string.week_flowering_week_title) { pages = it }; return@RecordsPage }
    holder.SaveableStateProvider("calendar|$visit") {
        val sameVisit = model.activeVisit == visit
        WeekBody(model.read.takeIf { sameVisit }, flowers, lang, active.canEdit, active.space.id,
            sameVisit && model.readError, sameVisit && model.writeError, model.busy, model.finished.takeIf { sameVisit },
            retry = { model.load(active, flowers, lang, visit) }, back = back,
            plant = { pages = listOf("plant:" + it) }, away = away, intervals = intervals,
            thumbnail = { id, name ->
                if (id == null) Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_sprout), null, Modifier.size(40.dp))
                else LocalPhoto(app.media, active.space, PlantPicture(id, null, null), name, Modifier.size(40.dp), inRow = true, revision = view.revision)
            },
            clear = model::clearError, mark = { form -> model.save(active, lang, form, visit) },
            undo = { model.undo(active, lang, visit) }, reviewToken = model.reviewToken, fromToday = fromToday)
    }
}

@Composable
internal fun WeekBody(read: WeekRead?, flowers: Boolean, lang: String, editor: Boolean, space: String,
    readError: Boolean, writeError: Boolean, busy: Boolean, finished: String?,
    retry: () -> Unit, back: () -> Unit, plant: (String) -> Unit, away: () -> Unit, intervals: () -> Unit,
    thumbnail: @Composable (String?, String) -> Unit = { _, _ -> },
    clear: () -> Unit, mark: (WeekDraft) -> Unit, undo: () -> Unit, reviewToken: String? = null, fromToday: Boolean = false) {
    val res = LocalResources.current
    val text = remember(res, lang) { TodayUiBuilder(res, lang) }
    val names = remember(res, lang) { SubjectNames(res) }
    val watering = remember(res, lang) { RoundUiBuilder(res, lang, RoundRequest.Due) }
    val water = stringResource(R.string.week_flowering_week_check_water)
    fun longDay(day: LocalDate) = weekDate(day, WeekDateKind.LongDay, read?.dateStyle ?: DateStyle.DayFirst,
        res.getString(R.string.today_format_long_day), lang)
    fun choices(day: WeekDay): List<TickChoice> {
        val actions = day.actions()
        return buildList {
            day.water.forEach { due -> add(TickChoice(due.plant.id, null, names.plant(due.plant).text, water,
                watering.doneLabel(due.guess.form), actions[WeekTick(due.plant.id)])) }
            day.care.forEach { group -> group.items.forEach { item ->
                add(TickChoice(item.plant.id, item.interval.id, names.plant(item.plant).text,
                    group.label, item.label, actions[WeekTick(item.plant.id, item.interval.id)]))
            } }
        }
    }
    var draft by rememberSaveable(stateSaver = draftSaver) { mutableStateOf<WeekDraft?>(null) }
    var cancelAsk by rememberSaveable { mutableStateOf(false) }
    var expandedDay by rememberSaveable { mutableStateOf<String?>(null) }
    val close = { draft = null; cancelAsk = false; clear() }
    LaunchedEffect(finished) { if (draft != null && finished == draft?.token) close() }
    val form = draft
    if (form != null) {
        val dirty = form.checked != form.initial
        GuardForm(form.token, space, null, dirty || busy, false, close, saving = busy)
        val current = read?.today
        FormSheet(close, changed = dirty, saving = busy) {
            Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val day = LocalDate.parse(form.day)
                val label = when (day) { current -> stringResource(R.string.plant_actions_ago_today)
                    current?.plus(1, DateTimeUnit.DAY) -> stringResource(R.string.today_tomorrow)
                    else -> longDay(day) }
                Heading(stringResource(R.string.week_flowering_week_mark_title, label))
                Text(if (day == current) stringResource(R.string.week_flowering_week_mark_today)
                    else stringResource(R.string.week_flowering_week_mark_later, label))
                if (day != current && form.choices.any { it.interval == null }) Text(stringResource(R.string.week_flowering_week_mark_water_note))
                var previous = ""
                form.choices.forEach { choice ->
                    if (choice.heading != previous) { Heading(choice.heading); previous = choice.heading }
                    val checked = choice.key in form.checked
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = !busy, role = Role.Checkbox) {
                        draft = form.copy(checked = if (it) form.checked + choice.key else form.checked - choice.key)
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, onCheckedChange = null, enabled = !busy)
                        Column(Modifier.padding(start = 8.dp)) {
                            Text(choice.name)
                            if (choice.label.isNotEmpty()) Text(choice.label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                val needsReview = reviewToken == form.token
                Announced {
                    if (needsReview) Text(stringResource(R.string.week_screen_changed))
                    else if (writeError) Failure(R.string.ci_card_log_failed)
                }
                if (needsReview) {
                    if (readError) OutlineButton(stringResource(R.string.ci_try_again), retry, enabled = !busy)
                    OutlineButton(stringResource(R.string.week_screen_review), {
                        val updated = read?.week?.days?.find { it.day.toString() == form.day && !it.away }
                            ?.let(::choices).orEmpty()
                        if (updated.isEmpty()) {
                            close()
                            return@OutlineButton
                        }
                        val checked = form.checked.intersect(updated.map { it.key }.toSet())
                        val initial = form.initial.intersect(updated.map { it.key }.toSet())
                        draft = form.copy(choices = updated, checked = checked, initial = initial)
                        clear()
                    }, enabled = !busy && read?.week != null)
                }
                val count = form.checked.size
                PrimaryButton(pluralStringResource(R.plurals.week_flowering_week_log, count, count),
                    enabled = count > 0 && !busy && !needsReview, onClick = { mark(form) }, modifier = Modifier.fillMaxWidth())
                OutlineButton(stringResource(R.string.cancel), { if (dirty) cancelAsk = true else close() }, enabled = !busy)
            }
        }
        if (cancelAsk && dirty && !busy) LeaveDialog(stay = { cancelAsk = false }, leave = close)
    }
    SettingsPage {
        BackButton(stringResource(if (fromToday) R.string.back else R.string.more), back, enabled = !busy)
        Title(stringResource(if (flowers) R.string.prop_tl_kind_flowering else R.string.week_flowering_week_title))
        Announced { if (readError) Text(stringResource(R.string.problems_app_read_failed)) }
        if (readError) {
            OutlineButton(stringResource(R.string.ci_try_again), retry)
        }
        if (read == null) { if (!readError) Loading(); return@SettingsPage }
        if (flowers) { read.flowers?.let { FlowerRows(it, read.today, lang, read.dateStyle, names, plant) }; return@SettingsPage }
        val week = read.week ?: return@SettingsPage
        if (editor && week.offersGoingAway) OutlineButton(stringResource(R.string.week_flowering_going_away), away, enabled = !busy)
        val count = read.receipt.count
        Announced {
            if (writeError && form == null) Failure(R.string.ci_card_undo_failed)
            else if (count > 0) Text(pluralStringResource(R.plurals.week_flowering_week_logged, count, count))
        }
        if (count > 0) {
            OutlineButton(stringResource(R.string.ci_card_undo), undo, enabled = !busy)
        }
        if (week.days.isEmpty()) {
            Muted(stringResource(R.string.week_flowering_week_empty))
            OutlineButton(stringResource(R.string.ci_title), intervals)
            return@SettingsPage
        }
        Muted(stringResource(R.string.week_flowering_week_estimates))
        week.days.forEach { day ->
            val today = read.today
            val label = when (day.day) {
                today -> stringResource(R.string.plant_page_today)
                today.plus(1, DateTimeUnit.DAY) -> stringResource(R.string.week_flowering_week_tomorrow)
                else -> longDay(day.day)
            }
            Panel {
                Heading(label)
                if (day.away) { Muted(stringResource(R.string.week_flowering_week_away)); return@Panel }
                if (day.count == 0) { Muted(stringResource(R.string.week_flowering_week_nothing)); return@Panel }
                OutlineButton(stringResource(R.string.week_flowering_week_mark_day), {
                    clear()
                    val initial = WeekPageRules.initialTicks(day, today).mapTo(linkedSetOf()) { it.plantId + "|" + it.intervalId.orEmpty() }
                    draft = WeekDraft(day.day.toString(), UUID.randomUUID().toString(), choices(day), initial, initial)
                }, enabled = !busy)
                val folded = WeekPageRules.folded(day, today)
                val expanded = expandedDay == day.day.toString()
                if (folded) {
                    val state = stringResource(if (expanded) R.string.week_screen_expanded else R.string.week_screen_collapsed)
                    OutlineButton(
                        onClick = { expandedDay = if (expanded) null else day.day.toString() },
                        modifier = Modifier.semantics { stateDescription = state },
                    ) {
                        Text(stringResource(R.string.week_flowering_week_today_count, day.count))
                        Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_chevron_down), null,
                            Modifier.rotate(if (expanded) 180f else 0f))
                    }
                }
                if (!folded || expanded) {
                    if (day.water.isNotEmpty()) Heading(water)
                    day.water.forEach { due ->
                        val row = text.waterRow(due, today)
                        PlantLine(row.name, row.meta, { plant(due.plant.id) }, desc = row.name + ", " + watering.dueLine(due.guess, today)) {
                            thumbnail(week.coverPhotoIds[due.plant.id], row.name)
                        }
                    }
                    day.care.forEach { group ->
                        Heading(group.label)
                        group.items.forEach { item ->
                            val name = names.plant(item.plant).text
                            PlantLine(name, CareIntervalTexts.everyText(res, item.interval.every, item.interval.unit), { plant(item.plant.id) }) {
                                thumbnail(week.coverPhotoIds[item.plant.id], name)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Failure(@androidx.annotation.StringRes id: Int) {
    Text(stringResource(id), color = MaterialTheme.colorScheme.error)
}

@Composable
private fun Heading(label: String) { Text(label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge) }

@Composable
private fun PlantLine(name: String, meta: String, click: () -> Unit, desc: String? = null,
    thumb: @Composable () -> Unit = {}) {
    TextButton(onClick = click, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        // The button's own round ends would cut the first letter, since the text starts at the edge
        shape = RectangleShape, contentPadding = PaddingValues(vertical = 8.dp)) {
        val spoken = if (desc == null) Modifier else Modifier.clearAndSetSemantics { contentDescription = desc }
        Row(spoken.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            thumb()
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun FlowerRows(rows: FloweringCalendarRows, today: LocalDate, lang: String, style: DateStyle, names: SubjectNames, open: (String) -> Unit) {
    val locale = CareIntervalTexts.locale(lang)
    val res = LocalResources.current
    fun month(n: Int) = CareIntervalTexts.monthName(n, locale)
    fun date(d: LooseDate): String {
        if (d.text.trim().length == 4) return d.text.trim()
        val (kind, key) = when {
            d.text.trim().length == 7 -> WeekDateKind.MonthYear to R.string.week_screen_month_year
            d.start.year == today.year -> WeekDateKind.ShortDay to R.string.week_screen_short_day
            else -> WeekDateKind.DayYear to R.string.week_screen_day_year
        }
        return weekDate(d.start, kind, style, res.getString(key), lang)
    }
    @Composable fun historic(row: FloweringMonthRow) {
        val years = row.years
        val whenText = if (years.size < 2) stringResource(R.string.week_flowering_in_years_one, years.joinToString())
            else stringResource(R.string.week_flowering_in_years_many, years.dropLast(1).joinToString(", "), years.last().toString())
        PlantLine(names.plant(row.plant).text, whenText, { open(row.plant.id) })
    }
    if (rows.showsEmpty) {
        Heading(stringResource(R.string.week_flowering_flowering_empty_title))
        Muted(stringResource(R.string.week_flowering_flowering_empty_body))
        var fail by rememberSaveable { mutableStateOf(false) }
        val uri = LocalUriHandler.current
        val url = "https://stikling.app/help#flowering"
        OutlineButton(stringResource(R.string.week_flowering_flowering_help_link), { fail = runCatching { uri.openUri(url) }.isFailure })
        Announced { if (fail) Text(stringResource(R.string.more_no_browser, url)) }
        return
    }
    if (rows.showsCurrent) {
        Heading(stringResource(R.string.week_flowering_flowering_in_flower_now))
        Panel {
            for ((items, label) in listOf(rows.inFlower to R.string.week_flowering_flowering_since, rows.buds to R.string.week_flowering_since_in_bud))
                items.forEach { PlantLine(names.plant(it.plant).text, stringResource(label, date(it.since)), { open(it.plant.id) }) }
        }
    }
    if (rows.usually.isNotEmpty()) {
        Heading(stringResource(R.string.week_flowering_flowering_usually_in, month(rows.nextMonth)))
        Panel { rows.usually.forEach { historic(it) } }
    }
    if (rows.showsYear) {
        Heading(stringResource(R.string.week_flowering_flowering_through_year))
        rows.months.forEach { m ->
            val isCurrent = m.month == today.month.ordinal + 1
            Panel {
                Text(month(m.month), Modifier.fillMaxWidth().semantics { heading(); selected = isCurrent },
                    style = if (isCurrent) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                    color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                if (m.plants.isEmpty()) Muted(stringResource(R.string.week_flowering_flowering_nothing_yet))
                m.plants.forEach { historic(it) }
            }
        }
    }
}
