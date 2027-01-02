package app.stikling.plantform

import android.app.Activity
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApp
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.SyncStatus
import app.stikling.account.Login
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.photos.PhotoInbox
import app.stikling.photos.PhotoRound
import app.stikling.photos.PhotoTarget
import app.stikling.photos.ShareActivity
import app.stikling.photos.TestPhotos
import app.stikling.pressBackInSheet
import app.stikling.problems.ProblemRecords.collection
import app.stikling.receiving.ReceiveActivity
import app.stikling.reminders.ReminderNotification
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import app.stikling.testStatus
import app.stikling.today.TodayUi
import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A tap that drops a form with something unsaved asks first, also when another page covers the form. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnsavedFormsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private val question = "Leave without saving?"
    private val one = "1 form you have open isn't saved yet."
    private val two = "2 forms you have open aren't saved yet."

    private fun await(what: SemanticsMatcher) = try {
        ui.waitUntil("Shows ${what.description}", 20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()
        }
    } catch (timeout: ComposeTimeoutException) {
        throw AssertionError("Missing ${what.description} on screen:\n" + ui.onAllNodes(isRoot()).printToString(), timeout)
    }
    private fun await(text: String) = await(hasText(text))
    private fun box(label: String) = ui.onNode(hasSetTextAction() and hasText(label))
    private fun type(label: String, text: String) = box(label).performScrollTo().performTextReplacement(text)
    private fun tap(text: String) = ui.onNode(hasText(text) and hasClickAction()).performClick()
    /** A form can have a day that says Today, so the tab is found as a tab. */
    private fun tapTab(name: String) = ui.onNode(hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
    private fun tapIcon(name: String) = ui.onNodeWithContentDescription(name).performClick()
    private fun waiting() = app.photos.state.value.waiting.orEmpty().size
    private fun noQuestion() = ui.onNodeWithText(question).assertDoesNotExist()

    private fun seed() {
        runBlocking {
            app.records.open().saveLocal(listOf(record("plants", """{"id":"${id(1)}","nickname":"Fern","genus":"Nephrolepis"}"""),
                record("wishes", """{"id":"${id(3)}","genus":"Monstera","createdAt":"2024-01-01T00:00:00Z"}""")))
        }
        app.collectionView.value = CollectionView(revision = 1)
    }

    private fun choosePhoto() {
        ui.onNode(hasText("Add a photo") and hasClickAction()).performScrollTo().performClick()
        tap("Choose from gallery")
        lateinit var request: org.robolectric.shadows.ShadowActivity.IntentForResult
        ui.activityRule.scenario.onActivity { request = shadowOf(it).nextStartedActivityForResult }
        val address = Uri.parse("content://gallery.test/covered")
        shadowOf(app.contentResolver).registerInputStreamSupplier(address) { ByteArrayInputStream(TestPhotos.jpeg()) }
        val result = Intent().apply {
            data = address
            clipData = ClipData.newRawUri(null, address)
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(address))
        }
        ui.activityRule.scenario.onActivity { it.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, result) }
        ui.waitUntil(20_000) { waiting() > 0 }
    }

    /** From the form for a propagation: one that has its own roots, and the form for a plant on top of it with nothing changed. */
    private fun coverWithAPlant() {
        await(hasContentDescription("Type: Cutting"))
        choosePhoto()
        ui.onNodeWithContentDescription("Type: Cutting").performScrollTo().performClick()
        tap("Offset / pup")
        ui.onNode(hasText("Add it as a plant") and hasClickAction()).performScrollTo().performClick()
        await(hasSetTextAction() and hasText("Genus"))
    }

    /** From a plant's page. */
    private fun startAndCover() {
        await(hasContentDescription("More about this plant"))
        tapIcon("More about this plant")
        tap("Start a propagation")
        coverWithAPlant()
    }

    private fun startFromPropagateAndCover() {
        tapTab("Propagate")
        await("Start a propagation")
        tap("Start a propagation")
        await(hasSetTextAction() and hasText("Genus"))
        coverWithAPlant()
    }

    private fun openFromSearch() {
        tapIcon("Search")
        await(hasSetTextAction())
        ui.onNode(hasSetTextAction()).performTextInput("Fern")
        val hit = hasText("Fern") and hasClickAction() and !hasSetTextAction()
        await(hit)
        ui.onNode(hit).performClick()
    }

    private fun staysAndThenLeaves(about: String = one, photos: String = "there", way: () -> Unit) {
        way()
        await(question)
        ui.onNodeWithText(about, substring = true).assertExists()
        ui.onNodeWithText("The photos you added $photos are removed too.", substring = true).assertExists()
        ui.onNodeWithText("Keep editing").performClick()
        box("Genus").assertExists()
        assertEquals(1, waiting())
        way()
        await(question)
        ui.onNodeWithText("Leave").performClick()
        ui.waitUntil(20_000) { waiting() == 0 }
        noQuestion()
    }

    private fun tapWidget() = openWith(ReminderNotification.EXTRA_OPEN_TODAY)
    private fun openWith(extra: String) {
        val open = Intent.makeMainActivity(ComponentName(app, MainActivity::class.java)).putExtra(extra, true)
        ui.activityRule.scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, open) }
    }

    private fun openLink(link: String) {
        val intent = Intent.makeMainActivity(ComponentName(app, MainActivity::class.java)).putExtra(ReceiveActivity.EXTRA_LINK, link)
        ui.activityRule.scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, intent) }
    }

    private fun typeAWish() {
        tapTab("More")
        await("Wishlist")
        ui.onNodeWithText("Wishlist").performScrollTo().performClick()
        await("Add a wish")
        ui.onAllNodesWithText("Add a wish")[0].performClick()
        await(hasSetTextAction() and hasText("Genus"))
        type("Genus", "Monstera")
    }

    /** Opening the search only covers a form, which comes back as it was, also when the phone is turned in between. */
    private fun lookInTheSearch(kept: () -> Unit) {
        for (turned in listOf(false, true)) {
            tapIcon("Search")
            await("Search everything")
            noQuestion()
            if (turned) {
                ui.activityRule.scenario.recreate()
                await("Search everything")
            }
            tapIcon("Close search")
            noQuestion()
            kept()
        }
    }

    private fun openBasil() {
        runBlocking {
            app.records.open().saveLocal(listOf(record("propagations",
                """{"id":"${id(4)}","nickname":"Basil","type":"Cutting","medium":"Water","initialCount":3,"startedOn":"2026-03-01","stage":"Started"}""")))
        }
        app.collectionView.value = CollectionView(revision = 1)
        tapTab("Propagate")
        await("Basil")
        ui.onNodeWithText("Basil").performClick()
        await("Note")
    }

    @Test
    fun cancelAndThenChangingTabsDiscardsOnlyTheConfirmedNote() {
        openBasil()
        tap("Note")
        await("Add a note")
        ui.onNode(hasSetTextAction()).performTextInput("Not written yet")
        ui.onNode(hasText("Cancel") and hasClickAction()).performScrollTo().performClick()
        await(question)
        tap("Keep editing")
        ui.onNode(hasSetTextAction()).assertTextContains("Not written yet")
        ui.onNode(hasText("Cancel") and hasClickAction()).performScrollTo().performClick()
        await(question)
        tap("Leave")
        tapTab("More")
        noQuestion()
        ui.onNode(hasText("More") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertIsSelected()
        assertTrue(runBlocking { app.records.open().list(MainSpaces.collection, "timeline").isEmpty() })
    }

    @Test
    fun aWidgetAsksAboutTheRecipientOfACuttingUntilItIsSaved() {
        openBasil()
        tap("Rooting?")
        val end = hasText("Gave some away") and hasClickAction()
        await(end)
        ui.onNode(end).performScrollTo().performClick()
        val recipient = hasSetTextAction() and hasText("Who got it?", substring = true)
        await(recipient)
        ui.onNode(recipient).performScrollTo().performTextInput("Aunt Fern")
        tapWidget()
        await(question)
        tap("Keep editing")
        ui.onNode(recipient).assertTextContains("Aunt Fern")
        ui.activityRule.scenario.recreate()
        await(recipient)
        tapWidget()
        await(question)
        tap("Keep editing")
        ui.onNode(recipient).assertTextContains("Aunt Fern")
        ui.onNode(hasText("Mark as given away") and hasClickAction()).performScrollTo().performClick()
        ui.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ui.onAllNodes(recipient).fetchSemanticsNodes().isEmpty()
        }
        val lines = runBlocking { app.records.open().list(MainSpaces.collection, "timeline") }
        assertEquals(1, lines.size)
        assertTrue(lines.single().data["text"].toString().contains("Aunt Fern"))
        tapWidget()
        noQuestion()
        ui.onNode(hasText("Today") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertIsSelected()
    }

    @Test
    fun anUndrawnStageChoiceIsGuardedForExactlyAsLongAsItsModelSurvives() {
        val application = app
        val restart = Restart(ui)
        var readyAtStart = true
        lateinit var ready: MutableState<Boolean>
        restart.show {
            ready = remember { mutableStateOf(readyAtStart) }
            StiklingApp(application.account, TodayUi.Loading, SyncStatus(active = ActiveRecords().takeIf { ready.value }),
                refresh = {}, collection = CollectionView(), plants = { _, _ -> }, onStartRound = {}, systemColours = false,
                systemColoursAvailable = false, onSystemColoursChanged = {})
        }
        openBasil()
        tap("Rooting?")
        val end = hasText("Gave some away") and hasClickAction()
        await(end)
        ui.onNode(end).performScrollTo().performClick()
        val recipient = hasSetTextAction() and hasText("Who got it?", substring = true)
        await(recipient)
        ui.onNode(recipient).performScrollTo().performTextInput("Still here")

        // Rotate before the collection is ready to redraw. The form still lives in the same model.
        readyAtStart = false
        restart.turn()
        ui.onNode(recipient).assertDoesNotExist()
        tapTab("Today")
        await(question)
        tap("Keep editing")
        ui.runOnIdle { ready.value = true }
        await(recipient)
        ui.onNode(recipient).assertTextContains("Still here")

        // The draft is also saved with the page, so a genuinely new model still asks before it is
        // dropped. Leaving it then drops it, and nothing is handed over.
        restart.now()
        tapTab("Today")
        await(question)
        tap("Leave")
        ui.onNode(hasText("Today") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertIsSelected()
        assertTrue(runBlocking { application.records.open().list(MainSpaces.collection, "timeline").isEmpty() })
    }

    @Test
    fun aWidgetTapDuringAPendingNoteSaveDoesNotOfferToDiscardIt() {
        openBasil()
        tap("Note")
        await("Add a note")
        ui.onNode(hasSetTextAction()).performTextInput("Counted three roots")
        val save = hasText("Add note") and hasClickAction()
        await(save and isEnabled())
        val store = runBlocking { app.records.open() }
        // Keep the write waiting at the same boundary as a pull, not for an estimated duration.
        runBlocking {
            store.withPullLock {
                ui.onNode(save).performScrollTo().performClick()
                await(save and !isEnabled())
                ui.activityRule.scenario.recreate()
                await(save and !isEnabled())
                tapWidget()
                noQuestion()
                ui.onNode(hasText("Counted three roots")).assertTextContains("Counted three roots").assertIsNotEnabled()
                ui.onNode(save).assertIsNotEnabled()
            }
        }
        ui.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ui.onAllNodes(save).fetchSemanticsNodes().isEmpty()
        }
        val notes = runBlocking { store.list(MainSpaces.collection, "timeline") }
        assertEquals(listOf(kotlinx.serialization.json.JsonPrimitive("Counted three roots")), notes.map { it.data["text"] })
        tapWidget()
        noQuestion()
        ui.onNode(hasText("Today") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertIsSelected()
    }

    @Test
    fun aSubmittedNoteStaysGuardedBeforeTheCollectionIsDrawnAgain() {
        val application = app
        val restart = Restart(ui)
        var readyAtStart = true
        lateinit var ready: MutableState<Boolean>
        var widget by mutableStateOf(0)
        restart.show {
            ready = remember { mutableStateOf(readyAtStart) }
            StiklingApp(application.account, TodayUi.Loading, SyncStatus(active = ActiveRecords().takeIf { ready.value }),
                refresh = {}, collection = CollectionView(), plants = { _, _ -> }, onStartRound = {}, systemColours = false,
                systemColoursAvailable = false, onSystemColoursChanged = {}, openToday = widget)
        }
        openBasil()
        tap("Note")
        await("Add a note")
        ui.onNode(hasSetTextAction()).performTextInput("After turning")
        val save = hasText("Add note") and hasClickAction()
        await(save and isEnabled())
        val store = runBlocking { application.records.open() }
        runBlocking {
            store.withPullLock {
                ui.onNode(save).performScrollTo().performClick()
                await(save and !isEnabled())
                readyAtStart = false
                restart.turn()
                ui.onNode(save).assertDoesNotExist()
                ui.runOnIdle { widget++ }
                noQuestion()
                tapTab("More")
                noQuestion()
                ui.onNode(hasText("Propagate") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertIsSelected()
            }
        }
        ui.runOnIdle { ready.value = true }
        await(hasText("Note") and hasClickAction())
        ui.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ui.onAllNodes(save).fetchSemanticsNodes().isEmpty() &&
                runBlocking { store.list(MainSpaces.collection, "timeline").isNotEmpty() }
        }
        val notes = runBlocking { store.list(MainSpaces.collection, "timeline") }
        assertEquals(listOf(kotlinx.serialization.json.JsonPrimitive("After turning")), notes.map { it.data["text"] })
        ui.runOnIdle { widget++ }
        noQuestion()
        ui.onNode(hasText("Today") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertIsSelected()
    }

    @Test
    fun aCountOnlyKindAndItsParentNoteAreEachProtectedUntilTheyClose() {
        openBasil()
        tap("Note")
        await("Add a note")
        ui.onNode(hasSetTextAction()).performTextInput("Keep my note")
        ui.onNode(hasText("Measure") and hasClickAction()).performScrollTo().performClick()
        ui.onNode(hasText("Add a kind") and hasClickAction()).performScrollTo().performClick()
        await("Count")
        tap("Count") // No name typed: only the unit changed.

        tapWidget()
        await(question)
        ui.onNodeWithText(two, substring = true).assertExists()
        tap("Keep editing")
        ui.onNode(hasText("Count") and isSelectable()).assertIsSelected()
        // The inner sheet's Cancel must not silently lose that choice either.
        ui.onNode(hasText("Cancel") and hasClickAction() and
            hasAnyAncestor(hasAnyDescendant(hasText("Measured as")))).performScrollTo().performClick()
        await(question)
        tap("Leave")
        await("Keep my note")

        tapWidget()
        await(question)
        ui.onNodeWithText("What you changed here isn't saved yet.", substring = true).assertExists()
        tap("Keep editing")
        ui.onNode(hasSetTextAction() and hasText("Keep my note")).assertExists()
    }

    private fun openPromiseAction(action: String): RawRecord {
        seed()
        val promise = record("promises", """{"id":"${id(8)}","of":"Plant","subjectId":"${id(1)}","to":"Anna",
            "state":"Reserved","madeOn":"2026-03-01","price":150,"createdAt":"2026-03-01T12:00:00Z"}""")
        runBlocking { app.records.open().saveLocal(listOf(promise)) }
        app.collectionView.value = CollectionView(revision = 2)
        tapTab("Plants")
        await("Fern")
        ui.onNodeWithText("Fern").performClick()
        await(hasContentDescription("More about this plant"))
        val button = hasText(action) and hasClickAction()
        // The card and sections above it load independently of the plant, so re-scroll until the button is actually on screen.
        ui.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            runCatching {
                ui.onNode(hasScrollToNodeAction()).performScrollToNode(button)
                ui.onNode(button).performScrollTo().assertIsDisplayed()
            }.isSuccess
        }
        ui.onNode(button).performSemanticsAction(SemanticsActions.OnClick)
        return promise
    }

    @Test
    fun aHandoverKeepsThePaymentChoiceUntilItIsExplicitlyLeft() {
        val promise = openPromiseAction("Hand over")
        val paid = hasText("They paid 150") and isToggleable()
        await(paid)
        ui.onNode(paid).performScrollTo().performClick()
        ui.pressBackInSheet()
        await(question)
        tap("Keep editing")
        ui.onNode(paid).assertIsOn()
        tapWidget()
        await(question)
        tap("Keep editing")
        ui.onNode(paid).assertIsOn()
        tapWidget()
        await(question)
        tap("Leave")
        noQuestion()
        ui.onNode(paid).assertDoesNotExist()
        assertEquals(promise, runBlocking { app.records.open().find(promise.key) })
    }

    @Test
    fun aWidgetCannotHideTheResultOfDeletingAPromise() {
        val promise = openPromiseAction("Delete")
        val confirmation = "Delete this promise?"
        await(confirmation)
        val confirm = hasText("Delete") and hasClickAction() and hasAnyAncestor(isDialog())
        val store = runBlocking { app.records.open() }
        runBlocking {
            store.withPullLock {
                ui.onNode(confirm).performClick()
                await(confirm and !isEnabled())
                tapWidget()
                noQuestion()
                ui.onNodeWithText(confirmation).assertExists()
                ui.onNode(confirm).assertIsNotEnabled()
            }
        }
        ui.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ui.onAllNodesWithText(confirmation).fetchSemanticsNodes().isEmpty()
        }
        val stamp = runBlocking { store.find(promise.key) }?.data?.get("deletedAt")
        assertTrue(stamp != null && stamp != kotlinx.serialization.json.JsonNull)
        tapWidget()
        noQuestion()
        ui.onNode(hasText("Today") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertIsSelected()
    }

    @Test
    fun aQuestionGoesAwayWhenSyncEndsTheFormItIsAbout() {
        val forms = UnsavedForms({ })
        val form = UnsavedForm("form", FormPlace.More, "space", null, photos = false)
        var moved = false
        forms.draw(form, unsaved = true) {}
        forms.ask({ _, _ -> true }) { moved = true }
        assertEquals(true, forms.askedAboutDrawn)
        forms.draw(form, unsaved = false) {}
        assertEquals(false, forms.askedAboutDrawn)
        assertEquals(false, moved)
        forms.ask({ _, _ -> true }) { moved = true }
        assertEquals(true, moved)
    }

    @Test
    fun aPlantsFormIsKeptUnderTheSearch() {
        seed()
        tapTab("Plants")
        await("Fern")
        ui.onNodeWithText("Fern").performClick()
        await(hasContentDescription("Edit plant"))
        tapIcon("Edit plant")
        await(hasSetTextAction() and hasText("Nickname"))
        type("Nickname", "Fred")

        lookInTheSearch {
            await(hasSetTextAction() and hasText("Nickname"))
            box("Nickname").assertTextContains("Fred")
        }
    }

    @Test
    fun aMoreResultKeepsTheUsualChoiceForACoveredDraft() {
        typeAWish()
        fun trySettings() {
            tapIcon("Search")
            await(hasSetTextAction())
            ui.onNode(hasSetTextAction()).performTextInput("sprog")
            await("PAGES · 1")
            tap("Settings")
            await(question)
        }
        trySettings()
        tap("Keep editing")
        tapIcon("Close search")
        await(hasSetTextAction() and hasText("Genus"))
        box("Genus").assertTextContains("Monstera")

        trySettings()
        tap("Leave")
        await("Appearance")
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        await("PAGES · 1")
        ui.onNode(hasSetTextAction()).assertTextContains("sprog")
    }

    @Test
    fun aWishAndItsPhotoAreKeptUnderTheSearch() {
        typeAWish()
        choosePhoto()

        lookInTheSearch {
            await(hasSetTextAction() and hasText("Genus"))
            box("Genus").assertTextContains("Monstera")
            assertEquals(1, waiting())
        }
    }

    @Test
    fun aSupplyIsKeptUnderTheSearch() {
        tapTab("More")
        await("All supplies")
        ui.onNodeWithText("All supplies").performScrollTo().performClick()
        await("Stock")
        ui.onNodeWithText("Stock").performClick()
        await("Add a supply")
        ui.onNodeWithText("Add a supply").performClick()
        val name = hasSetTextAction() and hasText("Name", substring = true)
        await(name)
        ui.onNode(name).performScrollTo().performTextInput("Orchid bark")

        lookInTheSearch {
            await(name)
            ui.onNode(name).assertTextContains("Orchid bark")
        }
    }

    @Test
    fun theSearchCanTellThatAFormOnScreenIsSaving() {
        val guard = UnsavedForms({})
        val form = UnsavedForm(id(9), FormPlace.More, MainSpaces.collection.id, makes = null, photos = false)

        guard.draw(form, true, saving = true) {}
        assertEquals(true, guard.isSaving)
        guard.cover(id(9))
        assertEquals(false, guard.isSaving)
        guard.draw(form, true) {}
        assertEquals(false, guard.isSaving)
    }

    @Test
    fun restoringAnUndrawnDraftKeepsTheWriteOnlyWithItsOriginalModel() {
        val submission = FormSubmission()
        val form = UnsavedForm("propagation-sheet|visit", FormPlace.Propagate, MainSpaces.collection.id,
            makes = null, photos = false, submission = submission)
        val before = UnsavedForms({})
        before.draw(form, true) {}
        submission.phase = FormSubmission.Phase.Writing
        val onDisk = Json.decodeFromString<List<UnsavedForm>>(before.save())
        val afterTurn = UnsavedForms({}, onDisk + before.keptByModels())
        var moved = false
        fun tap(guard: UnsavedForms) = guard.ask({ item, _ -> item.id == form.id }) { moved = true }
        tap(afterTurn)
        assertTrue(afterTurn.asked.isEmpty())
        assertFalse(moved)

        val afterDeath = UnsavedForms({}, onDisk)
        tap(afterDeath)
        assertEquals(listOf(form.id), afterDeath.asked.map { it.id })
        assertFalse(moved)

        submission.phase = FormSubmission.Phase.Editing // The write failed; the unsaved text can still be kept.
        tap(afterTurn)
        assertEquals(listOf(form.id), afterTurn.asked.map { it.id })
        afterTurn.stay()
        submission.phase = FormSubmission.Phase.Saved // The retry finished before redraw.
        tap(afterTurn)
        assertTrue(moved)
        assertFalse(afterTurn.knowsUndrawn(form.id))
    }

    @Test
    fun aWidgetAsksOnceAboutTheWishAndTheChoicesOnTopBeforeEitherCloses() {
        typeAWish()
        choosePhoto()
        val tile = hasContentDescription("Photo 1,", substring = true)
        fun tickIt() {
            openWith(ShareActivity.EXTRA_OPEN_PHOTOS)
            await(tile)
            ui.onNode(tile).assertIsOff().performClick().assertIsOn()
        }
        tickIt()
        tapWidget()
        tapWidget()
        await(question)
        ui.onNodeWithText(two, substring = true).assertExists()
        ui.onNodeWithText("The photos you added there are removed too.", substring = true).assertExists()

        ui.activityRule.scenario.recreate() // The outstanding question isn't approval.
        await(question)
        tap("Keep editing")
        ui.onNode(tile).assertIsOn()
        assertEquals(1, waiting())
        back() // Leaving just the inbox discards its changed selection, not the wish or its reserved photo.
        await(hasText(app.getString(R.string.plant_form_leave_text)) and hasAnyAncestor(isDialog()))
        ui.onAllNodes(isDialog()).assertCountEquals(1)
        tap("Leave")
        await(hasSetTextAction() and hasText("Genus"))
        assertEquals(1, waiting())
        box("Genus").assertTextContains("Monstera")

        tickIt()
        tapWidget()
        await(hasText(two, substring = true))
        tap("Leave")
        // A second question, or dropping just the top choices, never reaches this destination.
        await(hasText("Today") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and isSelected())
        noQuestion()
        ui.waitUntil(20_000) { waiting() == 0 }
        assertTrue(runBlocking { app.records.open().list(MainSpaces.collection, "wishes").isEmpty() })
    }

    @Test
    fun evenAnUntouchedPhotoPageStaysInFrontWhenALinkWouldCloseTheWishBelowIt() {
        typeAWish()
        openWith(ShareActivity.EXTRA_OPEN_PHOTOS)
        await("Add photos")
        val link = "https://stikling.app/received/short"
        openLink(link)
        await(question)
        ui.onNodeWithText(one, substring = true).assertExists()
        tap("Keep editing")
        await("Add photos")
        box("Genus").assertDoesNotExist()
        back()
        await(hasSetTextAction() and hasText("Genus"))
        box("Genus").assertTextContains("Monstera")
        openWith(ShareActivity.EXTRA_OPEN_PHOTOS)
        await("Add photos")
        openLink(link)
        await(question)
        tap("Leave")
        await(link)
        noQuestion()
        assertTrue(runBlocking { app.records.open().list(MainSpaces.collection, "wishes").isEmpty() })
    }

    @Test
    fun aQuestionFromTheOldCollectionCannotDiscardTheWishPhotoInTheNewOne() {
        typeAWish()
        choosePhoto()
        openWith(ShareActivity.EXTRA_OPEN_PHOTOS)
        val tile = hasContentDescription("Photo 1,", substring = true)
        await(tile)
        ui.onNode(tile).performClick().assertIsOn()
        val link = "https://stikling.app/received/short"
        openLink(link)
        await(question)
        val oldPhotos = app.photos.state.value.waiting.orEmpty().map { it.id }
        val viewer = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Viewer)
        ui.runOnIdle {
            app.collectionView.value = CollectionView(viewer.space, revision = 2)
            app.testStatus().value = SyncStatus(signedIn = true, localLoaded = true, active = viewer)
        }
        ui.waitUntil(20_000) { ui.onAllNodesWithText(question).fetchSemanticsNodes().isEmpty() }
        ui.onNode(tile).assertIsOff()
        ui.onNodeWithText(link).assertDoesNotExist()
        tapWidget()
        await(hasText("Today") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and isSelected())
        noQuestion()
        assertEquals(oldPhotos, app.photos.state.value.waiting.orEmpty().map { it.id })
        assertTrue(runBlocking { app.records.open().list(viewer.space, "photos").isEmpty() })
    }

    @Test
    fun aLinkDuringPhotoPlacementWaitsBeforeAskingAboutTheCoveredWish() {
        val store = runBlocking { app.records.open() }
        runBlocking {
            store.saveLocal(listOf(record("plants", """{"id":"${id(1)}","nickname":"Fern","fromNewerVersion":"still here"}""")))
        }
        app.collectionView.value = CollectionView(revision = 1)
        typeAWish()
        val address = Uri.parse("content://gallery.test/not-a-draft")
        shadowOf(app.contentResolver).registerInputStreamSupplier(address) { ByteArrayInputStream(TestPhotos.jpeg()) }
        runBlocking { app.photos.add(listOf(address), null)!!.join() }
        openWith(ShareActivity.EXTRA_OPEN_PHOTOS)
        await("Add photos")
        val fern = hasText("Fern") and hasClickAction()
        await(fern)
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(fern)
        ui.onNode(fern).performClick()
        val link = "https://stikling.app/received/short"
        runBlocking {
            store.withPullLock {
                tap("Add 1 photo")
                await(hasText("Working…") and hasClickAction() and !isEnabled())
                openLink(link)
                tapWidget() // The link takes precedence, but neither tap may close a write in progress.
                noQuestion()
                ui.onNode(hasText("Working…") and hasClickAction()).assertIsNotEnabled()
                ui.onNodeWithText(link).assertDoesNotExist()
            }
        }
        await(question)
        ui.onNodeWithText(one, substring = true).assertExists() // The photos were saved; only the wish still needs an answer.
        tap("Keep editing")
        await("1 photo added to Fern.")
        back()
        await(hasSetTextAction() and hasText("Genus"))
        box("Genus").assertTextContains("Monstera")
        assertEquals(1, runBlocking { store.list(MainSpaces.collection, "photos").size })
        assertEquals(kotlinx.serialization.json.JsonPrimitive("still here"),
            runBlocking { store.list(MainSpaces.collection, "plants").single().data["fromNewerVersion"] })
    }

    @Test
    fun aWishThatThePhotosPageCoveredAsks() {
        val here = "What you changed here isn't saved yet."
        for (way in listOf<() -> Unit>({ tapTab("More") }, ::tapWidget)) {
            typeAWish()
            choosePhoto()
            openWith(ShareActivity.EXTRA_OPEN_PHOTOS)
            await(hasContentDescription("Chosen for a wish that wasn't saved"))
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            await(hasSetTextAction() and hasText("Genus"))
            box("Genus").assertTextContains("Monstera")
            staysAndThenLeaves(here, "here", way)
            box("Genus").assertDoesNotExist()
        }
    }

    @Test
    fun aWishIsStillKnownWhenThePhoneIsTurned() {
        typeAWish()
        choosePhoto()
        ui.activityRule.scenario.recreate()
        await(hasSetTextAction() and hasText("Genus"))

        tapTab("Plants")
        await(question)
        ui.onNodeWithText("Keep editing").performClick()
        ui.activityRule.scenario.recreate()
        await(hasSetTextAction() and hasText("Genus"))
        box("Genus").assertTextContains("Monstera")
        assertEquals(1, waiting())

        tapTab("Plants")
        ui.onNodeWithText("Leave").performClick()
        ui.waitUntil(20_000) { waiting() == 0 }
        tapTab("More")
        noQuestion()
    }

    @Test
    fun aSavedShelfPhotoIsNotAskedAboutAfterItOpened() {
        runBlocking { app.records.open().saveLocal(listOf(record("places", """{"id":"${id(5)}","name":"Green room"}"""))) }
        app.collectionView.value = CollectionView(revision = 1)
        tapTab("More")
        await("Shelf photos")
        ui.onNodeWithText("Shelf photos").performScrollTo().performClick()
        await("Add a photo")
        tap("Add a photo")
        await("What is in the photo?")
        ui.onNode(hasText("Green room") and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
        choosePhoto()
        val save = hasText("Save") and hasClickAction() and isEnabled()
        await(save)
        ui.onNode(save).performScrollTo().performClick()
        // Newly saved photos open directly in marking mode, not the read-only photo view.
        await(hasText(app.getString(R.string.shelf_mark_done)) and hasClickAction())
        await(hasContentDescription(app.getString(R.string.shelf_photos_mark_keys_label)))

        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        await("Add a photo")
        tapTab("More")

        noQuestion()
        await("Wishlist")
    }

    @Test
    fun aWishAndACoveredPropagationAreAskedAboutAtOnce() {
        startFromPropagateAndCover()
        typeAWish()

        tapTab("Propagate")
        await(question)
        ui.onNodeWithText(two, substring = true).assertExists()
        ui.onNodeWithText("Keep editing").performClick()
        box("Genus").assertTextContains("Monstera")
        assertEquals(1, waiting())

        tapTab("Propagate")
        ui.onNodeWithText("Leave").performClick()
        await("Start a propagation")
        ui.waitUntil(20_000) { waiting() == 0 }
        tapTab("More")
        noQuestion()
    }

    @Test
    fun thePhotosOfAWishThatIsNotDrawnAreDropped() {
        val dropped = mutableListOf<PhotoTarget>()
        val before = UnsavedForms({})
        before.draw(UnsavedForm(id(9), FormPlace.More, MainSpaces.collection.id, SubjectType.Wish, photos = true), true) {}
        val guard = UnsavedForms(dropped::add, Json.decodeFromString<List<UnsavedForm>>(before.save()))
        var gone = 0

        guard.ask({ form, _ -> form.place == FormPlace.More }) { gone++ }
        assertEquals(0, gone)
        guard.leave()

        assertEquals(listOf(PhotoTarget(MainSpaces.collection, SubjectType.Wish, id(9), draft = true)), dropped)
        assertEquals(1, gone)
    }

    @Test
    fun aSupplyThatIsTypedAsksWhenTheWidgetIsTapped() {
        tapTab("More")
        await("All supplies")
        ui.onNodeWithText("All supplies").performScrollTo().performClick()
        await("Stock")
        ui.onNodeWithText("Stock").performClick()
        await("Add a supply")
        ui.onNodeWithText("Add a supply").performClick()
        val name = hasSetTextAction() and hasText("Name", substring = true)
        await(name)
        ui.onNode(name).performScrollTo().performTextInput("Orchid bark")
        ui.activityRule.scenario.recreate()
        await(name)

        tapWidget()
        await(question)
        ui.onNodeWithText("Keep editing").performClick()
        ui.onNode(name).assertTextContains("Orchid bark")
        tapWidget()
        await(question)
        ui.onNodeWithText("Leave").performClick()
        ui.waitUntil(20_000) { ui.onAllNodes(name).fetchSemanticsNodes().isEmpty() }
        tapTab("More")
        noQuestion()
    }

    /** A kind is typed in a sheet, which covers the bottom bar, so the way out is from outside the app. */
    private fun aKindAsksUntilItIsSaved(page: String, open: String, label: String) {
        val name = hasSetTextAction() and hasText(label)
        fun startOne() {
            tapTab("More")
            await(page)
            ui.onNodeWithText(page).performScrollTo().performClick()
            await(hasText(open) and hasClickAction())
            tap(open)
            await(name)
            ui.onNode(name).performScrollTo().performTextInput("Misted")
        }
        fun closed() = ui.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            // A save disables typing before it closes the sheet. The label stays until the sheet closes.
            ui.onAllNodes(hasText(label)).fetchSemanticsNodes().isEmpty()
        }

        startOne()
        ui.activityRule.scenario.recreate()
        await(name)
        tapWidget()
        await(question)
        ui.onNodeWithText("Keep editing").performClick()
        ui.onNode(name).assertTextContains("Misted")
        tapWidget()
        await(question)
        ui.onNodeWithText("Leave").performClick()
        closed()
        tapTab("More")
        noQuestion()

        startOne()
        ui.onNode(hasText("Add") and hasClickAction()).performScrollTo().performClick()
        closed()
        tapWidget()
        ui.waitForIdle()
        noQuestion()
    }

    private val every = hasSetTextAction() and hasText("Every")

    private fun newCareInterval() {
        tapTab("More")
        await("Care intervals")
        ui.onNodeWithText("Care intervals").performScrollTo().performClick()
        await(hasText("Add an interval") and hasClickAction())
        tap("Add an interval")
        await(every)
    }

    private fun back() = ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }

    @Test
    fun aCareIntervalThatIsTypedAsksOnEveryWayOut() {
        newCareInterval()
        type("Every", "5")
        ui.activityRule.scenario.recreate()
        await(every)

        val cancel = { ui.onNode(hasText("Cancel") and hasClickAction()).performScrollTo().performClick(); Unit }
        for (way in listOf<() -> Unit>(::back, cancel, ::tapWidget)) {
            way()
            await(question)
            ui.onNodeWithText("Keep editing").performClick()
            ui.onNode(every).assertTextContains("5")
        }

        back()
        await(question)
        ui.onNodeWithText("Leave").performClick()
        await(hasText("Add an interval") and hasClickAction())
        ui.onNode(every).assertDoesNotExist()
        tapTab("Plants")
        noQuestion()
    }

    @Test
    fun aKindOfCareThatIsTypedAsks() = aKindAsksUntilItIsSaved("Kinds of care", "Add a kind of care", "Name")

    @Test
    fun aKindOfMeasurementThatIsTypedAsks() = aKindAsksUntilItIsSaved("Measurements", "Add a kind", "Name of the kind")

    @Test
    fun aCareIntervalWithNothingToLoseIsNotAskedAbout() {
        newCareInterval()
        type("Every", "5")
        type("Every", "2")
        back()
        noQuestion()
        ui.onNode(every).assertDoesNotExist()

        tap("Add an interval")
        await(every)
        type("Every", "5")
        ui.onNode(hasText("Add interval") and hasClickAction()).performScrollTo().performClick()
        await(hasText("Every 5 weeks", substring = true))
        tapTab("Plants")
        noQuestion()
    }

    private fun openOrders() {
        tapTab("More")
        await("Orders")
        ui.onNodeWithText("Orders").performScrollTo().performClick()
    }

    @Test
    fun anOrderThatIsTypedAsksUntilItIsSaved() {
        val seller = hasSetTextAction() and hasText("Seller")
        fun startOne() {
            openOrders()
            await(hasText("New order") and hasClickAction())
            tap("New order")
            await(seller)
            type("Seller", "Leaf shop")
        }

        startOne()
        tapTab("Plants")
        await(question)
        ui.onNodeWithText("Keep editing").performClick()
        box("Seller").assertTextContains("Leaf shop")
        tapTab("Plants")
        await(question)
        ui.onNodeWithText("Leave").performClick()
        ui.waitUntil(20_000) { ui.onAllNodes(seller).fetchSemanticsNodes().isEmpty() }
        noQuestion()

        startOne()
        tap("Save")
        await("Order from Leaf shop")
        tapTab("Plants")
        ui.waitForIdle()
        noQuestion()
    }

    @Test
    fun aBoxWithSomethingPickedAsksUntilItIsUnpacked() {
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("orders", """{"id":"${id(1)}","sellerName":"Leaf shop","orderedOn":"2024-01-01","createdAt":"2024-01-01T00:00:00Z"}"""),
                record("orderItems", """{"id":"${id(2)}","orderId":"${id(1)}","name":"Fern","createdAt":"2024-01-01T00:00:00Z"}""")))
        }
        app.collectionView.value = CollectionView(revision = 1)
        val button = hasText("Unpack 1 item") and hasClickAction()
        fun open() {
            openOrders()
            await(hasText("Leaf shop") and hasClickAction())
            tap("Leaf shop")
            await(hasText("Unpack") and hasClickAction())
            tap("Unpack")
            await(button)
        }
        fun closed() = ui.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ui.onAllNodes(button).fetchSemanticsNodes().isEmpty()
        }

        open()
        ui.onNode(hasText("Cutting") and hasClickAction()).performScrollTo().performClick()
        tapWidget()
        await(question)
        ui.onNodeWithText("Keep editing").performClick()
        ui.onNode(hasText("Cutting") and isSelected()).assertExists()
        tapWidget()
        await(question)
        ui.onNodeWithText("Leave").performClick()
        closed()

        open()
        ui.onNode(button).performClick()
        closed()
        tapWidget()
        ui.waitForIdle()
        noQuestion()
    }

    @Test
    fun aPotThatIsTypedAsksUntilItIsSaved() {
        val name = hasSetTextAction() and hasText("Name (optional)")
        fun startOne() {
            tapTab("More")
            await("Pots")
            ui.onNodeWithText("Pots").performScrollTo().performClick()
            await("+ Add a nursery pot")
            tap("+ Add a nursery pot")
            await(name)
            type("Name (optional)", "Clear pot")
        }

        startOne()
        tapTab("Plants")
        await(question)
        ui.onNodeWithText("Keep editing").performClick()
        box("Name (optional)").assertTextContains("Clear pot")
        tapTab("Plants")
        await(question)
        ui.onNodeWithText("Leave").performClick()
        ui.waitUntil(20_000) { ui.onAllNodes(name).fetchSemanticsNodes().isEmpty() }
        noQuestion()

        startOne()
        ui.onNode(hasText("Add pot") and hasClickAction()).performScrollTo().performClick()
        await("+ Add a nursery pot")
        tapTab("Plants")
        ui.waitForIdle()
        noQuestion()
    }

    @Test
    fun everyWayOutOfTheSearchAsksAboutAFormUnderAnotherPage() {
        seed()
        for (way in listOf<() -> Unit>({ tapIcon("Close search") }, { tapTab("Plants") }, ::tapWidget)) {
            openFromSearch()
            startAndCover()
            staysAndThenLeaves(way = way)
            await(hasContentDescription("Search"))
        }
    }

    @Test
    fun aPageOpenedFromTodayAsks() {
        seed()
        val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(1))
        PhotoInbox(app).rounds.end(PhotoRound("round", target, 1, emptyList()), missing = 2)
        runBlocking { app.photos.load().join() }
        val missing = "2 photos didn’t come along. Choose them again."
        for (tab in listOf("Today", "More")) {
            await(missing)
            ui.onNodeWithText(missing).performClick()
            startAndCover()
            staysAndThenLeaves { tapTab(tab) }
            tapTab("Today")
        }
    }

    @Test
    fun aPlantOpenedFromAProblemAsks() {
        runBlocking { app.records.open().collection() }
        ui.activityRule.scenario.recreate()
        await("More")
        tapTab("More")
        ui.onNodeWithText("Pests and problems").performScrollTo().performClick()
        await("Thrips")
        ui.onNodeWithText("Yellow leaves", substring = true).performScrollTo().performClick()
        await("What happened")
        ui.onNodeWithText("Fern").performScrollTo().performClick()
        startAndCover()
        staysAndThenLeaves { tapTab("Plants") }
    }

    @Test
    fun aPlantOpenedFromTheWishlistAsksAlsoOnTheTabItIsUnder() {
        seed()
        for (tab in listOf("More", "Today")) {
            tapTab("More")
            ui.onNodeWithText("Wishlist").performScrollTo().performClick()
            await("Monstera")
            ui.onNode(hasSetTextAction()).performTextInput("Fern")
            val hit = hasText("Fern") and hasClickAction() and !hasSetTextAction()
            await(hit)
            ui.onNode(hit).performClick()
            startAndCover()
            staysAndThenLeaves { tapTab(tab) }
        }
    }

    @Test
    fun aCoveredFormIsStillKnownWhenThePhoneIsTurned() {
        startFromPropagateAndCover()
        ui.activityRule.scenario.recreate()
        await(hasSetTextAction() and hasText("Genus"))
        // Another tab only covers it
        tapTab("Today")
        noQuestion()
        ui.activityRule.scenario.recreate()
        await("Propagate")

        tapTab("Propagate")
        await(question)
        ui.onNodeWithText("Keep editing").performClick()
        assertEquals(1, waiting())
        tapTab("Propagate")
        ui.onNodeWithText("Leave").performClick()
        await("Start a propagation")
        ui.waitUntil(20_000) { waiting() == 0 }
    }

    @Test
    fun aCoveredFormIsStillKnownAfterJustOnePlantWasOpened() {
        seed()
        startFromPropagateAndCover()
        tapTab("Today")
        await("Just one plant")
        tap("Just one plant")
        await(hasContentDescription("Back to Today"))
        tapIcon("Back to Today")
        await("Propagate")

        tapTab("Propagate")
        await(question)
        ui.onNodeWithText("Leave").performClick()
        ui.waitUntil(20_000) { waiting() == 0 }
    }

    @Test
    fun twoFormsAreAskedAboutAtOnceAndStayKeepsBoth() {
        seed()
        openFromSearch()
        startAndCover()
        type("Nickname", "Young")
        tapIcon("Close search")
        await(question)
        ui.onNodeWithText(two, substring = true).assertExists()
        ui.onNodeWithText("Keep editing").performClick()
        ui.activityRule.scenario.recreate()
        await(hasSetTextAction() and hasText("Nickname"))
        box("Nickname").assertTextContains("Young")

        tapIcon("Close search")
        await(question)
        ui.onNodeWithText(two, substring = true).assertExists()
        ui.onNodeWithText("Keep editing").performClick()
        // The one underneath is still there too
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Leave").performClick()
        await(hasContentDescription("Type: Offset / pup"))
        assertEquals(1, waiting())

        tapIcon("Close search")
        ui.onNodeWithText("Leave").performClick()
        ui.waitUntil(20_000) { waiting() == 0 }
        tapTab("Plants")
        noQuestion()
    }

    @Test
    fun plantsKeepsACoveredFormSoNobodyIsAsked() {
        seed()
        tapTab("Plants")
        await("Fern")
        ui.onNodeWithText("Fern").performClick()
        startAndCover()
        tapTab("Today")
        noQuestion()
        tapTab("Plants")
        noQuestion()
        await(hasSetTextAction() and hasText("Genus"))
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        await(hasContentDescription("Type: Offset / pup"))
        assertEquals(1, waiting())
    }

    @Test
    fun aFormThatWentAwayWithTheSignInIsNotAskedAbout() {
        var active by mutableStateOf<ActiveRecords?>(ActiveRecords())
        val application = app
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    StiklingApp(
                        application.account, TodayUi.Loading, SyncStatus(localLoaded = true, lastSuccess = 1L, active = active), refresh = {},
                        collection = CollectionView(), plants = { _, _ -> }, onStartRound = {}, systemColours = false,
                        systemColoursAvailable = false, onSystemColoursChanged = {},
                    )
                }
            }
        }
        startFromPropagateAndCover()
        ui.runOnIdle { active = null }
        await(ui.activity.getString(R.string.sync_no_collection))
        ui.runOnIdle { active = ActiveRecords() }
        await("Start a propagation")

        tapTab("Today")
        noQuestion()
        tapTab("Propagate")
        noQuestion()
        await("Start a propagation")
    }

    @Test
    fun aFormThatGoesOnInAnotherRoleIsAskedAboutOnce() {
        val guard = UnsavedForms({})
        var active by mutableStateOf(ActiveRecords())
        var left = 0
        var gone = 0
        val application = app
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalUnsavedForms provides guard, LocalFormPlace provides FormPlace.Plants) {
                        PlantFormRoute(application, PlantFormSubject(id(9), true), id(9), active, 0, R.string.plants_back, leave = { left++ }, saved = {})
                    }
                }
            }
        }
        await(hasSetTextAction() and hasText("Nickname"))
        type("Nickname", "Fred")
        ui.runOnIdle { active = ActiveRecords(Login(null), role = CollectionRole.Helper) }
        await("You can't change plants in this collection.")

        ui.runOnIdle {
            guard.ask({ _, _ -> true }) { gone++ }
            assertEquals(listOf(id(9)), guard.asked.map { form -> form.id })
            guard.leave()
            assertEquals(1, left)
            assertEquals(1, gone)
            guard.ask({ _, _ -> true }) { gone++ }
            assertEquals(2, gone)
        }
    }

    @Test
    fun theFormsOnAStackOfPagesAreForgottenWithIt() {
        val guard = UnsavedForms({})
        var shown by mutableStateOf(true)
        var page by mutableStateOf("a")
        ui.activityRule.scenario.onActivity {
            it.setContent {
                CompositionLocalProvider(LocalUnsavedForms provides guard, LocalFormPlace provides FormPlace.Plants) {
                    if (shown) {
                        val holder = rememberSaveableStateHolder()
                        CompositionLocalProvider(LocalOpenForms provides rememberOpenForms(emptyList(), page)) {
                            holder.KeepPage(page) {
                                GuardForm(page, "space", makes = null, unsaved = true, photos = false, leave = {})
                            }
                        }
                    }
                }
            }
        }
        ui.runOnIdle { page = "b" }
        // The first page is covered and comes back as it was
        ui.runOnIdle { assertEquals(listOf(true, true), listOf("a", "b").map(guard::knows)) }
        // As when another collection is shown in its place
        ui.runOnIdle { shown = false }
        ui.runOnIdle { assertEquals(listOf(false, false), listOf("a", "b").map(guard::knows)) }
    }

    @Test
    fun aClosedPageTakesItsFormsWithIt() {
        val guard = UnsavedForms({})
        var page by mutableStateOf("a")
        lateinit var forms: OpenForms
        ui.activityRule.scenario.onActivity {
            it.setContent {
                CompositionLocalProvider(LocalUnsavedForms provides guard, LocalFormPlace provides FormPlace.Plants) {
                    val holder = rememberSaveableStateHolder()
                    forms = rememberOpenForms(emptyList(), page)
                    CompositionLocalProvider(LocalOpenForms provides forms) {
                        holder.KeepPage(page) {
                            GuardForm("form-$page", "space", makes = null, unsaved = true, photos = false, leave = {})
                        }
                    }
                }
            }
        }
        ui.runOnIdle { page = "b" }
        ui.runOnIdle {
            forms.close("b")
            page = "a"
        }
        // Only the one on the page that was closed. The page under it still has its own.
        ui.runOnIdle { assertEquals(listOf(true, false), listOf("form-a", "form-b").map(guard::knows)) }
    }

    /** As after Android stopped the app, while the page is still being read. */
    @Test
    fun aFormThatIsNotDrawnYetIsKnownToItsPageAndTakesItsPhotosWithIt() {
        val dropped = mutableListOf<String>()
        val form = UnsavedForm(NewPlant, FormPlace.Plants, "space", SubjectType.Plant, photos = true)
        val guard = UnsavedForms({ dropped += it.id }, listOf(form))
        val forms = OpenForms(mutableMapOf(NewPlant to "1|new:|form"))
        forms.guard = guard
        forms.top = "1|new:|form"
        assertTrue(forms.hasUndrawn())
        assertTrue(forms.hasPhotos())
        // Once it is drawn it asks by itself
        guard.draw(form, unsaved = true) {}
        assertFalse(forms.hasUndrawn())
        guard.cover(NewPlant)
        // It is not on the page that is on top of it
        forms.top = "2|plant:a"
        assertFalse(forms.hasUndrawn())
        assertFalse(forms.hasPhotos())
        forms.close("2|plant:a")
        assertTrue(guard.knows(NewPlant))
        forms.close("1|new:|form")
        assertFalse(guard.knows(NewPlant))
        assertEquals(listOf(NewPlant), dropped)
    }

    @Test
    fun aSavedFormKeepsItsPhotosWhenItsPageCloses() {
        val dropped = mutableListOf<String>()
        val form = UnsavedForm(NewPlant, FormPlace.Plants, "space", SubjectType.Plant, photos = true)
        val guard = UnsavedForms({ dropped += it.id }, listOf(form))
        val forms = OpenForms(mutableMapOf(NewPlant to "1|new:|form"))
        forms.guard = guard
        guard.forget(NewPlant)
        forms.close("1|new:|form")
        assertEquals(emptyList<String>(), dropped)
    }

    private companion object {
        /** The photos of a new plant wait under its id, so it has to be a real one. */
        const val NewPlant = "abcdef00-1234-4567-89ab-000000000001"
    }
}
