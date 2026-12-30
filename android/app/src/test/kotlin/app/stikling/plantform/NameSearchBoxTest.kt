package app.stikling.plantform

import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.font.FontStyle
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.names.NameInUse
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.NameSuggestion
import app.stikling.core.names.PlantDictionary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The search box on its own, with searches that end when the test says so. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NameSearchBoxTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val results = mutableMapOf<String, CompletableDeferred<List<NameSuggestion>>>()
    private val picked = mutableListOf<NameSuggestion>()

    @After
    fun closeStore() = runBlocking { (ui.activity.application as StiklingApplication).records.close() }

    private fun result(text: String) = results.getOrPut(text) { CompletableDeferred() }

    private fun show() {
        val suggester = NameSuggester(PlantDictionary.Empty, emptyList())
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    // As a search that can't be stopped: it ends after newer text was typed
                    NameSearchBox(suggester, onPick = { picked += it }, find = { _, text ->
                        withContext(NonCancellable) { result(text).await() }
                    })
                }
            }
        }
    }

    private fun box() = ui.onNode(hasSetTextAction())
    private fun type(text: String) {
        box().performTextReplacement(text)
        ui.waitForIdle()
    }

    private fun end(text: String, vararg names: NameSuggestion) {
        ui.runOnIdle { result(text).complete(names.toList()) }
        ui.waitForIdle()
    }

    private fun row(description: String) = ui.onNodeWithContentDescription(description)

    private val first = NameSuggestion("Testus", "primus")
    private val second = NameSuggestion("Testus", "secundus")

    @Test
    fun anOlderSearchThatEndsLateDoesNotReplaceANewerOne() {
        show()
        type("te")
        type("tes")
        end("tes", second)
        end("te", first)

        row("Testus secundus").assertExists()
        row("Testus primus").assertDoesNotExist()
    }

    @Test
    fun theRowsStayWhileTheNextSearchRunsAndGoWithABlankBox() {
        show()
        type("te")
        end("te", first)
        type("tes")
        row("Testus primus").assertExists()

        type("")
        row("Testus primus").assertDoesNotExist()
    }

    @Test
    fun theSearchKeyPicksTheFirstResult() {
        show()
        type("te")
        end("te", first, second)
        box().performImeAction()

        ui.runOnIdle { assertEquals(listOf(first), picked) }
        assertEquals("", box().fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    @Test
    fun theSearchKeyPicksNothingFoundForOlderText() {
        show()
        type("te")
        end("te", first)
        type("tes")
        box().performImeAction()

        ui.runOnIdle { assertEquals(emptyList<NameSuggestion>(), picked) }
        box().assertTextContains("tes")
    }

    @Test
    fun aGenusSuggestionCannotBeTappedAsACultivarWhileItsOwnLookupIsPending() {
        val names = NameSuggester(PlantDictionary.Empty, listOf(NameInUse("Hoya", "carnosa", null)))
        val changes = mutableListOf<Map<String, String>>()
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    NameBoxes("Ho", "linearis", "My clone", suggester = names, errorAt = { null }, change = { changes += it })
                }
            }
        }
        ui.onNode(hasSetTextAction() and hasText(ui.activity.getString(R.string.plant_form_genus))).performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Hoya").fetchSemanticsNodes().isNotEmpty() }

        // Hold the real suggester's lock so the previous result is still the most recent completed one.
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val worker = thread {
            synchronized(names) { locked.countDown(); release.await(15, TimeUnit.SECONDS) }
        }
        try {
            assertTrue(locked.await(5, TimeUnit.SECONDS))
            ui.onNode(hasSetTextAction() and hasText(ui.activity.getString(R.string.plant_form_cultivar))).performClick()
            val wrong = ui.onAllNodesWithText("'null'", substring = true)
            if (wrong.fetchSemanticsNodes().isNotEmpty()) wrong.onFirst().performClick()
            ui.runOnIdle { assertTrue("The cultivar must not be changed by an old genus chip", changes.isEmpty()) }
            wrong.assertCountEquals(0)
            ui.onAllNodesWithText("Hoya", substring = true).assertCountEquals(0)
        } finally {
            release.countDown()
            worker.join(5_000)
        }
    }

    @Test
    fun aRowIsAButton() {
        show()
        type("te")
        end("te", first)

        row("Testus primus").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    }

    @Test
    fun onlyGenusAndSpeciesAreItalic() {
        fun italic(line: androidx.compose.ui.text.AnnotatedString?) = line!!.spanStyles
            .filter { it.item.fontStyle == FontStyle.Italic }.map { line.text.substring(it.start, it.end) }
        val cultivar = NameSuggestion("Testus", "primus", "Nova")

        assertEquals(listOf("Testus primus"), italic(nameResultLines(cultivar, "").first))
        val everyday = nameResultLines(cultivar.copy(everyday = "Test plant"), "")
        assertEquals(emptyList<String>(), italic(everyday.first))
        assertEquals(listOf("Testus primus"), italic(everyday.second))
        val old = nameResultLines(cultivar.copy(formerly = "Oldus primus"), "now Testus primus 'Nova'")
        assertEquals(listOf("Oldus primus"), italic(old.first))
        assertEquals(listOf("Testus primus"), italic(old.second))
    }
}
