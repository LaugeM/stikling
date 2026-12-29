package app.stikling.crosses

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.crosses.BreedingCross
import app.stikling.core.crosses.BreedingPageLoader
import app.stikling.core.crosses.BreedingPages
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.plants.Relative
import app.stikling.plants.SmallHeading
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

internal val LocalBreedingView = staticCompositionLocalOf<CollectionView?> { null }

/** These are read-only, optional links. Their loader must never display another collection's records. */
@Composable
private fun LinkedBook(view: CollectionView?, content: @Composable (BreedingPages) -> Unit) {
    val app = LocalContext.current.applicationContext as? StiklingApplication ?: return
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val active = sync.active?.takeIf { it.space == view?.space } ?: return
    val language = stringResource(R.string.today_language)
    key(active, language) {
        var book by remember { mutableStateOf<BreedingPages?>(null) }
        var failed by remember { mutableStateOf(false) }
        var retry by remember { mutableIntStateOf(0) }
        LaunchedEffect(view, retry) {
            try {
                val data = withContext(Dispatchers.IO) {
                    val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
                    BreedingPageLoader(app.records.open(), active.space, TimeZone.currentSystemDefault()).load(language, role)
                }
                if (app.sync.state.value.active == active) { book = data; failed = false }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { book = null; failed = true }
        }
        if (failed) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                Text(stringResource(R.string.r7_cross_read_error))
                TextButton({ retry++ }, Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.r7_cross_try_again))
                }
            }
        } else book?.let { content(it) }
    }
}

/** The working name need not say which parent gave the pollen. Keep that role next to the link. */
@Composable
private fun OriginLink(cross: BreedingCross, open: (String) -> Unit, divider: Boolean = true) {
    Relative(stringResource(R.string.breeding_nav_from_cross, cross.fullName),
        stringResource(R.string.breeding_nav_pollen_parent, cross.pollen.label), divider) { open("crosses/" + cross.raw.key.id) }
}

/** Family on a plant: origin, then pod-parent crosses, then distinct pollen-parent crosses (as on the web). */
@Composable
internal fun PlantCrossLinks(plantId: String, open: (String) -> Unit) = LinkedBook(LocalBreedingView.current) { book ->
    val normalized = guid(plantId)
    val plant = book.plantOptions.firstOrNull { it.key.id == normalized }
    val batch = plant?.data?.word("fromPropagationId")?.let(::guid)
    book.lots.firstOrNull { lot -> lot.sowings.any { it.key.id == batch } }?.cross?.let { origin ->
        OriginLink(origin, open)
    }
    val parents = book.crosses.filter { it.pod.plant != null && it.pod.plant?.key?.id == normalized } +
        book.crosses.filter { !it.self && it.pollen.plant != null && it.pollen.plant?.key?.id == normalized }
    if (parents.isNotEmpty()) SmallHeading(stringResource(R.string.breeding_nav_plant_crosses, parents.size))
    parents.forEach { cross -> Relative(cross.fullName, null) { open("crosses/" + cross.raw.key.id) } }
}

/** A propagation retains the identity of its own seed lot, including after a pot-up or a split. */
@Composable
internal fun BatchCrossLinks(view: CollectionView, batchId: String, open: (String) -> Unit) = LinkedBook(view) { book ->
    book.lots.firstOrNull { lot -> lot.sowings.any { it.key.id == batchId } }?.let { lot ->
        Surface(shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
            Column {
                lot.cross?.let { OriginLink(it, open, divider = false) }
                Relative(lot.title, null, divider = lot.cross != null) { open("seedlots/" + lot.raw.key.id) }
            }
        }
    }
}

@Composable
internal fun PropagateBookLinks(view: CollectionView, open: (String) -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Column {
            // The permanent list/heading link remains available before there is a cross or even a propagation.
            Relative(stringResource(R.string.breeding_nav_book), null, divider = false) { open("crosses") }
            LinkedBook(view) { book ->
                val count = book.crosses.size
                val lots = book.lots.count { !it.isUsedUp }
                val pollen = book.pollen.count { it.raw.data.word("usedUpOn") == null }
                if (count > 0 || book.lots.isNotEmpty() || pollen > 0) {
                    SmallHeading(stringResource(R.string.breeding_nav_section))
                    if (book.mayEdit) Relative(stringResource(R.string.breeding_nav_record), null) { open("crosses/new") }
                    book.crosses.take(3).forEach { cross -> Relative(cross.fullName, null) { open("crosses/" + cross.raw.key.id) } }
                    Relative(stringResource(if (count == 1) R.string.breeding_nav_all_one else R.string.breeding_nav_all_other, count), null) { open("crosses") }
                    val lotText = if (book.lots.isEmpty()) stringResource(R.string.breeding_nav_no_lots)
                        else stringResource(if (lots == 1) R.string.breeding_nav_lots_one else R.string.breeding_nav_lots_other, lots)
                    Relative(lotText, null) { open("seedlots") }
                    Relative(stringResource(if (pollen == 1) R.string.breeding_nav_pollen_one else R.string.breeding_nav_pollen_other, pollen), null) { open("pollen") }
                }
            }
        }
    }
}
