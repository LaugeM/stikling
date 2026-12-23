package app.stikling.orders

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.time.LocalDate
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

    private fun openOrders() {
        ui.onNodeWithText("More").performClick()
        tap("Orders")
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

    @Test
    @Config(qualifiers = "da-rDK-w907dp-h412dp-land", fontScale = 2f)
    fun theFormAndTheBoxWorkInDanishOnAPhoneOnItsSideWithLargeText() {
        parcel()
        ui.onNodeWithText("Mere").performClick()
        tap("Bestillinger")
        await(hasScrollToNodeAction())
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Leaf shop"))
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
}
