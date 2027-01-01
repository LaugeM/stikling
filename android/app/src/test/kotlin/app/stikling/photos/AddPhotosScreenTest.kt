package app.stikling.photos

import app.stikling.R
import app.stikling.Restart
import app.stikling.scrollFar
import app.stikling.assertKept
import app.stikling.settle
import app.stikling.today.TodayRecords.record
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonPrimitive
import android.app.Activity
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import app.stikling.core.photos.photoCrop
import app.stikling.core.plants.PlantPicture
import app.stikling.plants.DiaryText
import app.stikling.plants.PagePhotos
import app.stikling.plants.PhotoViewer
import org.junit.Assert.assertArrayEquals
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.care.SubjectType
import app.stikling.core.photos.PhotoDestinations
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.webField
import app.stikling.core.sync.PhotoSize
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AddPhotosScreenTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val scenario: ActivityScenario<MainActivity> get() = compose.activityRule.scenario

    @After
    fun closeTheStore() = runBlocking { app.records.close() }

    private fun put(kind: String, json: String) = runBlocking { app.records.open().put(kind, json) }

    private fun all(kind: String) = runBlocking { app.records.open().list(MainSpaces.collection, kind) }

    private fun gallery(name: String, date: String = "2026:05:03 10:20:30"): Uri = Uri.parse("content://gallery.test/$name").also {
        shadowOf(app.contentResolver).registerInputStreamSupplier(it) {
            ByteArrayInputStream(TestPhotos.jpeg(exif = mapOf("DateTimeOriginal" to date)))
        }
    }

    private fun waitUntil(done: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        done()
    }

    private fun waitFor(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    // Drawn in capitals, and read out as it is written here
    private fun waitForHeading(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun scrollTo(text: String) = compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))

    private fun openWith(vararg photos: Uri) {
        runBlocking { app.photos.add(photos.toList(), null)?.join() }
        waitFor("More")
        compose.onNodeWithText("More").performClick()
        waitFor("Add photos")
        compose.onNodeWithText("Add photos").performScrollTo().performClick()
    }

    @Test
    fun fromTodaySortOnlyTheLoosePhotoOntoTheChosenKindAfterRotation() {
        val subjectId = id(1)
        put("plants", """{"id":"$subjectId","nickname":"Fern"}""")
        put("propagations", """{"id":"$subjectId","nickname":"Jar"}""")
        app.collectionView.value = app.collectionView.value.let { it.copy(revision = it.revision + 1) }
        val form = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(9), draft = true)
        runBlocking {
            app.photos.add(listOf(gallery("for-form")), form)!!.join()
            app.photos.add(listOf(gallery("loose")), null)!!.join()
        }
        assertEquals(1, app.photos.state.value.toSort)
        assertEquals(0, app.photos.state.value.copy(readFailed = true).toSort)
        val today = compose.onNode(hasScrollToIndexAction())
        waitUntil { runCatching { today.performScrollToKey("waiting-photos") }.isSuccess }
        compose.onNodeWithText("1 photo to sort").assertExists()
        compose.onNodeWithText("Sort").performClick()
        waitForHeading("1 photo waiting")
        // The photo count is available before the list of plants and propagations.
        waitUntil {
            try {
                scrollTo("Jar")
                true
            } catch (_: AssertionError) {
                false
            }
        }
        compose.onNodeWithText("Jar").performClick()
        scenario.recreate()
        waitFor("Add 1 photo")
        compose.onNodeWithText("Add 1 photo").assertIsEnabled().performClick()
        waitFor("1 photo added to Jar.")
        val saved = all("photos").single()
        assertEquals("Propagation", saved.data.webField("subjectType")?.jsonPrimitive?.content)
        assertEquals(subjectId, saved.data.webField("subjectId")?.jsonPrimitive?.content)
        assertEquals(listOf(form.id), app.photos.state.value.waiting.orEmpty().map { it.draft })
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitUntil { runCatching { today.performScrollToKey("counts") }.isSuccess }
        assertEquals(-1, today.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]("waiting-photos"))
    }

    @Test
    fun photosChosenForAPlantThatIsNotSavedAreLeftToItUnlessTheyAreTicked() {
        put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val form = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(9), draft = true)
        runBlocking { app.photos.add(listOf(gallery("form")), form)!!.join() }
        openWith(gallery("a", "2026:05:04 10:20:30"))
        waitForHeading("1 photo waiting")
        waitForHeading("Chosen for a plant or propagation you haven't saved yet")
        val theirs = compose.onNodeWithContentDescription("Photo 2, taken on 3 May 2026")
        theirs.assertIsOff()
        compose.onNodeWithContentDescription("Photo 1, taken on 4 May 2026").assertIsOn()

        // The list of plants is read after the photos, and can start below the edge of the screen.
        waitUntil { runCatching { scrollTo("Fern") }.isSuccess }
        compose.onNodeWithText("Fern").performClick()
        compose.onNodeWithText("Add 1 photo").performClick()
        waitFor("1 photo added to Fern.")

        assertEquals(listOf(id(9)), app.photos.state.value.waiting!!.map { it.draft })
        assertEquals(1, all("photos").size)
        // Someone who does want it here can tick it
        scenario.recreate()
        compose.onNodeWithContentDescription("Photo 1, taken on 3 May 2026").assertIsOff().performClick().assertIsOn()
        waitFor("Add 1 photo")
    }

    @Test
    fun photosChosenForAWishThatWasNotSavedAreSaidToBeForAWish() {
        val form = PhotoTarget(MainSpaces.collection, SubjectType.Wish, id(9), draft = true)
        runBlocking { app.photos.add(listOf(gallery("form")), form)!!.join() }
        openWith(gallery("a", "2026:05:04 10:20:30"))
        waitForHeading("Chosen for a wish that wasn't saved")
        waitFor("Tick the ones you want to add to a plant or a propagation, or discard.")
        compose.onNodeWithText("Chosen for a plant you haven't saved yet").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun photosChosenForAWishAreSaidToBeForAWishInDanish() {
        val form = PhotoTarget(MainSpaces.collection, SubjectType.Wish, id(9), draft = true)
        runBlocking { app.photos.add(listOf(gallery("form")), form)!!.join() }
        runBlocking { app.photos.add(listOf(gallery("a", "2026:05:04 10:20:30")), null)!!.join() }
        waitFor("Mere")
        compose.onNodeWithText("Mere").performClick()
        waitFor("Tilføj billeder")
        compose.onNodeWithText("Tilføj billeder").performScrollTo().performClick()
        waitForHeading("Valgt til et ønske der ikke blev gemt")
        waitFor("Sæt hak ved dem du vil tilføje til en plante eller en stikling, eller dem du vil kassere.")
        compose.onNodeWithText("Valgt til en plante du ikke har gemt endnu").assertDoesNotExist()
    }

    /** The page while a photo of a wish is on its way, after another one found nothing to go to. */
    private fun showAWishOnItsWay() {
        val wish = PhotoTarget(MainSpaces.collection, SubjectType.Wish, id(3))
        val state = PhotosState(waiting = emptyList(), coming = mapOf(wish to 1), page = PhotoResult(wish, failure = PhotoFailure.SubjectGone))
        scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    AddPhotosScreen(state, Destinations.Loading, PhotoAccess(MainSpaces.collection, true, null), app.media,
                        onTake = {}, onChoose = {}, onPlace = { _, _, _, _ -> }, onDiscard = {}, onMissingSeen = {}, onRetry = {}, onClose = {})
                }
            }
        }
    }

    @Test
    fun whatIsSaidAboutPhotosAlsoFitsAWish() {
        showAWishOnItsWay()
        waitFor("1 photo is still being added.")
        compose.onNodeWithText("What the photos were for is no longer here, so they weren’t added.", substring = true).assertExists()
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun whatIsSaidAboutPhotosAlsoFitsAWishInDanish() {
        showAWishOnItsWay()
        waitFor("1 billede er stadig ved at blive tilføjet.")
        compose.onNodeWithText("Det, billederne var til, er her ikke længere, så de blev ikke tilføjet.", substring = true).assertExists()
    }

    @Test
    fun waitingPhotosGoToThePickedPropagationWithTheNoteAlsoAfterTurningThePhone() {
        put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        put("propagations", """{"id":"${id(2)}","genus":"monstera","type":"Cutting"}""")
        openWith(gallery("a"), gallery("b"), gallery("c"))
        waitFor("Add 3 photos")
        compose.onNodeWithText("Add 3 photos").assertIsNotEnabled()

        val second = compose.onNodeWithContentDescription("Photo 2, taken on 3 May 2026")
        second.assertIsOn()
        second.performClick()
        second.assertIsOff()
        compose.onNodeWithText("Add a note (optional)").performTextInput("New leaf")
        waitFor("Cutting of Monstera")
        scrollTo("Cutting of Monstera")
        compose.onNodeWithText("Cutting of Monstera").performClick()

        scenario.recreate()

        waitFor("Add 2 photos")
        compose.onNodeWithText("New leaf").assertExists()
        waitFor("Cutting of Monstera")
        compose.onNodeWithText("Add 2 photos").assertIsEnabled().performClick()

        waitFor("2 photos added to Cutting of Monstera.")
        waitForHeading("1 photo waiting")
        compose.onAllNodesWithText("New leaf").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
        assertEquals(2, all("photos").size)
        assertTrue(all("photos").all { it.data["subjectId"].toString() == "\"${id(2)}\"" })
        assertEquals("\"New leaf\"", all("timeline").single().data["text"].toString())

        // The choice stays, as on the web, and the last photo is ticked again
        compose.onNodeWithText("Add 1 photo").assertIsEnabled().performClick()
        waitFor("All sorted")
        compose.onNodeWithText("Done").performClick()
        waitFor("Settings")
        assertEquals(3, all("photos").size)
    }

    @Test
    fun aPhotoCanBeSentToTheBotanicalNamePastedFromAnotherApp() {
        put("plants", """{"id":"${id(1)}","nickname":"Fern","genus":"Monstera","species":"deliciosa"}""")
        openWith(gallery("leaf"))
        waitFor("Fern")
        compose.onNodeWithText("Search your plants and propagations").performTextInput("MONSTERA\u00a0deliciosa")
        scrollTo("Fern")
        compose.onNodeWithText("Fern").performClick()
        compose.onNodeWithText("Add 1 photo").performClick()
        waitFor("1 photo added to Fern.")
        assertEquals(id(1), all("photos").single().data.getValue("subjectId").jsonPrimitive.content)
    }

    @Test
    fun aChoiceHiddenByTheSearchDoesNotCount() {
        put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        put("plants", """{"id":"${id(2)}","nickname":"Fig"}""")
        openWith(gallery("a"))
        waitFor("Fig")
        compose.onNodeWithText("Fig").performClick()
        compose.onNodeWithText("Add 1 photo").assertIsEnabled()
        compose.onNodeWithText("Search your plants and propagations").performTextInput("fern")
        compose.onNodeWithText("Add 1 photo").assertIsNotEnabled()
        compose.onNodeWithText("Search your plants and propagations").performTextInput("zzz")
        waitFor("Clear the search")
    }

    @Test
    fun discardingAsksFirst() {
        openWith(gallery("a"))
        waitFor("Discard")
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithText("Take the ticked photo off this list? The original is still in your gallery.").assertExists()
        assertEquals(1, app.photos.state.value.waiting!!.size)
        compose.onNodeWithText("Discard").performClick()
        compose.waitUntil(10_000) { app.photos.state.value.waiting!!.isEmpty() }
        waitFor("Choose from gallery")
    }

    private fun takePhoto(target: PhotoTarget?) = scenario.onActivity {
        forgetFileProviderFolders()
        // FileProvider compares paths with "/", so on Windows it finds none of its folders
        if (File.separatorChar == '\\') it.photoLaunchers.addressOf = { file -> Uri.parse("content://camera.test/${file.name}") }
        shadowOf(app).grantPermissions(android.Manifest.permission.CAMERA)
        it.photoLaunchers.takePhoto(target)
    }

    @Test
    fun aPhotoComesBackFromTheCameraToAnActivityMadeAnew() {
        put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(1))
        takePhoto(target)
        lateinit var camera: org.robolectric.shadows.ShadowActivity.IntentForResult
        scenario.onActivity { camera = shadowOf(it).nextStartedActivityForResult }
        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, camera.intent.action)
        val both = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        assertEquals(both, camera.intent.flags and both)
        assertNotNull(camera.intent.clipData)

        scenario.recreate()
        File(app.filesDir, "photo-camera").listFiles()!!.single().writeBytes(TestPhotos.jpeg())
        scenario.onActivity { it.activityResultRegistry.dispatchResult(camera.requestCode, Activity.RESULT_OK, null) }
        waitUntil { app.photos.state.value.button?.added == 1 }

        val photo = all("photos").single()
        assertEquals("\"${id(1)}\"", photo.data["subjectId"].toString())
        assertNotNull(runBlocking { app.media.photo(MainSpaces.collection, photo.key.id, PhotoSize.Full) })
    }

    @Test
    fun aRotatedCameraPhotoKeepsItsFrameWhenReopenedWithoutChangingEitherImage() {
        put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val space = MainSpaces.collection
        takePhoto(PhotoTarget(space, SubjectType.Plant, id(1)))
        scenario.onActivity {
            val camera = shadowOf(it).nextStartedActivityForResult
            val jpeg = TestPhotos.jpeg(800, 400, mapOf(ExifInterface.TAG_ORIENTATION to "6"))
            File(app.filesDir, "photo-camera").listFiles()!!.single().writeBytes(jpeg)
            it.activityResultRegistry.dispatchResult(camera.requestCode, Activity.RESULT_OK, null)
        }
        waitUntil { app.photos.state.value.button?.added == 1 }
        val photo = all("photos").single()
        fun bytes(size: PhotoSize) = runBlocking { checkNotNull(app.media.photo(space, photo.key.id, size)) }
        val full = bytes(PhotoSize.Full)
        val thumb = bytes(PhotoSize.Thumbnail)
        for (data in listOf(full, thumb)) {
            val image = BitmapFactory.decodeByteArray(data, 0, data.size)
            assertEquals(image.width * 2, image.height)
            assertTrue(Color.red(image.getPixel(image.width / 2, image.height / 4)) > 200)
            assertTrue(Color.blue(image.getPixel(image.width / 2, image.height * 3 / 4)) > 200)
        }

        val picture = PlantPicture(photo.key.id, null, "Camera portrait")
        val photos = PagePhotos(app.media, space) { false }
        val owner = all("plants").single().key
        val restart = Restart(compose)
        restart.show {
            PhotoViewer(listOf(picture), picture.id, "Fern", DiaryText(app.resources, "en"), photos, owner = owner) {}
        }
        fun openFrame() {
            waitFor("Frame photo")
            compose.onNodeWithText("Frame photo").performScrollTo().performClick()
            waitFor("Centre and reset")
        }
        openFrame()
        waitForHeading("Camera portrait")
        compose.onNodeWithContentDescription("Camera portrait").performTouchInput {
            val radius = Offset(width * .12f, 0f)
            down(0, center - radius)
            down(1, center + radius)
            for (step in 1..10) {
                val spread = radius * (1f + step / 10f)
                updatePointerTo(0, center - spread)
                updatePointerTo(1, center + spread)
                move()
            }
            up(1)
            up(0)
        }
        assertTrue(compose.onNodeWithContentDescription("Zoom").fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current > 1f)
        compose.onNodeWithContentDescription("Zoom").performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        waitForHeading("Camera portrait")
        compose.onNodeWithContentDescription("Camera portrait").performTouchInput {
            swipe(Offset(center.x, height * .75f), Offset(center.x, height * .25f))
        }
        compose.onNodeWithText("Save").performScrollTo().performClick()
        waitFor("Frame photo")
        val saved = checkNotNull(all("photos").single().data.photoCrop())
        assertEquals(2.0, saved.zoom, .001)
        // The upright image at 2x is six preview heights tall. Allow for touch slop at the start.
        assertEquals(.5 + .5 / 6, saved.y, .025)
        restart.now()
        openFrame()
        fun position(label: String) = compose.onNodeWithContentDescription(label).fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current
        assertEquals(saved.y.toFloat(), position("Vertical position"), .001f)
        assertEquals(2f, position("Zoom"), .001f)
        waitForHeading("Camera portrait")
        // The upward drag brings the blue lower half into the top third of the reopened preview.
        val preview = compose.onNodeWithContentDescription("Camera portrait").captureToImage().asAndroidBitmap()
        val pixel = preview.getPixel(preview.width / 2, preview.height / 3)
        assertTrue(Color.blue(pixel) > 200 && Color.red(pixel) < 60)
        assertArrayEquals(full, bytes(PhotoSize.Full))
        assertArrayEquals(thumb, bytes(PhotoSize.Thumbnail))
    }

    /** Takes a photo without camera access. Gives the number the answer to Android's question about it needs. */
    private fun askForTheCamera(target: PhotoTarget?): Int {
        var asked = 0
        shadowOf(app).denyPermissions(android.Manifest.permission.CAMERA)
        scenario.onActivity {
            it.photoLaunchers.takePhoto(target)
            val request = shadowOf(it).lastRequestedPermission
            assertEquals(listOf(android.Manifest.permission.CAMERA), request.requestedPermissions.toList())
            asked = request.requestCode
            // The question itself is also started as an activity
            while (shadowOf(it).nextStartedActivityForResult != null) Unit
        }
        return asked
    }

    @Test
    fun withoutCameraAccessTheReasonIsSaidAndNothingOpens() {
        val asked = askForTheCamera(null)
        scenario.onActivity {
            it.onRequestPermissionsResult(asked, arrayOf(android.Manifest.permission.CAMERA),
                intArrayOf(android.content.pm.PackageManager.PERMISSION_DENIED))
            assertEquals(null, shadowOf(it).nextStartedActivityForResult)
        }
        assertEquals(app.getString(R.string.camera_denied), org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        assertTrue(File(app.filesDir, "photo-camera").list().orEmpty().isEmpty())
    }

    @Test
    fun cameraAccessGivenToAnActivityMadeAnewStillTakesThePhotoForItsPlant() {
        put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val asked = askForTheCamera(PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(1)))
        scenario.recreate()
        forgetFileProviderFolders()
        lateinit var camera: org.robolectric.shadows.ShadowActivity.IntentForResult
        scenario.onActivity {
            if (File.separatorChar == '\\') it.photoLaunchers.addressOf = { file -> Uri.parse("content://camera.test/${file.name}") }
            it.onRequestPermissionsResult(asked, arrayOf(android.Manifest.permission.CAMERA),
                intArrayOf(android.content.pm.PackageManager.PERMISSION_GRANTED))
            camera = checkNotNull(shadowOf(it).nextStartedActivityForResult)
        }
        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, camera.intent.action)
        File(app.filesDir, "photo-camera").listFiles()!!.single().writeBytes(TestPhotos.jpeg())
        scenario.onActivity { it.activityResultRegistry.dispatchResult(camera.requestCode, Activity.RESULT_OK, null) }
        waitUntil { app.photos.state.value.button?.added == 1 }
        assertEquals("\"${id(1)}\"", all("photos").single().data["subjectId"].toString())
    }

    @Test
    fun aCameraClosedWithoutAPhotoLeavesNothing() {
        takePhoto(null)
        lateinit var camera: org.robolectric.shadows.ShadowActivity.IntentForResult
        scenario.onActivity { camera = shadowOf(it).nextStartedActivityForResult }
        scenario.onActivity { it.activityResultRegistry.dispatchResult(camera.requestCode, Activity.RESULT_CANCELED, null) }
        waitUntil { File(app.filesDir, "photo-camera").list()!!.isEmpty() }
        assertEquals(null, app.photos.state.value.page)
    }

    @Test
    fun theButtonForOnePlantOffersBothWaysAndSaysHowItWent() {
        put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(1))
        compose.waitUntil(10_000) { app.sync.state.value.active != null }
        scenario.onActivity { it.setContent { StiklingTheme { AddPhoto(target) } } }
        waitFor("Add a photo")
        compose.onNodeWithText("Add a photo").performClick()
        compose.onNodeWithText("Take a photo").assertExists()
        compose.onNodeWithText("Choose from gallery").assertExists()

        app.photos.add(listOf(gallery("a")), target)
        waitFor("1 photo added.")
        val line = compose.onNode(SemanticsMatcher("is read out") { it.config.getOrNull(SemanticsProperties.LiveRegion) != null })
        line.assertExists()
    }

    @Test
    fun photosThatDidNotComeAlongAreSaidAtTheButtonAndOnThePageUntilClosed() {
        put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(1))
        val rounds = PhotoInbox(app).rounds
        rounds.end(PhotoRound("first", target, 1, emptyList()), missing = 2)
        rounds.end(PhotoRound("second", null, 2, emptyList()), missing = 1)
        openWith()
        // Both the row under More and the page say it
        waitFor("3 photos didn’t come along. Choose them again.")
        waitFor("Photos from your gallery can go to a plant or propagation from here. Choose them, then pick where they belong.")
        compose.onNodeWithText("3 photos didn’t come along. Choose them again.").assertIsDisplayed()

        scenario.onActivity { it.setContent { StiklingTheme { AddPhoto(target) } } }
        waitFor("2 photos didn’t come along. Choose them again.")
        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("2 photos didn’t come along. Choose them again.").assertDoesNotExist()
        assertEquals(listOf(1), PhotoInbox(app).rounds.missing().map { it.count })
    }

    @Test
    fun photosOnTheirWayToAPlantAreSaidAndCannotBeTicked() {
        put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val gate = CountDownLatch(1)
        val slow = Uri.parse("content://gallery.test/slow")
        shadowOf(app.contentResolver).registerInputStreamSupplier(slow) {
            gate.await()
            ByteArrayInputStream(TestPhotos.jpeg())
        }
        try {
            openWith()
            val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(1))
            val work = app.photos.add(listOf(gallery("a"), slow), target)!!
            waitFor("2 photos are on their way to Fern.")
            compose.onNodeWithText("Discard").assertDoesNotExist()
            gate.countDown()
            runBlocking { work.join() }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("2 photos are on their way to Fern.").fetchSemanticsNodes().isEmpty()
            }
            assertEquals(2, all("photos").size)
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun aSharedPhotoIsKeptAndOpensTheAddPhotosPage() {
        val share = Intent(app, ShareActivity::class.java).setAction(Intent.ACTION_SEND_MULTIPLE).setType("image/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(gallery("a"), gallery("b")))
        val controller = Robolectric.buildActivity(ShareActivity::class.java, share).setup()
        waitUntil { controller.get().isFinishing }
        val open = shadowOf(controller.get()).nextStartedActivity
        assertEquals(MainActivity::class.java.name, open.component!!.className)
        assertTrue(open.getBooleanExtra(ShareActivity.EXTRA_OPEN_PHOTOS, false))
        assertEquals(2, app.photos.state.value.waiting!!.size)

        controller.destroy()

        scenario.onActivity {
            val own = it.intent
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, open)
            // The scenario knows its activity by the intent, and without it waits in vain for it to close
            it.intent = own
        }
        waitForHeading("2 photos waiting")
    }

    @Test
    fun searchingPutsTheFieldAtTheTopAndAChoiceEndsTheSearch() {
        // Enough plants for the list to scroll
        for (n in 1..15) put("plants", """{"id":"${id(n)}","nickname":"Plant $n"}""")
        openWith(gallery("a"), gallery("b"))
        val search = "Search your plants and propagations"
        waitFor(search)
        compose.onNodeWithText("Add a note (optional)").assertIsDisplayed()

        compose.onNodeWithText(search).performClick()
        compose.onNodeWithText(search).assertIsFocused().assertIsDisplayed()
        compose.onNodeWithText("Add a note (optional)").assertIsNotDisplayed()

        compose.onNodeWithText("Plant 1").performClick()
        compose.onNodeWithText(search).assertIsNotFocused()
        compose.onNodeWithText("Add 2 photos").assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun theListStaysWhereItWasWhenThePageStartsOver() {
        runBlocking {
            app.records.open().saveLocal((10..49).map { record("plants", """{"id":"${id(it)}","nickname":"Fern $it"}""") })
            app.photos.add(listOf(gallery("a")), null)?.join()
        }
        app.photos.load()
        waitUntil { !app.photos.state.value.waiting.isNullOrEmpty() }
        val state = app.photos.state.value
        val ready = runBlocking {
            Destinations.Ready(PhotoDestinations.load(app.records.open(), MainSpaces.collection, TimeZone.UTC, "en"))
        }
        var destinations by mutableStateOf<Destinations>(ready)
        val restart = Restart(compose)
        restart.show {
            AddPhotosScreen(state, destinations, PhotoAccess(MainSpaces.collection, true, null), app.media,
                onTake = {}, onChoose = {}, onPlace = { _, _, _, _ -> }, onDiscard = {}, onMissingSeen = {}, onRetry = {}, onClose = {})
        }
        compose.settle()
        fun row(n: Int) = hasText("Fern $n", substring = true)
        val far = compose.scrollFar(row(10), row(49))

        restart.stop()
        destinations = Destinations.Loading
        restart.start()
        compose.settle()
        compose.runOnIdle { destinations = ready }

        compose.assertKept(far)
    }
}
