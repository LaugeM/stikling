package app.stikling.measures

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.measurements.OwnKindChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeasureFieldsTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    /** Shows the open boxes with one own kind, so there are five. */
    private fun show() = app.activityRule.scenario.onActivity {
        it.setContent {
            StiklingTheme {
                Surface {
                    Box(Modifier.padding(horizontal = 24.dp)) {
                        val own = listOf(OwnKindChoice("own-1", "Pitchers", length = false))
                        MeasureFields(rememberMeasureBoxes(own, emptyList(), MeasureDraft(open = true)) {}, null, enabled = true)
                    }
                }
            }
        }
    }

    private fun box(label: String): Rect =
        app.onNode(hasText(label) and hasSetTextAction()).fetchSemanticsNode().boundsInRoot

    @Test
    fun theBoxesStandTwoAndTwoAndAnOddLastOneHasTheRow() {
        show()
        val height = box("Height (cm)")
        val width = box("Width (cm)")
        assertEquals(height.top, width.top, 1f)
        assertTrue("$height and $width overlap", height.right < width.left)
        assertEquals(height.width, width.width, 1f)
        assertEquals(box("Leaves").top, box("Root length (cm)").top, 1f)

        val last = box("Pitchers")
        assertEquals(height.left, last.left, 1f)
        assertEquals(width.right, last.right, 1f)
    }

    @Test
    @Config(qualifiers = "en-rGB-w360dp-h720dp")
    fun aNarrowPhoneHasRoomForTwoAsWell() {
        show()
        assertEquals(box("Height (cm)").top, box("Width (cm)").top, 1f)
    }

    @Test
    @Config(fontScale = 2.0f)
    fun withLargeTextEachBoxHasTheRow() {
        show()
        val height = box("Height (cm)")
        val width = box("Width (cm)")
        assertTrue("$width is beside $height", width.top >= height.bottom)
        assertEquals(height.left, width.left, 1f)
        assertEquals(height.right, width.right, 1f)
    }
}
