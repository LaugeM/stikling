package app.stikling.crosses

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.awaitNode
import app.stikling.awaitUiSignal
import app.stikling.core.crosses.BreedingForms
import app.stikling.core.crosses.CrossWrites
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.PhotoSize
import app.stikling.pots.PotViewerApplication
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Enter from More instead of mounting a copy of the destination. All records are invented. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w320dp-h740dp", fontScale = 2.0f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CrossBookJourneyTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun id(n: Int) = "b8000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    @After fun close() = runBlocking { app.records.close() }
    private fun click(m: SemanticsMatcher) { ui.awaitNode(m); ui.onNode(m).performScrollTo().performClick() }
    private fun button(label: String) = hasText(label) and hasClickAction()

    @Test fun anOwnerOpensThePairAndComparesAPlantWithASowing() = walk("en", null)
    @Test @Config(qualifiers = "da-rDK-w320dp-h740dp", fontScale = 2.0f, application = PotViewerApplication::class)
    fun aViewerCanMakeTheSameComparisonWithoutAWriteButton() = walk("da", CollectionRole.Viewer)

    @Test fun theActualComparisonDoesNotRenderAPotPhotoEvenWhenThePlantNamesItAsCover() =
        walk("en", null, onlyPot = true)

    private fun walk(language: String, role: CollectionRole?, onlyPot: Boolean = false) {
        val a = app
        ui.awaitUiSignal("Local collection is ready", 15_000) { a.sync.state.value.active?.let { it.role == role } == true }
        val space = checkNotNull(a.sync.state.value.active).space
        val w = BreedingWords(ui.activity, language)
        fun row(kind: String, n: Int, members: String) = RawRecord.read(space, kind, """{"id":"${id(n)}",$members}""")
        // In the owner journey the potted-up plant explicitly kept the sowing's picture.
        // The viewer journey has no explicit cover; its plant-owned photo must not bleed into the sowing.
        val plantId = if (onlyPot) 9 else 4
        val inherited = role == null && !onlyPot
        val selected = if (inherited || onlyPot) ""","coverPhotoId":"${id(5)}"""" else ""
        val photoOwner = if (onlyPot) "Pot" else if (inherited) "Propagation" else "Plant"
        // Generate a local image so even the signed-in fake viewer never fetches a photo.
        val bytes = ByteArrayOutputStream().apply {
            Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
        runBlocking {
            a.media.putFetchedPhoto(space, id(5), PhotoSize.Full, bytes)
            a.media.putFetchedPhoto(space, id(5), PhotoSize.Thumbnail, bytes)
            a.records.open().saveLocal(listOf(
            row("crosses", 1, """"name":"Indigo trial","podParentName":"Trial A","pollenParentName":"Trial B","pollinatedOn":"2024-01-03""""),
            row("crosses", 2, """"name":"Reverse trial","podParentName":"Trial B","pollenParentName":"Trial A","pollinatedOn":"2024-01-01""""),
            row("seedLots", 3, """"genus":"Begonia","crossId":"${id(1)}","amount":7.5,"amountUnit":"Grams""""),
            row("propagations", 4, """"nickname":"Trial sowing","seedLotId":"${id(3)}","type":"Seed","startedOn":"2024-02-01","initialCount":4,"seedsGerminated":4"""),
            row("plants", plantId, """"nickname":"Trial plant","fromPropagationId":"${id(4)}","verdict":"FutureUnknown","traits":["striped",null]""" + selected),
            row("photos", 5, """"subjectType":"$photoOwner","subjectId":"${id(plantId)}","takenAt":"2024-03-01T08:00:00Z""""),
            row("leaves", 6, """"subjectType":"Plant","subjectId":"${id(plantId)}","on":"2024-03-01","rating":"High""""),
            row("timeline", 7, """"subjectType":"Plant","subjectId":"${id(plantId)}","at":"2024-03-01T08:00:00Z""""),
            row("measurements", 8, """"subjectType":"Plant","subjectId":"${id(plantId)}","entryId":"${id(7)}","kind":"Height","value":17,"measuredAt":"2024-03-01T08:00:00Z""""),
        )) }
        ui.onNodeWithText(ui.activity.getString(R.string.more)).performClick()
        click(button(ui.activity.getString(R.string.breeding_nav_book)))
        ui.awaitNode(hasText(w.t("LogTitle") + " (2)"))
        click(hasText("Indigo trial", substring = true) and hasClickAction())
        ui.awaitNode(hasText(w.t("SownHeading", 1)))
        ui.onNodeWithText(w.t("PlantsHeading", 1)).assertExists()
        ui.onNodeWithText(w.t("TraitsHeading")).assertDoesNotExist()
        val stock = if (language == "da") "7,5 g" else "7.5 g"
        ui.onNode(hasText(stock, substring = true) and hasText("Begonia", substring = true) and hasClickAction()).assertExists()
        if (role != null) ui.onNode(button(w.t("Edit"))).assertDoesNotExist()
        click(button(w.t("PairLink", 2)))
        ui.awaitNode(hasText(w.t("PairTitle")))
        ui.onAllNodesWithText(w.t("Outcome") + ": " + w.t("OutcomeNotKnown")).assertCountEquals(2)
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        click(button(w.t("CompareStart")))
        click(hasText("Trial sowing") and isToggleable())
        ui.onNode(hasText("Trial sowing") and isToggleable()).assertIsOn()
        ui.onNode(hasText("Trial plant") and isToggleable()).assertIsOff()
        ui.onNode(button(w.t("CompareGo", 1))).assertIsNotEnabled()
        click(hasText("Trial plant") and isToggleable()); click(button(w.t("CompareGo", 2)))
        ui.awaitNode(hasText(w.t("CompareTitle")))
        ui.onNode(button("Trial plant")).assertExists()
        ui.onNode(button("Trial sowing")).assertExists()
        ui.onNodeWithText(w.t("TraitsHeading") + ": striped").assertExists()
        ui.onAllNodesWithContentDescription(ui.activity.getString(R.string.plants_photo, "Trial sowing")).assertCountEquals(if (inherited) 1 else 0)
        ui.onAllNodesWithContentDescription(ui.activity.getString(R.string.plants_photo, "Trial plant")).assertCountEquals(if (onlyPot) 0 else 1)
        ui.onAllNodesWithText(w.t("CompareNoPhoto")).assertCountEquals(if (onlyPot) 2 else if (inherited) 0 else 1)
        ui.onAllNodesWithText(w.t("CompareLeaf") + ": " + w.t("CompareNothing")).assertCountEquals(1)
        ui.onAllNodesWithText(w.t("CompareMeasure") + ": " + w.t("CompareNothing")).assertCountEquals(1)
        ui.onAllNodesWithText(w.t("CompareVerdict"), substring = true).assertCountEquals(0)
    }

    @Test @Config(qualifiers = "da-rDK-w320dp-h740dp", fontScale = 2.0f)
    fun anOwnerOpensAnotherLotAndKeepsItsHistoricalAmount() {
        val a = app
        ui.awaitUiSignal("Local owner is ready", 15_000) { a.sync.state.value.active?.canEdit == true }
        val space = checkNotNull(a.sync.state.value.active).space
        val w = BreedingWords(ui.activity, "da")
        val cross = RawRecord.read(space, "crosses",
            """{"id":"${id(1)}","name":"Copper trial","podParentName":"Trial A","pollenParentName":"Trial B","pollinatedOn":"2024-01-03"}""")
        val firstId = CrossWrites.lotFromCross(cross, emptyList(), emptyList()).id
        val first = RawRecord.read(space, "seedLots",
            """{"id":"$firstId","crossId":"${id(1)}","amount":"1.125","amountUnit":"Seeds","genus":"Trialia"}""")
        val store = runBlocking { a.records.open().also { it.saveLocal(listOf(cross, first)) } }
        ui.onNodeWithText(ui.activity.getString(R.string.more)).performClick()
        click(button(ui.activity.getString(R.string.breeding_nav_book)))
        click(hasText("Copper trial", substring = true) and hasClickAction())
        click(button(w.t("AnotherLot")))
        val amount = hasSetTextAction() and hasText(w.t("LotAmount"))
        ui.awaitNode(amount); ui.onNode(amount).performScrollTo().assertTextContains("1,125")
        click(button(w.t("Save")))
        ui.waitUntil(15_000) { runBlocking { store.list(space, "seedLots").size == 2 } }
        val fresh = runBlocking { store.list(space, "seedLots").single { it.key.id != firstId } }
        assertEquals("1,125", BreedingForms.displayedAmount(fresh.data, "amount", "da"))
        assertEquals(first.json, runBlocking { store.find(first.key) }?.json)
    }
}
