package app.stikling.search

import app.stikling.core.search.SearchCatalog
import app.stikling.core.search.SearchResults
import app.stikling.core.storage.RecordSpace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface SearchLoadState {
    data object Loading : SearchLoadState
    data object Failed : SearchLoadState
    data class Ready(val catalog: SearchCatalog) : SearchLoadState
}

internal data class SearchUiState(
    val load: SearchLoadState = SearchLoadState.Loading,
    val results: SearchResults = SearchResults.Empty,
    val searching: Boolean = false,
)

/**
 * Loads the open collection's search index and runs each search off the main thread. Answers to an
 * older query or an earlier collection are dropped before they can overwrite newer state.
 */
internal class SearchSession(
    private val scope: CoroutineScope,
    private val work: CoroutineDispatcher = Dispatchers.Default,
    private val runFind: suspend (SearchCatalog, String) -> SearchResults = { catalog, query ->
        catalog.index.find(query)
    },
) {
    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private var currentSpace: RecordSpace? = null
    private var catalog: SearchCatalog? = null
    private var latestQuery: String = ""
    private var loadGeneration: Long = 0
    private var searchGeneration: Long = 0
    private var loadJob: Job? = null
    private var searchJob: Job? = null

    fun load(space: RecordSpace, query: String, read: suspend () -> SearchCatalog) {
        loadJob?.cancel()
        searchJob?.cancel()
        latestQuery = query
        val generation = ++loadGeneration
        val switched = currentSpace != space
        currentSpace = space
        if (switched) {
            catalog = null
            _state.value = SearchUiState(load = SearchLoadState.Loading)
        } else if (catalog == null) {
            _state.value = _state.value.copy(load = SearchLoadState.Loading, searching = false)
        }
        loadJob = scope.launch {
            try {
                val loaded = withContext(work) { read() }
                ensureActive()
                val queryAtStart = latestQuery
                val initial = if (queryAtStart.isBlank()) {
                    SearchResults.Empty
                } else {
                    withContext(work) { runFind(loaded, queryAtStart) }
                }
                ensureActive()
                if (generation != loadGeneration || currentSpace != space) return@launch
                catalog = loaded
                if (latestQuery == queryAtStart) {
                    _state.value = SearchUiState(load = SearchLoadState.Ready(loaded), results = initial, searching = false)
                } else {
                    _state.value = SearchUiState(load = SearchLoadState.Ready(loaded), results = SearchResults.Empty, searching = true)
                    search(latestQuery)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation != loadGeneration || currentSpace != space) return@launch
                catalog = null
                _state.value = SearchUiState(load = SearchLoadState.Failed, results = SearchResults.Empty, searching = false)
            }
        }
    }

    fun search(query: String) {
        latestQuery = query
        searchJob?.cancel()
        val generation = ++searchGeneration
        val activeLoad = loadGeneration
        val loaded = catalog
        if (loaded == null) {
            if (query.isBlank()) {
                _state.value = _state.value.copy(results = SearchResults.Empty, searching = false)
            }
            return
        }
        if (query.isBlank()) {
            _state.value = _state.value.copy(results = SearchResults.Empty, searching = false)
            return
        }
        // A hit for the previous text must not open while the new query is still running.
        _state.value = _state.value.copy(results = SearchResults.Empty, searching = true)
        searchJob = scope.launch {
            val found = withContext(work) { runFind(loaded, query) }
            ensureActive()
            // A query can start on the old index while this same collection is being reloaded.
            if (generation != searchGeneration || activeLoad != loadGeneration || catalog !== loaded) return@launch
            _state.value = _state.value.copy(results = found, searching = false)
        }
    }
}
