package app.stikling.plantform

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import app.stikling.LeaveDialog

/** Lets a form with something unsaved ask before a tap outside it, like one on the bottom bar, takes it off the screen. */
internal class UnsavedForm {
    /** Set while there is such a form. It gets what to do once the person has chosen to leave. */
    var ask: ((() -> Unit) -> Unit)? = null

    fun leave(go: () -> Unit) = ask?.invoke(go) ?: go()
}

internal val LocalUnsavedForm = compositionLocalOf<UnsavedForm?> { null }

/**
 * Asks before a form with something [unsaved] is left, by Back, by a tap outside it or by its own way back, which is what
 * this gives. Nothing leaves it while it is [busy] saving. Once it is [saved] there is nothing to ask about.
 */
@Composable
internal fun leaveGuard(unsaved: Boolean, busy: Boolean, saved: Boolean, photos: Boolean, leave: () -> Unit): () -> Unit {
    var asking by rememberSaveable { mutableStateOf(false) }
    // Where a tap outside the form was headed, when that is what asked
    var headed by remember { mutableStateOf<(() -> Unit)?>(null) }
    val back = { if (busy) Unit else if (unsaved && !saved) { headed = null; asking = true } else leave() }
    val hold by rememberUpdatedState { go: () -> Unit -> if (!busy) { headed = go; asking = true } }
    val outside = LocalUnsavedForm.current
    if (outside != null && !saved && (unsaved || busy)) DisposableEffect(outside) {
        outside.ask = { hold(it) }
        onDispose { outside.ask = null }
    }
    BackHandler(enabled = unsaved || busy, onBack = back)
    if (asking) LeaveDialog(photos, stay = { asking = false }) {
        asking = false
        leave()
        headed?.invoke()
    }
    return back
}
