package app.stikling.dictionary

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.dictionary.DictionaryBrowser
import app.stikling.core.dictionary.NameNotes
import app.stikling.core.dictionary.NoteName
import app.stikling.core.dictionary.OpenedNote
import app.stikling.core.dictionary.OwnNames
import app.stikling.core.dictionary.RegionBook
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.PlantDictionary
import app.stikling.core.names.namesInUse
import app.stikling.core.settings.EverydayNameLanguage
import app.stikling.core.settings.SettingsReader
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.latestSettings
import app.stikling.core.today.WriteContext
import app.stikling.core.wishes.WishFallbacks
import app.stikling.edits.FormQuestion
import app.stikling.storage.saveWrites
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** The language the everyday names are shown in: the one chosen in the settings, or else [appLanguage]. */
internal suspend fun RecordStore.everydayLanguage(active: ActiveRecords, appLanguage: String, zone: TimeZone): String =
    when (SettingsReader(latestSettings(active.person, zone)?.data).choice("everydayNames", EverydayNameLanguage.entries)) {
        EverydayNameLanguage.English -> "en"
        EverydayNameLanguage.Danish -> "da"
        null -> appLanguage
    }

/** Reads and saves the person's own note on a name. */
internal class NoteSession(
    private val store: RecordStore, private val active: ActiveRecords, private val isCurrent: () -> Boolean,
    private val saved: () -> Unit, private val clock: Clock = Clock.System,
    private val zone: TimeZone = TimeZone.currentSystemDefault(), private val newId: () -> String = { Uuid.random().toString() },
) {
    private val notes = NameNotes(store, active.space)

    suspend fun read(name: NoteName) = OpenedNote.of(name, notes.stored(name))

    /** Compared with what is stored at that moment, under the lock the sync takes. Stops with [AskFirst] when it was changed. */
    suspend fun save(opened: OpenedNote, typed: String, answers: EditAnswers) {
        check(active.canEdit && isCurrent())
        store.saveWrites(isCurrent, saved) {
            val context = WriteContext(active.space, clock.now(), zone, active.personId, newId)
            NameNotes.save(notes.stored(opened.name), opened, typed, answers, context, CollectionRole.Editor) to Unit
        }
    }
}

/**
 * What the pages of the dictionary share for one collection. The names come first and then what the person has of them, so
 * a list is on the screen before the big files are read. Where the species grow wild and what the search needs are only
 * read when a page asks for them, and are let go of while the app is in the background. All of it goes a moment after the
 * last page of the dictionary was left.
 */
internal class DictionaryViewModel(application: Application) : AndroidViewModel(application) {
    private val app get() = getApplication<StiklingApplication>()
    var openStore: suspend () -> RecordStore = { app.records.open() }

    /** Null until it is read. It is empty when it couldn't be. */
    var browser by mutableStateOf<DictionaryBrowser?>(null)
        private set
    var names by mutableStateOf<PlantDictionary?>(null)
        private set
    var own by mutableStateOf<OwnNames?>(null)
        private set
    var ownFailed by mutableStateOf(false)
        private set
    var regions by mutableStateOf<RegionBook?>(null)
        private set
    var suggester by mutableStateOf<NameSuggester?>(null)
        private set

    /** The notes read so far. A name that isn't here isn't known yet, which is not the same as having no note. */
    val notes = mutableStateMapOf<NoteName, OpenedNote>()
    var failedNote by mutableStateOf<NoteName?>(null)
        private set

    /** The form that is being saved, saved or couldn't be. */
    var busy by mutableStateOf(false)
        private set
    var savedForm by mutableStateOf<String?>(null)
        private set
    var failedForm by mutableStateOf<String?>(null)
        private set
    val question = FormQuestion()

    private var loading: Job? = null
    private var loaded: List<Any>? = null
    private var pages = 0
    private var leaving: Job? = null

    /** How the search is made ready, known once the names are read. */
    private var newSuggester: (suspend () -> NameSuggester)? = null
    private var readingSuggester: Job? = null
    private var readingRegions: Job? = null
    private var searchWanted = false
    private var regionsWanted = false
    private var started = 0
    private var stopped = false
    private var stopping: Job? = null

    private fun current(active: ActiveRecords) = app.sync.state.value.active == active

    /** Every page asks for this when it opens. It is only read again when the [revision] of the collection is another one. */
    fun load(active: ActiveRecords, revision: Long, language: String, labels: WishFallbacks) {
        val wanted = listOf(active, revision, language)
        if (wanted == loaded) return
        loaded = wanted
        loading?.cancel()
        loading = viewModelScope.launch {
            val zone = TimeZone.currentSystemDefault()
            val opened = attempt { openStore().let { it to it.everydayLanguage(active, language, zone) } }
            val everyday = opened?.second ?: language
            val read = app.names.browser(everyday)
            // An open page keeps the names it has when they can't be read again
            if (!read.isEmpty || browser == null) browser = read
            val dictionary = if (read.isEmpty) names ?: return@launch else app.names.dictionary().also { names = it }
            val store = opened?.first
            val mine = if (store == null) null
                else attempt { withContext(Dispatchers.Default) { OwnNames.load(store, active.space, dictionary, language, labels) } }
            if (!current(active)) return@launch
            // What was read before stays when a later reading fails
            if (mine != null) own = mine
            ownFailed = mine == null
            val used = store?.let { attempt { withContext(Dispatchers.Default) { it.namesInUse(active.space) } } }.orEmpty()
            newSuggester = {
                val index = app.names.searchIndex(everyday)
                withContext(Dispatchers.Default) { NameSuggester(dictionary, used, index) }
            }
            // The one there is stays until the new one is ready
            readingSuggester?.cancel()
            readingSuggester = null
            readMore(again = true)
        }
    }

    /** A page shows where species grow wild. */
    fun wantRegions() {
        regionsWanted = true
        readMore()
    }

    /** Something is typed in the search. */
    fun wantSearch() {
        searchWanted = true
        readMore()
    }

    private fun readMore(again: Boolean = false) {
        if (stopped) return
        if (regionsWanted && regions == null && readingRegions?.isActive != true)
            readingRegions = viewModelScope.launch { regions = app.names.regions() }
        val make = newSuggester ?: return
        if (searchWanted && (again || suggester == null) && readingSuggester?.isActive != true)
            readingSuggester = viewModelScope.launch { suggester = make() }
    }

    /** The app is on the screen. */
    fun start() {
        started++
        stopping?.cancel()
        stopped = false
        readMore()
    }

    /** The app went to the background, or the phone is being turned. The names stay, since the open page stands on them. */
    fun stop() {
        started--
        stopping?.cancel()
        stopping = viewModelScope.launch {
            delay(5_000)
            if (started > 0) return@launch
            stopped = true
            forgetMore()
        }
    }

    private fun forgetMore() {
        readingRegions?.cancel()
        readingSuggester?.cancel()
        regions = null
        app.names.forgetRegions()
        suggester = null
    }

    /** Forgets that it was read, so [load] reads it again. */
    fun retry() {
        loaded = null
        browser = browser?.takeUnless { it.isEmpty }
        ownFailed = false
    }

    fun loadNote(active: ActiveRecords, name: NoteName) {
        viewModelScope.launch {
            val note = attempt { withContext(Dispatchers.Default) { session(openStore(), active).read(name) } }
            if (note != null) notes[name] = note
            failedNote = if (note == null) name else failedNote.takeIf { it != name }
        }
    }

    fun startForm(form: String) {
        question.opened(form)
        savedForm = null
        failedForm = null
    }

    /** One save runs at a time, so a second tap does nothing. */
    fun save(active: ActiveRecords, form: String, opened: OpenedNote, typed: String) {
        if (busy || !active.canEdit || !current(active)) return
        busy = true
        failedForm = null
        viewModelScope.launch {
            try {
                val answers = question.answers
                val stored = withContext(Dispatchers.Default) {
                    val session = session(openStore(), active)
                    session.save(opened, typed, answers)
                    // It is saved, whether or not it can be read again. The next reading of the collection reads it too.
                    attempt { session.read(opened.name) }
                }
                if (stored == null) notes.remove(opened.name) else notes[opened.name] = stored
                failedNote = opened.name.takeIf { stored == null }
                question.clear()
                savedForm = form
            } catch (asked: AskFirst) {
                question.ask(asked.question)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("Dictionary", "Couldn't save a note", e)
                failedForm = form
            } finally {
                busy = false
            }
        }
    }

    /** A page of the dictionary is on the screen. */
    fun enter() {
        pages++
        leaving?.cancel()
    }

    /** The page closed. Another one may be about to open, and turning the phone also closes it for a moment. */
    fun leave() {
        pages--
        leaving?.cancel()
        leaving = viewModelScope.launch {
            delay(5_000)
            // A note that is being saved is finished first
            while (busy) delay(1_000)
            if (pages > 0) return@launch
            loading?.cancel()
            loaded = null
            browser = null
            names = null
            own = null
            newSuggester = null
            searchWanted = false
            regionsWanted = false
            forgetMore()
            notes.clear()
        }
    }

    private fun session(store: RecordStore, active: ActiveRecords) =
        NoteSession(store, active, isCurrent = { current(active) }, saved = { app.sync.localWrite(active) })

    private suspend fun <T : Any> attempt(read: suspend () -> T): T? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("Dictionary", "Couldn't read the collection", e)
        null
    }

    companion object {
        val Factory = viewModelFactory { initializer { DictionaryViewModel(checkNotNull(this[APPLICATION_KEY])) } }
    }
}
