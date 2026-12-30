package app.stikling.round

import android.os.Bundle
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.StiklingApplication
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.sync.CollectionRole
import app.stikling.plants.SaveProblem
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlin.time.Duration.Companion.days
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OnePlantViewModelTest {
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }

    @After
    fun closeTheStore() = runBlocking { app.records.close() }

    private fun OnePlantViewModel.waitFor(what: (OnePlantUi) -> Boolean): OnePlantUi {
        val deadline = System.currentTimeMillis() + 20_000
        while (!what(state.value) && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        return state.value
    }

    @Test
    fun aCollectionWithNoPlantsSaysThereAreNoneToLookAtYet() {
        // The reading is held, or it can be over before the view model is made.
        val opening = CompletableDeferred<Unit>()
        val viewModel = OnePlantViewModel(app, clock, openStore = {
            opening.await()
            app.records.open()
        })
        assertEquals(OnePlantUi.Loading, viewModel.state.value)
        opening.complete(Unit)

        val empty = viewModel.waitFor { it is OnePlantUi.Empty } as OnePlantUi.Empty

        assertEquals("There are no plants to look at yet.", empty.message)
    }

    @Test
    fun theFlaggedPlantShowsFirstAndAnswersWriteToTheAppsStore() {
        runBlocking {
            val store = app.records.open()
            store.put("plants", """{"id":"${id(1)}","nickname":"Fern","attention":{"reason":"Drooping","since":"${day(-3)}"}}""")
            store.put("plants", """{"id":"${id(2)}","genus":"monstera","species":"deliciosa"}""")
        }
        val viewModel = OnePlantViewModel(app, clock)

        val shown = viewModel.waitFor { it is OnePlantUi.Showing } as OnePlantUi.Showing
        assertEquals("Fern", shown.name)
        assertEquals("Drooping", shown.flag)
        assertEquals("Watered", shown.waterLabel)

        viewModel.lookedOver()
        val looked = viewModel.waitFor { it is OnePlantUi.Showing && it.lookedOver && !it.busy } as OnePlantUi.Showing
        assertEquals("Fern", looked.name)
        val entries = runBlocking { app.records.open().list(MainSpaces.collection, "timeline") }
        assertEquals(1, entries.size)

        viewModel.oneMore()
        val next = viewModel.waitFor { it is OnePlantUi.Showing && it.name != "Fern" && !it.busy } as OnePlantUi.Showing
        assertEquals("Monstera deliciosa", next.name)
        assertTrue(next.italicName)

        viewModel.oneMore()
        val all = viewModel.waitFor { it is OnePlantUi.Empty } as OnePlantUi.Empty
        assertEquals("That was every plant.", all.message)
    }

    @Test
    fun aHelperIsNotOfferedLookedOverButAnEditorIs() {
        val helper = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
        val editor = ActiveRecords(Login(null), id(98), id(96), CollectionRole.Editor)
        runBlocking {
            val store = app.records.open()
            for (who in listOf(helper, editor)) {
                store.saveLocal(listOf(TodayRecords.record("plants", """{"id":"${id(1)}","nickname":"Fern"}""", who.space)))
            }
        }

        val forHelper = OnePlantViewModel(app, clock, helper).waitFor { it is OnePlantUi.Showing } as OnePlantUi.Showing
        val forEditor = OnePlantViewModel(app, clock, editor).waitFor { it is OnePlantUi.Showing } as OnePlantUi.Showing

        assertEquals(false, forHelper.canLookOver)
        assertEquals(true, forEditor.canLookOver)
    }

    @Test
    fun awayTimeSaysSo() {
        runBlocking {
            val store = app.records.open()
            store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
            store.put("awayStretches", """{"id":"${id(70)}","from":"${day(-1)}","until":"${day(3)}","kind":"Away"}""")
        }
        val viewModel = OnePlantViewModel(app, clock)

        val empty = viewModel.waitFor { it is OnePlantUi.Empty } as OnePlantUi.Empty

        assertEquals("You're away, so there's nothing to look at.", empty.message)
    }

    @Test
    fun aNoteIsSavedOnceAndWhatWasTypedSurvivesAndroidStoppingTheApp() {
        runBlocking {
            app.records.open().put("plants", """{"id":"${id(1)}","nickname":"Fern"}""", """{"id":"${id(2)}","nickname":"Ivy"}""")
        }
        val before = SavedStateHandle()
        val first = OnePlantViewModel(app, clock, savedState = before)
        first.waitFor { it is OnePlantUi.Showing }
        first.oneMore()
        first.waitFor { it is OnePlantUi.Showing && it.name == "Ivy" && !it.busy }
        first.draft.start(id(2))
        first.draft.note = first.draft.note!!.copy(text = "New leaf")

        @Suppress("RestrictedApi")
        val stopped: Bundle = before.savedStateProvider().saveState()
        @Suppress("RestrictedApi")
        val second = OnePlantViewModel(app, clock, savedState = SavedStateHandle.createHandle(stopped, null))
        assertEquals("New leaf", second.draft.of(id(2))?.text)
        assertTrue(second.draft.open)
        second.waitFor { it is OnePlantUi.Showing && it.name == "Ivy" }

        val note = second.draft.note!!
        second.addNote(note)
        second.addNote(note)
        second.waitFor { it is OnePlantUi.Showing && it.noted && !it.busy }
        second.waitFor { second.draft.note == null }

        assertEquals(null, second.draft.note)
        assertEquals(false, second.draft.open)
        assertEquals(1, runBlocking { app.records.open().list(MainSpaces.collection, "timeline") }.size)
    }

    @Test
    fun goingIntoANewDayReopensTodaysWateringWithoutLosingTheNoteDraft() {
        var moment = TodayRecords.now
        val moving = object : Clock { override fun now() = moment }
        runBlocking { app.records.open().put("plants", """{"id":"${id(1)}","nickname":"Night fern"}""") }
        val model = OnePlantViewModel(app, moving)
        model.waitFor { it is OnePlantUi.Showing && it.name == "Night fern" }
        model.water()
        model.waitFor { it is OnePlantUi.Showing && it.watered && !it.busy }
        model.draft.start(id(1))
        model.draft.note = model.draft.note!!.copy(text = "A new frond")
        moment += 1.days
        model.refreshIfNewDay()
        model.waitFor { it is OnePlantUi.Showing && it.today == day(1) && !it.watered && !it.busy }
        assertEquals("A new frond", model.draft.note?.text)
        assertEquals(1, runBlocking { app.records.open().list(MainSpaces.collection, "careLogs") }.size)
    }

    @Test
    fun aNoteThatIsNotSavedKeepsWhatWasTyped() {
        runBlocking { app.records.open().put("plants", """{"id":"${id(1)}","nickname":"Fern"}""") }
        val viewModel = OnePlantViewModel(app, clock)
        viewModel.waitFor { it is OnePlantUi.Showing }
        viewModel.draft.start(id(1))
        viewModel.draft.note = viewModel.draft.note!!.copy(text = "New leaf")
        runBlocking { app.records.open().put("plants", """{"id":"${id(1)}","nickname":"Fern","deletedAt":"${TodayRecords.now}"}""") }

        viewModel.addNote(viewModel.draft.note!!)
        val shown = viewModel.waitFor { it is OnePlantUi.Showing && it.noteProblem != null && !it.busy } as OnePlantUi.Showing

        assertEquals(SaveProblem.PlantGone, shown.noteProblem)
        assertEquals(null, shown.status)
        assertEquals("New leaf", viewModel.draft.of(id(1))?.text)
        assertTrue(viewModel.draft.open)
    }

    @Test
    fun aCoverAnotherDevicePickedShowsAtOnce() {
        fun photo(n: Int, day: Int) =
            """{"id":"${id(n)}","subjectId":"${id(1)}","subjectType":"Plant","takenAt":"${day(day)}T10:00:00Z"}"""
        runBlocking {
            app.records.open().put("plants", """{"id":"${id(1)}","nickname":"Fern","coverPhotoId":"${id(80)}"}""")
            app.records.open().put("photos", photo(80, -5), photo(81, -9))
        }
        val viewModel = OnePlantViewModel(app, clock)
        val before = viewModel.waitFor { it is OnePlantUi.Showing } as OnePlantUi.Showing
        assertEquals(id(80), before.photoId)

        runBlocking { app.records.open().put("plants", """{"id":"${id(1)}","nickname":"Fern","coverPhotoId":"${id(81)}"}""") }
        app.collectionView.value = CollectionView(revision = 5)

        val after = viewModel.waitFor { it is OnePlantUi.Showing && it.photoId == id(81) } as OnePlantUi.Showing
        assertEquals(id(81), after.photoId)
    }
}
