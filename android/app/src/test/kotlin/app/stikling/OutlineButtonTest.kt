package app.stikling

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** An outlined button has to look like one that can be pressed: an edge of at least 3 to 1 against what is around it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OutlineButtonTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun contrast(a: Color, b: Color): Float {
        val (light, dark) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (light + 0.05f) / (dark + 0.05f)
    }

    private fun check() {
        var behind = Color.Unspecified
        var green = Color.Unspecified
        var error = Color.Unspecified
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    behind = MaterialTheme.colorScheme.background
                    green = MaterialTheme.colorScheme.primary
                    error = MaterialTheme.colorScheme.error
                    Surface(Modifier.fillMaxSize(), color = behind) {
                        Column(Modifier.padding(80.dp)) {
                            OutlineButton("Ready", {}, Modifier.width(200.dp))
                            OutlineButton("Off", {}, Modifier.width(200.dp), enabled = false)
                            OutlineButton({}, Modifier.width(200.dp), color = error) { Text("Delete") }
                        }
                    }
                }
            }
        }
        ui.waitForIdle()
        val window = ui.runOnUiThread {
            val view = ui.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        fun edge(text: String): Color {
            val bounds = ui.onNodeWithText(text).fetchSemanticsNode().boundsInWindow
            return Color(window.getPixel(bounds.left.toInt(), bounds.center.y.toInt()))
        }

        assertEquals(green, edge("Ready"))
        assertEquals(error, edge("Delete"))
        assertTrue("The edge is ${contrast(edge("Ready"), behind)} to 1", contrast(edge("Ready"), behind) >= 3f)
        assertTrue("One that is off can still be told apart", contrast(edge("Off"), behind) < 3f)
    }

    @Test
    fun theEdgeCanBeSeenInLight() = check()

    @Test
    @Config(qualifiers = "en-rGB-w412dp-h907dp-night")
    fun theEdgeCanBeSeenInDark() = check()
}
