package app.stikling.identify

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.model.Plant
import app.stikling.core.model.Subject
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.isDeleted
import app.stikling.core.model.RecordReader
import kotlinx.datetime.TimeZone
import kotlinx.coroutines.CancellationException

/** The button under a missing or unsure name on a page, or null. Call it outside the page's lists, as [identification]. */
@Composable
internal fun profileIdentification(subject: Subject, parentId: String? = null): (@Composable () -> Unit)? {
    if (!subject.genus.isNullOrBlank() && subject.nameQualifier == null) return null
    val app = LocalContext.current.applicationContext as? StiklingApplication ?: return null
    val view by app.collectionView.collectAsStateWithLifecycle()
    if (subject.genus.isNullOrBlank() && parentId != null) {
        val known by produceState(true, parentId, view) {
            value = try {
                val parent = app.records.open().find(RecordKey(view.space, "plants", parentId))
                // A deleted parent stays on the phone for a while, but no name comes from it
                val plant = parent?.takeUnless { it.isDeleted() }?.let { RecordReader(TimeZone.currentSystemDefault()).decode<Plant>(it.data) }
                !plant?.genus.isNullOrBlank()
            } catch (e: CancellationException) { throw e } catch (_: Exception) { true }
        }
        if (known) return null
    }
    val type = if (subject is Plant) SubjectType.Plant else SubjectType.Propagation
    return identification(subject.id, type, save = { active, opened, suggestion ->
        saveIdentified(app.records.open(), active, opened, suggestion.genus, suggestion.species) {
            app.sync.state.value.active == active
        }
        app.sync.localWrite(active)
    })
}
