package app.stikling.promises

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.model.PromiseOf
import app.stikling.plants.MenuRow

/**
 * The row in the plant's menu that opens the form for a new promise, at the web's place in the
 * swap sheet. It asks the card's own view model to open the form, so the sheet opens on the page
 * under the menu, as the web does.
 */
@Composable
internal fun PromiseMenuRow(of: PromiseOf, subjectId: String, closeMenu: () -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val view by app.collectionView.collectAsStateWithLifecycle()
    val active = sync.active?.takeIf { it.space == view.space } ?: return
    val model: PromisesViewModel = viewModel(
        key = "promises|$of|$subjectId|${active.space.id}",
        factory = PromisesViewModel.factory(app),
    )
    MenuRow(
        icon = R.drawable.ic_sprout,
        title = stringResource(R.string.promises_sellers_promises_add),
        note = stringResource(R.string.promises_sellers_promises_menu_hint),
        enabled = true,
    ) {
        closeMenu()
        model.requestForm()
    }
}
