package app.stikling.round

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.stikling.BricolageFamily
import app.stikling.BricolageNarrow
import app.stikling.R

internal val PageWidth = 600.dp
internal val Control = RoundedCornerShape(10.dp)

/**
 * The watering round: one plant at a time, in the web's order, with the screen kept on. It only
 * lays out what [RoundUi] already worked out and hands every tap to [actions].
 */
@Composable
fun RoundScreen(
    state: RoundUi,
    actions: RoundActions,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onOnePlant: (() -> Unit)? = null,
) {
    KeepScreenOn()
    BackHandler(onBack = onClose)
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = PageWidth).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
        ) {
            TextButton(onClick = onClose, contentPadding = ButtonDefaults.TextButtonContentPadding) {
                Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.round_back_today))
            }
            Column(Modifier.padding(start = 8.dp)) {
                when (state) {
                    RoundUi.Loading -> Unit
                    is RoundUi.Failed -> {
                        Title(state.title)
                        Text(
                            stringResource(R.string.round_failed),
                            Modifier.padding(top = 16.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    is RoundUi.Empty -> {
                        Title(state.title)
                        Text(
                            state.message,
                            Modifier.padding(top = 12.dp, bottom = 20.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = onClose, shape = Control) { Text(stringResource(R.string.round_back_today_button)) }
                    }
                    is RoundUi.Going -> Going(state, actions, onOnePlant)
                    is RoundUi.Done -> Done(state, actions, onClose, onOnePlant)
                }
            }
        }
    }
}

/** FLAG_KEEP_SCREEN_ON while the round is on screen, so wet hands never have to wake the phone. */
@Composable
private fun KeepScreenOn() {
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

@Composable
internal fun Title(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineLarge,
        color = MaterialTheme.colorScheme.onBackground,
    )
}

@Composable
private fun Going(state: RoundUi.Going, actions: RoundActions, onOnePlant: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Title(state.title, Modifier.weight(1f))
        Text(
            state.position,
            Modifier.padding(start = 12.dp),
            style = MaterialTheme.typography.titleMedium.copy(fontFamily = BricolageFamily),
            color = colors.onSurfaceVariant,
        )
        TextButton(onClick = actions::back, enabled = state.canGoBack && !state.busy) {
            Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = null, Modifier.size(18.dp))
            Text(stringResource(R.string.back))
        }
    }
    val description = stringResource(R.string.round_progress)
    LinearProgressIndicator(
        progress = { if (state.total == 0) 0f else state.step.toFloat() / state.total },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp).clip(RoundedCornerShape(50))
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(state.step.toFloat(), 0f..state.total.toFloat())
            },
        color = colors.primary,
        trackColor = colors.primaryContainer,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
    if (state.onePlant && onOnePlant != null) OnePlantLink(onOnePlant, state.busy)
    state.leaveOutHand?.let { HandSwitch(it, state.busy, actions) }
    state.heading?.let {
        Text(
            it.uppercase(),
            Modifier.padding(bottom = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.03.em,
            ),
            color = colors.onSurfaceVariant,
        )
    }
    // The card slides in from the side it was reached from, as the web's round does.
    AnimatedContent(
        targetState = state,
        contentKey = { it.card.key to it.step },
        transitionSpec = {
            val sign = if (targetState.step >= initialState.step) 1 else -1
            (slideInHorizontally(tween(220)) { sign * it / 4 } + fadeIn(tween(220)))
                .togetherWith(slideOutHorizontally(tween(160)) { -sign * it / 4 } + fadeOut(tween(160)))
        },
        label = "round card",
    ) { shown -> Card(shown, actions) }
}

@Composable
private fun Card(state: RoundUi.Going, actions: RoundActions) {
    val card = state.card
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(colors.surface).border(1.dp, colors.outlineVariant, shape),
    ) {
        // Where the photo goes: there are no photos on the phone yet, so it shows the tile's drawing.
        Box(
            Modifier.fillMaxWidth().heightIn(min = 112.dp)
                .background(if (card.isPropagation) colors.primaryContainer else colors.tertiaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(if (card.isPropagation) R.drawable.ic_propagate else R.drawable.ic_sprout),
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = if (card.isPropagation) colors.primary else colors.tertiary,
            )
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                card.name,
                Modifier.semantics { contentDescription = card.description },
                style = if (card.italicName) {
                    // Bricolage has no italic, so a botanical name is set in the system font.
                    MaterialTheme.typography.titleLarge.copy(
                        fontFamily = null, fontStyle = FontStyle.Italic, fontWeight = FontWeight.SemiBold,
                    )
                } else {
                    MaterialTheme.typography.titleLarge.copy(fontFamily = BricolageNarrow, fontSize = 26.sp, lineHeight = 30.sp)
                },
                color = colors.onSurface,
            )
            card.species?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic), color = colors.onSurfaceVariant)
            }
            for (line in card.lines) {
                Text(line, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), color = colors.onSurfaceVariant)
            }
            if (card.dormant && card.dormantLabel != null) {
                Text(
                    card.dormantLabel,
                    Modifier.padding(top = 2.dp).clip(RoundedCornerShape(6.dp)).background(colors.primaryContainer)
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onPrimaryContainer,
                )
            }

            if (card.showReadings) Readings(card.reading, enabled = !state.busy, onPick = actions::reading)

            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                card.waterLabel?.let { label ->
                    Button(
                        onClick = actions::water,
                        enabled = !state.busy,
                        shape = Control,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .semantics { toggleableState = ToggleableState(card.watered) },
                    ) { Answer(label, card.watered) }
                }
                OutlinedButton(
                    // Green text, as the web's outline buttons: the Material default here is a muted grey
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                    onClick = actions::lookedOver,
                    enabled = !state.busy,
                    shape = Control,
                    border = BorderStroke(1.dp, if (state.busy) colors.outlineVariant else colors.primary),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .semantics { toggleableState = ToggleableState(card.lookedOver) },
                ) { Answer(stringResource(R.string.round_looked_over), card.lookedOver) }
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = actions::skip, enabled = !state.busy) {
                    Text(stringResource(R.string.round_skip))
                    Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, Modifier.size(18.dp))
                }
            }
            state.status?.let {
                Text(
                    it,
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.error,
                )
            }
        }
    }
}

@Composable
internal fun Answer(label: String, done: Boolean) {
    if (done) {
        Icon(painterResource(R.drawable.ic_check), contentDescription = null, Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
    }
    Text(label, style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
}

/** The meter's 0 to 10, as chips in rows of six: big enough for a thumb with soil on it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Readings(picked: Int?, enabled: Boolean, onPick: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Text(
        stringResource(R.string.round_meter_reading).uppercase(),
        Modifier.padding(top = 14.dp, bottom = 6.dp),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.03.em),
        color = colors.onSurfaceVariant,
    )
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        maxItemsInEachRow = 6,
    ) {
        for (n in 0..10) {
            val on = picked == n
            val shape = RoundedCornerShape(50)
            Box(
                Modifier.weight(1f).heightIn(min = 44.dp).clip(shape)
                    .background(if (on) colors.primaryContainer else colors.surface)
                    .border(if (on) 1.5.dp else 1.dp, if (on) colors.primary else colors.outlineVariant, shape)
                    .toggleable(value = on, enabled = enabled, role = Role.Button) { onPick(n) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    n.toString(),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = BricolageFamily, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    ),
                    color = if (on) colors.onPrimaryContainer else colors.onSurface,
                )
            }
        }
        // The last row keeps six columns, so 6 to 10 line up with 0 to 5.
        Spacer(Modifier.weight(1f))
    }
}

/** A way out for a day with little energy, where a round begins. */
@Composable
private fun OnePlantLink(onClick: () -> Unit, busy: Boolean) {
    TextButton(onClick = onClick, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.round_one))
    }
}

@Composable
private fun HandSwitch(on: Boolean, busy: Boolean, actions: RoundActions) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = on, enabled = !busy, role = Role.Switch, onValueChange = actions::leaveOutHand)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.round_leave_out_hand), Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = null, enabled = !busy)
    }
}

@Composable
private fun Done(state: RoundUi.Done, actions: RoundActions, onClose: () -> Unit, onOnePlant: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    Title(state.title, Modifier.padding(top = 8.dp, bottom = 16.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (tile in state.tiles) {
            val shape = RoundedCornerShape(14.dp)
            Column(
                Modifier.weight(1f).clip(shape).background(colors.primaryContainer)
                    .semantics(mergeDescendants = true) {}
                    .padding(vertical = 16.dp, horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    tile.count.toString(),
                    style = MaterialTheme.typography.headlineLarge.copy(fontFamily = BricolageNarrow, fontSize = 40.sp),
                    color = colors.onPrimaryContainer,
                )
                Text(
                    tile.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onPrimaryContainer,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
    state.meta?.let {
        Text(it, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
    state.leaveOutHand?.let {
        Text(stringResource(R.string.round_everyone_needs_hand), Modifier.padding(top = 12.dp))
        HandSwitch(it, state.busy, actions)
    }
    if (state.onePlant && onOnePlant != null) OnePlantLink(onOnePlant, state.busy)
    state.status?.let { Text(it, color = colors.error) }
    Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onClose, shape = Control, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Text(stringResource(R.string.round_back_today_button), style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
        }
        state.goThroughSkipped?.let {
            OutlinedButton(
                // Green text, as the web's outline buttons: the Material default here is a muted grey
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                onClick = actions::goThroughSkipped,
                shape = Control,
                border = BorderStroke(1.dp, colors.primary),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) { Text(it, style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp)) }
        }
    }
}
