package app.stikling

import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.VIEW_MODEL_STORE_OWNER_KEY
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.ext.junit.rules.ActivityScenarioRule
import app.stikling.plants.OpenPages

/** The app as it is after Android ended it: only what was saved with the screen is left, and no view models. */
internal class Restart(private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>) {
    private var running by mutableStateOf(true)
    private var registry by mutableStateOf(SaveableStateRegistry(null) { true })
    private var owner by mutableStateOf<ViewModelStoreOwner?>(null)

    /** Makes view models as the activity does, but keeps them here so a restart can drop them. */
    private fun owner(activity: MainActivity) = object : ViewModelStoreOwner, HasDefaultViewModelProviderFactory {
        override val viewModelStore = ViewModelStore()
        override val defaultViewModelProviderFactory = activity.defaultViewModelProviderFactory
        override val defaultViewModelCreationExtras: CreationExtras
            get() = MutableCreationExtras(activity.defaultViewModelCreationExtras).also {
                it[VIEW_MODEL_STORE_OWNER_KEY] = this
            }
    }

    private lateinit var activity: MainActivity

    fun show(app: StiklingApplication, first: List<String>) {
        show {
            var pages by rememberSaveable { mutableStateOf(first) }
            OpenPages(app, CollectionView(), pages, R.string.plants_back) { next -> pages = next }
        }
    }

    /** [prepare] gets the view model owner before anything is drawn from it. */
    fun show(prepare: (ViewModelStoreOwner) -> Unit = {}, content: @Composable () -> Unit) {
        ui.activityRule.scenario.onActivity {
            activity = it
            owner = owner(it).also(prepare)
            it.setContent {
                val models = owner
                if (running && models != null) {
                    CompositionLocalProvider(LocalSaveableStateRegistry provides registry, LocalViewModelStoreOwner provides models) {
                        StiklingTheme { content() }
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
        ui.runOnIdle { owner?.viewModelStore?.clear() }
    }

    /** [prepare] gets the new view model owner before anything is drawn from it. */
    fun start(prepare: (ViewModelStoreOwner) -> Unit = {}) {
        ui.runOnIdle {
            registry = SaveableStateRegistry(kept) { true }
            owner = owner(activity).also(prepare)
            running = true
        }
    }
}
