package app.stikling.today

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.today.BoardAction
import app.stikling.core.today.SkipKind
import app.stikling.edits.sheetOwner
import app.stikling.takesFocus

@Composable
internal fun TodayButtonFrame(state: TodayUi, modifier: Modifier, content: @Composable (TodayUi) -> Unit) {
    CompositionLocalProvider(LocalButtonBoard provides (state as? TodayUi.Ready)?.buttons) {
        BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
            val noticeHeight = maxHeight * 0.4f
            Column(Modifier.fillMaxSize(), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = 600.dp).heightIn(max = noticeHeight).verticalScroll(rememberScrollState())) { TodayButtonMessage() }
                Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.TopCenter) { content(showWaterReplies(state)) }
            }
        }
    }
}

@Composable
private fun TodayButtonMessage() {
    val actions = LocalTodayButtons.current ?: return
    val board = LocalButtonBoard.current ?: return
    actions.photoResult?.let { result ->
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            app.stikling.photos.PhotoResultLines(result, actions.photoName, null, waitingHere = false)
            TextButton(actions::hidePhoto) { Text(stringResource(R.string.act_close)) }
        }
    }
    val message = actions.notice?.takeIf { it.day == board.targets.day } ?: return
    if (message.moveFocus) LaunchedEffect(message) {
        kotlinx.coroutines.delay(1800)
        actions.focused(message)
    }
    Column(Modifier.fillMaxWidth().padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
        Text(message.text, color = if (message.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.takesFocus(message.moveFocus && message.focus == null))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(actions::dismiss) { Text(stringResource(R.string.act_close)) }
        }
    }
}

/** Put-offs are editor changes, not helper care logs. Each expiry belongs to this one occurrence. */
@Composable
internal fun ReminderButton(section: String, row: RowUi, next: String? = null, place: WaterPlace? = null) {
    val actions = LocalTodayButtons.current ?: return
    if (!actions.owner.canEdit) return
    val targets = LocalButtonBoard.current?.targets ?: return
    val item = "${section.removeSuffix(":coming")}:${row.key}"
    val target = targets.later[item] ?: return
    // Inputs to rememberSaveable alone are not checked when restoring a saved value.
    // A previous collection or a new bloom on the same plant must not inherit the open choices.
    var choose by key(actions.owner.sheetOwner, item, target.key, targets.day.toString()) {
        rememberSaveable { mutableStateOf(false) }
    }
    val label = stringResource(R.string.td_button_today_row_put_off)
    val spoken = "${row.name}: $label"
    TextButton(onClick = { choose = !choose }, enabled = !actions.busy,
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = spoken }
            .takesFocus(actions.notice?.takeIf { it.moveFocus }?.focus == "$section:${row.key}")) { Text(label) }
    if (!choose) return
    fun pick(days: Int?) {
        choose = false
        actions.perform(targets.day, BoardAction.Delay(item, target, days), row.name, next, place)
    }
    Text(stringResource(R.string.td_button_today_row_put_off_until), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (days in app.stikling.core.today.TodayButtonTargets.days) {
            val text = when (days) {
                1 -> stringResource(R.string.td_button_today_row_tomorrow)
                7 -> stringResource(R.string.td_button_today_row_week)
                else -> stringResource(R.string.td_button_today_row_days, days)
            }
            OutlineButton(text, { pick(days) }, Modifier.heightIn(min = 48.dp), enabled = !actions.busy)
        }
        target.skip?.let {
            val text = when (it.kind) {
                SkipKind.Today -> R.string.td_button_today_skip_today
                SkipKind.Month -> R.string.td_button_today_skip_month
                SkipKind.Season -> R.string.td_button_skip_season
                SkipKind.Flowering -> R.string.td_button_skip_flowering
                SkipKind.Year -> R.string.td_button_today_not_this_year
                SkipKind.Winter -> R.string.today_not_this_winter
            }
            TextButton({ pick(null) }, enabled = !actions.busy) { Text(stringResource(text)) }
        }
    }
}

@Composable
internal fun BoardRowButtons(section: String, row: RowUi, next: String?, index: Int) {
    val actions = LocalTodayButtons.current ?: return
    val targets = LocalButtonBoard.current?.targets ?: return
    val pot = targets.pots[row.key]
    val undo = row.waterUndo
    val water = section == "water" || section == "water:coming"
    when {
        water && undo != null && actions.owner.canEdit ->
            NamedButton(R.string.td_button_undo, row.name, !actions.busy, actions.notice?.takeIf { it.moveFocus }?.focus == "$section:${row.key}") {
                actions.perform(targets.day, undo, row.name, "$section:${row.key}")
            }
        section == "outerPot" && pot != null && actions.owner.canEdit ->
            NamedButton(R.string.td_button_today_emptied, row.name, !actions.busy, actions.notice?.takeIf { it.moveFocus }?.focus == "$section:${row.key}") {
                actions.perform(targets.day, BoardAction.Empty(mapOf(row.key to pot)), row.name, next)
            }
        section == "bringIn" && actions.owner.canEdit -> MovedInButton(row)
        section == "changeWater" && row.key in targets.changeWater && actions.owner.canLog ->
            NamedButton(R.string.td_button_today_water_changed, row.name, !actions.busy, actions.notice?.takeIf { it.moveFocus }?.focus == "$section:${row.key}") {
                actions.perform(targets.day, BoardAction.Changed(row.key, targets.changeWater[row.key]), row.name, next)
            }
        else -> ReminderButton(section, row, next, if (water) WaterPlace(section == "water:coming", index) else null)
    }
}

@Composable
private fun NamedButton(label: Int, name: String, enabled: Boolean, focus: Boolean, click: () -> Unit) {
    val text = stringResource(label)
    OutlineButton(text, click, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "$name: $text" }.takesFocus(focus), enabled = enabled)
}

@Composable
internal fun EmptyAllButton() {
    val actions = LocalTodayButtons.current ?: return
    val targets = LocalButtonBoard.current?.targets ?: return
    if (!actions.owner.canEdit || targets.pots.size < 2) return
    val name = pluralStringResource(R.plurals.today_plants, targets.pots.size, targets.pots.size)
    OutlineButton(stringResource(R.string.td_button_today_all_emptied), {
        actions.perform(targets.day, BoardAction.Empty(targets.pots), name)
    }, Modifier.heightIn(min = 48.dp), enabled = !actions.busy)
}

internal fun LazyListScope.photoButtons(photos: List<PhotoButtonRow>, expanded: MutableMap<String, Boolean>) {
    if (photos.isEmpty()) return
    val show = expanded["photoRound:list"] == true
    item(key = "photoRound:start") {
        TextButton({ expanded["photoRound:list"] = !show }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(if (show) R.string.act_close else R.string.td_button_water_start))
        }
    }
    if (show) itemsIndexed(photos, key = { _, p -> "photoRound:${p.type}:${p.row.key}" }) { _, photo ->
        RowCard(photo.row, null)
        val actions = LocalTodayButtons.current
        if (actions?.owner?.canLog == true) {
            val name = stringResource(R.string.td_button_photo_row_take_photo_of, photo.row.name)
            TextButton({ actions.camera(photo.type, photo.row.key, photo.row.name) }, enabled = !actions.cameraBusy, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(painterResource(R.drawable.ic_camera), null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(name)
            }
            val aim = actions.sameAngle
            if (photo.hasEarlierPhoto && aim != null) {
                val label = stringResource(R.string.today_same_angle_of, photo.row.name)
                TextButton({ aim(photo) }, enabled = !actions.cameraBusy,
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = label }) {
                    Text(stringResource(R.string.round_camera_same_angle))
                }
            }
        }
    }
}
