package app.stikling.quickadd

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.core.quickadd.QuickPlant
import app.stikling.moving.*
import app.stikling.problems.*
import kotlinx.coroutines.*

@Composable
internal fun QuickAddScreen(view: CollectionView, parent: Int, back: () -> Unit, done: () -> Unit) {
    TransferHost(view, "quick-add", "QuickAdd", parent, true, back) { session, words, root ->
        val batch = remember(session) { QuickBatch(session, quickFile(root, session)) }
        var draft by remember(batch) { mutableStateOf<QuickDraft?>(null) }
        var rooms by remember(batch) { mutableStateOf(emptyList<String>()) }
        var attempt by remember { mutableIntStateOf(0) }
        var failed by remember { mutableStateOf(false) }
        var unreadable by remember(batch) { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        BackHandler(busy) {}
        LaunchedEffect(batch, attempt) {
            failed = false
            draft = null
            unreadable = false
            try {
                draft = withContext(Dispatchers.IO) { batch.restore() }
            } catch (_: kotlinx.serialization.SerializationException) {
                unreadable = true
                failed = true
            } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
        }
        LaunchedEffect(batch, view.revision, attempt) {
            try {
                rooms = withContext(Dispatchers.IO) {
                    val places = batch.places()
                    places.currentRooms.flatMap { room ->
                        listOf(room.name) + places.spotsIn(room.id).mapNotNull { places.nameOf(it.id) }
                    }.sorted()
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
        }
        if (failed) {
            ErrorLine(stringResource(R.string.quick_failed))
            TButton(words.get("Retry"), !busy) { attempt++ }
            if (unreadable) TButton(stringResource(R.string.quick_discard), !busy) {
                try { batch.discard(); attempt++ } catch (_: Exception) { failed = true }
            }
        }
        val current = draft ?: return@TransferHost
        fun change(next: QuickDraft) {
            if (busy) return
            try { batch.edit(next); draft = next; failed = false }
            catch (_: Exception) { failed = true }
        }
        var preview by remember(batch, current.text, current.removed, view.revision, attempt) {
            mutableStateOf<List<QuickPlant>?>(null)
        }
        LaunchedEffect(batch, current.text, current.removed, view.revision, attempt) {
            try { preview = withContext(Dispatchers.Default) { batch.preview(current) } }
            catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
        }
        Muted(stringResource(R.string.quick_hint))
        OutlinedTextField(current.text, { change(current.copy(text = it, removed = emptySet())) },
            Modifier.fillMaxWidth(), enabled = !busy, minLines = 5,
            label = { Text(stringResource(R.string.quick_names)) },
            placeholder = { Text(stringResource(R.string.quick_placeholder)) })
        OutlinedTextField(current.room, { change(current.copy(room = it)) }, Modifier.fillMaxWidth(),
            enabled = !busy, singleLine = true, label = { Text(stringResource(R.string.ci_room)) })
        Muted(stringResource(R.string.quick_roomhint))
        if (rooms.isNotEmpty()) {
            Choice(stringResource(R.string.quick_pick), current.room, rooms.map { it to it }) {
                change(current.copy(room = it))
            }
        }
        val rows = preview.orEmpty()
        val label = when (rows.size) {
            0 -> stringResource(R.string.quick_add)
            1 -> stringResource(R.string.quick_add_one, 1)
            else -> stringResource(R.string.quick_add_other, rows.size)
        }
        TPrimary(label, rows.isNotEmpty() && !busy) {
            if (!busy && current == draft) {
                busy = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { batch.save(current, rows) }
                        done()
                    } catch (e: CancellationException) { throw e } catch (_: Exception) {
                        // A storage error can arrive after commit. Recheck the receipt before allowing edits.
                        draft = null
                        failed = true
                    }
                    finally { busy = false }
                }
            }
        }
        TButton(stringResource(R.string.cancel), !busy) {
            try { batch.discard(); back() } catch (_: Exception) { failed = true }
        }
        rows.forEach { row ->
            Panel {
                Body(row.name)
                row.everyday?.let { Muted(it) }
                row.notes?.let { Muted(it) }
                if (row.alreadyHave) Muted(stringResource(R.string.quick_havethis))
                QuietButton(stringResource(R.string.quick_remove, row.name), !busy,
                    { change(current.copy(removed = current.removed + row.index)) })
            }
        }
    }
}
