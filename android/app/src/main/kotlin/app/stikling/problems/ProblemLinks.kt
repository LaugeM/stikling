package app.stikling.problems

import androidx.compose.runtime.staticCompositionLocalOf

/** Opens a case or a problem from another screen, as "case:id" or "problem:id". */
internal val LocalOpenProblem = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** Opens the form for what is wrong with a plant. Null for someone who can't write it down. */
internal val LocalReportProblem = staticCompositionLocalOf<((String) -> Unit)?> { null }
