package app.stikling.crosses

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
            Text(stringResource(R.string.r7_cross_read_error))
            NavLine(stringResource(R.string.r7_cross_try_again)) { retry++ }
        } else book?.let { content(it) }
    }
}

@Composable
private fun NavLine(label: String, onClick: () -> Unit) {
    TextButton(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(label) }
}

/** The working name need not say which parent gave the pollen. Keep that role next to the link. */
@Composable
private fun OriginLink(cross: BreedingCross, open: (String) -> Unit) {
    Column {
        NavLine(stringResource(R.string.breeding_nav_from_cross, cross.fullName)) { open("crosses/" + cross.raw.key.id) }
        Text(stringResource(R.string.breeding_nav_pollen_parent, cross.pollen.label))
    }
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
    if (parents.isNotEmpty()) Text(stringResource(R.string.breeding_nav_plant_crosses, parents.size), Modifier.semantics { heading() })
    parents.forEach { cross -> NavLine(cross.fullName) { open("crosses/" + cross.raw.key.id) } }
}

/** A propagation retains the identity of its own seed lot, including after a pot-up or a split. */
@Composable
internal fun BatchCrossLinks(view: CollectionView, batchId: String, open: (String) -> Unit) = LinkedBook(view) { book ->
    book.lots.firstOrNull { lot -> lot.sowings.any { it.key.id == batchId } }?.let { lot ->
        lot.cross?.let { OriginLink(it, open) }
        NavLine(lot.title) { open("seedlots/" + lot.raw.key.id) }
    }
}

@Composable
internal fun PropagateBookLinks(view: CollectionView, open: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // The permanent list/heading link remains available before there is a cross or even a propagation.
        NavLine(stringResource(R.string.breeding_nav_book)) { open("crosses") }
        LinkedBook(view) { book ->
            val count = book.crosses.size
            val lots = book.lots.count { !it.isUsedUp }
            val pollen = book.pollen.count { it.raw.data.word("usedUpOn") == null }
            if (count > 0 || book.lots.isNotEmpty() || pollen > 0) {
                Text(stringResource(R.string.breeding_nav_section), Modifier.semantics { heading() })
                if (book.mayEdit) NavLine(stringResource(R.string.breeding_nav_record)) { open("crosses/new") }
                book.crosses.take(3).forEach { cross -> NavLine(cross.fullName) { open("crosses/" + cross.raw.key.id) } }
                NavLine(stringResource(if (count == 1) R.string.breeding_nav_all_one else R.string.breeding_nav_all_other, count)) { open("crosses") }
                val lotText = if (book.lots.isEmpty()) stringResource(R.string.breeding_nav_no_lots)
                    else stringResource(if (lots == 1) R.string.breeding_nav_lots_one else R.string.breeding_nav_lots_other, lots)
                NavLine(lotText) { open("seedlots") }
                NavLine(stringResource(if (pollen == 1) R.string.breeding_nav_pollen_one else R.string.breeding_nav_pollen_other, pollen)) { open("pollen") }
            }
        }
    }
}
