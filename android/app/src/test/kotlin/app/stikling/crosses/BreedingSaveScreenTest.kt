package app.stikling.crosses

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.Restart
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.crosses.CrossWrites
import app.stikling.core.storage.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Open the shipped local pages, press their real Save button, and read the queued record.
 * The navigation host records a successful hand-off; it does not implement any persistence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BreedingSaveScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val w get() = BreedingWords(app, app.getString(R.string.today_language))
    private val id = "56000000-0000-4000-8000-000000000001"
    private val space = MainSpaces.collection
    private var arrived by mutableStateOf<String?>(null)
    @After fun close() = runBlocking { app.records.close() }

    private fun open(path: String, revision: () -> Long = { 0L }) {
        ui.waitUntil(10_000) { app.sync.state.value.active?.canEdit == true }
        val active = requireNotNull(app.sync.state.value.active)
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            MaterialTheme { BreedingPage(app, active, revision(), requireNotNull(breedingPagePath(path)), { arrived = it }, { arrived = "back" }) }
        } }
        ui.waitUntil(10_000) { ui.onAllNodesWithText(w.t("Save")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun box(label: String) = ui.onNode(hasSetTextAction() and hasText(label))
    private fun type(label: String, value: String) { box(label).performScrollTo().performTextReplacement(value) }
    private fun click(label: String) { ui.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick() }
    private fun verify(kind: String, key: String, value: JsonElement) {
        ui.waitUntil(10_000) { arrived != null }
        runBlocking {
            val store = app.records.open()
            val one = store.list(space, kind).single { it.data[key] == value }
            assertTrue(store.isPending(one.key))
            assertEquals(if (kind == "pollen" || one.key.id == id) "back" else (if (kind == "seedLots") "seedlots" else kind) + "/" + one.key.id, arrived)
        }
    }

    @Test fun turningThePhoneKeepsTheBottomOfTheCrossFormInView() {
        ui.waitUntil(10_000) { app.sync.state.value.active?.canEdit == true }
        val active = requireNotNull(app.sync.state.value.active)
        val restart = Restart(ui)
        restart.show { BreedingPage(app, active, 0, BreedingRoute("crossEdit"), {}, {}) }
        val save = hasText(w.t("Save")) and hasClickAction()
        fun loaded() = ui.waitUntil(10_000) { ui.onAllNodes(save).fetchSemanticsNodes().isNotEmpty() }
        loaded()
        type(w.t("WorkingName"), "North × South")
        click(w.t("EditMore"))
        ui.onNode(save).performScrollTo().assertIsDisplayed()
        restart.turn()
        loaded()
        ui.onNode(save).assertIsDisplayed()
        ui.onNodeWithText("North × South").assertExists()
        ui.onNodeWithText(w.t("FlowersPollinated")).assertExists()
    }

    @Test fun aRefusedSaveShowsItsReasonEachTime() {
        open("pollen/new")
        repeat(2) {
            click(w.t("Save"))
            ui.waitUntil(10_000) { ui.onAllNodesWithText(w.t("ErrPollenNeedsPlant")).fetchSemanticsNodes().isNotEmpty() }
            ui.waitForIdle()
            ui.onNodeWithText(w.t("ErrPollenNeedsPlant")).assertIsDisplayed()
        }
        assertNull(arrived)
    }

    @Test fun saveCrossReportsTheBadAmountAtItsFieldThenWritesTheCorrection() {
        val cross = RawRecord.read(space, "crosses", """{"id":"$id","podParentName":"Alfa","pollenParentName":"Alfa","pollinatedOn":"2026-01-03","seedAmount":3,"future":{"x":7}}""")
        runBlocking { app.records.open().saveLocal(listOf(cross)) }
        open("crosses/$id/edit")
        ui.onNodeWithText(w.t("SelfNote")).assertExists()
        ui.onNodeWithText(w.t("Outcome") + ": " + w.t("OutcomeNotKnown")).assertExists()
        val field = w.t("SeedAmount")
        type(field, "1,5,,")
        click(w.t("Save"))
        ui.waitUntil(10_000) { ui.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Error, w.t("ErrAmount")) and hasText(field)).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(w.t("ErrAmount"), useUnmergedTree = true).assertIsDisplayed()
        assertNull(arrived)
        runBlocking { assertEquals(JsonPrimitive(3), app.records.open().find(cross.key)!!.data["seedAmount"]) }
        type(field, "1,125")
        click(w.t("Save"))
        ui.waitUntil(10_000) { ui.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Error, w.t("NumberGrouped")) and hasText(field)).fetchSemanticsNodes().isNotEmpty() }
        runBlocking { assertEquals(JsonPrimitive(3), app.records.open().find(cross.key)!!.data["seedAmount"]) }
        type(field, "1,5")
        click(w.t("Save"))
        verify("crosses", "seedAmount", JsonPrimitive(1.5))
        runBlocking { assertEquals(cross.data["future"], app.records.open().find(cross.key)!!.data["future"]) }
    }

    @Test fun groupingErrorsWinEvenWhenTheNewSpellingEqualsTheRawLegacyToken() {
        val lot = RawRecord.read(space, "seedLots", """{"id":"$id","genus":"Trialia","amount":"12.000"}""")
        runBlocking { app.records.open().saveLocal(listOf(lot)) }
        open("seedlots/$id/edit")
        val label = w.t("LotAmount")
        box(label).assertTextContains("12")
        for (text in listOf("12.000", "1.000.000")) {
            type(label, text)
            click(w.t("Save"))
            val grouped = SemanticsMatcher.expectValue(SemanticsProperties.Error, w.t("NumberGrouped")) and hasText(label)
            ui.waitUntil(10_000) { ui.onAllNodes(grouped).fetchSemanticsNodes().isNotEmpty() }
            assertNull(arrived)
            runBlocking { assertEquals(lot.json, app.records.open().find(lot.key)!!.json) }
        }
        type(label, "7,5"); click(w.t("Save"))
        verify("seedLots", "amount", JsonPrimitive(7.5))
    }

    @Test fun lateCrossAndFirstLotDoNotRedirectOrReplaceTheTypedOrdinaryLot() {
        val rev = mutableLongStateOf(0L)
        open("seedlots/new?cross=$id") { rev.longValue }
        type(w.t("LotSource"), "Trial stand")
        type(w.t("Note"), "Draft at the stand")
        val cross = RawRecord.read(space, "crosses", """{"id":"$id","name":"Trial cross","podParentName":"Trial A","pollenParentName":"Trial B","pollinatedOn":"2024-02-01"}""")
        val firstId = CrossWrites.lotFromCross(cross, emptyList(), emptyList()).id
        val first = RawRecord.read(space, "seedLots", """{"id":"$firstId","crossId":"$id","note":"Remote first lot"}""")
        runBlocking { app.records.open().saveLocal(listOf(cross, first)) }
        ui.runOnIdle { rev.longValue++ }
        // Wait for the newly loaded book without selecting the newly available cross.
        click(w.t("LotCross") + ": " + w.t("LotNoCross"))
        val option = hasText("Trial cross") and hasAnyAncestor(isDialog())
        ui.waitUntil(10_000) { ui.onAllNodes(option).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText(app.getString(android.R.string.cancel)) and hasAnyAncestor(isDialog())).performClick()
        assertNull(arrived)
        click(w.t("Save"))
        ui.waitUntil(10_000) { arrived != null }
        runBlocking {
            val store = app.records.open()
            val added = store.list(space, "seedLots").single { it.key.id != firstId }
            assertEquals("seedlots/" + added.key.id, arrived)
            assertEquals("Draft at the stand", added.data.word("note"))
            assertEquals("Trial stand", added.data.word("source")); assertNull(added.data.word("crossId"))
            assertEquals(first.json, store.find(first.key)!!.json)
        }
    }

    @Test fun saveANewLotFromItsEditorWritesTheEnteredDecimalAndItsSwitch() {
        open("seedlots/new")
        ui.onNodeWithText(w.t("LotUsedUpOn"), substring = true).assertDoesNotExist()
        type(w.t("HeaderGenus"), "Hoya")
        type(w.t("LotAmount"), "4,5")
        // The text, not the checkbox glyph, must be the same toggle action.
        ui.onNode(hasText(w.t("AmountIsAbout")) and isToggleable()).performScrollTo().performClick()
        ui.onNode(hasText(w.t("AmountIsAbout")) and isToggleable()).assertIsOn()
        click(w.t("Save"))
        verify("seedLots", "amount", JsonPrimitive(4.5))
        runBlocking { assertEquals(JsonPrimitive(true), app.records.open().list(space, "seedLots").single { it.data.word("genus") == "Hoya" }.data["amountIsAbout"]) }
    }

    @Test fun aStaleDeleteConfirmationShowsTheChangedRecordBeforeItCanBeDeleted() {
        val cross = RawRecord.read(space, "crosses", """{"id":"$id","podParentName":"Alfa","pollenParentName":"Beta","pollinatedOn":"2026-01-03","seedAmount":2,"note":"Before sync"}""")
        runBlocking { app.records.open().saveLocal(listOf(cross)) }
        open("crosses/$id/edit")
        click(w.t("Delete"))
        val confirm = hasText(w.t("Delete")) and hasAnyAncestor(isDialog())
        ui.onNode(confirm).assertExists()
        val latest = RawRecord.read(space, "crosses", JsonObject(cross.data + mapOf("SeedAmount" to JsonPrimitive(12), "note" to JsonPrimitive("After sync"))).toString())
        runBlocking { app.records.open().saveLocal(listOf(latest)) }
        ui.onNode(confirm).performClick()
        val error = w.t("DeleteError", w.t("TryAgain"))
        ui.waitUntil(10_000) { ui.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }
        runBlocking { assertEquals(latest.json, app.records.open().find(cross.key)!!.json) }
        assertNull(arrived)
        // The form's opening and dirty values still belong to its own draft. Only the new
        // confirmation is bound to the latest reviewed bytes.
        click(w.t("Delete"))
        ui.onNodeWithText(app.getString(R.string.newer_title)).assertExists()
        val note = w.t("Note") + ": After sync"
        ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText(note))
        ui.onNodeWithText(note).assertIsDisplayed()
        val amountHeading = listOf("SeedAmount", "Unit", "AmountIsAbout").joinToString(" / ") { w.t(it) }
        val actual = amountHeading + ": 12 · " + w.t("UnitSeeds")
        ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText(actual))
        ui.onNodeWithText(actual).assertIsDisplayed()
        ui.onNode(confirm).performClick()
        ui.waitUntil(10_000) { arrived == "back" }
        runBlocking {
            val saved = app.records.open().find(cross.key)!!
            assertTrue(saved.isDeleted())
            assertEquals(JsonPrimitive("After sync"), saved.data["note"])
            assertEquals(JsonPrimitive(12), saved.data.webField("seedAmount"))
        }
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun aStaleLotConfirmationDisplaysTheOnlyAmountAliasWithADanishComma() {
        val lot = RawRecord.read(space, "seedLots", """{"id":"$id","genus":"Hoya","amount":2}""")
        runBlocking { app.records.open().saveLocal(listOf(lot)) }
        open("seedlots/$id/edit")
        click(w.t("Delete"))
        val confirm = hasText(w.t("Delete")) and hasAnyAncestor(isDialog())
        val newer = RawRecord.read(space, "seedLots", """{"id":"$id","genus":"Hoya","Amount":7.5,"future":{"x":7}}""")
        runBlocking { app.records.open().saveLocal(listOf(newer)) }
        ui.onNode(confirm).performClick()
        val error = app.getString(R.string.away_edit_delete_failed)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }
        assertNull(arrived)
        click(w.t("Delete"))
        val heading = listOf("LotAmount", "Unit", "AmountIsAbout").joinToString(" / ") { w.t(it) }
        val actual = heading + ": 7,5 · " + w.t("UnitSeeds")
        ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText(actual))
        ui.onNodeWithText(actual).assertIsDisplayed()
        ui.onNode(hasText(w.t("Cancel")) and hasAnyAncestor(isDialog())).performClick()
        runBlocking { assertEquals(newer.json, app.records.open().find(lot.key)!!.json) }
    }

    @Test fun aLotCanKeepTheNamedNewerCrossWhenBothStoredGuidsUsedUppercase() {
        val ids = (1..3).map { "abcdef00-0000-4000-8000-00000000000" + it }
        val crosses = listOf("Alpha" to "Beta", "Gamma" to "Delta", "Epsilon" to "Zeta").mapIndexed { i, (pod, pollen) ->
            RawRecord.read(space, "crosses", """{"id":"${ids[i]}","podParentName":"$pod","pollenParentName":"$pollen","pollinatedOn":"2026-01-03"}""")
        }
        val lot = RawRecord.read(space, "seedLots", """{"id":"$id","CrossId":"${ids.first().uppercase()}","genus":"Hoya"}""")
        runBlocking { app.records.open().saveLocal(crosses + lot) }
        open("seedlots/$id/edit")
        click(w.t("LotCross") + ": Alpha × Beta")
        ui.onNode(hasText("Gamma × Delta") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        val newer = RawRecord.read(space, "seedLots", JsonObject(lot.data + ("CrossId" to JsonPrimitive(ids.last().uppercase()))).toString())
        runBlocking { app.records.open().saveLocal(listOf(newer)) }
        click(w.t("Save"))
        val caption = app.getString(R.string.newer_theirs)
        val choice = hasText(caption) and hasText("Epsilon × Zeta") and hasClickAction()
        ui.waitUntil(10_000) { ui.onAllNodes(choice).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(choice).performScrollTo().performClick()
        click(w.t("Save"))
        ui.waitUntil(10_000) { arrived == "back" }
        runBlocking {
            val saved = app.records.open().find(lot.key)!!
            assertEquals(JsonPrimitive(ids.last().uppercase()), saved.data["CrossId"])
            assertFalse("crossId" in saved.data)
        }
    }

    private fun saveOverOldPods(typed: String, expected: JsonElement) {
        val old = RawRecord.read(space, "crosses",
            """{"id":"$id","podParentName":"Alpha","pollenParentName":"Beta","pollinatedOn":"2026-01-03","podsSet":"?","future":{"n":11}}""")
        runBlocking { app.records.open().saveLocal(listOf(old)) }
        open("crosses/$id/edit")
        box(w.t("PodsSet")).assert(hasText("?"))
        type(w.t("PodsSet"), typed)
        click(w.t("Save"))
        ui.waitUntil(10_000) { arrived == "back" }
        runBlocking {
            val store = app.records.open()
            val saved = store.find(old.key)!!
            assertTrue(store.isPending(old.key))
            assertEquals(expected, saved.data["podsSet"])
            assertEquals(old.data["future"], saved.data["future"])
        }
    }

    @Test fun saveCanCorrectTheOldPodCount() = saveOverOldPods("2", JsonPrimitive(2))
    @Test fun saveCanClearTheOldPodCount() = saveOverOldPods("", JsonNull)

    @Test fun retypingTheSameSourceAndSavingANoteDoesNotPickAnotherNamesakeAfterSync() {
        val old = "56000000-0000-4000-8000-000000000033"
        val remote = "56000000-0000-4000-8000-000000000044"
        val first = "56000000-0000-4000-8000-000000000022"
        val lot = RawRecord.read(space, "seedLots", """{"id":"$id","genus":"Hoya","sellerId":"$old","source":"Green"}""")
        runBlocking { app.records.open().saveLocal(listOf(first, old, remote).map { seller ->
            RawRecord.read(space, "sellers", """{"id":"$seller","name":"Green"}""")
        } + lot) }
        open("seedlots/$id/edit")
        type(w.t("LotSource"), "Gree"); type(w.t("LotSource"), "Green")
        type(w.t("Note"), "Still the same source")
        val latest = RawRecord.read(space, "seedLots", JsonObject(lot.data + mapOf(
            "sellerId" to JsonPrimitive(remote), "future" to JsonPrimitive(37))).toString())
        runBlocking { app.records.open().saveLocal(listOf(latest)) }
        click(w.t("Save"))
        verify("seedLots", "note", JsonPrimitive("Still the same source"))
        runBlocking {
            val result = app.records.open().find(lot.key)!!
            assertEquals(JsonPrimitive(remote), result.data["sellerId"])
            assertEquals(JsonPrimitive(37), result.data["future"])
        }
    }

    @Test fun enteringANewAmountCannotUndoASyncDeletionUntilTheEditorChoosesToBringItBack() {
        val opened = RawRecord.read(space, "crosses", """{"id":"$id","podParentName":"Alfa","pollenParentName":"Beta","pollinatedOn":"2026-01-03","seedAmount":3}""")
        runBlocking { app.records.open().saveLocal(listOf(opened)) }
        open("crosses/$id/edit")
        type(w.t("SeedAmount"), "7,5")
        val deleted = RawRecord.read(space, "crosses", JsonObject(opened.data + mapOf(
            "deletedAt" to JsonPrimitive("2026-01-04T12:00:00Z"), "DeletedAt" to JsonNull, "future" to JsonPrimitive(37))).toString())
        runBlocking { app.records.open().saveLocal(listOf(deleted)) }
        click(w.t("Save"))
        val question = app.getString(R.string.newer_gone_title)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(question).fetchSemanticsNodes().isNotEmpty() }
        assertNull(arrived)
        runBlocking { assertEquals(deleted.json, app.records.open().find(opened.key)!!.json) }
        click(app.getString(R.string.newer_bring_back))
        verify("crosses", "seedAmount", JsonPrimitive(7.5))
        runBlocking {
            val restored = app.records.open().find(opened.key)!!
            assertEquals(JsonNull, restored.data["deletedAt"])
            assertEquals(JsonNull, restored.data["DeletedAt"])
            assertEquals(JsonPrimitive(37), restored.data["future"])
        }
    }

    @Test fun savePollenFromItsEditorKeepsTheTextAmountAndCollectedDate() {
        open("pollen/new")
        ui.onNodeWithText(w.t("PollenCollectedOn"), substring = true).assertExists()
        type(w.t("TypedNameLabel", w.t("PollenFrom")), "South window")
        click(w.t("PollenMore"))
        type(w.t("PollenAmount"), "1,5 tubes")
        click(w.t("Save"))
        verify("pollen", "amount", JsonPrimitive("1,5 tubes"))
        runBlocking {
            val row = app.records.open().list(space, "pollen").single { it.data.word("fromName") == "South window" }
            assertNotNull(row.data.word("collectedOn"))
        }
    }
}
