package app.stikling.careintervals

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.stikling.Announced
import app.stikling.R
import app.stikling.today.CareGroupUi
import app.stikling.today.CareItemUi
import app.stikling.today.RowUi
import app.stikling.takesFocus
import kotlinx.coroutines.delay

private val CardRadius = 12.dp
private val RowGap = 10.dp

/** Renders an error banner for the Care section on Today when logging or undoing fails. */
internal fun LazyListScope.careErrorBanner(error: TodayCareError?) {
    if (error == null) return
    item(key = "care:error") {
        val colors = MaterialTheme.colorScheme
        val text = stringResource(
            if (error == TodayCareError.LogFailed) R.string.ci_card_log_failed else R.string.ci_card_undo_failed,
        )
        Text(
            text,
            Modifier.fillMaxWidth()
                .padding(bottom = RowGap)
                .clip(RoundedCornerShape(CardRadius))
                .background(colors.errorContainer)
                .border(1.dp, colors.error, RoundedCornerShape(CardRadius))
                .semantics { liveRegion = LiveRegionMode.Polite }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onErrorContainer,
        )
    }
}

/**
 * Reads out a tick or an Undo, and lets focus move only once for it. It stays outside the list, so it
 * is there before there is anything to say and wherever the list is scrolled to.
 */
@Composable
internal fun CareAnnouncer(careActions: TodayCareActions) {
    val move = careActions.careState.move
    if (move?.focus == true) LaunchedEffect(move.id) {
        // Longer than takesFocus waits
        delay(1000)
        careActions.careFocused(move.id)
    }
    Announced {
        if (move != null) {
            val items = move.action.items
            val who = items.singleOrNull()?.plantName
                ?: CareIntervalTexts.plantsCount(LocalResources.current, items.size)
            val said = stringResource(
                if (move.undone) R.string.ci_card_undone_announce else R.string.ci_card_done_announce,
                move.action.groupSnapshot.label,
                who,
            )
            Box(Modifier.size(1.dp).semantics { contentDescription = said })
        }
    }
}

/**
 * Renders one care interval group card on Today (CareIntervalCard.razor), keeping each row as its
 * own LazyColumn item so long lists stay virtualized and scroll-to-node always lands on the row.
 */
@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.careIntervalCard(
    prefix: String,
    group: CareGroupUi,
    expanded: Boolean,
    onExpand: () -> Unit,
    careActions: TodayCareActions?,
) {
    val key = "$prefix:${group.key}"
    val careState = careActions?.careState ?: TodayCareState()
    val canLog = careActions?.canLog == true
    val busy = careState.busy
    val move = careState.move?.takeIf { it.action.coming == group.coming && it.action.groupKey == group.key }

    fun actionOf(item: CareItemUi): DoneCareAction? = careState.done[item.intervalId to item.plantId]

    val remaining = group.items.filter { actionOf(it) == null }
    val allDone = if (group.items.isNotEmpty() && group.items.all { actionOf(it) != null }) {
        group.items.mapNotNull(::actionOf).firstOrNull { it.all }
    } else null

    // As on the web: after a tick the next row still to do, after an Undo the first row taken back, and
    // otherwise the card itself
    val rowsShown = if (expanded) group.items else group.items.take(5)
    val focusRow = move?.let { moved ->
        val first = moved.action.items.first()
        fun same(item: CareItemUi) = item.intervalId == first.intervalId && item.plantId == first.plantId
        when {
            moved.undone -> rowsShown.firstOrNull(::same)
            moved.action.all -> null
            else -> rowsShown.dropWhile { !same(it) }.drop(1).firstOrNull { actionOf(it) == null }
        }
    }
    val cardTarget = if (move != null && focusRow == null) Modifier.takesFocus(move.focus) else Modifier

    if (allDone != null) {
        item(key = "$key:all-done") {
            val resources = LocalResources.current
            val colors = MaterialTheme.colorScheme
            val bg = if (group.coming) Color.Transparent else colors.surface
            val shape = RoundedCornerShape(CardRadius)
            FlowRow(
                Modifier.fillMaxWidth()
                    .padding(bottom = RowGap)
                    .clip(shape)
                    .background(bg)
                    .border(1.dp, colors.outlineVariant, shape)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                CareTile(group)
                Column(Modifier.weight(1f, fill = true).widthIn(min = textsWidth()).then(cardTarget).semantics(mergeDescendants = true) {}) {
                    Text(
                        group.label,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (group.coming) colors.onSurfaceVariant else colors.onSurface,
                    )
                    Text(
                        stringResource(
                            R.string.ci_card_done_for,
                            CareIntervalTexts.plantsCount(resources, allDone.items.size),
                        ),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                        color = colors.onSurfaceVariant,
                    )
                }
                OutlinedButton(
                    onClick = { careActions?.undoCare(allDone) },
                    enabled = !busy,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
                    border = BorderStroke(1.dp, colors.primary),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.ci_card_undo))
                }
            }
        }
        return
    }

    val shownItems = rowsShown
    val showMore = group.hasMore && !expanded

    // Header of the card
    item(key = "$key:head") {
        val resources = LocalResources.current
        val colors = MaterialTheme.colorScheme
        val bg = if (group.coming) Color.Transparent else colors.surface
        val hasBody = shownItems.isNotEmpty() || showMore
        val shape = if (hasBody) RoundedCornerShape(topStart = CardRadius, topEnd = CardRadius) else RoundedCornerShape(CardRadius)
        Column(
            Modifier.fillMaxWidth()
                .clip(shape)
                .background(bg)
                .cardEdgeBorder(colors.outlineVariant, top = true, bottom = !hasBody)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                CareTile(group)
                Column(Modifier.weight(1f, fill = true).widthIn(min = textsWidth()).then(cardTarget).semantics(mergeDescendants = true) {}) {
                    Text(
                        group.label,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (group.coming) colors.onSurfaceVariant else colors.onSurface,
                    )
                    val countText = CareIntervalTexts.plantsCount(resources, group.items.size)
                    val meta = if (group.every.isNotEmpty()) "$countText · ${group.every}" else countText
                    Text(
                        meta,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                        color = colors.onSurfaceVariant,
                    )
                }
                if (!group.coming && remaining.size >= 2 && canLog) {
                    OutlinedButton(
                        onClick = { careActions.logCare(group, remaining, all = true) },
                        enabled = !busy,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
                        border = BorderStroke(1.dp, colors.primary),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.ci_card_done_for_all))
                    }
                }
            }
        }
    }

    // Plant rows
    shownItems.forEachIndexed { index, item ->
        val isLast = !showMore && index == shownItems.lastIndex
        val doneAction = actionOf(item)
        item(key = "$key:${item.row.key}", contentType = "care-row") {
            val colors = MaterialTheme.colorScheme
            val bg = if (group.coming) Color.Transparent else colors.surface
            val shape = if (isLast) RoundedCornerShape(bottomStart = CardRadius, bottomEnd = CardRadius) else RoundedCornerShape(0.dp)
            Column(
                Modifier.fillMaxWidth()
                    .padding(bottom = if (isLast) RowGap else 0.dp)
                    .clip(shape)
                    .background(bg)
                    .cardEdgeBorder(colors.outlineVariant, top = false, bottom = isLast),
            ) {
                HorizontalDivider(color = colors.outlineVariant)
                if (doneAction != null) {
                    DonePlantRow(
                        groupLabel = group.label,
                        plantName = item.plantName,
                        busy = busy,
                        onUndo = { careActions?.undoCare(doneAction) },
                    )
                } else {
                    DuePlantRow(
                        groupLabel = group.label,
                        row = item.row,
                        canLog = canLog,
                        busy = busy,
                        tickModifier = if (move != null && item == focusRow) Modifier.takesFocus(move.focus) else Modifier,
                        onDone = { careActions?.logCare(group, listOf(item), all = false) },
                    )
                }
            }
        }
    }

    // Show all footer
    if (showMore) {
        item(key = "$key:more") {
            val colors = MaterialTheme.colorScheme
            val bg = if (group.coming) Color.Transparent else colors.surface
            val shape = RoundedCornerShape(bottomStart = CardRadius, bottomEnd = CardRadius)
            Column(
                Modifier.fillMaxWidth()
                    .padding(bottom = RowGap)
                    .clip(shape)
                    .background(bg)
                    .cardEdgeBorder(colors.outlineVariant, top = false, bottom = true),
            ) {
                HorizontalDivider(color = colors.outlineVariant)
                TextButton(
                    onClick = onExpand,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp).heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.today_show_all, group.rows.size))
                }
            }
        }
    }
}

/**
 * The least room a card's texts get beside its button. With less they break word by word, so the
 * button goes to a line of its own instead. It grows with the text size.
 */
@Composable
private fun textsWidth() = (90 * LocalDensity.current.fontScale).dp

@Composable
private fun CareTile(group: CareGroupUi) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(CareIntervalTexts.careIcon(group.kind)),
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = colors.primary,
        )
    }
}

@Composable
private fun DuePlantRow(
    groupLabel: String,
    row: RowUi,
    canLog: Boolean,
    busy: Boolean,
    tickModifier: Modifier,
    onDone: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.weight(1f)
                .clearAndSetSemantics { contentDescription = row.description },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.tertiaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_propagate),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = colors.tertiary,
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    row.name,
                    style = if (row.italicName) {
                        MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontStyle = FontStyle.Italic,
                            fontSize = 16.sp,
                        )
                    } else {
                        MaterialTheme.typography.titleMedium
                    },
                    color = colors.onSurface,
                )
                if (row.meta.isNotEmpty()) {
                    Text(
                        row.meta,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
        if (canLog) {
            val tickLabel = stringResource(R.string.ci_card_done_for_plant, groupLabel, row.name)
            val tickShape = RoundedCornerShape(12.dp)
            Box(
                Modifier.size(48.dp)
                    .clip(tickShape)
                    .background(colors.surface)
                    .border(1.dp, colors.outlineVariant, tickShape)
                    .then(tickModifier)
                    .clickable(enabled = !busy, role = Role.Button, onClick = onDone)
                    .clearAndSetSemantics { contentDescription = tickLabel },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = colors.onPrimaryContainer,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DonePlantRow(
    groupLabel: String,
    plantName: String,
    busy: Boolean,
    onUndo: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val undoLabel = stringResource(R.string.ci_card_undo_for, groupLabel, plantName)
    FlowRow(
        Modifier.fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            plantName,
            Modifier.weight(1f, fill = true),
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
        )
        Text(
            stringResource(R.string.ci_card_done),
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onPrimaryContainer,
        )
        TextButton(
            onClick = onUndo,
            enabled = !busy,
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = undoLabel },
        ) {
            Text(stringResource(R.string.ci_card_undo))
        }
    }
}

/** One piece of a card's outline. A side that isn't an edge runs on into the next piece. */
private fun Modifier.cardEdgeBorder(color: Color, top: Boolean, bottom: Boolean) = drawBehind {
    val stroke = 1.dp.toPx()
    val half = stroke / 2f
    val radius = CardRadius.toPx()
    // Past the piece's own bounds, the corners are cut away and only the straight sides are left
    val from = if (top) half else -2 * radius
    val to = if (bottom) size.height - half else size.height + 2 * radius
    clipRect {
        drawRoundRect(
            color,
            topLeft = Offset(half, from),
            size = Size(size.width - stroke, to - from),
            cornerRadius = CornerRadius(radius - half),
            style = Stroke(stroke),
        )
    }
}
