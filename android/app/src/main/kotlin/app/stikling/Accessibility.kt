package app.stikling

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Text set so large that things which sit side by side need a line each. */
@Composable
internal fun largeText(): Boolean = LocalDensity.current.fontScale >= 1.3f

/** A phone on its side, or a window as low as that. */
@Composable
internal fun lowScreen(): Boolean =
    with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < 480.dp

/**
 * Reads out what appears or changes inside. It stays on screen also when it is empty, since TalkBack
 * can miss a live region that only arrives together with its text.
 */
@Composable
internal fun Announced(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.fillMaxWidth().heightIn(min = 1.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) { content() }
}

/** A menu row that shows and says which one is picked. */
@Composable
internal fun PickedItem(label: String, picked: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = onClick,
        modifier = Modifier.semantics { selected = picked },
        trailingIcon = if (picked) {
            { Icon(painterResource(R.drawable.ic_check), contentDescription = null, Modifier.size(20.dp)) }
        } else {
            null
        },
    )
}

/** A spinner that says what it means. */
@Composable
internal fun Loading(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.loading)
    CircularProgressIndicator(modifier.semantics { contentDescription = label })
}

/**
 * True once [key] is another than the first one seen here, so a screen can tell what an action brought
 * up from what it opened with.
 */
@Composable
internal fun movedOn(key: Any?): Boolean {
    val seen = remember { mutableSetOf<Any>() }
    if (key != null) seen.add(key)
    return seen.size > 1
}

/**
 * Takes focus, and TalkBack with it, when it appears after [move] turned true. The wait lets the screen
 * reader see the new node first, or it never hears that the node got focus.
 */
internal fun Modifier.takesFocus(move: Boolean): Modifier = composed {
    val requester = remember { FocusRequester() }
    if (move) {
        LaunchedEffect(Unit) {
            delay(300)
            requester.requestFocus()
        }
    }
    focusRequester(requester).focusable()
}
