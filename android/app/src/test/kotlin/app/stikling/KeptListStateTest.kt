package app.stikling

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeptListStateTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test
    fun aFirstOpeningThatIsScrolledBeforeTheRowsAreReadyDoesNotJump() {
        var ready by mutableStateOf(false)
        app.activityRule.scenario.onActivity {
            it.setContent {
                val list = rememberKeptListState("collection", ready)
                LazyColumn(state = list) {
                    items(30) { n -> Text("Head $n", Modifier.height(80.dp)) }
                    if (ready) items(30) { n -> Text("Row $n", Modifier.height(80.dp)) }
                    else item { Text("Reading", Modifier.height(80.dp)) }
                }
            }
        }
        val far = app.scrollFar(hasText("Head 20"))

        app.runOnIdle { ready = true }

        app.assertKept(far)
    }
}
