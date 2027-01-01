package app.stikling.edits

import android.util.Log
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.care.NotLoggedStretch
import app.stikling.core.edits.NotLoggedEdits
import app.stikling.core.edits.NotLoggedResult
import app.stikling.core.storage.RecordKey
import app.stikling.core.today.WriteContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlin.time.Clock

/** Bound to the collection/role that opened this page. No resurrection, history row, or new record. */
internal suspend fun StiklingApplication.changeNotLogged(
    active: ActiveRecords, plantId: String, opened: NotLoggedStretch, wanted: NotLoggedStretch,
): NotLoggedResult = withContext(Dispatchers.IO) {
    val store = records.open()
    val key = RecordKey(active.space, "plants", plantId)
    val result = store.withPullLock {
        val ctx = WriteContext(active.space, Clock.System.now(), TimeZone.currentSystemDefault(), active.personId) {
            error("Changing dates creates no records")
        }
        NotLoggedEdits.change(key, opened, wanted, ctx, { active.canEdit && active == sync.state.value.active },
            store::find) { before, after, guard ->
            store.saveRestore(listOf(after), mapOf(key to before), checkActive = guard)
        }
    }
    if (result == NotLoggedResult.Saved) {
        // The row and its pending mark are durable. A refresh/scheduling error is not a failed save.
        try { sync.localWrite(active) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Log.w("NotLogged", "Post-save refresh failed: ${e.javaClass.simpleName}") }
    }
    result
}
