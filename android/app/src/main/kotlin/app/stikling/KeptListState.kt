package app.stikling

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable

/**
 * Where a list was scrolled to, kept until its rows are there again.
 *
 * After Android has stopped the app, the page is drawn before its records are read. A list with only a
 * heading and a spinner can't stand as far down as it did, so the place would be set back to the top.
 * Until [ready] the list gets a state of its own. A place belongs to one [collection].
 */
@Composable
internal fun rememberKeptListState(collection: String, ready: Boolean): LazyListState {
    val kept = rememberSaveable(collection, saver = LazyListState.Saver) { LazyListState() }
    val waiting = remember(collection) { LazyListState() }
    return if (ready) kept else waiting
}
