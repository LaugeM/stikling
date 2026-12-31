package app.stikling.watering

import app.stikling.core.tour.TourStop
import app.stikling.tour.tourMark
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.*
import app.stikling.R
import app.stikling.core.care.WateringForm
import app.stikling.core.model.Feed
import app.stikling.core.settings.WaterCheck
import app.stikling.core.storage.RawRecord
import app.stikling.core.today.PassGroup
import app.stikling.core.watering.WaterBook
import app.stikling.core.watering.WaterCard
import app.stikling.core.watering.WaterStage
import app.stikling.core.watering.WaterTap
import app.stikling.core.watering.WaterVisit
import app.stikling.problems.*
import app.stikling.round.RoundRequest
import app.stikling.settings.LocalUnits
import app.stikling.today.SubjectNames

private data class Line(val key: String, val heading: String? = null, val label: Int = 0, val card: WaterCard? = null)

private fun lines(groups: List<PassGroup>, showRooms: Boolean) = buildList {
    for (group in groups) {
        val id = group.roomId
        if (showRooms) add(Line("room:$id", heading = group.name))
        for (row in group.rows.filter { it.form == WateringForm.TopWatered }) add(Line("plant:${row.plant.id}", card = WaterCard(row = row)))
        val others = group.rows.filter { it.form != WateringForm.TopWatered }
        if (others.isNotEmpty()) add(Line("top:$id", label = R.string.wp_water_top_up))
        for (row in others) add(Line("plant:${row.plant.id}", card = WaterCard(row = row)))
        if (group.cuttings.isNotEmpty()) add(Line("cut:$id", label = R.string.wp_water_cuttings))
        for (cut in group.cuttings) add(Line("propagation:${cut.propagation.id}", card = WaterCard(cutting = cut)))
        if (group.rows.isEmpty() && group.cuttings.isEmpty()) add(Line("empty:$id", label = R.string.wp_water_no_plants))
    }
}

@Composable
internal fun WaterScreen(
    book: WaterBook, visit: WaterVisit, editor: Boolean, names: SubjectNames, mayEdit: (RawRecord?) -> Boolean,
    busy: Boolean, issue: Int, notice: String, focus: String?, onFocus: () -> Unit,
    change: (WaterVisit) -> Unit, method: (WaterCheck) -> Unit, tap: (WaterCard, WaterTap) -> Unit,
    backLabel: String, back: () -> Unit, open: (String) -> Unit, one: ((RoundRequest) -> Unit)?,
) {
    val groups = remember(book, visit.rooms, visit.due) { book.groups(visit) }
    val lines = remember(groups, book.rooms.size) { lines(groups, book.rooms.size > 1 || groups.size > 1) }
    val cards = remember(lines) { lines.mapNotNull { it.card } }
    val check = visit.localCheck?.let { code -> WaterCheck.entries.find { it.name == code } } ?: book.check
    val enabled = !busy
    val scroll = key(visit.stage) { rememberLazyGridState() }
    // With very large text or a low landscape window the footer scrolls with the content.
    val pinned = visit.stage == WaterStage.List && !largeText() && !lowScreen() && book.rooms.isNotEmpty()
    val manager = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    val followFocus = manager?.isTouchExplorationEnabled == true || LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val stageMoved = movedOn(visit.stage) && followFocus
    var focused by remember(visit.stage) { mutableStateOf<String?>(null) }
    LaunchedEffect(focus, visit.stage) {
        if (focus != null && visit.stage == WaterStage.List) {
            // Moving focus should not scroll a different Watered button under a finger after a tap.
            if (!followFocus) { onFocus(); return@LaunchedEffect }
            val at = lines.indexOfFirst { it.key == focus.removePrefix("next:") }
            val index = if (focus.startsWith("next:")) (at + 1 until lines.size).firstOrNull {
                lines[it].card?.let { c -> c.done == null } == true
            } else at.takeIf { it >= 0 }
            focused = index?.let { lines[it].key } ?: "finish"
            if (index != null || !pinned) scroll.scrollToItem(1 + (index ?: lines.size))
            onFocus()
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = if (visit.stage != WaterStage.List || maxWidth < 960.dp) 1 else
            (maxWidth / (if (check == WaterCheck.Meter) 640.dp else 360.dp)).toInt().coerceIn(1, if (check == WaterCheck.Meter) 2 else 3)
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Announced { if (issue != 0) ErrorLine(stringResource(issue)) else if (notice.isNotEmpty()) Muted(notice) }
            val width = if (visit.stage == WaterStage.List) Modifier.fillMaxWidth() else Modifier.widthIn(max = 768.dp).fillMaxWidth()
            LazyVerticalGrid(GridCells.Fixed(columns), width.weight(1f).testTag("water-list"), state = scroll,
                contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item("intro", span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.tourMark(TourStop.Watering).widthIn(max = 768.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        BackButton(backLabel, back, enabled)
                        Title(stringResource(if (visit.stage == WaterStage.Start) R.string.wp_round_start else R.string.wp_water_title))
                        if (book.data.unreadable > 0) Muted(pluralStringResource(R.plurals.today_unreadable, book.data.unreadable, book.data.unreadable))
                        when {
                            book.rooms.isEmpty() -> {
                                Muted(stringResource(R.string.wp_water_empty))
                                val plants = LocalWaterPlants.current
                                PrimaryButton(stringResource(R.string.wp_go_plants), enabled, { back(); plants?.invoke() })
                            }
                            visit.stage == WaterStage.Rooms -> {
                                Muted(stringResource(R.string.wp_water_lead))
                                PrimaryButton(stringResource(R.string.wp_water_all_rooms), enabled, {
                                    change(visit.copy(rooms = book.rooms.map { it.id }, due = null, stage = WaterStage.List))
                                })
                                Heading(stringResource(R.string.wp_water_pick_rooms))
                            }
                            visit.stage == WaterStage.List -> PassControls(book, visit, check, cards, editor, enabled, change, method)
                            visit.stage == WaterStage.Summary -> Heading(stringResource(R.string.wp_water_done_heading), Modifier.takesFocus(stageMoved))
                            else -> Unit
                        }
                    }
                }
                if (book.rooms.isEmpty()) return@LazyVerticalGrid
                when (visit.stage) {
                    WaterStage.Start -> item("choose") { StartPass(book, visit, enabled, one, change) }
                    WaterStage.Rooms -> {
                        items(book.rooms, key = { "room:" + it.id }) { room ->
                            val index = visit.rooms.indexOf(room.id)
                            val text = if (index < 0) room.name else stringResource(R.string.wp_room_position,
                                stringResource(R.string.wp_water_number, index + 1), room.name)
                            CheckRow(text, index >= 0, {
                                change(visit.copy(rooms = if (index < 0) visit.rooms + room.id else visit.rooms - room.id))
                            })
                        }
                        item("start") { PrimaryButton(stringResource(R.string.wp_water_start), enabled && visit.rooms.isNotEmpty(),
                            { change(visit.copy(stage = WaterStage.List, due = null)) }) }
                    }
                    WaterStage.Summary -> {
                        val watered = cards.filter { it.done != null }
                        if (watered.isEmpty()) item { Body(stringResource(R.string.wp_water_nothing_watered)) }
                        items(watered, key = { it.key }) { card ->
                            Body(stringResource(R.string.wp_water_done_line, card.name(names), doneText(card, book).lowercase()))
                        }
                        item("leave") {
                            Buttons {
                                PrimaryButton(backLabel, enabled, back)
                                SecondaryButton(stringResource(R.string.wp_water_keep_going), enabled, { change(visit.copy(stage = WaterStage.List)) })
                            }
                        }
                    }
                    WaterStage.List -> {
                        items(lines, key = { it.key }, span = { GridItemSpan(if (it.card == null) maxLineSpan else 1) }) { line ->
                            when {
                                line.card != null -> WaterPanel(book, visit, line.card, names, mayEdit, check, editor, enabled,
                                    focused == line.key, change, tap, open)
                                line.heading != null -> Heading(line.heading)
                                else -> Heading(stringResource(line.label))
                            }
                        }
                        if (!pinned) item("finish", span = { GridItemSpan(maxLineSpan) }) {
                            FinishPass(cards, visit, check, editor, enabled, focused == "finish", change)
                        }
                    }
                }
            }
            if (pinned) FinishPass(cards, visit, check, editor, enabled, focused == "finish", change)
        }
    }
}

@Composable
private fun FinishPass(cards: List<WaterCard>, visit: WaterVisit, check: WaterCheck, editor: Boolean, enabled: Boolean,
    focus: Boolean, change: (WaterVisit) -> Unit) {
    val all = cards.count { it.top }
    val checked = cards.count { it.top && (it.done != null || it.answer(visit, check, editor) != null) }
    val watered = cards.count { it.done != null }
    Column(Modifier.padding(8.dp).takesFocus(focus), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Body(when {
            all == 0 -> stringResource(R.string.wp_water_nothing_to_check, watered)
            checked == all -> stringResource(R.string.wp_water_all_checked, watered)
            else -> stringResource(R.string.wp_water_checked, checked, all, watered)
        })
        PrimaryButton(stringResource(R.string.wp_done), enabled, { change(visit.copy(stage = WaterStage.Summary)) })
    }
}

@Composable
private fun StartPass(book: WaterBook, v: WaterVisit, enabled: Boolean, one: ((RoundRequest) -> Unit)?, change: (WaterVisit) -> Unit) {
    val room = book.rooms.find { it.id == v.room } ?: book.rooms.first()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Heading(stringResource(R.string.wp_round_which))
        Chips(listOf("due" to stringResource(R.string.wp_round_due_now, book.due.size),
            "room" to stringResource(R.string.wp_round_a_room)) + if (v.one) emptyList() else listOf("all" to stringResource(R.string.wp_round_all)),
            { it == v.which }, { change(v.copy(which = it)) }, enabled)
        if (v.which == "room") Chips(book.rooms.map { it.id to it.name }, { room.id == it }, { change(v.copy(room = it)) }, enabled)
        if (one != null) {
            Heading(stringResource(R.string.wp_round_how))
            Chips(listOf(false to stringResource(R.string.wp_round_as_list), true to stringResource(R.string.wp_round_one_at_a_time)),
                { v.one == it }, { change(v.copy(one = it, which = if (it && v.which == "all") "due" else v.which)) }, enabled)
        }
        PrimaryButton(stringResource(R.string.wp_water_start), enabled, {
            if (v.one && one != null && (v.which != "room" || book.data.places.find(room.id) != null))
                one(if (v.which == "room") RoundRequest.Room(room.id) else RoundRequest.Due)
            else change(v.copy(stage = WaterStage.List, due = book.due.takeIf { v.which == "due" },
                rooms = if (v.which == "all") book.rooms.map { it.id } else listOf(room.id)))
        })
    }
}

@Composable
private fun PassControls(book: WaterBook, v: WaterVisit, check: WaterCheck, cards: List<WaterCard>, editor: Boolean,
    enabled: Boolean, change: (WaterVisit) -> Unit, method: (WaterCheck) -> Unit) {
    if (book.rooms.size > 1 || v.due != null) QuietButton(stringResource(R.string.wp_water_change_rooms), enabled,
        { change(v.copy(stage = if (book.rooms.size == 1) WaterStage.List else WaterStage.Rooms, due = null,
            rooms = if (book.rooms.size == 1) listOf(book.rooms.single().id) else v.rooms)) })
    Label(stringResource(R.string.wp_water_how_you_check))
    Chips(listOf(WaterCheck.Meter to stringResource(R.string.wp_water_meter), WaterCheck.Soil to stringResource(R.string.wp_water_feel_soil)),
        { check == it }, { if (it != check) method(it) }, enabled)
    Muted(stringResource(if (check == WaterCheck.Meter) R.string.wp_water_lead_meter else if (LocalUnits.current.inches)
        R.string.wp_water_lead_soil_inches else R.string.wp_water_lead_soil))
    if (!editor && check == WaterCheck.Soil) Muted(stringResource(R.string.wp_helper_touch))
    if (book.options.isNotEmpty()) {
        val round = book.options.firstOrNull { it.id == v.choices.roundFeed }
        FeedPicker(stringResource(R.string.wp_water_round_feed), book.options, round, true, v.picker == "round", enabled,
            { change(v.copy(picker = if (v.picker == "round") null else "round")) },
            { change(v.copy(picker = null, choices = v.choices.copy(roundFeed = it))) })
        val left = cards.mapNotNull { it.row }.filter { it.doneTodayId == null }
        val own = left.count { it.defaultFeed != null }
        val rest = left.size - own
        Muted(when {
            own == 0 -> stringResource(R.string.wp_water_round_feed_help)
            rest == 0 -> stringResource(R.string.wp_water_round_feed_all_own)
            else -> stringResource(if (own == 1) R.string.wp_water_round_feed_own_one else R.string.wp_water_round_feed_own_other, own) +
                " " + stringResource(if (rest == 1) R.string.wp_water_round_feed_rest_one else R.string.wp_water_round_feed_rest_other, rest)
        })
    }
}

@Composable
internal fun FeedPicker(label: String, options: List<Feed>, feed: Feed?, round: Boolean, expanded: Boolean, enabled: Boolean,
    toggle: () -> Unit, pick: (String?) -> Unit) {
    val none = stringResource(if (round) R.string.wp_water_round_no_feed else R.string.wp_water_no_feed)
    SecondaryButton(stringResource(R.string.wp_feed_selection, label, feed?.name ?: none), enabled, toggle)
    if (expanded) Chips(listOf(null to none) + options.map { it.id to it.name.orEmpty() }, { it == feed?.id }, pick, enabled)
}

internal fun WaterCard.name(names: SubjectNames) =
    row?.let { names.plant(it.plant).text } ?: names.propagation(checkNotNull(cutting).propagation).text

internal fun doneLabel(card: WaterCard) = when (card.row?.form) {
    WateringForm.Reservoir -> R.string.wp_watering_done_refilled
    WateringForm.InWater -> R.string.wp_watering_done_topped_up
    else -> R.string.wp_watering_done_watered
}

@Composable
internal fun doneText(card: WaterCard, book: WaterBook): String {
    val label = stringResource(doneLabel(card))
    return book.doneFeed(card)?.let { stringResource(R.string.wp_water_done_with_feed, label, it) } ?: label
}
