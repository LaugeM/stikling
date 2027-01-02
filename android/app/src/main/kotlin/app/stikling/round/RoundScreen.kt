package app.stikling.round

import app.stikling.KeepScreenOn
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.foundation.focusable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import app.stikling.Announced
import app.stikling.BricolageFamily
import app.stikling.BricolageNarrow
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.largeText
import app.stikling.movedOn
import app.stikling.takesFocus

internal val PageWidth = 600.dp
internal val Control = RoundedCornerShape(10.dp)

/**
 * Whether a card has settled on screen, by its key and step. Each card gives its own answer, and it is asked when a
 * key arrives, just as when a button is tapped. So a card on its way out can't answer for one on its way in.
 */
private class SettledCard {
    var focusedDescription: Pair<String, Int>? = null
    private val cards = mutableMapOf<Pair<String, Int>, () -> Boolean>()

    fun set(card: Pair<String, Int>, settled: () -> Boolean) { cards[card] = settled }

    fun isSettled(card: Pair<String, Int>) = cards[card]?.invoke() == true
}

/**
 * The watering round: one plant at a time, in the web's order, with the screen kept on. It only
 * lays out what [RoundUi] already worked out and hands every tap to [actions].
 */
@Composable
internal fun RoundScreen(
    state: RoundUi,
    actions: RoundActions,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onOnePlant: (() -> Unit)? = null,
    photo: ShowPhoto = { _, _, space -> Box(space) },
    origin: RoomRoundOrigin = RoomRoundOrigin.Other,
    camera: @Composable (RoundCardUi, Boolean) -> Unit = { _, _ -> },
) {
    KeepScreenOn()
    BackHandler(onBack = onClose)
    val moved = movedOn(
        when (state) {
            is RoundUi.Going -> state.card.key to state.step
            is RoundUi.Done -> "done"
            else -> null
        },
    )
    val backTitle = state.backPlaceName ?: stringResource(when (origin) {
        RoomRoundOrigin.Map -> R.string.map_show_map
        RoomRoundOrigin.RoomPage -> R.string.rooms_title
        RoomRoundOrigin.Plants -> R.string.plants
        RoomRoundOrigin.Other -> R.string.round_back_today
    })
    val back = if (origin != RoomRoundOrigin.Other) stringResource(R.string.round_back_to, backTitle)
        else stringResource(R.string.round_back_today_button)
    // Nothing is drawn while loading, so a restored scroll waits here or it would be set back to the top.
    val scroll = if (state == RoundUi.Loading) remember { ScrollState(0) } else rememberScrollState()
    val keys = remember { FocusRequester() }
    val keyboard = hasKeyboard()
    val cardFocused = remember { mutableStateOf(false) }
    // The keys wait until the slide of the card has settled, as a tap does
    val settled = remember { SettledCard() }

    // The wrapper holds the keyboard: keys reach it from the card or a button inside it, and a text field
    // in place of the card keeps its own letters since it takes them before they could bubble out here.
    val going = state as? RoundUi.Going
    // Without a keyboard nothing takes the focus, so a screen reader stays where it was.
    LaunchedEffect(going?.card?.key, going?.step, keyboard) {
        if (going != null && keyboard) runCatching { keys.requestFocus() }
    }
    Box(
        modifier.fillMaxSize().onKeyEvent { event ->
            if (going == null) return@onKeyEvent false
            val card = going.card.key to going.step
            if (!settled.isSettled(card)) return@onKeyEvent false
            val arrows = keyboard && (cardFocused.value || settled.focusedDescription == card)
            val answer = RoundKeys.answer(event, going.card.showReadings, going.busy, going.canGoBack, arrows)
                ?: return@onKeyEvent false
            RoundKeys.send(actions, answer, event.key)
            true
        }.focusRequester(keys).onFocusChanged { cardFocused.value = it.isFocused }.focusable(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier.widthIn(max = PageWidth).fillMaxWidth().verticalScroll(scroll)
                .padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
        ) {
            TextButton(
                onClick = onClose,
                modifier = Modifier.semantics { contentDescription = back },
                contentPadding = ButtonDefaults.TextButtonContentPadding,
            ) {
                Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(backTitle)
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
                        Button(onClick = onClose, shape = Control) { Text(back) }
                    }
                    is RoundUi.Going -> Going(state, actions, onOnePlant, moved, photo, camera, settled)
                    is RoundUi.Done -> Done(state, actions, onClose, onOnePlant, moved, back)
                }
            }
        }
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
private fun Going(
    state: RoundUi.Going, actions: RoundActions, onOnePlant: (() -> Unit)?, moved: Boolean, photo: ShowPhoto,
    camera: @Composable (RoundCardUi, Boolean) -> Unit,
    settled: SettledCard,
) {
    val colors = MaterialTheme.colorScheme
    val where: @Composable RowScope.() -> Unit = {
        Text(
            state.position,
            style = MaterialTheme.typography.titleMedium.copy(fontFamily = BricolageFamily),
            color = colors.onSurfaceVariant,
        )
        TextButton(onClick = actions::back, enabled = state.canGoBack && !state.busy) {
            Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = null, Modifier.size(18.dp))
            Text(stringResource(R.string.back))
        }
    }
    if (largeText()) {
        Title(state.title)
        Row(verticalAlignment = Alignment.CenterVertically, content = where)
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Title(state.title, Modifier.weight(1f).padding(end = 12.dp))
            where()
        }
    }
    val description = stringResource(R.string.round_progress)
    LinearProgressIndicator(
        progress = { if (state.total == 0) 0f else state.step.toFloat() / state.total },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp).clip(RoundedCornerShape(50))
            .semantics {
                contentDescription = description
                stateDescription = state.position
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
    ) { shown ->
        val shownSettled = {
            transition.currentState == EnterExitState.Visible && transition.targetState == EnterExitState.Visible
        }
        // The keys answer for the card that has settled on screen, like the taps do
        settled.set(shown.card.key to shown.step, shownSettled)
        Card(shown, actions.onlyWhen(shownSettled), moved, photo, settled) { card, enabled -> camera(card, enabled && shownSettled()) }
    }
    if (hasKeyboard()) Text(
        stringResource(R.string.round_keys),
        Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
    )
}

/**
 * The answers of one card. A card that is still sliding in or out drops them, so the second tap of a double tap
 * never answers for a plant that hasn't been seen.
 */
private fun RoundActions.onlyWhen(settled: () -> Boolean): RoundActions {
    val actions = this
    return object : RoundActions by actions {
        override fun reading(value: Int) {
            if (settled()) actions.reading(value)
        }

        override fun water() {
            if (settled()) actions.water()
        }

        override fun lookedOver() {
            if (settled()) actions.lookedOver()
        }

        override fun skip() {
            if (settled()) actions.skip()
        }
    }
}

@Composable
private fun Card(state: RoundUi.Going, actions: RoundActions, moved: Boolean, photo: ShowPhoto, settled: SettledCard,
    camera: @Composable (RoundCardUi, Boolean) -> Unit) {
    val card = state.card
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(colors.surface).border(1.dp, colors.outlineVariant, shape),
    ) {
        CardPhoto(card.photoId, card.name, card.isPropagation, photo)
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // One sentence for a screen reader, and where focus goes when an answer brings up the next card
            Column(
                Modifier.fillMaxWidth().onFocusChanged {
                    val key = card.key to state.step
                    if (it.isFocused) settled.focusedDescription = key
                    else if (settled.focusedDescription == key) settled.focusedDescription = null
                }.takesFocus(moved)
                    .clearAndSetSemantics { contentDescription = card.description },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    card.name,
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
                if (card.canLookOver) OutlineButton(
                    onClick = actions::lookedOver,
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .semantics { toggleableState = ToggleableState(card.lookedOver) },
                ) { Answer(stringResource(R.string.round_looked_over), card.lookedOver) }
            }
            camera(card, !state.busy)
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = actions::skip, enabled = !state.busy) {
                    Text(stringResource(R.string.round_skip))
                    Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, Modifier.size(18.dp))
                }
            }
            Announced {
                state.status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.error) }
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
    // The gap between the chips is part of each chip's touch target, so six still fit on a narrow phone.
    FlowRow(Modifier.fillMaxWidth().bleed(3.dp).selectableGroup(), maxItemsInEachRow = 6) {
        for (n in 0..10) {
            val on = picked == n
            val shape = RoundedCornerShape(50)
            val press = remember { MutableInteractionSource() }
            val label = stringResource(R.string.round_reading_chip, n)
            Box(
                Modifier.weight(1f)
                    .selectable(on, press, indication = null, enabled = enabled, role = Role.RadioButton) { onPick(n) }
                    .semantics { contentDescription = label }
                    .padding(3.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(shape)
                        .background(if (on) colors.primaryContainer else colors.surface)
                        .border(if (on) 1.5.dp else 1.dp, if (on) colors.primary else colors.outlineVariant, shape)
                        .indication(press, ripple()),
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
        }
        // The last row keeps six columns, so 6 to 10 line up with 0 to 5.
        Spacer(Modifier.weight(1f))
    }
}

/** Lets a row reach [by] past each side of its parent, to make up for the padding inside its items. */
private fun Modifier.bleed(by: Dp) = layout { measurable, constraints ->
    val extra = by.roundToPx()
    val placeable = measurable.measure(constraints.offset(horizontal = extra * 2))
    layout(placeable.width - extra * 2, placeable.height) { placeable.place(-extra, 0) }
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
private fun Done(
    state: RoundUi.Done, actions: RoundActions, onClose: () -> Unit, onOnePlant: (() -> Unit)?, moved: Boolean,
    back: String,
) {
    val colors = MaterialTheme.colorScheme
    Title(state.title, Modifier.padding(top = 8.dp, bottom = 16.dp).takesFocus(moved))
    // Three tiles side by side break words apart when the text is large, so then they stack.
    if (largeText()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (tile in state.tiles) Tile(tile, Modifier.fillMaxWidth())
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (tile in state.tiles) Tile(tile, Modifier.weight(1f))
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
    Announced { state.status?.let { Text(it, color = colors.error) } }
    Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onClose, shape = Control, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Text(back, style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
        }
        state.goThroughSkipped?.let {
            OutlineButton(
                onClick = actions::goThroughSkipped,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) { Text(it, style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp)) }
        }
    }
}

@Composable
private fun Tile(tile: RoundTile, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(colors.primaryContainer)
            .semantics(mergeDescendants = true) {}
            .padding(vertical = 16.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            tile.count.toString(),
            style = MaterialTheme.typography.headlineLarge.copy(
                fontFamily = BricolageNarrow, fontSize = 40.sp, lineHeight = 44.sp,
            ),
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

/** True while a keyboard is connected. The keys of a round are only told about then, as the web hides them on a phone. */
@Composable
private fun hasKeyboard() = LocalConfiguration.current.let {
    it.keyboard == Configuration.KEYBOARD_QWERTY && it.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_YES
}
