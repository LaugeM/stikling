package app.stikling.edits

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.awaitNode
import app.stikling.core.edits.EditQuestion
import app.stikling.core.edits.EditUnit
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What a screen reader hears when a question comes up while someone is typing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NewerVersionFocusTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val question = FormQuestion()
    private lateinit var page: ComposeView
    private var focusHeard = 0

    private object Words : EditWords {
        override fun heading(unit: EditUnit) = unit.name
        override fun value(unit: EditUnit, values: JsonObject): String? = null
        override fun reason(reason: Any) = ""
    }

    private val title = hasText("This was deleted somewhere else")
    private val typed = hasSetTextAction() and hasText("Notes")
    private val other = hasSetTextAction() and hasText("Name")

    /** Shows a form with the text field in use. */
    private fun show() {
        shadowOf(RuntimeEnvironment.getApplication().getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager).apply {
            setEnabled(true)
            setTouchExplorationEnabled(true)
            setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        }
        app.activityRule.scenario.onActivity {
            page = ComposeView(it).apply {
                setContent {
                    StiklingTheme {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            OutlinedTextField("Typed", {}, label = { Text("Notes") })
                            OutlinedTextField("Other", {}, label = { Text("Name") })
                            NewerVersion(question, Words, enabled = true, onBringBack = {}, onLeave = {})
                        }
                    }
                }
            }
            it.setContentView(object : FrameLayout(it) {
                override fun requestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
                    if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) focusHeard++
                    return super.requestSendAccessibilityEvent(child, event)
                }
            }.apply { addView(page) })
        }
        app.awaitNode(typed)
        app.onNode(typed).performClick()
        app.awaitNode(typed and isFocused())
        // The screen reader's picture of the page is up to date before the question comes
        app.mainClock.advanceTimeBy(1_000)
        app.waitForIdle()
    }

    private fun keyboard(height: Int) = app.runOnUiThread {
        ViewCompat.dispatchApplyWindowInsets(page, WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height))
            .setVisible(WindowInsetsCompat.Type.ime(), height > 0).build())
    }

    private fun isFocusedOnTheQuestion() = app.onAllNodes(title and isFocused()).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theFocusOnTheQuestionIsHeard() {
        show()
        focusHeard = 0

        app.runOnUiThread { question.ask(EditQuestion.Deleted) }
        app.awaitNode(title and isFocused())
        app.mainClock.advanceTimeBy(1_000)
        app.waitForIdle()

        // A screen reader isn't told about focus on something it hasn't seen yet
        assertEquals(1, focusHeard)
    }

    @Test
    fun theFocusMovesWhenTheKeyboardHasClosed() {
        show()
        keyboard(800)
        app.waitForIdle()

        app.runOnUiThread { question.ask(EditQuestion.Deleted) }
        app.awaitNode(title)
        app.mainClock.advanceTimeBy(600)
        app.waitForIdle()
        assertEquals(false, isFocusedOnTheQuestion())

        keyboard(0)
        app.awaitNode(title and isFocused())
    }

    @Test
    fun aKeyboardThatStaysOpenDoesNotKeepTheFocusAway() {
        show()
        keyboard(800)

        app.runOnUiThread { question.ask(EditQuestion.Deleted) }

        app.awaitNode(title and isFocused())
    }

    @Test
    fun aBoxTappedMeanwhileKeepsTheFocus() {
        show()

        app.runOnUiThread { question.ask(EditQuestion.Deleted) }
        app.awaitNode(title)
        app.onNode(other).performClick()
        app.mainClock.advanceTimeBy(3_000)
        app.waitForIdle()

        assertEquals(false, isFocusedOnTheQuestion())
        app.onNode(other).assertIsFocused()
    }

    @Test
    fun theSameBoxTappedAgainKeepsTheFocusAndTheKeyboard() {
        show()
        keyboard(800)
        app.waitForIdle()

        app.runOnUiThread { question.ask(EditQuestion.Deleted) }
        app.awaitNode(title)
        keyboard(0)
        app.waitForIdle()
        // The tap opens the keyboard again, and the focus is where it was
        keyboard(800)
        app.mainClock.advanceTimeBy(3_000)
        app.waitForIdle()

        assertEquals(false, isFocusedOnTheQuestion())
        app.onNode(typed).assertIsFocused()
    }
}
