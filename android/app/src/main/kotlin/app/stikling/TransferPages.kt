package app.stikling

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.stikling.compare.CompareScreen
import app.stikling.core.sync.guid
import app.stikling.core.model.Place
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.RecordKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import app.stikling.imports.ImportPlantsScreen
import app.stikling.imports.ImportPropagationsScreen
import app.stikling.moving.LocalTransferParentLabel
import app.stikling.moving.MovingHouseScreen
import app.stikling.moving.PlaceAfterMoveScreen
import app.stikling.plants.OpenPages
import kotlinx.serialization.Serializable

@Serializable
internal data object CompareWithFriendPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = MoreTransferPages(context, "compare:")
}

@Serializable
internal data object MovingHomePage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = MoreTransferPages(context, "move:")
}

@Composable
private fun MoreTransferPages(context: MorePageContext, root: String) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    var pages by rememberSaveable(context.collection.space.id, root) { mutableStateOf(listOf(root)) }
    OpenPages(app, context.collection, pages, LocalMenuLabel.current) { if (it.isEmpty()) context.back() else pages = it }
}

/** Compare's only native detail URLs. Text supplied by a friend never becomes a navigation target. */
internal fun localComparePage(href: String): String? {
    val parts = href.split('/')
    if (parts.size != 2) return null
    val id = guid(parts[1]) ?: return null
    return when (parts[0]) {
        "plants" -> "plant:$id"
        "propagations" -> "propagation:$id"
        else -> null
    }
}

@Composable
internal fun TransferPage(route: String, collection: CollectionView, parent: Int, back: () -> Unit, open: (String) -> Unit) {
    val kind = route.substringBefore(':')
    val originatingRoom = if (route.startsWith("move:room/")) guid(route.substringAfter('/')) else null
    // Save the ID in navigation, not a large or stale user-entered name.
    val roomLabel = if (originatingRoom == null) null else {
        val application = LocalContext.current.applicationContext as StiklingApplication
        val name by produceState<String?>(null, collection, originatingRoom) {
            value = try {
                withContext(Dispatchers.IO) {
                    application.records.open().find(RecordKey(collection.space, "places", originatingRoom))?.let {
                        RecordReader(TimeZone.currentSystemDefault()).decode<Place>(it.data)?.name
                    }
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        }
        name
    }
    CompositionLocalProvider(LocalTransferParentLabel provides (roomLabel ?: stringResource(parent))) {
        when (kind) {
            "compare" -> CompareScreen(collection, back, onSubject = { href -> localComparePage(href)?.let(open) })
            "move" -> MovingHouseScreen(collection, back, onPlace = { open("place-after-move:") }, onCatalogue = { open("moving-catalogue:") },
                onRooms = { if (parent == R.string.rooms_title && originatingRoom == null) back() else open("room-list:") })
            "place-after-move" -> PlaceAfterMoveScreen(collection, back, onRooms = { if (parent == R.string.rooms_title) back() else open("room-list:") })
            "plant-import" -> ImportPlantsScreen(collection, back)
            "cutting-import" -> ImportPropagationsScreen(collection, back)
            "moving-catalogue" -> CatalogueOnWeb(back)
        }
    }
}

/** The catalogue has no native screen yet. It is not a local PDF and does not send records to the site. */
@Composable
private fun CatalogueOnWeb(back: () -> Unit) {
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    var unavailable by rememberSaveable { mutableStateOf(false) }
    app.stikling.problems.Page {
        app.stikling.problems.BackButton(stringResource(R.string.r7_transfer_moving_title), back)
        app.stikling.problems.Title(stringResource(R.string.r7_transfer_catalogue_linkfrommoving))
        app.stikling.problems.Muted(stringResource(R.string.moving_catalogue_web_hint))
        app.stikling.moving.TButton(stringResource(R.string.more_web_app)) {
            try { uri.openUri("https://stikling.app/catalogue") }
            catch (_: IllegalArgumentException) { unavailable = true }
            catch (_: SecurityException) { unavailable = true }
        }
        if (unavailable) app.stikling.moving.Notice(stringResource(R.string.more_no_browser, "https://stikling.app/catalogue"))
    }
}
