package app.stikling.plantform

import android.app.Activity
import android.content.Intent
import android.media.ExifInterface
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.settle
import app.stikling.pressBackInSheet
import app.stikling.reachItem
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.care.SubjectType
import app.stikling.core.sync.CollectionRole
import app.stikling.core.storage.MainSpaces
import app.stikling.identify.cameraFile
import app.stikling.photos.KeptPhoto
import app.stikling.photos.OriginalPhoto
import app.stikling.photos.PhotoTarget
import app.stikling.photos.TestPhotos
import app.stikling.plants.OpenPages
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The form in the real app, with its own database, on a phone without an account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantFormScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun seed(vararg plants: String) = runBlocking {
        app.records.open().saveLocal(plants.map { record("plants", it) } + record("places", """{"id":"${id(5)}","name":"Kitchen"}"""))
    }

    private val fern = """{"id":"${id(1)}","nickname":"Fern","genus":"Nephrolepis","notes":"Old note","placeId":"${id(5)}","madeUp":7}"""
    private fun plants() = runBlocking { app.records.open().list(MainSpaces.collection, "plants").map { it.data } }
    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

    private fun await(what: SemanticsMatcher) = ui.waitUntil("Shows ${what.description}", 10_000) { ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }
    private fun await(text: String) = await(hasText(text))
    private fun box(label: String) = ui.onNode(hasSetTextAction() and hasText(label))
    private fun type(label: String, text: String) = box(label).performScrollTo().performTextReplacement(text)
    private fun tap(text: String) = ui.onNode(hasText(text) and hasClickAction()).performClick()
    private fun goBack() = ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
    private fun awaitDescription(text: String) = ui.waitUntil("Shows $text", 10_000) {
        ui.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty()
    }
    private fun tapDescription(text: String) {
        awaitDescription(text)
        ui.onNodeWithContentDescription(text).performScrollTo().performClick()
    }

    /** Opens the folded part the light field is in. */
    private fun openLight(title: String = "Light where it stands") {
        ui.onNode(hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
            .performScrollTo().performClick()
    }

    /** The sheet scrolls; the plant form's own save button is outside its scrolling area. */
    private fun lightSave(label: String = "Save") = hasText(label) and hasClickAction() and
        hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))

    private fun openNew() {
        tap("Plants")
        await("Add plant")
        tap("Add plant")
        await(hasSetTextAction() and hasText("Genus"))
    }

    private fun openPlant() {
        tap("Plants")
        // The extra actions above the grid put even its first plant below a short landscape viewport.
        ui.reachItem(id(1), 10_000)
        await("Fern")
        ui.onNodeWithText("Fern").performClick()
        await(hasContentDescription("Edit plant"))
    }

    private fun openEdit() {
        openPlant()
        ui.onNodeWithContentDescription("Edit plant").performClick()
        await(hasSetTextAction() and hasText("Genus"))
    }

    @Test
    fun aPlantIsAddedFromPlantsAndItsPageOpens() {
        openNew()
        type("Genus", "Hoya")
        type("Nickname", "Climber")
        ui.onNode(hasText("+ New room")).performScrollTo().performClick()
        type("New room", "Hall")
        ui.onNode(hasText("Add plant") and hasClickAction()).assertHeightIsAtLeast(48.dp).performClick()

        await("About this plant")
        ui.onAllNodesWithText("Climber").onFirst().assertExists()
        assertEquals("Hoya", plants().single().text("genus"))
        assertNotNull(plants().single().text("placeId"))
        // Back goes to the list, not to the form that is done
        goBack()
        await("Search plants")
        assertEquals(1, plants().size)
    }

    /** Keeps a photo on the form that is open, as the sheet that finds names does. */
    private fun keepPhoto() {
        val file = cameraFile(app.cacheDir)
        file.writeBytes(TestPhotos.jpeg(exif = mapOf(ExifInterface.TAG_DATETIME_ORIGINAL to "2026:05:03 10:20:30")))
        val form = ui.runOnIdle { checkNotNull(formPhotos) }
        assertNotEquals(id(1), form.id)
        runBlocking { assertEquals(KeptPhoto.Added, app.photos.keepIdentification(OriginalPhoto(file, null, Instant.fromEpochSeconds(1), false), form)) }
        awaitDescription("Photo to keep on the plant")
    }

    private var formPhotos: PhotoTarget? = null

    private fun openStoredForm(): () -> Int {
        var opening by mutableIntStateOf(1)
        var closed = 0
        val active = checkNotNull(app.sync.state.value.active)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    key(opening) {
                        // The model's own target is what the form hands to the sheet
                        formPhotos = PhotoTarget(active.space, SubjectType.Plant, id(70 + opening), draft = true)
                        PlantFormRoute(app, PlantFormSubject(id(1), isNew = false), id(70 + opening), active, 0, R.string.plants_back,
                            leave = { closed++; opening++ }, saved = { closed++; opening++ })
                    }
                }
            }
        }
        await(hasSetTextAction() and hasText("Genus"))
        return { closed }
    }

    private fun stored(kind: String) = runBlocking { app.records.open().list(MainSpaces.collection, kind).map { it.data } }

    @Test
    fun aKeptPhotoOnAnEditedPlantWaitsForSaveAndGoesWhenTheFormIsLeft() {
        seed(fern)
        val closed = openStoredForm()
        val before = plants()
        keepPhoto()
        assertEquals(before, plants())
        assertTrue(stored("photos").isEmpty())
        assertTrue(runBlocking { app.media.photoUploads(MainSpaces.collection, null, 10) }.isEmpty())

        goBack()
        tap("Leave")
        ui.waitUntil(10_000) { closed() == 1 && app.photos.state.value.waiting?.isEmpty() == true }
        assertEquals(before, plants())
        assertTrue(stored("photos").isEmpty())

        // Leaving once drops nothing of the next opening, and there the photo is saved with the form
        await(hasSetTextAction() and hasText("Genus"))
        keepPhoto()
        ui.onNode(hasText("Save") and hasClickAction()).performClick()
        // The save ends on another thread, so the screen has to get its turn between the looks
        ui.waitUntil(10_000) { ui.runOnIdle { closed() } == 2 }
        val photo = stored("photos").single()
        assertEquals(id(1), photo.text("subjectId"))
        assertTrue(photo.text("takenAt")!!.startsWith("2026-05-03T10:20:30"))
        assertEquals(photo.text("id"), plants().single().text("coverPhotoId"))
        assertEquals("7", plants().single().text("madeUp"))
        assertTrue(app.photos.state.value.waiting!!.isEmpty())
    }

    @Test
    fun anOpenExplanationStaysOpenWhenThePhoneIsTurned() {
        openNew()
        ui.onNode(hasText("Watering") and hasClickAction()).performScrollTo().performClick()
        ui.onNodeWithContentDescription("What is the reading to water at?").performScrollTo().performClick()
        val help = "The moisture meter reading you water at"
        ui.onNodeWithText(help, substring = true).assertExists()

        for (turned in listOf("+w907dp-h412dp-land", "+w412dp-h907dp-port")) {
            RuntimeEnvironment.setQualifiers(turned)
            ui.activityRule.scenario.recreate()
            await(hasSetTextAction() and hasText("Genus"))
            ui.onNodeWithText(help, substring = true).assertExists()
        }
    }

    @Test
    fun theLetterIsLevelWithTheFieldItExplains() {
        openNew()
        ui.onNode(hasText("Watering") and hasClickAction()).performScrollTo().performClick()
        val letter = ui.onNodeWithContentDescription("What is the reading to water at?").performScrollTo().fetchSemanticsNode()
        val field = box("Water at").fetchSemanticsNode()
        // Half of the label's line of 16 dp sits over the edge of the field
        assertEquals(field.positionInRoot.y + (field.size.height + 8) / 2f, letter.positionInRoot.y + letter.size.height / 2f, 1f)
    }

    @Test
    fun anEditIsSavedAndBackIsThePlantsPage() {
        seed(fern)
        openEdit()
        box("Nickname").assertTextContains("Fern")
        type("Nickname", "Fred")
        tap("Save")

        await("About this plant")
        await("Fred")
        val plant = plants().single()
        assertEquals("Fred", plant.text("nickname"))
        assertEquals("Old note", plant.text("notes"))
        assertEquals("7", plant.text("madeUp"))
    }

    private fun sunnyKitchen() = runBlocking {
        app.records.open().saveLocal(listOf(
            record("places", """{"id":"${id(5)}","name":"Kitchen","sunHours":"OverFour","fromWindow":"AtWindow","inTheWay":"Nothing"}""")
        ))
    }

    @Test
    fun fromAddPlantAcceptingTheOfferChangesOnlyTheDraftUntilThePlantIsSaved() {
        sunnyKitchen()
        openNew()
        type("Genus", "Hoya")
        ui.onNodeWithText("Kitchen").performScrollTo().performClick()
        openLight()
        await("The light check for Kitchen says direct sun.")
        awaitDescription("Light where it stands: Not set")
        ui.onNode(hasText("Use this") and hasClickAction()).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        awaitDescription("Light where it stands: Some direct sun")
        assertTrue(plants().isEmpty())

        RuntimeEnvironment.setQualifiers("+w907dp-h412dp-land")
        ui.activityRule.scenario.recreate()
        awaitDescription("Light where it stands: Some direct sun")
        box("Genus").assertTextContains("Hoya")
        tap("Save")
        await(hasContentDescription("Edit plant"))
        val kept = plants().single()
        assertEquals(id(5), kept.text("placeId"))
        assertEquals("DirectSun", kept.text("light"))
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h720dp", fontScale = 2f)
    fun aTypedRoomOffersTheCheckButMyOwnLightWinsWhenIDoNotUseIt() {
        sunnyKitchen()
        tap("Planter")
        await("Tilføj plante")
        tap("Tilføj plante")
        await(hasSetTextAction() and hasText("Slægt"))
        type("Slægt", "Hoya")
        ui.onNodeWithText("+ Nyt rum").performScrollTo().performClick()
        type("Nyt rum", " kitchen ")
        openLight("Lys hvor den står")
        await("Lystjekket for Kitchen siger: direkte sol.")
        val line = "Lystjekket for Kitchen siger: direkte sol."
        ui.onNodeWithText(line).performScrollTo()
        val measured = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(line, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(measured)
        val text = measured.single()
        assertTrue(text.lineCount > 0 && !text.didOverflowHeight)
        for (i in 0 until text.lineCount) {
            assertFalse(text.isLineEllipsized(i))
            assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
        tapDescription("Lys hvor den står: Ikke angivet")
        ui.onNodeWithText("Lidt lys").performClick()
        RuntimeEnvironment.setQualifiers("+w720dp-h360dp-land")
        ui.activityRule.scenario.recreate()
        awaitDescription("Lys hvor den står: Lidt lys")
        ui.onNode(hasText("Brug det") and hasClickAction()).performScrollTo().assertIsEnabled()
        assertTrue(plants().isEmpty())
        tap("Gem")
        ui.waitUntil(10_000) { plants().size == 1 }
        assertEquals("Low", plants().single().text("light"))
        assertEquals(id(5), plants().single().text("placeId"))
        assertEquals(1, stored("places").size)
    }

    @Test
    fun onlyEditableCollectionsCanUseOrAnswerTheOfferOnARestoredRoute() {
        for ((i, role) in listOf(null, CollectionRole.Editor, CollectionRole.Helper, CollectionRole.Viewer).withIndex()) {
            val active = if (role == null) ActiveRecords() else ActiveRecords(Login(null), id(98), id(99), role)
            runBlocking {
                app.records.open().saveLocal(listOf(
                    record("plants", fern, active.space),
                    record("places", """{"id":"${id(5)}","name":"Kitchen","sunHours":"OverFour","fromWindow":"AtWindow","inTheWay":"Nothing"}""", active.space),
                    record("places", """{"id":"${id(6)}","name":"Hall"}""", active.space),
                ))
            }
            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    StiklingTheme {
                        key(i) {
                            PlantFormRoute(app, PlantFormSubject(id(1), isNew = false), id(70 + i), active, 0,
                                R.string.plants_back, leave = {}, saved = {})
                        }
                    }
                }
            }
            await(hasSetTextAction() and hasText("Genus"))
            openLight()
            await("The light check for Kitchen says direct sun.")
            val button = ui.onNodeWithText("Use this")
            if (active.canEdit) button.assertIsEnabled() else button.assertIsNotEnabled()
            ui.onNodeWithText("Hall").performScrollTo().performClick()
            val link = ui.onNodeWithText("Not sure? Answer three questions about the spot")
            if (active.canEdit) link.assertIsEnabled() else link.assertDoesNotExist()
        }
    }

    @Test
    fun aStoppedNewPlantFormKeepsTheSheetAndANewerRoomAnswerIsNeverSilentlyReplaced() {
        seed()
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("settings", """{"id":"${id(80)}","lengths":"Inches","updatedAt":"2026-12-01T00:00:00Z"}""", MainSpaces.person)
            ))
        }
        val restart = Restart(ui)
        restart.show(app, listOf("new:|${id(70)}"))
        await(hasSetTextAction() and hasText("Genus"))
        type("Genus", "Hoya")
        ui.onNodeWithText("Kitchen").performScrollTo().performClick()
        openLight()
        tapDescription("Light where it stands: Not set")
        ui.onNodeWithText("Low light").performClick()
        ui.onNodeWithText("Not sure? Answer three questions about the spot").performScrollTo().performClick()
        ui.onNodeWithText("3 to 6 ft").assertExists()
        ui.onNodeWithText("1 to 2 m").assertDoesNotExist()
        ui.onNodeWithText("Over 4 hours").performScrollTo().performClick()
        ui.onNodeWithText("At the window").performScrollTo().performClick()
        restart.now()
        await(hasText("Three questions about Kitchen", substring = true))
        ui.onNodeWithText("Over 4 hours").assertIsSelected()
        ui.onNodeWithText("At the window").assertIsSelected()
        ui.onNodeWithText("Nothing").performScrollTo().performClick()

        val newer = record("places", """{"id":"${id(5)}","name":"Kitchen","sunHours":"UnderTwo","future":"keep"}""")
        runBlocking { app.records.open().saveLocal(listOf(newer)) }
        fun saveAnswers() = ui.onNode(lightSave()).performScrollTo().performClick()
        whileSavesWait {
            saveAnswers()
            ui.onNodeWithText("Over 4 hours").assertIsNotEnabled()
            ui.onNodeWithText("Save").assertIsNotEnabled()
        }
        await("There is a newer version")
        assertEquals(newer.data, stored("places").single())
        ui.onNode(hasText("The newer one") and hasClickAction()).performScrollTo().performClick()
        saveAnswers()
        await("The light check for Kitchen says bright indirect light.")
        val kept = stored("places").single()
        assertEquals("UnderTwo", kept.text("sunHours"))
        assertEquals("AtWindow", kept.text("fromWindow"))
        assertEquals("Nothing", kept.text("inTheWay"))
        assertEquals("keep", kept.text("future"))
        assertTrue(plants().isEmpty())
        awaitDescription("Light where it stands: Low light")
        box("Genus").assertTextContains("Hoya")
    }

    @Test
    fun clearingATypedAnswerInThePlantFormNeverSilentlyKeepsTheNewerRoomAnswer() = plantClearAfterPull(reselect = false)

    @Test
    fun choosingTheOriginalChipAfterAPlantFormConflictKeepsTheChipAndThePlantDraft() = plantClearAfterPull(reselect = true)

    private fun plantClearAfterPull(reselect: Boolean) {
        val initial = if (reselect) ""","sunHours":"None" """ else ""
        val kitchen = record("places", """{"id":"${id(5)}","name":"Kitchen"$initial}""")
        runBlocking { app.records.open().saveLocal(listOf(kitchen)) }
        openNew()
        type("Genus", "Hoya")
        ui.onNodeWithText("Kitchen").performScrollTo().performClick()
        openLight()
        ui.onNodeWithText("Not sure? Answer three questions about the spot").performScrollTo().performClick()
        ui.onNodeWithText("Over 4 hours").performScrollTo().performClick()
        val newer = record("places", """{"id":"${id(5)}","name":"Kitchen","sunHours":"UnderTwo","fromWindow":"AtWindow","inTheWay":"FutureShade","notes":"Windy","future":{"b":2}}""")
        runBlocking {
            val store = app.records.open()
            store.withPullLock { store.saveLocal(listOf(newer)) }
        }
        app.collectionView.value = app.collectionView.value.let { it.copy(revision = it.revision + 1) }
        ui.onNodeWithText("Clear the answers").performScrollTo().performClick()
        ui.onNode(lightSave()).performScrollTo().performClick()
        await("There is a newer version")
        assertEquals(newer.data, stored("places").single())
        if (reselect) {
            ui.onNode(lightSave("None")).performScrollTo().performClick()
            ui.onNode(lightSave()).performScrollTo().performClick()
            await(hasText("What you typed") and hasText("None") and hasClickAction())
            assertEquals(newer.data, stored("places").single())
            ui.onNode(hasText("The newer one") and hasClickAction()).performScrollTo().performClick()
            ui.onNode(lightSave("None") and !hasText("What you typed")).performScrollTo().performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithText("There is a newer version").fetchSemanticsNodes().isEmpty() }
            ui.onNode(lightSave()).performScrollTo().performClick()
            await("There is a newer version")
            assertEquals(newer.data, stored("places").single())
        }
        ui.onNode(hasText("What you typed") and hasClickAction()).performScrollTo().performClick()
        ui.onNode(lightSave()).performScrollTo().performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Three questions about Kitchen", substring = true).fetchSemanticsNodes().isEmpty() }
        val kept = stored("places").single()
        assertEquals(if (reselect) JsonPrimitive("None") else kotlinx.serialization.json.JsonNull, kept["sunHours"])
        for (f in listOf("notes", "fromWindow", "inTheWay", "future")) assertEquals(newer.data[f], kept[f])
        box("Genus").assertTextContains("Hoya")
        assertTrue(plants().isEmpty())
    }

    @Test
    fun deletingTheSelectedRoomKeepsAllThreeAnswersUntilICanSaveToTheSameRoomAgain() =
        lightSheetAfterPull(merged = false)

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h720dp", fontScale = 2f)
    fun mergingTheSelectedRoomDoesNotMoveTheSheetOrMyAnswersToTheOtherRoom() =
        lightSheetAfterPull(merged = true)

    private fun lightSheetAfterPull(merged: Boolean) {
        val res = ui.activity.resources
        val kitchen = """{"id":"${id(5)}","name":"Kitchen"}"""
        val hall = record("places", """{"id":"${id(6)}","name":"Hall","future":"keep"}""")
        runBlocking { app.records.open().saveLocal(listOf(record("places", kitchen), hall)) }
        val genus = res.getString(R.string.plant_form_genus)
        val add = res.getString(R.string.plant_form_add)
        tap(res.getString(R.string.plants))
        await(add)
        tap(add)
        await(hasSetTextAction() and hasText(genus))
        type(genus, "Hoya")
        ui.onNodeWithText("Kitchen").performScrollTo().performClick()
        openLight(res.getString(R.string.plant_form_light_stands))
        ui.onNodeWithText(res.getString(R.string.plant_form_light_check_not_sure)).performScrollTo().performClick()
        val answers = listOf(R.string.rooms_sun_over_four, R.string.rooms_distance_at_window, R.string.rooms_shade_nothing)
        for (answer in answers) ui.onNodeWithText(res.getString(answer)).performScrollTo().performClick()

        // Publish the same local revision the screen receives after a pull, without an account or a connection.
        fun receive(json: String) {
            runBlocking {
                val store = app.records.open()
                store.withPullLock { store.saveLocal(listOf(record("places", json))) }
            }
            app.collectionView.value = app.collectionView.value.let { it.copy(revision = it.revision + 1) }
        }
        // Ordinary deletions can arrive stripped of the name; merge links keep it.
        val link = if (merged) ""","name":"Kitchen","mergedIntoId":"${id(6)}" """ else ""
        val stamp = "2026-12-20T12:00:00Z"
        receive("""{"id":"${id(5)}","updatedAt":"$stamp","deletedAt":"$stamp"$link}""")
        val afterPull = stored("places").associateBy { it.text("id") }
        assertEquals(hall.data, afterPull.getValue(id(6)))
        val save = lightSave(res.getString(R.string.rooms_save))
        fun stillHere() {
            await(res.getString(R.string.plant_form_err_place))
            await(res.getString(R.string.rooms_light_intro, "Kitchen"))
            ui.onNodeWithText(res.getString(R.string.rooms_light_intro, "Hall")).assertDoesNotExist()
            for (answer in answers) ui.onNodeWithText(res.getString(answer)).assertIsSelected()
            ui.onNode(save).assertIsNotEnabled()
            assertEquals(afterPull, stored("places").associateBy { it.text("id") })
            assertTrue(plants().isEmpty())
        }
        stillHere()
        RuntimeEnvironment.setQualifiers("+w720dp-h360dp-land")
        ui.activityRule.scenario.recreate()
        stillHere()
        ui.pressBackInSheet()
        await(res.getString(R.string.plant_form_leave_title))
        tap(res.getString(R.string.plant_form_leave_no))
        stillHere()

        if (merged) {
            ui.onNodeWithText(res.getString(R.string.rooms_cancel)).performScrollTo().performClick()
            await(res.getString(R.string.plant_form_leave_title))
            tap(res.getString(R.string.plant_form_leave_yes))
            await(hasSetTextAction() and hasText(genus))
            ui.onNodeWithText(res.getString(R.string.rooms_light_intro, "Kitchen")).assertDoesNotExist()
            assertEquals(afterPull, stored("places").associateBy { it.text("id") })
        } else {
            // The very same id is back. Saving now takes the three answers the person kept, only on Kitchen.
            receive("""{"id":"${id(5)}","name":"Kitchen","updatedAt":"2026-12-21T12:00:00Z"}""")
            await(save and isEnabled())
            ui.onNode(save).performScrollTo().performClick()
            await(res.getString(R.string.plant_form_light_check_says, "Kitchen", res.getString(R.string.rooms_level_direct_sun)))
            val kept = stored("places").associateBy { it.text("id") }
            assertEquals(hall.data, kept.getValue(id(6)))
            val light = kept.getValue(id(5))
            assertEquals("OverFour", light.text("sunHours"))
            assertEquals("AtWindow", light.text("fromWindow"))
            assertEquals("Nothing", light.text("inTheWay"))
        }
        box(genus).assertTextContains("Hoya")
        assertTrue(plants().isEmpty())
    }

    @Test
    fun theLightCheckOfThePlaceIsOfferedAndUseThisOnlyFillsTheField() {
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("plants", fern),
                record("places", """{"id":"${id(5)}","name":"Kitchen","sunHours":"OverFour","fromWindow":"AtWindow","inTheWay":"Nothing"}"""),
            ))
        }
        openEdit()
        openLight()
        await("The light check for Kitchen says direct sun.")
        ui.onNode(hasText("Use this") and hasClickAction()).performScrollTo().performClick()
        awaitDescription("Light where it stands: Some direct sun")
        // The offer fills the draft only, and nothing is saved by it
        assertNull(plants().single().text("light"))
        assertEquals("Fern", plants().single().text("nickname"))
    }

    @Test
    fun aSpotWithoutItsOwnAnswersUsesItsRooms() {
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("plants", """{"id":"${id(1)}","nickname":"Fern","genus":"Nephrolepis","placeId":"${id(6)}"}"""),
                record("places", """{"id":"${id(5)}","name":"Kitchen","sunHours":"OverFour","fromWindow":"AtWindow","inTheWay":"Nothing"}"""),
                record("places", """{"id":"${id(6)}","name":"Windowsill","roomId":"${id(5)}"}"""),
            ))
        }
        openEdit()
        openLight()
        await("The light check for Kitchen / Windowsill says direct sun.")
    }

    @Test
    fun noPlaceOffersNoLightCheck() {
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("plants", """{"id":"${id(1)}","nickname":"Fern","genus":"Nephrolepis"}"""),
                record("places", """{"id":"${id(5)}","name":"Kitchen","sunHours":"OverFour","fromWindow":"AtWindow","inTheWay":"Nothing"}"""),
            ))
        }
        openEdit()
        openLight()
        ui.onNodeWithText("The light check for", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Use this").assertDoesNotExist()
        ui.onNodeWithText("Not sure? Answer three questions about the spot").assertDoesNotExist()
    }

    @Test
    fun answeringTheLightCheckSavesOnThePlaceAndKeepsWhatIsTyped() {
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("plants", fern),
                record("places", """{"id":"${id(5)}","name":"Kitchen"}"""),
            ))
        }
        openEdit()
        type("Nickname", "Fred")
        openLight()
        ui.onNode(hasText("Not sure? Answer three questions about the spot") and hasClickAction()).performScrollTo().performClick()
        await(hasText("Three questions about Kitchen", substring = true))
        ui.onNodeWithText("Over 4 hours").performScrollTo().performClick()
        ui.onNodeWithText("At the window").performScrollTo().performClick()
        ui.onNodeWithText("Nothing").performScrollTo().performClick()
        // The sheet's own Save, not the form's under it
        ui.onNode(lightSave()).performScrollTo().performClick()

        await("The light check for Kitchen says direct sun.")
        val kitchen = stored("places").single { it.text("id") == id(5) }
        assertEquals("OverFour", kitchen.text("sunHours"))
        assertEquals("AtWindow", kitchen.text("fromWindow"))
        assertEquals("Nothing", kitchen.text("inTheWay"))
        // What was typed on the form is untouched, and the plant is not saved
        box("Nickname").assertTextContains("Fred")
        assertEquals("Fern", plants().single().text("nickname"))
    }

    @Test
    @Config(qualifiers = "en-rGB-w907dp-h412dp-land")
    fun onAPhoneOnItsSideSaveIsBesideTheTitle() {
        seed(fern)
        openEdit()
        type("Nickname", "Fred")
        val title = ui.onNode(hasText("Edit plant") and !hasClickAction()).getUnclippedBoundsInRoot()
        val save = ui.onNode(hasText("Save") and hasClickAction()).assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
        assertTrue(save.top < title.bottom && save.bottom > title.top)
        tap("Save")

        // The rest of the plant's page is below the edge of so low a screen, and not there yet
        await(hasContentDescription("Edit plant"))
        assertEquals("Fred", plants().single().text("nickname"))
    }

    @Test
    fun aYoungPlantIsMadeFromItsParentsPage() {
        seed(fern)
        openPlant()
        ui.onNodeWithContentDescription("More about this plant").performClick()
        ui.onNodeWithText("Pot").performClick()
        ui.onNodeWithText("A new plant from it").performClick()
        await(hasSetTextAction() and hasText("Genus"))
        box("Genus").assertTextContains("Nephrolepis")
        tap("Add plant")

        ui.waitUntil(10_000) { plants().size == 2 }
        val young = plants().single { it.text("id") != id(1) }
        assertEquals(id(1), young.text("parentPlantId"))
        assertEquals(id(5), young.text("placeId"))
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h720dp", fontScale = 2f)
    fun largeTextIsNeitherSqueezedNorOnTopOfAnotherField() {
        seed(fern.replace("}", ""","lowestTemperature":12,"acquiredOn":"2024-05-03"}"""))
        ui.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { OpenPages(app, CollectionView(), listOf("edit:${id(1)}|${id(70)}"), R.string.plants_back) {} } }
        }
        await(hasSetTextAction() and hasText("Slægt"))
        val day = ui.onNode(hasText("2024", substring = true) and hasClickAction()).performScrollTo()
        val dayText = ui.onNode(hasText("2024", substring = true) and !hasClickAction(), useUnmergedTree = true)
        assertTrue("The day has room for its words", dayText.getUnclippedBoundsInRoot().run { right - left } > 100.dp)
        assertTrue(dayText.getUnclippedBoundsInRoot().right <= day.getUnclippedBoundsInRoot().right)

        val label = "Laveste temperatur den tåler (°C)"
        ui.onNode(hasSetTextAction() and hasText(label)).performScrollTo()
        val above = ui.onNode(hasContentDescription("Vækstsæson", substring = true)).getUnclippedBoundsInRoot()
        assertTrue("The label is under the field above", ui.onNode(hasText(label) and !hasSetTextAction(), useUnmergedTree = true)
            .getUnclippedBoundsInRoot().top >= above.bottom)
    }

    @Test
    fun humidityHelpIsHiddenAndShownByItsInfoButton() {
        openNew()
        ui.onNode(hasText("What it likes") and hasClickAction()).performScrollTo().performClick()
        val help = "Low is a normal room, under about 40%. High is 60% or more, like a cabinet or next to a humidifier."
        val button = ui.onNodeWithContentDescription("What is the difference between low and high humidity?")
        ui.onNodeWithText(help).assertDoesNotExist()
        button.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))

        button.performScrollTo().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        ui.onNodeWithText(help).performScrollTo().assertIsDisplayed()
        button.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse))

        button.performScrollTo().performClick()
        ui.onNodeWithText(help).assertDoesNotExist()
        button.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
    }

    @Test
    fun aCollectionWithAPotIsNotToldItHasNone() {
        seed(fern.replace("}", ""","innerPotId":"${id(10)}"}"""))
        runBlocking { app.records.open().saveLocal(listOf(record("pots", """{"id":"${id(10)}","name":"Terracotta","topCm":12}"""))) }
        openEdit()
        ui.onNode(hasContentDescription("Outer pot: No outer pot")).performScrollTo().assertExists()
        ui.onNodeWithText("No pots yet", substring = true).assertDoesNotExist()
    }

    @Test
    fun aPotThatIsWiderByExactlyTheLimitGetsNoWarning() {
        seed(fern.replace("}", ""","innerPotId":"${id(10)}"}"""))
        runBlocking {
            app.records.open().saveLocal(listOf(5.3 to 10, 10.3 to 11, 10.4 to 12).map { (top, number) ->
                record("pots", """{"id":"${id(number)}","name":"Pot $number","topCm":$top}""")
            })
        }
        openEdit()
        fun pick(from: String, to: String) {
            ui.onNode(hasContentDescription("Pot: $from")).performScrollTo().performClick()
            await(to)
            ui.onNodeWithText(to).performClick()
            await(hasContentDescription("Pot: $to"))
        }
        val warning = "That's a lot bigger"
        pick("Pot 10, 5.3 cm", "Pot 11, 10.3 cm")
        ui.onNodeWithText("From 5.3 cm to 10.3 cm across the top.").assertExists()
        ui.onNodeWithText(warning, substring = true).assertDoesNotExist()
        pick("Pot 11, 10.3 cm", "Pot 12, 10.4 cm")
        ui.onNodeWithText(warning, substring = true).assertExists()
    }

    @Test
    fun leavingWithChangesAsksFirstAndWithoutThemDoesNot() {
        seed(fern)
        openEdit()
        goBack()
        await("About this plant")

        ui.onNodeWithContentDescription("Edit plant").performClick()
        await(hasSetTextAction() and hasText("Genus"))
        type("Nickname", "Fred")
        goBack()
        ui.onNodeWithText("Leave without saving?").assertExists()
        ui.onNodeWithText("Keep editing").performClick()
        box("Nickname").assertTextContains("Fred")

        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithText("Leave").performClick()
        await("About this plant")
        assertEquals("Fern", plants().single().text("nickname"))
        // Opened again, it has what is stored and not what was left
        ui.onNodeWithContentDescription("Edit plant").performClick()
        await(hasSetTextAction() and hasText("Genus"))
        box("Nickname").assertTextContains("Fern")
    }

    @Test
    fun anErrorIsListedOnTopAndAtItsBoxAndGoesWhenItIsPutRight() {
        openNew()
        type("Species", "carnosa")
        tap("Add plant")

        await("Look at these before you save")
        ui.onNodeWithText("Look at these before you save").assertIsDisplayed()
        val wrong = SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Error, "Give the plant a nickname or a genus.")
        ui.onNode(hasText("Genus") and wrong).assertExists()
        box("Species").assertTextContains("carnosa")
        assertTrue(plants().isEmpty())

        type("Genus", "Hoya")
        ui.onAllNodes(wrong).assertCountEquals(0)
        tap("Add plant")
        await("About this plant")
    }

    @Test
    fun aCareGuideFollowsTheUnsavedMediumAndLeavesAllFormFieldsAlone() {
        openNew()
        type("Genus", "Trialus")
        ui.onNode(hasText("Pot and soil") and hasClickAction()).performScrollTo().performClick()
        val link = "How to move to semi-hydro"
        ui.onNodeWithText(link).assertDoesNotExist()
        tapDescription("Grows in: Soil")
        tap("PON")
        ui.onNode(hasText(link) and hasClickAction()).performScrollTo().performClick()
        await("Moving a plant to semi-hydro")
        ui.onNode(hasText("Back to Add plant") and hasClickAction()).performScrollTo().performClick()
        awaitDescription("Grows in: PON")
        box("Genus").assertTextContains("Trialus")
        assertTrue(plants().isEmpty())
        tapDescription("Grows in: PON")
        tap("Soil")
        awaitDescription("Grows in: Soil")
        ui.onNodeWithText(link).assertDoesNotExist()
    }

    @Test
    fun anErrorInAFoldedPartOpensIt() {
        openNew()
        type("Genus", "Hoya")
        ui.onNode(hasText("How many in the pot")).assertDoesNotExist()
        ui.onNode(hasText("Pot and soil") and hasClickAction()).performScrollTo().performClick()
        type("How many in the pot", "many")
        ui.onNode(hasText("Pot and soil") and hasClickAction()).performScrollTo().performClick()
        ui.onNode(hasText("How many in the pot")).assertDoesNotExist()
        tap("Add plant")

        await("Look at these before you save")
        await(hasSetTextAction() and hasText("How many in the pot"))
        box("How many in the pot").assertTextContains("many")
    }

    @Test
    fun aHalfTypedPlantRestoresItsPlaceInTheLongFormAndNotOnlyItsFields() {
        val restart = Restart(ui)
        restart.show(app, listOf("new:|${id(2)}"))
        await(hasSetTextAction() and hasText("Genus"))
        type("Genus", "Hoya")
        val section = hasText("What it likes") and hasClickAction()
        ui.onNode(section).performScrollTo().performClick()
        ui.onNode(section).performScrollTo()
        ui.settle()
        val scroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyDescendant(section)
        val before = ui.onNode(scroll).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue(before > 0f)
        restart.now()
        await(hasSetTextAction() and hasText("Genus"))
        box("Genus").assertTextContains("Hoya")
        ui.settle()
        assertEquals(before, ui.onNode(scroll).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value(), 1f)
        assertTrue(plants().isEmpty())
    }

    @Test
    fun aNewPlantKeepsTheTypedGenusAndFocusWhenThePhoneIsTurned() {
        openNew()
        val genus = box("Genus")
        genus.performScrollTo().performClick().performTextInput("Testgenus")
        genus.assertIsFocused()

        for (turned in listOf("+w907dp-h412dp-land", "+w412dp-h907dp-port")) {
            RuntimeEnvironment.setQualifiers(turned)
            ui.activityRule.scenario.recreate()
            await(hasSetTextAction() and hasText("Genus") and isFocused())
            genus.assertTextContains("Testgenus").assertIsFocused().assertIsDisplayed()
        }

        tap("Add plant")
        await("About this plant")
        assertEquals("Testgenus", plants().single().text("genus"))
    }

    @Test
    fun whatIsTypedStaysWhenThePhoneIsTurned() {
        seed(fern)
        openEdit()
        type("Nickname", "Fred")
        ui.onNode(hasText("What it likes") and hasClickAction()).performScrollTo().performClick()
        type("Lowest temperature it takes (°C)", "12,")

        ui.activityRule.scenario.recreate()
        await(hasSetTextAction() and hasText("Genus"))

        box("Nickname").assertTextContains("Fred")
        box("Lowest temperature it takes (°C)").assertTextContains("12,")
        tap("Save")
        await("About this plant")
        assertEquals("Fred", plants().single().text("nickname"))
        assertEquals("Old note", plants().single().text("notes"))
    }

    @Test
    fun whatIsTypedComesBackWhenAndroidEndedTheAppAndIsHeldAgainstTheFormAsItOpened() {
        seed(fern)
        val restart = Restart(ui)
        restart.show(app, listOf("plant:${id(1)}", "edit:${id(1)}|${id(70)}"))
        await(hasSetTextAction() and hasText("Genus"))
        type("Nickname", "Fred")

        restart.now()
        // Something else changed the plant while the app was gone
        seed(fern.replace("Old note", "From elsewhere"))
        await(hasSetTextAction() and hasText("Genus"))
        box("Nickname").assertTextContains("Fred")
        tap("Save")

        await("About this plant")
        assertEquals("Fred", plants().single().text("nickname"))
        assertEquals("From elsewhere", plants().single().text("notes"))
    }

    @Test
    fun aNewPlantCanStartFromItsPhotosWithTheGalleryFirst() {
        seed()
        val res = ui.activity.resources
        val restart = Restart(ui)
        restart.show(app, listOf("newphotos:|${id(2)}"))
        await(hasSetTextAction() and hasText(res.getString(R.string.plant_form_genus)))

        // The photo section is above the name, opens with the gallery and says where the photos go
        val hint = res.getString(R.string.plant_from_photos_hint)
        ui.onNodeWithText(hint).performScrollTo().assertIsDisplayed()
        val pick = ui.onNode(hasText(res.getString(R.string.plant_from_photos_pick)) and hasClickAction())
        pick.assertHeightIsAtLeast(48.dp)
        assertTrue(pick.getUnclippedBoundsInRoot().top < box(res.getString(R.string.plant_form_genus)).getUnclippedBoundsInRoot().top)

        // A photo chosen here waits for the plant and moves the day it was got back to its own
        val address = Uri.parse("content://gallery.test/march")
        shadowOf(app.contentResolver).registerInputStreamSupplier(address) {
            ByteArrayInputStream(TestPhotos.jpeg(exif = mapOf(ExifInterface.TAG_DATETIME_ORIGINAL to "2024:03:05 10:20:30")))
        }
        pick.performClick()
        ui.onNodeWithText(res.getString(R.string.photos_choose)).performClick()
        // The phone's photo picker answers with the chosen picture
        ui.activityRule.scenario.onActivity {
            val picker = shadowOf(it).nextStartedActivityForResult
            shadowOf(it).receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(address))
        }
        ui.waitUntil(10_000) { ui.onAllNodes(hasContentDescription("Photo of the new plant")).fetchSemanticsNodes().isNotEmpty() }
        await(hasText("2024", substring = true))
        // More photos can be added once some are there
        ui.onNode(hasText(res.getString(R.string.plant_from_photos_more)) and hasClickAction()).performScrollTo().assertExists()

        type(res.getString(R.string.plant_form_genus), "Hoya")
        tap(res.getString(R.string.plant_form_add))
        await(hasContentDescription("Edit plant"))
        val saved = plants().single()
        assertEquals("Hoya", saved.text("genus"))
        assertEquals("2024-03-05", saved.text("acquiredOn"))
        val photo = stored("photos").single()
        assertEquals(saved.text("id"), photo.text("subjectId"))
        assertEquals("Plant", photo.text("subjectType"))
        assertTrue(photo.text("takenAt")!!.startsWith("2024-03-05T10:20:30"))
    }

    @Test
    fun aNewPlantSavedJustBeforeTheAppEndedIsNotMadeTwice() {
        seed()
        val restart = Restart(ui)
        restart.show(app, listOf("new:|${id(2)}"))
        await(hasSetTextAction() and hasText("Genus"))
        type("Genus", "Hoya")
        restart.now()
        seed("""{"id":"${id(2)}","genus":"Hoya"}""")
        await("Edit plant")
        // It is no longer a new plant, and what is typed now is saved on the one that is there
        type("Nickname", "Climber")
        tap("Save")

        await("About this plant")
        assertEquals(1, plants().size)
        assertEquals("Climber", plants().single().text("nickname"))
        assertEquals("Hoya", plants().single().text("genus"))
    }

    /** Keeps a save from getting through until [block] is done. */
    private fun whileSavesWait(block: () -> Unit) {
        val gate = CompletableDeferred<Unit>()
        val held = CompletableDeferred<Unit>()
        // Asked for here, since the activity can't be had from another thread while this one waits
        val records = app.records
        val holding = CoroutineScope(Dispatchers.IO).launch {
            records.open().withPullLock {
                held.complete(Unit)
                gate.await()
            }
        }
        ui.waitUntil(10_000) { held.isCompleted }
        try { block() } finally { gate.complete(Unit) }
        ui.waitUntil(10_000) { holding.isCompleted }
    }

    @Test
    fun theDayFromAPhotoStaysWhenTheAppEndedDuringTheSaveAndThePhotosAreReadFirst() {
        seed()
        val restart = Restart(ui)
        restart.show(app, listOf("new:|${id(2)}"))
        await(hasSetTextAction() and hasText("Genus"))
        type("Genus", "Hoya")
        val address = Uri.parse("content://gallery.test/march")
        shadowOf(app.contentResolver).registerInputStreamSupplier(address) {
            ByteArrayInputStream(TestPhotos.jpeg(exif = mapOf(ExifInterface.TAG_DATETIME_ORIGINAL to "2024:03:05 10:20:30")))
        }
        val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(2), draft = true)
        val adding = app.photos.add(listOf(address), target)!!
        ui.waitUntil(10_000) { adding.isCompleted }
        await(hasText("2024", substring = true))
        whileSavesWait {
            tap("Add plant")
            await("Saving…")
            restart.stop()
        }
        // The plant and its photo were saved as the app ended, so the photo no longer waits
        seed("""{"id":"${id(2)}","genus":"Hoya","acquiredOn":"2024-03-05"}""")
        val dropping = app.photos.drop(target, app.photos.state.value.waiting!!.map { it.id })
        ui.waitUntil(10_000) { dropping.isCompleted }
        assertEquals(0, app.photos.state.value.waiting!!.size)

        // The photos are known from before, so they are there ahead of the plant
        restart.start()
        await("Edit plant")
        type("Nickname", "Climber")
        tap("Save")

        await("About this plant")
        assertEquals("Climber", plants().single().text("nickname"))
        assertEquals("2024-03-05", plants().single().text("acquiredOn"))
    }

    @Test
    fun nothingIsTypedInAFormThatIsBeingSaved() {
        openNew()
        type("Genus", "Hoya")
        whileSavesWait {
            tap("Add plant")
            await("Saving…")
            type("Genus", "Hoya and more")
            box("Genus").assertTextContains("Hoya")
            ui.onNode(hasText("Add a photo") and hasClickAction()).performScrollTo().assertIsNotEnabled()
        }
        await("About this plant")
        assertEquals("Hoya", plants().single().text("genus"))
    }

    @Test
    fun onlyAPlantInTheCollectionCanBeMarkedAsGone() {
        val more = hasContentDescription("More about this plant")
        fun show(plant: String) {
            seed(plant)
            Restart(ui).show(app, listOf("plant:${id(1)}"))
            await("About this plant")
        }
        for (out in listOf(""","pottedWithPlantId":"${id(3)}"}""", ""","livesElsewhere":true}""")) {
            show(fern.replace("}", out))
            await(more)
            ui.onNode(more).performClick()
            await("Delete plant")
            ui.onNodeWithText("It's not here any more").assertDoesNotExist()
            ui.onNodeWithText("It died").assertDoesNotExist()
        }
        show(fern)
        await(more)
        ui.onNode(more).performClick()
        await("It's not here any more")
        ui.onNodeWithText("It's not here any more").performScrollTo().performClick()
        await("It died")
    }

    @Test
    fun aTapOutsideTheFormAsksWhereverItWasOpenedFrom() {
        seed(fern)
        fun editFern() {
            await(hasContentDescription("Edit plant"))
            ui.onNodeWithContentDescription("Edit plant").performClick()
            await(hasSetTextAction() and hasText("Genus"))
            type("Nickname", "Fred")
        }
        fun staysAndThenLeaves(tap: () -> Unit) {
            tap()
            ui.onNodeWithText("Leave without saving?").assertExists()
            ui.onNodeWithText("Keep editing").performClick()
            box("Nickname").assertTextContains("Fred")
            tap()
            ui.onNodeWithText("Leave").performClick()
        }
        // From the search, both with its own button and with the bar at the bottom
        for (way in listOf("Close search", "Today")) {
            ui.onNodeWithContentDescription("Search").performClick()
            await(hasSetTextAction())
            ui.onNode(hasSetTextAction()).performTextInput("Fern")
            await(hasText("Fern") and hasClickAction() and !hasSetTextAction())
            ui.onNode(hasText("Fern") and hasClickAction() and !hasSetTextAction()).performClick()
            editFern()
            staysAndThenLeaves { if (way == "Today") tap("Today") else ui.onNodeWithContentDescription(way).performClick() }
            ui.onNodeWithContentDescription("Search").assertExists()
        }
        // From the Plants tab
        openPlant()
        editFern()
        staysAndThenLeaves { tap("Today") }
        // The tab it is on keeps it, and with nothing changed no one is asked.
        // The plant itself is still open in the tab, so there is no list to find it in.
        tap("Plants")
        await(hasContentDescription("Edit plant"))
        ui.onNodeWithContentDescription("Edit plant").performClick()
        await(hasSetTextAction() and hasText("Genus"))
        tap("Plants")
        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()
        tap("Today")
        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()
        assertEquals("Fern", plants().single().text("nickname"))
    }

    @Test
    fun aPhotoStillOnItsWayInGoesWhenTheFormIsLeft() {
        seed()
        Restart(ui).show(app, listOf("new:|${id(2)}"))
        await(hasSetTextAction() and hasText("Genus"))
        val gate = CountDownLatch(1)
        val address = Uri.parse("content://gallery.test/slow")
        shadowOf(app.contentResolver).registerInputStreamSupplier(address) {
            gate.await()
            ByteArrayInputStream(TestPhotos.jpeg())
        }
        val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(2), draft = true)
        val adding = app.photos.add(listOf(address), target)!!
        ui.waitUntil(10_000) { target in app.photos.state.value.busy }

        goBack()
        ui.onNodeWithText("The photos you added here are removed too.", substring = true).assertExists()
        ui.onNodeWithText("Leave").performClick()
        gate.countDown()
        runBlocking { adding.join() }

        ui.waitUntil(10_000) { app.photos.state.value.busy.isEmpty() }
        assertEquals(emptyList<String>(), app.photos.state.value.waiting.orEmpty().map { it.id })
    }

    @Test
    fun aPlantThatDiedIsMarkedFromItsPageAndCanComeBack() {
        seed(fern)
        openPlant()
        ui.onNodeWithContentDescription("More about this plant").performClick()
        ui.onNodeWithText("It's not here any more").performClick()
        ui.onNodeWithText("It died").performClick()
        box("What happened? (optional)").performTextInput("Too dry")
        ui.onNodeWithText("Mark as died").performClick()
        ui.waitUntil(10_000) { plants().single().text("status") == "Died" }
        assertEquals("Too dry", plants().single().text("causeOfDeath"))
        await("What happened is saved.")

        ui.onNodeWithContentDescription("More about this plant").performClick()
        // A plant that is gone has no young plants made from it here
        ui.onNodeWithText("Pot").assertDoesNotExist()
        ui.onNodeWithText("A new plant from it").assertDoesNotExist()
        ui.onNodeWithText("Back in the collection").performClick()
        ui.waitUntil(10_000) { plants().single().text("status") == "Active" }
    }

    @Test
    fun aSearchResultFillsAllThreeNameBoxesWithoutTouchingTheRest() {
        seed("""{"id":"${id(2)}","nickname":"Other","genus":"Testus","species":"hidden","cultivar":"Chosen"}""")
        openNew()
        type("Nickname", "Keep me")
        type("What plant is it?", "testus")
        tapDescription("Testus hidden 'Chosen'")

        box("Genus").assertTextContains("Testus")
        box("Species").assertTextContains("hidden")
        box("Cultivar / variety").assertTextContains("Chosen")
        box("Nickname").assertTextContains("Keep me")
        assertEquals("", box("What plant is it?").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    @Test
    fun anEnglishEverydayNameIsFoundAndReadAsAWholeName() {
        openNew()
        type("What plant is it?", "snake plant")
        val description = "Snake plant, Dracaena trifasciata"
        awaitDescription(description)
        ui.onNodeWithContentDescription(description).assertHeightIsAtLeast(48.dp)
        tapDescription(description)

        box("Genus").assertTextContains("Dracaena")
        box("Species").assertTextContains("trifasciata")
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun aStoredOwnNumberShowsACommaAndInvalidTypingCannotEraseIt() {
        val fieldId = id(70)
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("plants", """{"id":"${id(1)}","nickname":"Fern","genus":"Nephrolepis","ownFields":{"$fieldId":"7.5"}}"""),
                record("ownFields", """{"id":"$fieldId","name":"Prøvetal","kind":"Number"}"""),
            ))
        }
        tap("Planter")
        await("Fern")
        ui.onNodeWithText("Fern").performClick()
        tapDescription("Rediger plante")
        await(hasSetTextAction() and hasText("Prøvetal"))
        box("Prøvetal").performScrollTo().assertTextContains("7,5")
        type("Prøvetal", "7,5,,")
        tap("Gem")
        await("Det er ikke et tal.")
        box("Prøvetal").assertTextContains("7,5,,")
        assertEquals("7.5", (plants().single()["ownFields"] as JsonObject).text(fieldId))
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun aNewerOwnNumberIsAskedAboutWithAComma() {
        val fieldId = id(70)
        fun fern(value: String) = record("plants", """{"id":"${id(1)}","nickname":"Fern","genus":"Nephrolepis","ownFields":{"$fieldId":"$value"}}""")
        runBlocking { app.records.open().saveLocal(listOf(fern("7.5"), record("ownFields", """{"id":"$fieldId","name":"Prøvetal","kind":"Number"}"""))) }
        tap("Planter")
        await("Fern")
        ui.onNodeWithText("Fern").performClick()
        tapDescription("Rediger plante")
        await(hasSetTextAction() and hasText("Prøvetal"))
        type("Prøvetal", "8,5")
        runBlocking { app.records.open().saveLocal(listOf(fern("9.5"))) }
        tap("Gem")
        await("Der er kommet en nyere version")
        ui.onNodeWithText("9,5", substring = true).assertExists()
        ui.onNodeWithText("9.5", substring = true).assertDoesNotExist()
        assertEquals("9.5", (plants().single()["ownFields"] as JsonObject).text(fieldId))
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun aDanishEverydayNameIsFoundInThePlantForm() {
        tap("Planter")
        await("Tilføj plante")
        tap("Tilføj plante")
        await(hasSetTextAction() and hasText("Slægt"))
        type("Hvilken plante er det?", "svigermors tunge")
        tapDescription("Svigermors tunge, Dracaena trifasciata")

        box("Slægt").assertTextContains("Dracaena")
        box("Art").assertTextContains("trifasciata")
    }

    @Test
    fun anOldNameFillsTheNameItGoesByNow() {
        openNew()
        type("What plant is it?", "Scindapsus aureus")
        tapDescription("Scindapsus aureus, now Epipremnum aureum")

        box("Genus").assertTextContains("Epipremnum")
        box("Species").assertTextContains("aureum")
    }

    @Test
    fun nothingFoundSaysTheWebSentence() {
        openNew()
        type("What plant is it?", "no such plant")
        await("Nothing by that name in the app's list. You can still type it in below.")
    }

    @Test
    fun aSearchAloneDoesNotAskBeforeBack() {
        openNew()
        type("What plant is it?", "snake")
        goBack()
        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()
    }

    @Test
    fun aSearchQuerySurvivesTurningThePhone() {
        openNew()
        type("What plant is it?", "snake")
        ui.activityRule.scenario.recreate()
        await(hasSetTextAction() and hasText("What plant is it?"))
        box("What plant is it?").assertTextContains("snake")
        awaitDescription("Snake plant, Dracaena trifasciata")
    }

    @Test
    fun theKeyboardsSearchKeyFillsTheFirstResult() {
        openNew()
        type("What plant is it?", "snake plant")
        awaitDescription("Snake plant, Dracaena trifasciata")
        box("What plant is it?").performImeAction()

        box("Genus").assertTextContains("Dracaena")
        box("Species").assertTextContains("trifasciata")
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h720dp")
    fun saveIsOnScreenOnASmallPhoneInDanish() {
        tap("Planter")
        await("Tilføj plante")
        tap("Tilføj plante")
        await(hasSetTextAction() and hasText("Slægt"))
        ui.onNode(hasText("Tilføj plante") and hasClickAction()).assertIsDisplayed()
    }
}
