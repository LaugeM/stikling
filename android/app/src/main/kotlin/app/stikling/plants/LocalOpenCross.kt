package app.stikling.plants

import androidx.compose.runtime.staticCompositionLocalOf

/** Opens a cross on the current record stack when the breeding pages are installed. */
internal val LocalOpenCross = staticCompositionLocalOf<((String) -> Unit)?> { null }
