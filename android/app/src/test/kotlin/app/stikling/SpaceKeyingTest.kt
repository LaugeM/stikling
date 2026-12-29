package app.stikling

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.measures.NewMeasureKindSheet
import app.stikling.measures.newMeasureKindViewModelKey
import app.stikling.ownkinds.KindsOfCareScreen
import app.stikling.ownkinds.MeasurementKindsScreen
import app.stikling.ownkinds.OwnKindsViewModel
import app.stikling.ownkinds.kindsOfCareViewModelKey
import app.stikling.ownkinds.measurementKindsViewModelKey
import app.stikling.pots.PotsScreen
import app.stikling.pots.PotsViewModel
import app.stikling.pots.potsViewModelKey
import app.stikling.propagations.PropagationActionsViewModel
import app.stikling.propagations.PropagationRoute
import app.stikling.propagations.propagationActionsViewModelKey
import app.stikling.supplies.SuppliesScreen
import app.stikling.supplies.SuppliesViewModel
import app.stikling.supplies.suppliesViewModelKey
import app.stikling.wishes.WishlistScreen
import app.stikling.wishes.WishlistViewModel
import app.stikling.wishes.wishlistViewModelKey
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Switching collections gives each space its own ViewModel, and the three own-kind UIs do not share one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpaceKeyingTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application get() = app.activity.application as StiklingApplication
    private val first = MainSpaces.collection
    private val second = RecordSpace(RecordOwner.Collection, "second-collection")

    @After
    fun closeStore() {
        application.sync.hidden()
        runBlocking { application.records.close() }
    }

    private fun awaitIdle() {
        shadowOf(Looper.getMainLooper()).idle()
        app.waitForIdle()
    }

    /** Only returns a ViewModel the screen already created under [key]; fails if it was never created. */
    private val existingOnly = object : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            error("Screen did not create ${modelClass.simpleName} under the expected key.")
    }

    private fun <T : ViewModel> existing(key: String, type: Class<T>): T =
        ViewModelProvider(app.activity, existingOnly)[key, type]

    @Test
    fun switchingSpacesCreatesFreshViewModelsPerSpace() {
        var current by mutableStateOf(CollectionView(first, revision = 1))
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    SuppliesScreen(current, onBack = {})
                    PotsScreen(current, onBack = {})
                    KindsOfCareScreen(current, onBack = {})
                    MeasurementKindsScreen(current, onBack = {})
                    NewMeasureKindSheet(current.space, close = {})
                    WishlistScreen(current, onBack = {})
                    PropagationRoute(current, empty = { _, _ -> })
                }
            }
        }
        awaitIdle()

        val suppliesA = existing(suppliesViewModelKey(first), SuppliesViewModel::class.java)
        val potsA = existing(potsViewModelKey(first), PotsViewModel::class.java)
        val careKindsA = existing(kindsOfCareViewModelKey(first), OwnKindsViewModel::class.java)
        val measureKindsA = existing(measurementKindsViewModelKey(first), OwnKindsViewModel::class.java)
        val newMeasureA = existing(newMeasureKindViewModelKey(first), OwnKindsViewModel::class.java)
        val wishlistA = existing(wishlistViewModelKey(first), WishlistViewModel::class.java)
        val propagationA = existing(propagationActionsViewModelKey(first), PropagationActionsViewModel::class.java)

        // The three OwnKindsViewModel screens must not share a ViewModel instance
        assertNotSame(careKindsA, measureKindsA)
        assertNotSame(careKindsA, newMeasureA)
        assertNotSame(measureKindsA, newMeasureA)

        app.runOnIdle {
            current = CollectionView(second, revision = 2)
        }
        awaitIdle()

        val suppliesB = existing(suppliesViewModelKey(second), SuppliesViewModel::class.java)
        val potsB = existing(potsViewModelKey(second), PotsViewModel::class.java)
        val careKindsB = existing(kindsOfCareViewModelKey(second), OwnKindsViewModel::class.java)
        val measureKindsB = existing(measurementKindsViewModelKey(second), OwnKindsViewModel::class.java)
        val newMeasureB = existing(newMeasureKindViewModelKey(second), OwnKindsViewModel::class.java)
        val wishlistB = existing(wishlistViewModelKey(second), WishlistViewModel::class.java)
        val propagationB = existing(propagationActionsViewModelKey(second), PropagationActionsViewModel::class.java)

        assertNotSame(suppliesA, suppliesB)
        assertNotSame(potsA, potsB)
        assertNotSame(careKindsA, careKindsB)
        assertNotSame(measureKindsA, measureKindsB)
        assertNotSame(newMeasureA, newMeasureB)
        assertNotSame(wishlistA, wishlistB)
        assertNotSame(propagationA, propagationB)

        assertNull(suppliesB.problem)
        assertNull(potsB.savedForm)
        assertNull(careKindsB.result)
        assertNull(measureKindsB.result)
        assertNull(newMeasureB.result)
        assertNull(propagationB.sheet)
    }
}
