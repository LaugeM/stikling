package app.stikling.plants

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.CollectionView
import app.stikling.Loading
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.orders.OrderForm
import app.stikling.orders.OrderPage
import app.stikling.orders.ordersModel
import app.stikling.plantform.PlantFormRoute
import app.stikling.plantform.PlantFormSubject
import app.stikling.propagations.PropagationRoute
import app.stikling.rooms.RoomsScreen
import kotlin.uuid.Uuid

/** The page for adding a plant. */
internal fun newPlantPage() = "new:|${Uuid.random()}"

/** The page for adding an order. */
internal fun newOrderPage() = "neworder:|${Uuid.random()}"

/** The pages opened from a list or a search, the last one shown. Each is a kind and an id, like "plant:id". */
@Composable
internal fun OpenPages(
    app: StiklingApplication, view: CollectionView, pages: List<String>,
    /** Names what the first page goes back to. The ones on top of it only say back. */
    backLabel: Int,
    show: (List<String>) -> Unit,
) {
    // A page keeps where it was read to and what was typed on it while another one is on top
    val holder = rememberSaveableStateHolder()
    val page = pages.lastOrNull() ?: return
    val top = "${pages.size}|$page"
    val back = {
        holder.removeState(top)
        show(pages.dropLast(1))
    }
    BackHandler(onBack = back)
    val label = if (pages.size == 1) backLabel else R.string.back
    val open = { next: String -> show(pages + next) }
    // Each form gets an id of its own, also when the same plant is edited again. A new plant keeps it as its own.
    val form = { kind: String, id: String -> open("$kind:$id|${Uuid.random()}") }
    val id = page.substringAfter(':')
    holder.SaveableStateProvider(top) {
        when (page.substringBefore(':')) {
            "plant" -> {
                val sync by app.sync.state.collectAsStateWithLifecycle()
                // For a moment after a change of collection the two can differ
                val active = sync.active?.takeIf { it.space == view.space }
                if (active == null) Loading(Modifier.padding(32.dp))
                else PlantPageRoute(app, id, active, view.revision,
                    PlantLinks(back, label, { open("plant:$it") }, { open("room:$it") }, { open("propagation:$it") },
                        edit = { form("edit", id) }.takeIf { active.canEdit }, young = { form("new", id) }.takeIf { active.canEdit }))
            }
            // "edit" with the plant, or "new" with its parent when it has one
            "edit", "new" -> {
                val (about, formId) = id.split('|', limit = 2)
                val sync by app.sync.state.collectAsStateWithLifecycle()
                val active = sync.active?.takeIf { it.space == view.space }
                val isNew = page.startsWith("new:")
                val subject = if (isNew) PlantFormSubject(formId, true, about.ifEmpty { null }) else PlantFormSubject(about, false)
                if (active == null) Loading(Modifier.padding(32.dp))
                else PlantFormRoute(app, subject, formId, active, view.revision, label, leave = back, saved = {
                    holder.removeState(top)
                    // A new plant is shown where its form was
                    show(if (isNew) pages.dropLast(1) + "plant:$formId" else pages.dropLast(1))
                })
            }
            // With "|unpack" the box is opened at once
            "order" -> {
                val sync by app.sync.state.collectAsStateWithLifecycle()
                val active = sync.active?.takeIf { it.space == view.space }
                val orderId = id.substringBefore('|')
                if (active == null) Loading(Modifier.padding(32.dp))
                else OrderPage(ordersModel(app, active, view.revision), orderId, id.endsWith("|unpack"), label, back, open) { form("editorder", orderId) }
            }
            "editorder", "neworder" -> {
                val (about, formId) = id.split('|', limit = 2)
                val sync by app.sync.state.collectAsStateWithLifecycle()
                val active = sync.active?.takeIf { it.space == view.space }
                if (active == null) Loading(Modifier.padding(32.dp))
                else OrderForm(ordersModel(app, active, view.revision), about.ifEmpty { null }, formId, label, leave = back, saved = { saved ->
                    holder.removeState(top)
                    show(if (about.isEmpty()) pages.dropLast(1) + "order:$saved" else pages.dropLast(1))
                }, deleted = {
                    holder.removeState(top)
                    show(pages.dropLast(1).filterNot { it.startsWith("order:$about") })
                })
            }
            "room" -> RoomsScreen(view, back, initialPlaceId = id, backLabel = label)
            else -> PropagationRoute(view, start = id, onBack = back, backLabel = label, openPlant = { open("plant:$it") }) {
                Text(stringResource(R.string.prop_det_not_found), Modifier.padding(16.dp))
            }
        }
    }
}
