package app.stikling.wishes

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.wishes.WishFallbacks
import app.stikling.core.wishes.WishScreenData
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/**
 * Holds the wishlist through a turn of the phone. The reading and writing is in [WishSession];
 * this connects it to the screen. One save runs at a time, so a second tap does nothing. A new
 * revision of the collection reads again without clearing what is on the screen.
 */
internal class WishlistViewModel(application: Application) : AndroidViewModel(application) {
    private val app get() = getApplication<StiklingApplication>()

    var clock: Clock = Clock.System

    /** The last data that was read, kept while a new read is under way. */
    var data by mutableStateOf<WishScreenData?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var saveError by mutableStateOf(false)
        private set

    private var session: WishSession? = null
    private var owner: ActiveRecords? = null

    fun load(view: CollectionView, language: String, fallbacks: WishFallbacks) {
        viewModelScope.launch {
            try {
                val active = app.sync.state.value.active?.takeIf { it.space == view.space } ?: return@launch
                if (owner != active) {
                    owner = active
                    session = WishSession(
                        app.records.open(), active, clock, TimeZone.currentSystemDefault(),
                        isCurrent = { app.sync.state.value.active == active },
                        saved = { app.sync.localWrite(active) },
                    )
                }
                val loaded = withContext(Dispatchers.Default) { session!!.load(language, fallbacks) }
                data = loaded
                failed = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log(error)
                // What was read before stays, since the next revision reads the records again anyway
                failed = data == null
            }
        }
    }

    fun putBack(id: String, view: CollectionView, language: String, fallbacks: WishFallbacks) {
        val session = session ?: return
        if (busy) return
        busy = true
        saveError = false
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.putBack(id) }
                load(view, language, fallbacks)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: WishGoneException) {
                load(view, language, fallbacks)
            } catch (error: Exception) {
                log(error)
                saveError = true
            } finally {
                busy = false
            }
        }
    }

    // Only the type and where it was thrown: a message can quote a record.
    private fun log(error: Exception) {
        Log.e("Wishlist", "A wish failed: ${error.javaClass.name}\n${error.stackTrace.joinToString("\n")}")
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { WishlistViewModel(checkNotNull(this[APPLICATION_KEY])) }
        }
    }
}
