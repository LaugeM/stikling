package app.stikling

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.account.Login
import app.stikling.core.sync.CollectionRole
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordsPageTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun records() = ActiveRecords(Login("person-1"), "person-1", "collection-1", CollectionRole.Editor)

    @Test
    fun aPageKeepsWhatWasTypedAfterAStop() {
        var active by mutableStateOf(records())
        var registry by mutableStateOf(SaveableStateRegistry(null) { true })
        var shown by mutableStateOf(true)
        lateinit var typed: MutableState<String>
        ui.activityRule.scenario.onActivity {
            it.setContent {
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                    if (shown) RecordsPage(active) { typed = rememberSaveable { mutableStateOf("") } }
                }
            }
        }
        ui.runOnIdle { typed.value = "half typed" }

        val saved = ui.runOnIdle { registry.performSave() }
        ui.runOnIdle { shown = false }
        ui.runOnIdle {
            // A new process reads the sign-in again, so the same account has another Login
            active = records()
            registry = SaveableStateRegistry(saved) { true }
            shown = true
        }

        ui.runOnIdle { assertEquals("half typed", typed.value) }
    }
}
