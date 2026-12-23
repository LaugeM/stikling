package app.stikling.promises

import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.work.testing.WorkManagerTestInitHelper
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.AccountSession
import app.stikling.account.FakeAuthServer
import app.stikling.account.FakeTokenStore
import app.stikling.account.StoredAccount
import app.stikling.core.model.PromiseOf
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PromisesCardTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application get() = app.activity.application as StiklingApplication
    private val space = MainSpaces.collection

    @After
    fun closeStore() = runBlocking { application.records.close() }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun plant(n: Int, more: String = "") =
        RawRecord.read(space, "plants",
            """{"id":"${id(n)}","nickname":"Fern","status":"Active","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null$more}""")

    private fun promise(n: Int, of: String, subject: Int, to: String, state: String = "Reserved",
        count: Int? = null, price: String? = null, note: String? = null, more: String = "") =
        RawRecord.read(space, "promises",
            """{"id":"${id(n)}","of":"$of","subjectId":"${id(subject)}","to":"$to","state":"$state","madeOn":"2026-12-01","count":${count?.toString() ?: "null"},"price":${price ?: "null"},"note":${note?.let { "\"$it\"" } ?: "null"},"createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null$more}""")

    private fun save(vararg records: RawRecord) = runBlocking { application.records.open().saveLocal(records.toList()) }

    private fun rows(kind: String): List<JsonObject> = runBlocking { application.records.open().list(space, kind) }.map { it.data }
        .filter { it.text("deletedAt") == null }
    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    private fun seen(text: String) = app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String) = app.waitUntil(10_000) { seen(text) }
    private fun waitForGone(text: String) = app.waitUntil(10_000) { !seen(text) }

    /** Shows the promises card for one subject with the given records. */
    private fun show(vararg records: RawRecord, of: PromiseOf = PromiseOf.Plant, subject: Int = 1,
        asksCount: Boolean = false, showWhenEmpty: Boolean = true,
        content: @Composable () -> Unit = {
            PromisesRoute(of, id(subject), asksCount, showWhenEmpty)
        }) {
        save(*records)
        val view = CollectionView(space, revision = System.nanoTime())
        application.collectionView.value = view
        app.waitUntil(10_000) { application.sync.state.value.active != null }
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { content() } }
        }
    }

    private fun field(label: String) =
        app.onNode(hasSetTextAction() and hasText(label, substring = true)).performScrollTo()

    @Test
    fun aRowShowsAllItsParts() {
        show(plant(1), promise(10, "Plant", 1, "Anna", price = "150", note = "For the windowsill"))
        waitFor("Promised and reserved")
        app.onNodeWithText("Anna", substring = true).assertIsDisplayed()
        app.onNodeWithText("asked 150", substring = true).assertIsDisplayed()
        app.onNodeWithText("Reserved", substring = true).assertIsDisplayed()
        app.onNodeWithText("For the windowsill", substring = true).assertIsDisplayed()
        app.onNodeWithText("2026-12-01", substring = true).assertIsDisplayed()
    }

    @Test
    fun theCardIsHiddenOnAPlantWithNothingPromised() {
        show(plant(1), showWhenEmpty = false)
        app.waitForIdle()
        waitForGone("Promised and reserved")
    }

    @Test
    fun theCardIsShownOnAPlantThatIsOffered() {
        show(plant(1, ""","spare":"UpForSwap""""), showWhenEmpty = true)
        waitFor("Promised and reserved")
        app.onNodeWithText("Nothing is promised yet.", substring = true).assertIsDisplayed()
    }

    @Test
    fun theCardIsAlwaysShownOnAPropagation() {
        show(plant(1), of = PromiseOf.Propagation, asksCount = true, showWhenEmpty = true)
        waitFor("Promised and reserved")
        app.onNodeWithText("Nothing is promised yet.", substring = true).assertIsDisplayed()
    }

    @Test
    fun anEmptyNameIsRefused() {
        show(plant(1))
        waitFor("Promised and reserved")
        app.onNodeWithText("Promise to someone").performClick()
        waitFor("Promise to someone")
        app.waitForIdle()
        field("To").performTextReplacement("")
        waitFor("Write who it is promised to.")
        assertEquals(0, rows("promises").size)
    }

    @Test
    fun handOverWithoutTheyPaid() {
        show(plant(1), promise(10, "Plant", 1, "Anna", price = "150"))
        waitFor("Promised and reserved")
        app.onNodeWithText("Hand over").performClick()
        app.waitForIdle()
        waitFor("Hand it over to Anna?")
        // The sheet's own Hand over button is the last one with that text
        val nodes = app.onAllNodesWithText("Hand over").fetchSemanticsNodes()
        app.onAllNodesWithText("Hand over")[nodes.size - 1].performClick()
        app.waitUntil(10_000) { rows("promises").single().text("state") == "HandedOver" }
        val plant = rows("plants").single()
        assertEquals("GivenAway", plant.text("status"))
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-w412dp-h907dp")
    fun theDanishCardShowsDanishTexts() {
        show(plant(1), promise(10, "Plant", 1, "Anna"))
        waitFor("Lovet og reserveret")
        app.onNodeWithText("Anna", substring = true).assertIsDisplayed()
        app.onNodeWithText("Reserveret", substring = true).assertIsDisplayed()
        app.onNodeWithText("Aflever", substring = true).assertIsDisplayed()
        app.onNodeWithText("Opgiv", substring = true).assertIsDisplayed()
    }

    @Test
    @Config(application = PromisesViewer::class)
    fun aViewerSeesNoButtons() {
        app.waitUntil(10_000) { application.sync.state.value.active?.role == CollectionRole.Viewer }
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme { PromisesRoute(PromiseOf.Plant, id(1), asksCount = false, showWhenEmpty = true) }
            }
        }
        waitFor("Promised and reserved")
        app.onNodeWithText("Anna", substring = true).assertIsDisplayed()
        app.onNodeWithText("Hand over").assertDoesNotExist()
        app.onNodeWithText("Drop").assertDoesNotExist()
        app.onNodeWithText("Edit").assertDoesNotExist()
        app.onNodeWithText("Delete").assertDoesNotExist()
        app.onNodeWithText("Promise to someone").assertDoesNotExist()
    }
}

/** Signed in and offline, in a collection the person may only look at. */
internal class PromisesViewer : StiklingApplication() {
    private val person = "abcdef00-1234-4567-89ab-000000000002"
    private val collection = "abcdef00-1234-4567-89ab-000000000003"
    override val account = AccountSession(
        FakeTokenStore(StoredAccount("access", 0, "refresh", null, null, person, collection)),
        FakeAuthServer().apply { onRefresh = { throw IOException() } },
    )

    override fun onCreate() {
        WorkManagerTestInitHelper.initializeTestWorkManager(this)
        runBlocking {
            val store = records.open()
            val space = RecordSpace(RecordOwner.Collection, "${person}_$collection")
            fun record(kind: String, n: Int, json: String) =
                RawRecord.read(space, kind, """{"id":"abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}",$json}""")
            store.saveDirectory(CollectionDirectory(person, listOf(Membership(collection, "Work", CollectionRole.Viewer))))
            store.saveLocal(listOf(
                record("plants", 1, """"nickname":"Fern","status":"Active","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null"""),
                record("promises", 10, """"of":"Plant","subjectId":"abcdef00-1234-4567-89ab-000000000001","to":"Anna","state":"Reserved","madeOn":"2026-12-01","count":null,"price":null,"createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null"""),
            ))
        }
        super.onCreate()
    }
}
