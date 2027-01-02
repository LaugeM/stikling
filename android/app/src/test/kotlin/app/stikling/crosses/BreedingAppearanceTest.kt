package app.stikling.crosses

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Use the actual Compose row and back control, with the visible destination as its spoken label. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w320dp-h740dp", fontScale = 2.0f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BreedingAppearanceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun longRowsWrapAndRetainOneButtonInBothLanguages() {
        val first = "Begonia, north windowsill × Begonia from the south greenhouse · 12 seeds sown"
        val second = "Begonia i nordvinduet × Begonia fra det sydlige drivhus · 12 frø sået"
        val name = mutableStateOf(first)
        var opens = 0
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    Column(Modifier.width(250.dp).verticalScroll(rememberScrollState())) {
                        RecordRow(name.value) { opens++ }
                    }
                }
            }
        }
        for (line in listOf(first, second)) {
            ui.runOnIdle { name.value = line }
            ui.onAllNodes(hasText(line) and hasClickAction()).assertCountEquals(1)
            val layout = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(line, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
            assertTrue(layout.single().lineCount > 1)
            val result = layout.single()
            assertFalse(result.didOverflowHeight)
            for (i in 0 until result.lineCount) {
                assertFalse(result.isLineEllipsized(i))
                assertTrue(result.getLineRight(i) - result.getLineLeft(i) <= result.size.width + 1)
            }
            assertEquals(line.length, layout.single().getLineEnd(layout.single().lineCount - 1))
            ui.onNodeWithText(line).performClick()
        }
        ui.runOnIdle { assertEquals(2, opens) }
    }

    @Test fun aNestedBreadcrumbKeepsOneSpokenBackActionAndCannotLeaveDuringSave() {
        val app = ApplicationProvider.getApplicationContext<StiklingApplication>()
        val da = android.content.res.Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag("da")) }
        val words = BreedingWords(app.createConfigurationContext(da), "da")
        val destination = "Krydsning med lang arbejdstitel"
        val enabled = mutableStateOf(true)
        var backs = 0
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    Column(Modifier.width(250.dp)) {
                        CompositionLocalProvider(LocalBreedingParentTitle provides destination) {
                            BreedingBack(BreedingRoute("pollenEdit"), words, null, enabled.value) { backs++ }
                        }
                    }
                }
            }
        }
        val back = hasText(destination) and hasClickAction()
        ui.onAllNodes(back).assertCountEquals(1)
        ui.onNode(back).performClick()
        ui.runOnIdle { assertEquals(1, backs); enabled.value = false }
        ui.onNode(back).assertIsNotEnabled()
        ui.onNode(back).performSemanticsAction(SemanticsActions.OnClick)
        ui.runOnIdle { assertEquals(1, backs) }
    }
}
