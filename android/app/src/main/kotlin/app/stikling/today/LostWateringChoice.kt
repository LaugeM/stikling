package app.stikling.today

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.today.BoardAction
import app.stikling.core.today.LostMode
import app.stikling.core.today.WateringBase
import app.stikling.edits.SheetCopy
import app.stikling.edits.sheetOwner
import app.stikling.plants.DayField
import app.stikling.plants.DiaryText
import app.stikling.rooms.PickChip
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.serialization.json.Json
import java.util.UUID

internal val expandedTodaySaver = listSaver<SnapshotStateMap<String, Boolean>, String>(
    save = { map -> map.filterValues { it }.keys.toList() },
    restore = { keys -> mutableStateMapOf<String, Boolean>().apply { keys.forEach { put(it, true) } } },
)

@Composable
internal fun LostWateringChoice() {
    val board = LocalButtonBoard.current ?: return
    val lost = board.lost ?: return
    val actions = LocalTodayButtons.current ?: return
    if (!actions.owner.canEdit) return
    key(actions.owner.sheetOwner, board.targets.day.toString()) { LostForm(lost, board.targets.day, actions) }
}

/**
 * Only the draft and a compact copy of the chosen plants are saved, never an entire collection in a Bundle.
 * On Today it starts folded behind the away button; a place's page opens it for [fixed] alone, already chosen
 * and without the scope chips, with [close] returning to that page instead of folding it away.
 */
@Composable
internal fun LostForm(
    lost: LostScopeUi, today: LocalDate, actions: TodayButtonActions,
    fixed: String? = null, close: (() -> Unit)? = null,
) {
    val owner = actions.owner
    val scopeKey = owner.sheetOwner
    val dayKey = today.toString()
    val cache = LocalContext.current.cacheDir
    val token = rememberSaveable(scopeKey, dayKey) { UUID.randomUUID().toString() }
    val copy = remember(scopeKey, token) { SheetCopy(SheetCopy.folder(cache, owner.person), token) }
    var open by rememberSaveable(scopeKey, dayKey) { mutableStateOf(fixed != null) }
    var all by rememberSaveable(scopeKey, dayKey) { mutableStateOf(fixed == null) }
    var place by rememberSaveable(scopeKey, dayKey) { mutableStateOf<String?>(fixed) }
    var mode by rememberSaveable(scopeKey, dayKey) { mutableStateOf(LostMode.SinceLastWatering) }
    var from by rememberSaveable(scopeKey, dayKey) { mutableStateOf(today.minus(30, DateTimeUnit.DAY).toString()) }
    var review by rememberSaveable(scopeKey, dayKey) { mutableStateOf(false) }
    var result by rememberSaveable(scopeKey, dayKey) { mutableStateOf<String?>(null) }
    // A reloaded board must not replace the record versions the choice was based on.
    var original by rememberSaveable(scopeKey, dayKey, stateSaver = listSaver<List<WateringBase>, String>(
        save = { list -> copy.saveText("before", Json.encodeToString(list))?.let(::listOf).orEmpty() },
        restore = { saved -> saved.firstOrNull()?.let { copy.readText("before", it) }?.let {
            runCatching { Json.decodeFromString<List<WateringBase>>(it) }.getOrNull()
        }.orEmpty() },
    )) { mutableStateOf(if (fixed == null) emptyList() else lost.chosen(fixed)) }

    fun select(every: Boolean, id: String?) {
        all = every
        place = id
        original = if (every || id != null) lost.chosen(if (every) null else id) else emptyList()
        review = false
    }
    result?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }); return }
    if (!open) {
        if (fixed == null) OutlineButton(stringResource(R.string.td_button_lost_track_away), {
            mode = LostMode.SinceLastWatering
            from = today.minus(30, DateTimeUnit.DAY).toString()
            select(true, null)
            open = true
        }, Modifier.heightIn(min = 48.dp), enabled = !actions.busy)
        return
    }

    val disabled = actions.busy
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (fixed == null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PickChip(stringResource(R.string.td_button_lost_track_all_plants), all, { select(true, null) }, !disabled)
                PickChip(stringResource(R.string.td_button_lost_track_one_room), !all, { select(false, null) }, !disabled)
            }
            if (!all) {
                val parent = lost.rooms.firstOrNull { it.id == place }?.let { it.room ?: it.id }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (room in lost.rooms.filter { it.room == null }) PickChip(room.name, place == room.id,
                        { select(false, room.id) }, !disabled)
                }
                if (parent != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (spot in lost.rooms.filter { it.room == parent }) PickChip(spot.name, place == spot.id,
                        { select(false, spot.id) }, !disabled)
                }
            }
        }
        Text(stringResource(R.string.td_button_lost_track_since_when), style = MaterialTheme.typography.titleMedium)
        for ((value, label) in listOf(
            LostMode.SinceLastWatering to R.string.td_button_lost_track_since_last_watering,
            LostMode.FromDay to R.string.td_button_lost_track_from_day,
            LostMode.StartOver to R.string.td_button_lost_track_start_over,
        )) {
            PickChip(stringResource(label), mode == value, { mode = value }, !disabled)
            if (value == LostMode.FromDay && mode == value) {
                val picked = LocalDate.parse(from)
                val res = LocalResources.current
                val words = remember(res) { DiaryText(res, res.getString(R.string.today_language)) }
                if (disabled) Text(words.date(picked, today))
                else DayField(stringResource(label), words.date(picked, today), picked, today, today.minus(1, DateTimeUnit.DAY)) {
                    from = it.toString()
                }
            }
        }
        Text(stringResource(if (mode == LostMode.StartOver) R.string.td_button_lost_track_confirm else R.string.td_button_lost_track_gaps_left_out))
        if (review || original.isEmpty() && (all || place != null) && lost.chosen(place).isNotEmpty()) {
            Text(stringResource(R.string.td_button_lost_changed), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            OutlineButton(stringResource(R.string.td_button_review), { select(all, place) }, enabled = !disabled)
        } else if (original.isEmpty() && (all || place != null)) Text(stringResource(R.string.td_button_lost_track_none))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlineButton(stringResource(R.string.plant_page_save), {
                actions.perform(today, BoardAction.Reset(if (all) null else place, mode,
                    from.takeIf { mode == LostMode.FromDay }?.let(LocalDate::parse), original), "") { ok ->
                    if (ok) { result = actions.notice?.text; open = false; original = emptyList() } else review = true
                }
            }, Modifier.heightIn(min = 48.dp), enabled = !disabled && !review && original.isNotEmpty())
            TextButton({
                if (close != null) close() else { open = false; original = emptyList() }
            }, enabled = !disabled) { Text(stringResource(R.string.plant_page_cancel)) }
        }
    }
}
