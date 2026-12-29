package app.stikling.photos

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeleted
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Says on Today that photos didn't come along when the app was stopped, or that they couldn't be added. A tap opens the
 * plant or propagation they were for, as [onOpen] gets it for the shared pages, or Add photos when they wait there or
 * there isn't one to open.
 */
@Composable
internal fun MissingPhotosCard(app: StiklingApplication, active: ActiveRecords?, onOpen: (String) -> Unit, onAddPhotos: () -> Unit) {
    val state by app.photos.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { app.photos.load() }
    val missing = state.missing
    if (missing.isEmpty()) return
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 16.dp).clip(RoundedCornerShape(12.dp)).background(colors.primaryContainer),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier.weight(1f).clickable(role = Role.Button) {
                scope.launch {
                    val page = try {
                        // Only someone who can add photos finds the line on the page too
                        active?.takeIf { it.canLog }?.let { missing.pageIn(app.records.open(), it.space) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (page != null) onOpen(page) else onAddPhotos()
                }
            }.padding(12.dp),
        ) {
            Text(missingPhotosText(missing, waitingHere = false), color = colors.onPrimaryContainer)
            Text(stringResource(R.string.photos_title), style = MaterialTheme.typography.titleMedium)
        }
        TextButton({ app.photos.missingSeen(missing) }, Modifier.heightIn(min = 48.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = colors.onPrimaryContainer)) { Text(stringResource(R.string.act_close)) }
    }
}

/**
 * The page of the one plant or propagation all of these were for, when it is in [space] and none of them wait under Add
 * photos. It keeps its id when a form saves it and when signing in moves it.
 */
internal suspend fun List<MissingPhotos>.pageIn(store: RecordStore, space: RecordSpace): String? = withContext(Dispatchers.Default) {
    if (any { it.failure != null || it.again || it.target?.type == SubjectType.Wish || it.target?.type == SubjectType.Pot || it.target?.type == SubjectType.Place }) return@withContext null
    val (kind, id) = map { one -> one.target?.key?.let { it.kind to it.id } }.distinct().singleOrNull() ?: return@withContext null
    val record = store.find(RecordKey(space, kind, id)) ?: return@withContext null
    if (record.isDeleted()) null
    else if (first().target?.type == SubjectType.Propagation) "propagation:$id" else "plant:$id"
}
