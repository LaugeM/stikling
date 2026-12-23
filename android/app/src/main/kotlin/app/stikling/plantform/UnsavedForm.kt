package app.stikling.plantform

import androidx.compose.runtime.compositionLocalOf

/** Lets a form with something unsaved ask before a tap outside it, like one on the bottom bar, takes it off the screen. */
internal class UnsavedForm {
    /** Set while there is such a form. It gets what to do once the person has chosen to leave. */
    var ask: ((() -> Unit) -> Unit)? = null

    fun leave(go: () -> Unit) = ask?.invoke(go) ?: go()
}

internal val LocalUnsavedForm = compositionLocalOf<UnsavedForm?> { null }
