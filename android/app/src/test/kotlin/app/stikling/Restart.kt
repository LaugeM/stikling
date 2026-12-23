package app.stikling

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.ext.junit.rules.ActivityScenarioRule
import app.stikling.plants.OpenPages

/** The app as it is after Android ended it: only what was saved with the screen is left, and no view models. */
internal class Restart(private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>) {
    private var running by mutableStateOf(true)
    private var registry by mutableStateOf(SaveableStateRegistry(null) { true })
    private var owner by mutableStateOf(owner())

    private fun owner() = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }

    fun show(app: StiklingApplication, first: List<String>) = ui.activityRule.scenario.onActivity {
        it.setContent {
            if (running) {
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry, LocalViewModelStoreOwner provides owner) {
                    StiklingTheme {
                        var pages by rememberSaveable { mutableStateOf(first) }
                        OpenPages(app, CollectionView(), pages, R.string.plants_back) { next -> pages = next }
                    }
                }
            }
        }
    }

    private var kept: Map<String, List<Any?>> = emptyMap()

    fun now() {
        stop()
        start()
    }

    fun stop() {
        kept = ui.runOnIdle { registry.performSave() }
        ui.runOnIdle { running = false }
        ui.runOnIdle { owner.viewModelStore.clear() }
    }

    fun start() {
        ui.runOnIdle {
            registry = SaveableStateRegistry(kept) { true }
            owner = owner()
            running = true
        }
    }
}
