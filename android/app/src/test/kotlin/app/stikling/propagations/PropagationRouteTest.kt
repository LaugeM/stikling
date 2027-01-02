package app.stikling.propagations

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApp
import app.stikling.today.TodayUi
import app.stikling.CollectionView
import app.stikling.assertKept
import app.stikling.scrollFar
import app.stikling.today.TodayRecords
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.propagations.BatchPhoto
import app.stikling.core.storage.*
import app.stikling.core.sync.PhotoSize
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PropagationRouteTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val main = MainSpaces.collection
    private val other = RecordSpace(RecordOwner.Collection, "other")
    private val id = "abcdef00-1234-4567-89ab-000000000001"
    private val photo = "abcdef00-1234-4567-89ab-000000000002"

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun batch(name: String, space: RecordSpace = main) = RawRecord.read(space, "propagations",
        """{"id":"$id","nickname":"$name","type":"Seed","initialCount":5,"startedOn":"2026-03-01",
            "stage":"Rooting","notes":"By the window","unknown":{"number":1.00}}""")

    private fun waitFor(text: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun openSeedlingsLinks(): String {
        val crossId = "fe000000-0000-4000-8000-000000000001"
        val lotId = "fe000000-0000-4000-8000-000000000002"
        val seedling = RawRecord.read(main, "propagations",
            """{"id":"$id","nickname":"Seedling 17","type":"Seed","seedLotId":"$lotId","startedOn":"2026-03-01","notes":"By the window"}""")
        val cross = RawRecord.read(main, "crosses",
            """{"id":"$crossId","name":"Window pair","podParentName":"Alfa","pollenParentName":"Beta","pollinatedOn":"2026-01-03"}""")
        val lot = RawRecord.read(main, "seedLots", """{"id":"$lotId","crossId":"$crossId","genus":"Hoya"}""")
        // The links cannot be in the first viewport even with a tall test display.
        val entries = (1..30).map { n ->
            val eventId = "fe100000-0000-4000-8000-" + n.toString().padStart(12, '0')
            RawRecord.read(main, "timeline",
                """{"id":"$eventId","subjectId":"$id","subjectType":"Propagation","kind":"Note","occurredAt":"2026-03-12T12:00:00Z","text":"Observation $n"}""")
        }
        runBlocking { app.records.open().saveLocal(entries + listOf(seedling, cross, lot)) }
        ui.onNodeWithText("Propagate").performClick()
        // The counts load above the list and can move the seedling while it is being tapped.
        waitFor("1 cross · 1 seed lot")
        ui.onNode(hasScrollToIndexAction()).performScrollToKey(id)
        ui.onNodeWithText("Seedling 17").performClick()
        waitFor("By the window")
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToKey("breeding")
        val crossLink = "From the cross Window pair (Alfa × Beta)"
        waitFor(crossLink)
        ui.onNodeWithText(crossLink).performScrollTo()
        return crossLink
    }

    private fun seedBook(vararg records: Pair<String, String>) = runBlocking {
        app.records.open().saveLocal(listOf(batch("Basil")) + records.map { (kind, json) -> RawRecord.read(main, kind, json) })
    }

    @Test
    fun anEmptyPropagationListLinksToItsLocalGuideAndReturnsToTheSameTab() {
        ui.onNodeWithText("Propagate").performClick()
        waitFor(ui.activity.getString(R.string.batch_form_start))
        val link = ui.activity.getString(R.string.prop_empty_cutting_guide)
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("empty-help")
        ui.onNodeWithText(link).performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("A cutting is a piece of stem", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitUntil(10_000) { ui.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("empty-help")
        ui.onNodeWithText(ui.activity.getString(R.string.prop_empty_help_link)).assertExists()
    }

    @Test
    fun sharingAnExperimentOffersTheWholeResultAndFinishedBatchesKeepTheirAge() {
        val first = RawRecord.read(main, "propagations",
            """{"id":"$id","nickname":"Fern","experiment":"Tray","startedOn":"2026-03-01","medium":"Water","stage":"Failed"}""")
        val second = RawRecord.read(main, "propagations",
            """{"id":"$photo","nickname":"Mint","experiment":"tray","startedOn":"2026-03-02","medium":"Soil"}""")
        runBlocking { app.records.open().saveLocal(listOf(first, second)) }
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Search propagations")
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToKey("experiment:tray")
        ui.onNodeWithContentDescription("Share tray as a picture").assertDoesNotExist()
        list.performScrollToIndex(0)
        ui.onNodeWithText("All").performClick()
        waitFor("Tray (2 batches)")
        list.performScrollToKey(id)
        val days = ChronoUnit.DAYS.between(LocalDate.parse("2026-03-01"), LocalDate.now())
        ui.onNodeWithText("$days days").assertExists()
        list.performScrollToKey("experiment:Tray")
        ui.onNodeWithContentDescription("Share Tray as a picture").performClick()
        waitFor("Save")
        ui.waitUntil(10_000) {
            ui.onAllNodesWithContentDescription("How many rooted so far", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithContentDescription("Water, 0 of 1", substring = true).assertExists()
        ui.onNodeWithContentDescription("Soil, 0 of 1", substring = true).assertExists()
    }

    @Test
    fun onlyTheLatestSearchCanPublishItsExperimentRows() {
        val rows = (1..1000).map { n ->
            val key = "fe200000-0000-4000-8000-" + n.toString().padStart(12, '0')
            val name = if (n == 1000) "Fern" else "Mint"
            RawRecord.read(main, "propagations",
                """{"id":"$key","nickname":"$name","experiment":"Tray","startedOn":"2026-03-01"}""")
        }
        runBlocking { app.records.open().saveLocal(rows) }
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Search propagations")
        ui.onNode(hasSetTextAction()).performTextReplacement("Mint")
        ui.onNode(hasSetTextAction()).performTextReplacement("Fern")
        waitFor("Tray (1 batch)")
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("experiment:Tray")
        waitFor("Fern")
        ui.onNodeWithText("Mint").assertDoesNotExist()
    }

    @Test
    fun theExperimentComparesFilteredBatchesButSelectStillPicksIndividualLabels() {
        val otherId = "fe200000-0000-4000-8000-000000000002"
        val first = RawRecord.read(main, "propagations", """{"id":"$id","nickname":"First cutting","experiment":"Tray","startedOn":"2026-03-01","medium":"Water"}""")
        val second = RawRecord.read(main, "propagations", """{"id":"$otherId","nickname":"Second cutting","experiment":"tray","startedOn":"2026-03-02","medium":"Perlite"}""")
        runBlocking { app.records.open().saveLocal(listOf(first, second)) }
        ui.onNodeWithText("Propagate").performClick()
        ui.waitUntil(10_000) { ui.onAllNodes(hasText("Select") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToKey("experiment:Tray")
        ui.onNodeWithText("Tray (2 batches)").assertExists()
        list.performScrollToKey(id)
        ui.onNodeWithText("First cutting").performClick()
        waitFor("Note")
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitUntil(10_000) { ui.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().size == 1 }
        val returnedList = ui.onNode(hasScrollToIndexAction())
        returnedList.performScrollToIndex(0)
        ui.onNodeWithText("Select").performClick()
        returnedList.performScrollToKey(otherId)
        ui.onNodeWithText("Second cutting").performClick()
        ui.onNodeWithText("Tray (2 batches)").assertDoesNotExist()
    }

    @Test
    fun resultsAndLabelReaderReturnToTheFilteredPropagationList() {
        seedBook()
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Basil")
        ui.onNode(hasSetTextAction()).performTextInput("Basil")
        fun openAndBack(entry: Int, expected: Int) {
            val label = ui.activity.getString(entry)
            ui.onNode(hasScrollToIndexAction()).performScrollToKey("breeding")
            ui.onNodeWithText(label).performClick()
            waitFor(ui.activity.getString(expected))
            ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitFor("Basil")
            ui.onNode(hasSetTextAction()).assertTextContains("Basil")
        }
        openAndBack(R.string.more_propagation_results, R.string.plant_stats_stats_how_title)
        openAndBack(R.string.scan_title, R.string.scan_intro)
    }

    @Test
    fun everydayNamesFollowTheLanguageChosenInTheSettings() {
        val settings = RawRecord.read(MainSpaces.person, "settings",
            """{"id":"abcdef00-1234-4567-89ab-000000000005","everydayNames":"Danish","updatedAt":"2026-12-25T01:00:00Z"}""")
        val dracaena = RawRecord.read(main, "propagations",
            """{"id":"$id","genus":"Dracaena","species":"trifasciata","type":"Cutting","startedOn":"2026-03-01"}""")
        runBlocking { app.records.open().saveLocal(listOf(settings)) }
        runBlocking { app.records.open().saveLocal(listOf(dracaena)) }
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Svigermors tunge")
        ui.onNode(hasSetTextAction()).performTextInput("Svigermors")
        ui.onNodeWithText("Dracaena trifasciata").assertExists()
        ui.onNodeWithText("Svigermors tunge").assertExists()
    }

    @Test
    fun theCrossesAreOneRowWithCountsThatOpensTheBook() {
        seedBook(
            "crosses" to """{"id":"fe000000-0000-4000-8000-000000000001","podParentName":"Alfa","pollenParentName":"Beta","pollinatedOn":"2026-01-03"}""",
            "crosses" to """{"id":"fe000000-0000-4000-8000-000000000002","podParentName":"Beta","pollenParentName":"Alfa","pollinatedOn":"2026-01-04"}""",
            "seedLots" to """{"id":"fe000000-0000-4000-8000-000000000003","genus":"Hoya","usedUpOn":"2026-02-01"}""",
            "pollen" to """{"id":"fe000000-0000-4000-8000-000000000004","fromName":"Alfa","collectedOn":"2026-01-03"}""",
        )
        ui.onNodeWithText("Propagate").performClick()
        waitFor("2 crosses · 1 pollen kept") // the used up lot isn't counted
        ui.onNodeWithText("Alfa × Beta").assertDoesNotExist()
        ui.onNodeWithText("Record a cross").assertDoesNotExist()
        ui.onNode(hasText("Crosses and seeds") and hasText("2 crosses · 1 pollen kept") and hasClickAction()).performClick()
        waitFor("Record a cross")
    }

    @Test
    fun theRowToTheBookHasNoCountsBeforeThereIsACross() {
        seedBook()
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Basil")
        ui.onNode(hasText("Crosses and seeds") and hasClickAction()).assertIsDisplayed()
        ui.onAllNodesWithText("0 ", substring = true).assertCountEquals(0)
    }

    @Test
    fun aSeedlingsCrossLinkNamesItsPollenParent() {
        val link = openSeedlingsLinks()
        ui.onNode(hasText(link) and hasText("Pollen parent: Beta") and hasClickAction()).assertIsEnabled()
    }

    @Test
    fun aSeedlingsCrossAndLotReturnToItsPlaceInTheHistory() {
        val crossLink = openSeedlingsLinks()
        ui.onNodeWithText(crossLink).performClick()
        waitFor("Window pair") // the page shows the parents under the name
        ui.onNode(hasAnyAncestor(hasTestTag("breedingBack")) and hasText("Seedling 17") and hasClickAction())
            .performScrollTo().performClick()
        waitFor(crossLink) // no second scroll through the thirty observations
        ui.onNodeWithText("Hoya").performScrollTo().performClick()
        waitFor("Sow from this lot")
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor(crossLink)
    }

    @Test
    fun aRestoredBatchOffersItsPicturesForBothPairAndTimeLapseOffline() {
        val bytes = ByteArrayOutputStream().apply {
            Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
        runBlocking {
            val photos = listOf("1", "\"1\"", "\"Propagation\"").mapIndexed { index, kind ->
                val key = TodayRecords.id(10 + index)
                app.media.putFetchedPhoto(main, key, PhotoSize.Thumbnail, bytes)
                RawRecord.read(main, "photos",
                    """{"id":"$key","subjectId":"$id","subjectType":$kind,"takenAt":"2026-03-0${index + 1}T12:00:00Z"}""")
            }
            app.records.open().saveLocal(photos + batch("Basil"))
        }
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Basil")
        ui.onNodeWithText("Basil").performClick()
        waitFor("Share")
        ui.onNodeWithText("Share").performClick()
        waitFor("Before and after")
        ui.onNodeWithText("Before and after").performScrollTo().performClick()
        ui.onNodeWithText("Choose two photos.").assertExists()
        ui.onNodeWithText("Time-lapse").performScrollTo().performClick()
        ui.onNodeWithText("3 of 3 photos.", substring = true).assertExists()
    }

    @Test
    fun labelsOpenFromSelectionAndFromThePropagationMenu() {
        runBlocking { app.records.open().saveLocal(listOf(batch("Basil"))) }
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Basil")
        ui.onNodeWithText("Select").performClick()
        ui.onNodeWithText("Basil").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Mint")
        waitFor("Clear search")
        ui.onNodeWithText("Labels").assertIsNotEnabled()
        ui.onNodeWithText("Clear search").performClick()
        waitFor("Basil")
        ui.onNodeWithText("Labels").performClick()
        waitFor("Leave out Basil")
        ui.onNodeWithText("Back").performClick()
        waitFor("Done")
        ui.onNodeWithText("Done").performClick()
        ui.onNodeWithText("Basil").performClick()
        waitFor("By the window")
        ui.onNodeWithContentDescription("More for this propagation").performClick()
        waitFor("Print a label")
        ui.onNodeWithText("Print a label").performScrollTo().performClick()
        waitFor("Leave out Basil")
        ui.onNodeWithText("Back").performClick()
        waitFor("By the window")
    }

    @Test
    fun aLabelOpenedFarDownACuttingReturnsToTheSameDiaryRowAfterTurning() {
        runBlocking {
            val notes = (1..25).map { day -> RawRecord.read(main, "timeline",
                """{"id":"${TodayRecords.id(day)}","subjectId":"$id","subjectType":"Propagation","kind":"Note",
                    "occurredAt":"2026-03-${day.toString().padStart(2, '0')}T12:00:00Z","text":"Diary $day"}""") }
            app.records.open().saveLocal(notes + batch("Basil cutting"))
        }
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Basil cutting")
        ui.onNodeWithText("Basil cutting").performClick()
        waitFor("By the window")
        val far = ui.scrollFar(hasText("Diary 1"))
        ui.onNodeWithContentDescription("More for this propagation").performClick()
        ui.onNodeWithText("Print a label").performScrollTo().performClick()
        waitFor("Leave out Basil cutting")
        ui.activityRule.scenario.recreate()
        waitFor("Leave out Basil cutting")
        ui.onNodeWithText("Back").performClick()
        ui.assertKept(far)

        // Leaving the cutting for good ends the visit: opening it again starts at its name.
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("Search propagations")
        ui.onNodeWithText("Basil cutting").performClick()
        waitFor("By the window")
        ui.onNodeWithText("Basil cutting").assertIsDisplayed()
    }

    @Test
    fun lastCuttingRemovedElsewhereKeepsTheWayBackToItsSearch() {
        val records = runBlocking { app.records.open() }
        val mother = RawRecord.read(main, "plants", """{"id":"$photo","nickname":"Basil mother"}""")
        runBlocking { records.saveLocal(listOf(batch("Basil cutting"), mother)) }
        ui.onNodeWithContentDescription("Search").performClick()
        waitFor("Search everything")
        ui.onNode(hasSetTextAction()).performTextInput("bas")
        waitFor("Basil cutting")
        ui.onNodeWithText("Basil cutting").performClick()
        waitFor("By the window")

        // What a pull from another device delivers: a stripped tombstone and a new revision.
        val removed = RawRecord.read(main, "propagations",
            """{"id":"$id","deletedAt":"2026-03-04T10:00:00Z"}""")
        runBlocking { records.saveLocal(listOf(removed)) }
        app.collectionView.value = app.collectionView.value.let { it.copy(revision = it.revision + 1) }
        waitFor("That propagation doesn't exist or was deleted.")
        ui.onNodeWithText("Back to search").assertIsDisplayed().performClick()
        waitFor("Basil mother")
        ui.onNode(hasSetTextAction() and hasText("bas")).assertExists()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Basil cutting").fetchSemanticsNodes().isEmpty() }
        assertEquals(removed, runBlocking { records.find(removed.key) })
    }

    /** Both a matching name and a finished batch: clearing only one of the two cannot pass. */
    private fun clearFromTheTab() {
        val application = app
        val basil = batch("Basil")
        val sage = RawRecord.read(main, "propagations",
            """{"id":"$photo","nickname":"Garden sage","stage":"Done","startedOn":"2026-03-01","future":{"keep":true}}""")
        val store = runBlocking { application.records.open() }
        runBlocking { store.saveLocal(listOf(basil, sage)) }
        val restart = Restart(ui)
        restart.show {
            val sync by application.sync.state.collectAsState()
            val view by application.collectionView.collectAsState()
            StiklingApp(application.account, TodayUi.Loading, sync, {}, view, plants = { _, _ -> },
                onStartRound = {}, systemColours = false, systemColoursAvailable = false, onSystemColoursChanged = {})
        }
        fun tapText(res: Int) = hasText(application.getString(res)) and hasClickAction()
        fun show(m: SemanticsMatcher): SemanticsNodeInteraction {
            // The previous rows stay visible until the background filter finishes.
            ui.waitUntil(20_000) {
                if (ui.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().size != 1) return@waitUntil false
                try {
                    ui.onNode(hasScrollToIndexAction()).performScrollToNode(m)
                    true
                } catch (_: AssertionError) {
                    false
                }
            }
            return ui.onNode(m).performScrollTo()
        }
        val clear = tapText(R.string.prop_list_clear_filters)
        val finished = tapText(R.string.prop_list_progress_finished)
        val active = tapText(R.string.prop_list_progress_active)
        ui.onNode(tapText(R.string.propagate)).performClick()
        show(active)
        ui.onNode(clear).assertDoesNotExist()
        show(finished).performClick()
        show(hasSetTextAction()).performTextReplacement("no match")
        // The separate empty-state shortcut is deliberately search-only, as on the web.
        show(tapText(R.string.prop_list_clear_search)).performClick()
        show(hasText("Garden sage")).assertIsDisplayed()
        show(hasSetTextAction()).performTextReplacement("sage")
        restart.turn()
        show(hasText("Garden sage")).assertIsDisplayed()
        assertEquals("sage", show(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text)

        // Two activations before the button leaves the composition must have the same effect as one.
        val click = show(clear).assertHeightIsAtLeast(48.dp).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        ui.runOnIdle { click(); click() }
        show(hasText("Basil")).assertIsDisplayed()
        restart.now() // Saved state only; no surviving view models.
        show(hasText("Basil")).assertIsDisplayed()
        assertEquals("", show(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        show(active).assertIsSelected()
        ui.onNode(clear).assertDoesNotExist()
        ui.onNodeWithText("Garden sage").assertDoesNotExist()
        assertEquals(basil, runBlocking { store.find(basil.key) })
        assertEquals(sage, runBlocking { store.find(sage.key) })
    }

    @Test fun clearFiltersRestoresTheWholeActiveList() = clearFromTheTab()

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun clearFiltersFromTheDanishTabAtDoubleTextSize() = clearFromTheTab()

    @Test
    fun emptySearchProfileAndBackKeepTheQueryAndNeverWrite() {
        ui.onNodeWithText("Propagate").performClick()
        waitFor("No propagations yet")
        val saved = batch("Basil")
        runBlocking {
            app.records.open().saveLocal(listOf(saved, RawRecord.read(main, "timeline",
                """{"id":"$id","subjectId":"$id","subjectType":"Propagation","kind":"Note",
                    "occurredAt":"2026-03-04T12:00:00Z","text":"First green"}""")))
        }
        app.collectionView.value = CollectionView(revision = 1)
        waitFor("Basil")
        ui.onNodeWithText("Germinating").assertExists()
        // The day count is one label, the number with its word
        val days = ChronoUnit.DAYS.between(LocalDate.parse("2026-03-01"), LocalDate.now())
        ui.onNodeWithText("$days days").assertExists()
        ui.onNode(hasSetTextAction()).performTextInput("Mint")
        waitFor("No propagations match.")
        ui.onNodeWithText("Clear search").performClick()
        ui.onNodeWithText("Finished").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Mint")
        ui.onNodeWithText("Clear filters").performClick()
        waitFor("Basil")
        ui.onNodeWithText("Clear filters").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextInput("Bas")
        ui.onNodeWithText("Basil").performClick()
        waitFor("By the window")
        ui.onAllNodesWithText("First green").onFirst().assertExists()
        ui.onNodeWithText("Back").performClick()
        waitFor("Search propagations")
        ui.onNodeWithText("Bas").assertExists()
        assertEquals(saved, runBlocking { app.records.open().find(saved.key) })
    }

    @Test
    @Config(qualifiers = "da-rDK-w1000dp-h800dp-night")
    fun aRevisionRefreshesAnOpenProfileAndASwitchDropsItEvenForTheSameId() {
        runBlocking {
            val store = app.records.open()
            store.saveLocal(listOf(batch("Basilikum")))
            store.saveLocal(listOf(batch("Dild", other)))
        }
        // Switch between the test spaces without changing the app's sign-in.
        val view = mutableStateOf(CollectionView())
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme { PropagationRoute(view.value) { _, _ -> } }
            }
        }
        waitFor("Basilikum")
        ui.onNodeWithText("Spirer").assertExists()
        ui.onNodeWithText("Basilikum").performClick()
        waitFor("By the window")
        ui.onAllNodesWithText("Basilikum").assertCountEquals(2)
        runBlocking { app.records.open().saveLocal(listOf(batch("Mynte"))) }
        view.value = CollectionView(revision = 1)
        // The profile and the filtered list finish loading independently in the wide layout.
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Mynte").fetchSemanticsNodes().size == 2 }
        waitFor("By the window")
        ui.onNodeWithText("Basilikum").assertDoesNotExist()
        view.value = CollectionView(other, 2)
        waitFor("Dild")
        ui.onNodeWithText("Mynte").assertDoesNotExist()
        ui.onNodeWithText("By the window").assertDoesNotExist()
    }

    @Test
    fun aReferencePhotoIsShownApartFromTheHistoryAndOpens() {
        ui.onNodeWithText("Propagate").performClick()
        waitFor("No propagations yet")
        runBlocking {
            app.records.open().saveLocal(listOf(batch("Basil"), RawRecord.read(main, "photos",
                """{"id":"$photo","subjectId":"$id","subjectType":"Propagation","isReference":true,
                    "takenAt":"2026-03-02T12:00:00Z","description":"A grown one in a shop"}""")))
        }
        app.collectionView.value = CollectionView(revision = 1)
        waitFor("Basil")
        ui.onNodeWithText("Basil").performClick()
        waitFor("By the window")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Reference · not this propagation"))
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(referencePhoto)
        // It isn't a photo of the batch, so it never becomes the large one at the top.
        ui.onNodeWithText("A grown one in a shop", substring = true).assertDoesNotExist()
        ui.onNode(referencePhoto).performClick()
        waitForPart("A grown one in a shop")
        ui.onNodeWithContentDescription("Close photo").performClick()
        ui.onNodeWithText("A grown one in a shop", substring = true).assertDoesNotExist()
    }

    @Test
    fun aPhotoAskedForFromAllPhotosOpensOnceAndStaysClosed() {
        val newest = "abcdef00-1234-4567-89ab-000000000003"
        val oldest = "abcdef00-1234-4567-89ab-000000000004"
        runBlocking {
            app.records.open().saveLocal(listOf(
                batch("Basil"),
                RawRecord.read(main, "photos",
                    """{"id":"$newest","subjectId":"$id","subjectType":"Propagation","takenAt":"2026-03-02T12:00:00Z","description":"Newest leaf"}"""),
                RawRecord.read(main, "photos",
                    """{"id":"$oldest","subjectId":"$id","subjectType":"Propagation","takenAt":"2026-02-02T12:00:00Z","description":"Oldest leaf"}"""),
            ))
        }
        // Set to take the route out of the composition and put it back, as a turn of the phone saves and restores it
        val shown = mutableStateOf(true)
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    val holder = rememberSaveableStateHolder()
                    if (shown.value) holder.SaveableStateProvider("route") {
                        PropagationRoute(CollectionView(), start = id, startPhoto = oldest, onBack = {}) { _, _ -> }
                    }
                }
            }
        }
        waitFor("By the window")
        // The viewer opens at the photo asked for, not at the cover
        waitForPart("Oldest leaf")
        ui.onNodeWithContentDescription("Close photo").assertExists()
        ui.onNodeWithContentDescription("Close photo").performClick()
        ui.onNodeWithContentDescription("Close photo").assertDoesNotExist()
        ui.onNodeWithText("Oldest leaf", substring = true).assertDoesNotExist()
        // Away and back again, as a turn of the phone would save and restore the route: it stays closed
        shown.value = false
        ui.waitForIdle()
        shown.value = true
        ui.waitForIdle()
        waitFor("By the window")
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Close photo").assertDoesNotExist()
        ui.onNodeWithText("Oldest leaf", substring = true).assertDoesNotExist()
    }

    /** The small photo, by what TalkBack says a tap on it does. */
    private val referencePhoto = SemanticsMatcher("opens a reference photo") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open reference photo"
    }

    private fun waitForPart(text: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun imagesUseLocalBytesAndStayInTheirCollection() {
        val bytes = ByteArrayOutputStream().apply {
            Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
        val media = app.media
        runBlocking {
            val photos = LocalPhotos(media, main, TimeZone.UTC)
            assertNull(photos.load(photo, true))
            media.putFetchedPhoto(main, photo, PhotoSize.Full, byteArrayOf(1, 2))
            assertNull(photos.load(photo, false))
            media.putFetchedPhoto(main, photo, PhotoSize.Thumbnail, bytes)
            assertEquals(32, photos.load(photo, false)?.width)
            assertNull(LocalPhotos(media, other, TimeZone.UTC).load(photo, false))
        }
    }

    @Test
    fun aDamagedFullImageIsFetchedAgainWhenItIsShown() {
        val bytes = ByteArrayOutputStream().apply {
            Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, this)
        }.toByteArray()
        val media = app.media
        runBlocking { media.putFetchedPhoto(main, photo, PhotoSize.Full, byteArrayOf()) }
        val photos = LocalPhotos(media, main, TimeZone.UTC, fetchFull = {
            media.putFetchedPhoto(main, it, PhotoSize.Full, bytes)
            true
        })
        ui.activity.setContent {
            StiklingTheme { photos.Show(BatchPhoto(photo, null, "New leaf"), "Basil", Modifier.size(100.dp)) }
        }
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("New leaf").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun backFromASearchLeadsToThePropagationThatWasOpen() {
        ui.onNodeWithText("Propagate").performClick()
        runBlocking { app.records.open().saveLocal(listOf(batch("Basil"))) }
        app.collectionView.value = CollectionView(revision = 1)
        waitFor("Basil")
        ui.onNodeWithText("Basil").performClick()
        waitFor("By the window")

        ui.onNodeWithContentDescription("Search").performClick()
        waitFor("Search everything")
        ui.onNodeWithText("By the window").assertDoesNotExist()
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        waitFor("By the window")

        // Picked in the menu, the list is what opens
        ui.onNodeWithContentDescription("Search").performClick()
        waitFor("Search everything")
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Germinating")
        ui.onNodeWithText("By the window").assertDoesNotExist()
    }
}
