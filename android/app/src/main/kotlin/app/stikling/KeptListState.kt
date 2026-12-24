package app.stikling

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot

/**
 * Where a list was scrolled to, kept until its rows are there again.
 *
 * After Android has stopped the app, the page is drawn before its records are read. A list with only a
 * heading and a spinner can't stand as far down as it did, so the place would be set back to the top.
 * A list with a place to lose gets a state of its own until [ready]. A place belongs to one [collection].
 */
@Composable
internal fun rememberKeptListState(collection: String, ready: Boolean): LazyListState {
    val kept = rememberSaveable(collection, saver = LazyListState.Saver) { LazyListState() }
    return shownState(kept, ready, { kept.firstVisibleItemIndex == 0 && kept.firstVisibleItemScrollOffset == 0 }) {
        LazyListState()
    }
}

/**
 * [rememberKeptListState] for a grid. Hand in [kept] when the place has to be remembered further out
 * than [ready] is known.
 */
@Composable
internal fun rememberKeptGridState(
    collection: String,
    ready: Boolean,
    kept: LazyGridState = rememberSaveable(collection, saver = LazyGridState.Saver) { LazyGridState() },
): LazyGridState = shownState(kept, ready, { kept.firstVisibleItemIndex == 0 && kept.firstVisibleItemScrollOffset == 0 }) {
    LazyGridState()
}

/**
 * Decided once each time [kept] or [ready] changes, so someone who scrolls while a page opens the first
 * time isn't moved. The place is read without being observed, or every scroll would compose the page again.
 */
@Composable
private fun <T : Any> shownState(kept: T, ready: Boolean, atTop: () -> Boolean, waiting: () -> T): T =
    remember(kept, ready) { if (ready || Snapshot.withoutReadObservation(atTop)) kept else waiting() }
