package app.stikling.catalogue

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.viewModelScope
import app.stikling.edits.FormQuestion
import app.stikling.core.edits.AskFirst
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.feeds.FeedCatalogue
import app.stikling.core.feeds.FeedScreenLabels
import app.stikling.core.storage.RecordStore
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject

internal data class GardenOwner(val active: ActiveRecords,val page: FeedCatalogue)
internal enum class Trouble { Read, Save, Gone, Changed, LegacyIngredientRows }

internal class GardenModel(application: Application) : AndroidViewModel(application) {
    companion object {
        val Factory = viewModelFactory { initializer { GardenModel(checkNotNull(this[APPLICATION_KEY])) } }
    }

    private val app get() = getApplication<StiklingApplication>()
    var openStore: suspend () -> RecordStore = { app.records.open() }
    val question = FormQuestion()
    var now: Clock = Clock.System
    private var reading: Job? = null
    private var readingSeq = 0L
    private var writing: GardenOwner? by mutableStateOf(null)
    private var result: Pair<GardenOwner,GardenData>? by mutableStateOf(null)
    private var error: Pair<GardenOwner,Trouble>? by mutableStateOf(null)
    private var receipt: Pair<GardenOwner,String>? by mutableStateOf(null)
    private var next: JsonObject? = null
    fun nextSheet(owner: GardenOwner, request: String) = next.takeIf { saved(owner) == request }
    fun data(owner: GardenOwner) = result?.takeIf { it.first == owner }?.second
    fun trouble(owner: GardenOwner) = error?.takeIf { it.first == owner }?.second
    fun saving(owner: GardenOwner) = writing == owner
    fun saved(owner: GardenOwner) = receipt?.takeIf { it.first == owner }?.second
    fun clear(owner: GardenOwner) { if (error?.first == owner) error = null }
    fun acknowledge(owner: GardenOwner) { if (receipt?.first == owner) { receipt = null; next = null } }

    var activeOwner: () -> ActiveRecords? = { app.sync.state.value.active }
    private fun live(owner: GardenOwner) = activeOwner() == owner.active
    private suspend fun session(owner: GardenOwner): GardenSession {
        check(live(owner))
        val db = openStore()
        check(live(owner)) // Opening a different account while storage was suspended invalidates this request.
        return GardenSession(owner.active,db,now,TimeZone.currentSystemDefault(),{ live(owner) },{ app.sync.localWrite(owner.active) })
    }

    fun load(owner: GardenOwner, language: String, labels: FeedScreenLabels, soilNames: List<String>) {
        val seq = ++readingSeq
        reading?.cancel()
        reading = viewModelScope.launch {
            try {
                val session = session(owner)
                val page = withContext(Dispatchers.Default) { session.load(owner.page,language,labels,soilNames) }
                if (live(owner) && seq == readingSeq) {
                    result = owner to page
                    if (trouble(owner) == Trouble.Read) clear(owner)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (live(owner) && seq == readingSeq) error = owner to Trouble.Read }
        }
    }
    fun write(owner: GardenOwner, request: String, operation: suspend GardenSession.() -> Unit) {
        writeForStock(owner,request) { operation(); null }
    }

    fun writeForStock(owner: GardenOwner, request: String, operation: suspend GardenSession.() -> JsonObject?) {
        if (writing != null || !live(owner) || !owner.active.canEdit) return
        writing = owner; clear(owner); acknowledge(owner)
        viewModelScope.launch {
            try {
                val session = session(owner)
                val sheet = withContext(Dispatchers.Default) { session.operation() }
                if (live(owner)) { next = sheet; receipt = owner to request }
            } catch (e: CancellationException) { throw e }
            catch (e: AskFirst) {
                if (live(owner) && question.form == request) question.ask(e.question)
            }
            catch (e: Exception) {
                if (live(owner)) error = owner to when (e) {
                    is GardenGone -> Trouble.Gone
                    is GardenChanged -> Trouble.Changed
                    is app.stikling.core.edits.EditsDontFit ->
                        when {
                            "LegacyIngredientRows" in e.reasons -> Trouble.LegacyIngredientRows
                            "RowsChanged" in e.reasons -> Trouble.Changed
                            else -> Trouble.Save
                        }
                    else -> Trouble.Save
                }
            } finally { writing = null }
        }
    }
}
