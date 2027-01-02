package app.stikling.orders

import app.stikling.Restart
import app.stikling.scrollFar
import app.stikling.assertKept
import app.stikling.awaitNode
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.orders.OrderPageRules
import app.stikling.core.orders.ParcelChoice
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.plantform.FormPlace
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.UnsavedForm
import app.stikling.plantform.UnsavedForms
import app.stikling.pressBackInSheet
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowActivity
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The orders in the real app with its own database, on a phone without an account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OrdersScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun await(what: SemanticsMatcher) = ui.waitUntil(15_000) { ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }
    private fun awaitGone(what: SemanticsMatcher) = ui.waitUntil(15_000) { ui.onAllNodes(what).fetchSemanticsNodes().isEmpty() }
    /** For what isn't on the screen. A wait like that doesn't run the main thread's work by itself. */
    private fun awaitState(met: () -> Boolean) = ui.waitUntil(15_000) {
        shadowOf(Looper.getMainLooper()).idle()
        met()
    }
    private fun button(text: String) = hasText(text) and hasClickAction()
    private fun box(label: String) = hasSetTextAction() and hasText(label)
    private fun tap(text: String) {
        await(button(text))
        ui.onAllNodes(button(text)).onLast().performScrollTo().performClick()
    }
    /** A button that is outside what scrolls. */
    private fun press(text: String) {
        await(button(text))
        ui.onNode(button(text)).performClick()
    }
    private fun type(label: String, text: String) {
        await(box(label))
        ui.onAllNodes(box(label)).onLast().performScrollTo().performTextInput(text)
    }
    private fun rows(kind: String) = runBlocking { app.records.open().list(MainSpaces.collection, kind) }.map { it.data }
    private fun live(kind: String) = rows(kind).filter { it["deletedAt"]?.jsonPrimitive?.contentOrNull == null }
    private fun put(vararg records: Pair<String, String>, space: RecordSpace = MainSpaces.collection) =
        runBlocking { app.records.open().saveLocal(records.map { (kind, json) -> record(kind, json, space) }) }

    private fun parcel(expected: String? = null, space: RecordSpace = MainSpaces.collection) = put(
        "orders" to """{"id":"${id(1)}","sellerName":"Leaf shop","orderedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00Z"${expected?.let { ""","expectedOn":"$it"""" }.orEmpty()}}""",
        "orderItems" to """{"id":"${id(2)}","orderId":"${id(1)}","name":"Fern","createdAt":"2026-12-01T00:00:00Z"}""",
        "orderItems" to """{"id":"${id(3)}","orderId":"${id(1)}","genus":"Hoya","price":20,"createdAt":"2026-12-02T00:00:00Z"}""", space = space)

    /**
     * For a screen too short to draw the row. The page before this one has a list as well, so [intro] says that the list is
     * the one with the orders. They are read after it is drawn, and until then there is no row to scroll to.
     */
    private fun scrollToOrder(seller: String, intro: String) {
        val list = hasScrollToNodeAction()
        await(list and hasAnyDescendant(hasText(intro)))
        ui.waitUntil(15_000) {
            try {
                ui.onNode(list).performScrollToNode(hasText(seller))
                true
            } catch (_: AssertionError) {
                false
            }
        }
    }

    private fun openOrders() {
        ui.onNodeWithText("More").performClick()
        tap("Orders")
    }

    private fun receipt(name: String = "Receipt.pdf", space: RecordSpace = MainSpaces.collection) = put("files" to
        """{"id":"${id(7)}","subjectType":"Order","subjectId":"${id(1)}","name":"$name","contentType":"application/pdf","size":8,"future":17}""", space = space)

    private fun awaitDocumentPicker(): ShadowActivity.IntentForResult {
        var request: ShadowActivity.IntentForResult? = null
        awaitState { request = shadowOf(ui.activity).nextStartedActivityForResult; request != null }
        return checkNotNull(request)
    }

    private fun fileMenu(name: String) {
        val options = hasContentDescription(ui.activity.getString(R.string.order_file_options, name))
        await(options)
        ui.onNode(options).performScrollTo().performClick()
    }

    @Test
    fun renameSurvivesRecreationAndAsksWhenAnotherDeviceAlsoRenamedTheReceipt() {
        parcel(); receipt()
        openOrders(); tap("Leaf shop"); fileMenu("Receipt.pdf"); tap("Rename")
        ui.onNode(box("File name")).performTextClearance()
        press("Save")
        await(hasText("Give the file a name."))
        type("File name", "My invoice")
        ui.runOnUiThread { ui.activity.viewModelStore.clear() }
        ui.activityRule.scenario.recreate()
        await(box("My invoice"))
        receipt("Changed elsewhere")
        press("Save")
        await(hasText("There is a newer version"))
        assertEquals("Changed elsewhere", live("files").single().getValue("name").jsonPrimitive.content)
        tap("What you typed")
        val save = checkNotNull(ui.onNode(button("Save")).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        ui.runOnUiThread { save(); save() }
        awaitGone(box("File name"))
        await(hasText("My invoice"))
        assertEquals("17", live("files").single().getValue("future").jsonPrimitive.content)
    }

    @Test
    fun saveToDeviceAsksOnceAndTheChosenContentUriReceivesTheBytesAfterRecreation() {
        parcel(); receipt("Invoice 42")
        val bytes = "%PDF-1.7".encodeToByteArray()
        runBlocking { app.media.putFile(MainSpaces.collection, id(7), bytes) }
        openOrders(); tap("Leaf shop"); fileMenu("Invoice 42")
        val save = button("Save to device")
        await(save)
        val click = checkNotNull(ui.onNode(save).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        ui.runOnUiThread { click(); click() }
        val pick = awaitDocumentPicker()
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, pick.intent.action)
        assertEquals("application/pdf", pick.intent.type)
        assertEquals("Invoice 42.pdf", pick.intent.getStringExtra(Intent.EXTRA_TITLE))
        assertTrue(pick.intent.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals(null, shadowOf(ui.activity).nextStartedActivityForResult)
        ui.runOnUiThread { ui.activity.viewModelStore.clear() }
        ui.activityRule.scenario.recreate()
        val uri = Uri.parse("content://documents.example/new-invoice")
        val sink = ByteArrayOutputStream()
        @Suppress("DEPRECATION")
        shadowOf(app.contentResolver).registerOutputStream(uri, sink)
        ui.activityRule.scenario.onActivity { it.activityResultRegistry.dispatchResult(pick.requestCode, Activity.RESULT_OK, Intent().setData(uri)) }
        await(hasText("Copy saved."))
        assertTrue(bytes.contentEquals(sink.toByteArray()))
        assertEquals("Invoice 42", live("files").single().getValue("name").jsonPrimitive.content)
    }

    @Test
    fun aMissingReceiptDoesNotLeaveAnEmptyDocumentAndThePickerCanBeCancelled() {
        parcel(); receipt()
        openOrders(); tap("Leaf shop"); fileMenu("Receipt.pdf"); tap("Save to device")
        await(hasText(ui.activity.getString(R.string.order_file_not_here)))
        assertEquals(null, shadowOf(ui.activity).nextStartedActivityForResult)
        runBlocking { app.media.putFile(MainSpaces.collection, id(7), "%PDF-test".encodeToByteArray()) }
        fileMenu("Receipt.pdf"); tap("Save to device")
        val pick = awaitDocumentPicker()
        ui.activityRule.scenario.onActivity { it.activityResultRegistry.dispatchResult(pick.requestCode, Activity.RESULT_CANCELED, null) }
        fileMenu("Receipt.pdf")
        await(button("Save to device"))
        ui.onNodeWithText("Copy saved.").assertDoesNotExist()
        assertEquals(1, live("files").size)
    }

    @Test
    fun aViewerAndAHelperCanSaveButAnOldPickerCannotCopyAnIdenticalIdFromTheirNextCollection() {
        val login = Login("sample")
        val viewer = ActiveRecords(login, id(91), id(92), CollectionRole.Viewer)
        val helper = viewer.copy(collectionId = id(93), role = CollectionRole.Helper)
        var active by mutableStateOf(viewer)
        val models = listOf(viewer, helper).associateWith { membership ->
            parcel(space = membership.space)
            receipt(membership.role!!.name, membership.space)
            runBlocking { app.media.putFetchedFile(membership.space, id(7), "%PDF-${membership.role}".encodeToByteArray()) }
            OrdersViewModel(app, membership, "en", currentRecords = { active })
        }
        show {
            val model = models.getValue(active)
            androidx.compose.runtime.LaunchedEffect(model) { model.refresh() }
            OrderPage(model, id(1), false, R.string.orders_list_title, {}, {}, {})
        }
        fileMenu("Viewer")
        ui.onNode(button("Rename")).assertDoesNotExist()
        ui.onNode(button("Delete")).assertDoesNotExist()
        tap("Save to device")
        val old = awaitDocumentPicker()
        ui.runOnIdle { active = helper }
        await(hasText("Helper"))
        val uri = Uri.parse("content://documents.example/chosen-by-viewer")
        val sink = ByteArrayOutputStream()
        @Suppress("DEPRECATION")
        shadowOf(app.contentResolver).registerOutputStream(uri, sink)
        ui.activityRule.scenario.onActivity { it.activityResultRegistry.dispatchResult(old.requestCode, Activity.RESULT_OK, Intent().setData(uri)) }
        fileMenu("Helper")
        ui.onNode(button("Rename")).assertDoesNotExist()
        ui.onNode(button("Delete")).assertDoesNotExist()
        assertEquals(0, sink.size())
        tap("Save to device")
        val fresh = awaitDocumentPicker()
        assertEquals("Helper.pdf", fresh.intent.getStringExtra(Intent.EXTRA_TITLE))
        ui.activityRule.scenario.onActivity { it.activityResultRegistry.dispatchResult(fresh.requestCode, Activity.RESULT_OK, Intent().setData(uri)) }
        await(hasText("Copy saved."))
        assertTrue("%PDF-Helper".encodeToByteArray().contentEquals(sink.toByteArray()))
    }

    @Test @Config(qualifiers = "da-rDK-w907dp-h412dp-land", fontScale = 2f)
    fun theDanishFileActionsAndRenameFieldRemainReachableAtDoubleTextSize() {
        parcel(); receipt("Kvittering.pdf")
        ui.onNodeWithText("Mere").performClick(); tap("Bestillinger")
        scrollToOrder("Leaf shop", intro = "Planter du har købt, indtil kassen kommer.")
        tap("Leaf shop"); fileMenu("Kvittering.pdf")
        ui.onNode(button("Gem på enheden")).performScrollTo().assertIsDisplayed()
        tap("Omdøb")
        ui.onNode(box("Filnavn")).performScrollTo().performTextReplacement("Faktura til bregnen")
        tap("Gem")
        await(hasContentDescription("Valg for Faktura til bregnen"))
    }

    @Test
    fun aReceiptArrivesWhileTheOrderIsOpenAndDeletionAsksBeforeFreeingItsBytes() {
        parcel()
        openOrders()
        tap("Leaf shop")
        await(hasText("Add file"))
        put("files" to """{"id":"${id(7)}","subjectType":"Order","subjectId":"${id(1)}","name":"Receipt.pdf","contentType":"application/pdf","size":8}""")
        runBlocking { app.media.putFile(MainSpaces.collection, id(7), "%PDF-1.7".encodeToByteArray()) }
        app.sync.localWrite(checkNotNull(app.sync.state.value.active))
        await(hasText("Receipt.pdf"))
        fileMenu("Receipt.pdf")
        tap("Delete")
        await(hasText("Delete this file?", substring = true))
        assertEquals(1, live("files").size)
        ui.onAllNodes(button("Delete")).onLast().performClick()
        awaitGone(hasText("Receipt.pdf"))
        assertTrue(live("files").isEmpty())
        assertTrue(runBlocking { !app.media.hasFile(MainSpaces.collection, id(7)) })
    }

    @Test
    fun anOrderIsWrittenDownTurnedAndSaved() {
        openOrders()
        tap("New order")
        press("Save")
        await(hasText("Say who the order is from."))
        type("Seller", "Leaf shop")
        tap("Add item")
        type("Name of the plant or cutting", "Fern")
        type("Price", "12,5")
        assertTrue(rows("orders").isEmpty())

        ui.activityRule.scenario.recreate()

        await(hasSetTextAction() and hasText("12,5"))
        press("Save")
        await(hasText("Order from Leaf shop"))
        assertEquals("Leaf shop", live("sellers").single()["name"]?.jsonPrimitive?.content)
        assertEquals("12.5", live("orderItems").single()["price"]?.jsonPrimitive?.content)
        assertEquals(1, live("orders").size)
        ui.onNodeWithText("On the way").assertExists()
    }

    @Test
    fun aBoxIsUnpackedOnceAndEachItemLeadsToWhatItBecame() {
        parcel()
        openOrders()
        tap("Leaf shop")
        press("Unpack")
        await(button("Unpack 2 items"))
        ui.onAllNodes(button("Cutting")).onFirst().performScrollTo().performClick()

        ui.activityRule.scenario.recreate()

        await(button("Unpack 2 items"))
        ui.onNode(button("Unpack 2 items")).performClick()
        awaitGone(button("Unpack 2 items"))
        await(hasText("Now a cutting"))
        assertEquals(1, live("plants").size)
        assertEquals(1, live("propagations").size)
        ui.onNode(button("Unpack")).assertDoesNotExist()
        tap("Now a plant")
        await(hasContentDescription("More about this plant"))
    }

    @Test
    fun aSheetComesBackClosedWhenTheBoxWasUnpackedAlready() {
        parcel()
        openOrders()
        tap("Leaf shop")
        press("Unpack")
        await(button("Unpack 2 items"))
        // As when the app was stopped right after the save, or another device got there first
        put("orderItems" to """{"id":"${id(2)}","orderId":"${id(1)}","name":"Fern","didNotCome":true}""",
            "orderItems" to """{"id":"${id(3)}","orderId":"${id(1)}","genus":"Hoya","didNotCome":true}""")
        ui.activityRule.scenario.recreate()
        awaitGone(hasText("Unpack order from Leaf shop"))
        await(hasText("Didn't come"))
        assertTrue(rows("plants").isEmpty())
    }

    @Test
    fun anOrderIsDeletedFromItsFormAndTheListIsShown() {
        parcel()
        openOrders()
        tap("Leaf shop")
        press("Edit")
        tap("Delete order")
        press("Delete")
        await(hasText("Plants you've bought, until the box arrives."))
        assertTrue(live("orders").isEmpty() && live("orderItems").isEmpty())
    }

    @Test
    fun typingIsNotLostByBackWithoutAsking() {
        parcel()
        openOrders()
        tap("Leaf shop")
        press("Edit")
        type("Shipping", "8")
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        await(hasText("Leave without saving?"))
        press("Keep editing")
        ui.onNode(hasSetTextAction() and hasText("8")).assertExists()
    }

    private fun shipping() = live("orders").single()["shipping"]?.jsonPrimitive?.contentOrNull

    @Test
    fun aShippingPriceChangedElsewhereIsAskedAboutBeforeItIsSaved() {
        parcel()
        openOrders()
        tap("Leaf shop")
        press("Edit")
        type("Shipping", "8")
        put("orders" to """{"id":"${id(1)}","sellerName":"Leaf shop","orderedOn":"2026-12-01","shipping":12,"notes":"New note","createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-03T00:00:00Z"}""")
        press("Save")

        await(hasText("There is a newer version"))
        ui.awaitNode(hasText("There is a newer version") and isFocused())
        assertEquals("12", shipping())
        ui.onNode(hasText("12") and isSelectable()).performScrollTo().assertIsNotSelected()
        ui.onNode(hasText("8") and isSelectable()).performScrollTo().performClick()
        press("Save")

        awaitState { shipping() == "8" }
        assertEquals("New note", live("orders").single()["notes"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun anOrderDeletedWhileItsFormWasOpenOnlyComesBackWhenAskedTo() {
        parcel()
        openOrders()
        tap("Leaf shop")
        press("Edit")
        type("Shipping", "8")
        deleteOrder()
        press("Save")

        await(hasText("This was deleted somewhere else"))
        assertTrue(live("orders").isEmpty())
        ui.onNode(button("Delete order")).assertDoesNotExist()
        tap("Undo the deletion and save")

        awaitState { live("orders").size == 1 }
        assertEquals("8", shipping())
    }

    @Test
    fun anOrderExpectedTodayOpensItsBoxFromToday() {
        parcel(expected = LocalDate.now().toString())
        put("plants" to """{"id":"${id(9)}","nickname":"Ivy"}""")
        // Read again, since the records were put in behind the app's back
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        val row = hasContentDescription("Leaf shop", substring = true) and hasClickAction()
        await(row)
        ui.onNode(row).performScrollTo().performClick()
        await(hasText("Unpack order from Leaf shop"))
    }

    @Test
    fun aViewerSeesTheOrderAndCannotChangeIt() {
        val active = ActiveRecords(Login("synthetic"), id(98), id(97), CollectionRole.Viewer)
        parcel(space = active.space)
        ui.activityRule.scenario.onActivity { it.setContent { StiklingTheme {
            OrderPage(ordersModel(app, active, 1), id(1), true, R.string.orders_list_title, {}, {}, {})
        } } }
        await(hasText("Order from Leaf shop"))
        ui.onNode(button("Unpack")).assertDoesNotExist()
        ui.onNode(button("Edit")).assertDoesNotExist()
        ui.onNode(hasText("Unpack order from Leaf shop")).assertDoesNotExist()
    }

    @Test
    fun aFailedSaveIsSaidAndKeepsWhatWasTyped() {
        // Another collection than the one that is open, which a save refuses
        val active = ActiveRecords(Login("synthetic"), id(98), id(97), CollectionRole.Editor)
        parcel(space = active.space)
        var closed = false
        ui.activityRule.scenario.onActivity { it.setContent { StiklingTheme {
            OrderForm(ordersModel(app, active, 1), id(1), "form", R.string.back, { closed = true }, { closed = true }, { closed = true })
        } } }
        type("Shipping", "8")
        press("Save")
        await(hasText("It couldn't be saved. What you wrote is still here, so you can try again."))
        ui.onNode(hasSetTextAction() and hasText("8")).assertExists()
        assertTrue(!closed)
    }

    @Test
    fun theSkippedItemsAreSaidUntilAnItemIsOpened() {
        parcel()
        openOrders()
        tap("Leaf shop")
        press("Unpack")
        await(button("Unpack 2 items"))
        put("orderItems" to """{"id":"${id(2)}","orderId":"${id(1)}","name":"Fern","didNotCome":true,"createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-03T00:00:00Z"}""")
        press("Unpack 2 items")
        val skipped = hasText("1 item had already been changed", substring = true)
        await(skipped)

        tap("Now a plant")
        await(hasContentDescription("More about this plant"))
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        await(hasText("Order from Leaf shop"))

        ui.onNode(skipped).assertDoesNotExist()
    }

    @Test
    fun anotherDevicesUnpackLeavesTheRowsThatStillWait() {
        parcel()
        openOrders()
        tap("Leaf shop")
        press("Unpack")
        await(button("Unpack 2 items"))
        ui.onAllNodes(button("Cutting")).onLast().performScrollTo().performClick()
        ui.onAllNodes(hasText("Hoya") and hasClickAction()).onLast().performScrollTo().performClick()
        await(button("Unpack 1 item"))
        put("orderItems" to """{"id":"${id(2)}","orderId":"${id(1)}","name":"Fern","didNotCome":true,"createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-03T00:00:00Z"}""")

        ui.activityRule.scenario.recreate()
        ui.waitForIdle()

        ui.onNode(hasText("Unpack order from Leaf shop")).assertExists()
        ui.onNode(hasText("Hoya") and hasClickAction()).assertExists()
        ui.onAllNodes(hasText("Hoya") and hasClickAction()).onLast().performScrollTo().performClick()
        ui.onNode(hasText("Cutting") and isSelected()).assertExists()
    }

    @Test
    fun anOldUnpackInputWithoutASaveMarkIsRead() {
        val input = Json.decodeFromString<UnpackInput>("""{"id":"old","choices":[]}""")
        assertEquals(false, input.saveStarted)
    }

    @Test
    fun anExpectedDayInAnotherYearShowsTheYear() {
        val expected = LocalDate.now().plusYears(1).withMonth(1).withDayOfMonth(15)
        parcel(expected = expected.toString())
        openOrders()
        await(hasText("15 January ${expected.year}", substring = true))
    }

    @Test
    fun aFormSaysWhenAPlantOrCuttingIsGone() {
        parcel()
        put(
            "orderItems" to """{"id":"${id(4)}","orderId":"${id(1)}","name":"Gone fern","plantId":"${id(8)}","arrivedOn":"2026-12-03","createdAt":"2026-12-03T00:00:00Z","updatedAt":"2026-12-03T00:00:00Z"}""",
            "orderItems" to """{"id":"${id(5)}","orderId":"${id(1)}","name":"Gone cutting","propagationId":"${id(9)}","arrivedOn":"2026-12-03","createdAt":"2026-12-03T00:00:00Z","updatedAt":"2026-12-03T00:00:00Z"}""",
        )
        openOrders()
        tap("Leaf shop")
        press("Edit")
        await(hasText("Added as a plant that is gone now"))
        await(hasText("Added as a cutting that is gone now"))
    }

    @Test
    fun theLinkedPlantOpensFromTheOrderFormAndWhatWasTypedIsStillThereOnTheWayBackAndAfterARestart() {
        parcel()
        put(
            "plants" to """{"id":"${id(9)}","nickname":"Fern"}""",
            "orderItems" to """{"id":"${id(2)}","orderId":"${id(1)}","name":"Fern","plantId":"${id(9)}","arrivedOn":"2026-12-03","createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-03T00:00:00Z"}""",
        )
        openOrders()
        tap("Leaf shop")
        press("Edit")
        type("Shipping", "8")
        await(hasText("Fern") and hasClickAction())
        ui.onNode(hasText("Fern") and hasClickAction()).performScrollTo().performClick()

        await(hasContentDescription("More about this plant"))
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        await(box("Shipping") and hasText("8"))
        ui.onNode(hasText("Fern") and hasClickAction()).assertExists()

        ui.runOnUiThread { ui.activity.viewModelStore.clear() }
        ui.activityRule.scenario.recreate()
        await(box("Shipping") and hasText("8"))
        press("Save")
        awaitState { shipping() == "8" }
    }

    @Test
    fun aDeletedOrderIsSaidWhenTheNextReadFails() {
        parcel()
        openOrders()
        tap("Leaf shop")
        press("Unpack")
        await(button("Unpack 2 items"))
        put(
            "orders" to """{"id":"${id(1)}","sellerName":"Leaf shop","orderedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-03T00:00:00Z","deletedAt":"2026-12-03T00:00:00Z"}""",
            "orders" to """{"id":"${id(10)}","sellerName":"Other shop","orderedOn":"2026-12-02","createdAt":"2026-12-02T00:00:00Z","updatedAt":"2026-12-02T00:00:00Z"}""",
            "orderItems" to """{"id":"${id(9)}","orderId":"${id(10)}","name":"Bad","didNotCome":null,"createdAt":"2026-12-03T00:00:00Z","updatedAt":"2026-12-03T00:00:00Z"}""",
        )
        press("Unpack 2 items")
        await(hasText("The order was deleted on another device, so it can't be saved."))
        ui.onNode(hasText("Unpack order from Leaf shop")).assertExists()
    }

    private fun show(content: @Composable () -> Unit) = ui.activityRule.scenario.onActivity { it.setContent { StiklingTheme { content() } } }

    private fun open(): ActiveRecords {
        awaitState { app.sync.state.value.active != null }
        return checkNotNull(app.sync.state.value.active)
    }

    private fun deleteOrder() = put(
        "orders" to """{"id":"${id(1)}","sellerName":"Leaf shop","orderedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-03T00:00:00Z","deletedAt":"2026-12-03T00:00:00Z"}""",
    )

    @Test
    fun theBoxStaysOpenWhileItIsSaved() {
        parcel()
        val hold = AtomicBoolean()
        val released = CountDownLatch(1)
        // The save asks for the time off the main thread, and waits there until it is let go
        val clock = object : Clock {
            override fun now(): Instant {
                if (hold.get() && Looper.myLooper() != Looper.getMainLooper()) released.await(30, TimeUnit.SECONDS)
                return Clock.System.now()
            }
        }
        val model = OrdersViewModel(app, open(), "en", clock)
        ui.runOnUiThread { model.refresh() }
        show { OrderPage(model, id(1), false, R.string.orders_list_title, {}, {}, {}) }
        press("Unpack")
        await(button("Unpack 2 items"))
        hold.set(true)
        ui.onNode(button("Unpack 2 items")).performClick()

        ui.pressBackInSheet()

        ui.onNode(hasText("Unpack order from Leaf shop")).assertExists()
        released.countDown()
        await(hasText("Now a plant"))
    }

    @Test
    fun aSaveThatFailedWithoutTheBoxIsSaidOnTheOrder() {
        // Another collection than the one that is open, which a save refuses
        val active = ActiveRecords(Login("synthetic"), id(98), id(97), CollectionRole.Editor)
        parcel(space = active.space)
        val model = OrdersViewModel(app, active, "en")
        ui.runOnUiThread { model.refresh() }
        awaitState { model.data != null }
        ui.runOnUiThread {
            val choices = OrderPageRules.startingChoices(checkNotNull(model.data?.parcel(id(1))))
            model.unpack("a box that is gone", id(1), choices, model.today, null)
        }
        awaitState { model.job?.state == OrderWorkState.Failed }

        show { OrderPage(model, id(1), false, R.string.orders_list_title, {}, {}, {}) }

        val failed = hasText("The box couldn't be unpacked. You can try again.")
        await(failed)
        press("Unpack")
        await(button("Unpack 2 items"))
        ui.pressBackInSheet()
        ui.onNode(failed).assertDoesNotExist()
    }

    @Test
    fun aBoxForAnOrderThatIsGoneIsNotAskedAboutAfterARestart() {
        parcel()
        openOrders()
        tap("Leaf shop")
        press("Unpack")
        await(button("Unpack 2 items"))
        ui.onAllNodes(button("Cutting")).onFirst().performScrollTo().performClick()
        deleteOrder()

        // As after Android ended the app: the screen comes back without its view models
        ui.runOnUiThread { ui.activity.viewModelStore.clear() }
        ui.activityRule.scenario.recreate()
        val missing = hasText("That order isn't here any more.")
        await(missing)
        val left = ui.onNode(missing).fetchSemanticsNode().boundsInRoot.left
        assertTrue("The text starts at $left", left < ui.onRoot().fetchSemanticsNode().size.width / 10)
        ui.onNodeWithText("Plants").performClick()
        ui.waitForIdle()

        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()
    }

    @Test
    fun aNewOrderFromASellerCanBeTriedAgainUntilTheReadWorks() {
        put("sellers" to """{"id":"${id(5)}","name":"Leaf shop","kind":"Shop","createdAt":"2026-12-01T00:00:00Z"}""")
        val failing = AtomicBoolean()
        val failures = AtomicInteger()
        val store = runBlocking { app.records.open() }
        val flaky = object : RecordStore by store {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                if (failing.get()) {
                    failures.incrementAndGet()
                    throw IOException()
                }
                return store.list(space, kind)
            }
        }
        val model = OrdersViewModel(app, open(), "en", open = { flaky })
        ui.runOnUiThread { model.refresh() }
        awaitState { model.data != null }

        // The orders were read, and the read for the seller's name then fails
        failing.set(true)
        show { OrderForm(model, null, "form", R.string.back, {}, {}, {}, seller = id(5)) }
        await(button("Try again"))
        val before = failures.get()
        press("Try again")
        awaitState { failures.get() > before }
        ui.waitForIdle()
        await(button("Try again"))

        failing.set(false)
        press("Try again")
        await(box("Seller") and hasText("Leaf shop"))
    }

    @Test
    fun theOrdersForgetTheirFormsWhenTheyAreGone() {
        val guard = UnsavedForms({})
        guard.draw(UnsavedForm("box", FormPlace.More, "space", null, false), true) {}
        var shown by mutableStateOf(true)
        val active = open()
        show {
            CompositionLocalProvider(LocalUnsavedForms provides guard) {
                if (shown) OrdersScreen(CollectionView(), active, {})
            }
        }
        ui.waitForIdle()
        assertTrue(guard.knows("box"))

        ui.runOnIdle { shown = false }
        ui.waitForIdle()

        assertTrue(!guard.knows("box"))
    }

    @Test
    fun aBoxThatComesBackAfterItsOwnSaveClosesThoughAnItemStillWaits() {
        parcel()
        put(
            "plants" to """{"id":"${id(9)}","nickname":"Fern"}""",
            "orderItems" to """{"id":"${id(2)}","orderId":"${id(1)}","name":"Fern","plantId":"${id(9)}","arrivedOn":"2026-12-03","createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-03T00:00:00Z"}""",
        )
        val input = UnpackInput("saved before the restart",
            listOf(ParcelChoice(id(2), "Fern", false), ParcelChoice(id(3), "Hoya", true, ticked = false)), saveStarted = true)
        val model = OrdersViewModel(app, open(), "en")
        ui.runOnUiThread { model.refresh() }
        awaitState { model.data != null }
        var closed = false

        show {
            val data = checkNotNull(model.data)
            UnpackSheet(model, data, checkNotNull(data.parcel(id(1))), input, orderText(), {}, { closed = true })
        }
        ui.waitForIdle()

        // The sheet closes itself once it is drawn, which running the looper alone doesn't bring about
        ui.waitUntil(15_000) {
            ui.waitForIdle()
            closed
        }
    }

    @Test
    fun anItemIsFoundByItsEverydayName() {
        openOrders()
        tap("New order")
        tap("Add item")
        type("Name of the plant or cutting", "swiss cheese vine")
        await(hasContentDescription("Swiss cheese vine, Monstera adansonii"))
    }

    @Test
    @Config(qualifiers = "da-rDK-w907dp-h412dp-land", fontScale = 2f)
    fun theFormAndTheBoxWorkInDanishOnAPhoneOnItsSideWithLargeText() {
        parcel()
        ui.onNodeWithText("Mere").performClick()
        tap("Bestillinger")
        scrollToOrder("Leaf shop", intro = "Planter du har købt, indtil kassen kommer.")
        tap("Leaf shop")
        tap("Rediger")
        type("Fragt", "9")
        press("Gem")
        tap("Pak ud")
        tap("Pak 2 ting ud")
        await(hasText("Nu en plante"))
        assertEquals(2, live("plants").size)
        assertEquals("9", live("orders").single()["shipping"]?.jsonPrimitive?.content)
    }

    @Test
    fun theListStaysWhereItWasWhenThePageStartsOver() {
        put(*(10..49).flatMap {
            listOf(
                "orders" to """{"id":"${id(it)}","sellerName":"Shop $it","orderedOn":"2026-12-01","createdAt":"2026-12-01T00:$it:00Z"}""",
                "orderItems" to """{"id":"${id(it + 100)}","orderId":"${id(it)}","name":"Fern","createdAt":"2026-12-01T00:00:00Z"}""",
            )
        }.toTypedArray())
        ui.waitUntil(10_000) { app.sync.state.value.active != null }
        val active = app.sync.state.value.active!!
        val restart = Restart(ui)
        restart.show { OrdersScreen(CollectionView(MainSpaces.collection), active, onBack = {}) }
        fun row(n: Int) = hasText("Shop $n", substring = true)
        ui.awaitNode(row(10) or row(49))
        val far = ui.scrollFar(row(10), row(49))

        restart.now()

        ui.assertKept(far)
    }
}
