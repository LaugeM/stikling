package app.stikling.search

import app.stikling.core.search.SearchCatalog
import app.stikling.core.search.SearchLoader
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchSessionTest {
    private val spaceA = RecordSpace(RecordOwner.Collection, "space-a")
    private val spaceB = RecordSpace(RecordOwner.Collection, "space-b")

    private suspend fun catalog(space: RecordSpace, vararg plants: Pair<Int, String>): SearchCatalog {
        val store = MemoryRecordStore()
        store.saveLocal(plants.map { (n, name) ->
            val id = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
            RawRecord.read(space, "plants", """{"id":"$id","nickname":"$name"}""")
        })
        return SearchLoader(store, space, TimeZone.UTC).load("en")
    }

    @Test
    fun dropsAnswersToAnOlderQueryWhenANewerOneFinishesFirst() = runTest {
        val worker = StandardTestDispatcher(testScheduler)
        val slowFirst = CompletableDeferred<Unit>()
        val firstStarted = CompletableDeferred<Unit>()
        val loaded = catalog(spaceA, 1 to "Monstera", 2 to "Mint")

        val session = SearchSession(this, work = worker) { cat, query ->
            if (query == "m") {
                firstStarted.complete(Unit)
                slowFirst.await()
            }
            cat.index.find(query)
        }

        session.load(spaceA, "") { loaded }
        advanceUntilIdle()

        session.search("m")
        firstStarted.await()
        // A newer query arrives before the slow one finishes.
        session.search("mint")
        advanceUntilIdle()
        assertEquals(listOf("Mint"), session.state.value.results.plants.map { it.title })
        assertFalse(session.state.value.searching)

        // Completing the stale search must never overwrite the newer answer.
        slowFirst.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("Mint"), session.state.value.results.plants.map { it.title })
    }

    @Test
    fun dropsAnEarlierCollectionLoadAfterSwitchingCollections() = runTest {
        val worker = StandardTestDispatcher(testScheduler)
        val slowA = CompletableDeferred<SearchCatalog>()
        val loadedA = catalog(spaceA, 1 to "Aloe")
        val loadedB = catalog(spaceB, 2 to "Basil")

        val session = SearchSession(this, work = worker)
        session.load(spaceA, "a") { slowA.await() }
        session.load(spaceB, "b") { loadedB }
        advanceUntilIdle()
        assertEquals(listOf("Basil"), session.state.value.results.plants.map { it.title })

        slowA.complete(loadedA)
        advanceUntilIdle()
        assertEquals(listOf("Basil"), session.state.value.results.plants.map { it.title })
    }

    @Test
    fun noOldRowCanBeOpenedWhileTheNewQueryFindsNothing() = runTest {
        val worker = StandardTestDispatcher(testScheduler)
        val loaded = catalog(spaceA, 1 to "Aloe")
        val session = SearchSession(this, work = worker)
        session.load(spaceA, "aloe") { loaded }
        advanceUntilIdle()
        assertEquals(listOf("Aloe"), session.state.value.results.plants.map { it.title })

        session.search("zznohit")
        assertTrue(session.state.value.searching)
        assertTrue(session.state.value.results.isEmpty)
        advanceUntilIdle()
        assertFalse(session.state.value.searching)
        assertTrue(session.state.value.results.isEmpty)
    }

    @Test
    fun aQueryAlreadyRunningWhenTheIndexIsReplacedCannotBringTheOldHitsBack() = runTest {
        val worker = StandardTestDispatcher(testScheduler)
        val old = catalog(spaceA, 1 to "Aloe old")
        val newer = catalog(spaceA, 1 to "Aloe new")
        val releaseLoad = CompletableDeferred<Unit>()
        val startedOldFind = CompletableDeferred<Unit>()
        val releaseOldFind = CompletableDeferred<Unit>()
        val session = SearchSession(this, work = worker) { catalog, query ->
            if (catalog === old && query == "aloe") {
                startedOldFind.complete(Unit)
                releaseOldFind.await()
            }
            catalog.index.find(query)
        }
        session.load(spaceA, "") { old }
        advanceUntilIdle()
        session.load(spaceA, "") { releaseLoad.await(); newer }
        session.search("aloe")
        startedOldFind.await()

        releaseLoad.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("Aloe new"), session.state.value.results.plants.map { it.title })
        releaseOldFind.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("Aloe new"), session.state.value.results.plants.map { it.title })
    }

    @Test
    fun reportsDatabaseFailureAndRunsTheTypedQueryOnRetry() = runTest {
        val worker = StandardTestDispatcher(testScheduler)
        val loaded = catalog(spaceA, 1 to "Fern")
        val session = SearchSession(this, work = worker)

        session.load(spaceA, "fern") { throw IllegalStateException("disk full") }
        advanceUntilIdle()
        assertTrue(session.state.value.load is SearchLoadState.Failed)
        assertTrue(session.state.value.results.isEmpty)

        session.load(spaceA, "fern") { loaded }
        advanceUntilIdle()
        assertTrue(session.state.value.load is SearchLoadState.Ready)
        assertEquals(listOf("Fern"), session.state.value.results.plants.map { it.title })
    }
}
