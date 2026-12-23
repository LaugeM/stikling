package app.stikling.promises

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.model.PromiseOf
import kotlinx.datetime.toLocalDateTime

/**
 * The promises card for one subject, with its own view model. The card is loaded when the route
 * starts and after each revision of the collection, so a write from here or from another device
 * shows. What is typed in a sheet stays through a read.
 */
@Composable
internal fun PromisesRoute(
    of: PromiseOf,
    subjectId: String,
    asksCount: Boolean,
    showWhenEmpty: Boolean,
    modifier: Modifier = Modifier,
) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val language = stringResource(R.string.today_language)
    val danish = language == "da"
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val view by app.collectionView.collectAsStateWithLifecycle()
    val active = sync.active?.takeIf { it.space == view.space } ?: return
    val model: PromisesViewModel = viewModel(
        key = "promises|$of|$subjectId|${active.space.id}",
        factory = PromisesViewModel.Factory,
    )
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        model.load(view, of, subjectId, asksCount, showWhenEmpty)
    }
    LaunchedEffect(view.revision) {
        model.load(view, of, subjectId, asksCount, showWhenEmpty)
    }
    val card = model.data(view.space, subjectId) ?: return
    val today = remember(model.clock, model.zone) { model.clock.now().toLocalDateTime(model.zone).date }
    PromisesCard(card, model, view, danish, today, modifier)
}
