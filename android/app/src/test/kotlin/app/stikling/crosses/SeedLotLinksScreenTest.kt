package app.stikling.crosses

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.compare.CrossComparison
import app.stikling.core.crosses.BreedingPages
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w320dp-h740dp", fontScale = 2f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SeedLotLinksScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    @After fun closeStore() = runBlocking { app.records.close() }
    private fun id(n: Int) = "dc220000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun row(kind: String, n: Int, fields: String) =
        RawRecord.read(MainSpaces.collection, kind, """{"id":"${id(n)}",$fields}""")
    @Test fun ownerCanSaveAllThreeNamesFromOfflineSuggestions() {
        val store = runBlocking { app.records.open() }
        runBlocking { store.saveLocal(listOf(row("plants", 1,
            """"genus":"Testoria","species":"distincta","cultivar":"Cloud Nine""""))) }
        ui.waitUntil(15_000) { app.sync.state.value.active?.canEdit == true }
        val active = requireNotNull(app.sync.state.value.active)
        var opened = ""
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            MaterialTheme { BreedingPage(app, active, 0, BreedingRoute("lotEdit"), { opened = it }, {}) }
        } }
        fun pick(field: Int, prefix: String, suggestion: String) {
            val box = hasSetTextAction() and hasText(app.getString(field))
            ui.waitUntil(15_000) { ui.onAllNodes(box).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(box).performScrollTo().performClick().performTextReplacement(prefix)
            val chip = hasText(suggestion) and hasClickAction()
            ui.waitUntil(30_000) { ui.onAllNodes(chip).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(chip).performScrollTo().performClick()
        }
        pick(R.string.plant_form_genus, "Testor", "Testoria")
        pick(R.string.plant_form_species, "distin", "distincta")
        pick(R.string.plant_form_cultivar, "Cloud", "'Cloud Nine'")
        val words = BreedingWords(app, "en")
        ui.onNode(hasText(words.t("Save")) and hasClickAction()).performScrollTo().performClick()
        ui.waitUntil(15_000) { opened.isNotEmpty() }
        val lot = runBlocking { store.list(MainSpaces.collection, "seedLots").single() }
        assertEquals("Testoria", lot.data.word("genus"))
        assertEquals("distincta", lot.data.word("species"))
        assertEquals("Cloud Nine", lot.data.word("cultivar"))
    }

    @Test fun comparisonPhotoAndNameHaveTheSameDestinationForAViewer() {
        val rows = listOf(
            row("crosses", 1, """"podParentName":"Alfa","pollenParentName":"Beta","pollinatedOn":"2026-01-01""""),
            row("seedLots", 2, """"crossId":"${id(1)}""""),
            row("propagations", 3, """"nickname":"Amber","type":"Seed","seedLotId":"${id(2)}","coverPhotoId":"${id(5)}""""),
            row("propagations", 4, """"nickname":"Lime","type":"Seed","seedLotId":"${id(2)}""""),
        )
        val role = CollectionRole.Viewer
        val pages = BreedingPages(MainSpaces.collection, rows, TimeZone.UTC, "en", role)
        val comparison = CrossComparison(MainSpaces.collection, rows, TimeZone.UTC, "en", role)
        val links = mutableListOf<String>()
        val screen = BreedingUi(app, BreedingSession(MemoryRecordStore(), ActiveRecords(login = Login("viewer"), role = role), "en", { true }, {}),
            BreedingRoute("compare", id(1), ids = "${id(3)},${id(4)}"), pages, comparison, BreedingWords(app, "en"),
            { links.add(it) }, {}, BreedingJob(), { _, _ -> })
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { Comparisons(screen) } }
        } }
        ui.onNodeWithContentDescription("Photo of Amber").performScrollTo().assertHasClickAction().performClick()
        ui.onNode(hasClickAction() and hasText("Amber")).performScrollTo().performClick()
        ui.runOnIdle { assertEquals(List(2) { "propagations/${id(3)}" }, links) }
    }
}
