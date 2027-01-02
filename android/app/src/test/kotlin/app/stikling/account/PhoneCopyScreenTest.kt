package app.stikling.account

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import app.stikling.MainActivity
import app.stikling.PhoneCopy
import app.stikling.R
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "da-w320dp-h600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneCopyScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test fun bothNamedAnswersStayReachableAtDoubleTextSize() {
        val choice = PhoneCopy(Login(null), "person-one", Membership("collection-one", "Drivhus", CollectionRole.Editor))
        val answers = mutableListOf<Boolean>()
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PhoneCopyOptions(choice, false, false, R.string.sync_failed, answers::add)
                    }
                }
            }
        }
        val activity = app.activity
        val apart = activity.getString(R.string.phone_copy_apart, "Drivhus")
        val combine = activity.getString(R.string.phone_copy_combine, "Drivhus")
        app.onNodeWithText(apart).performScrollTo().performClick()
        app.onNodeWithText(combine).performScrollTo().performClick()
        assertEquals(listOf(false, true), answers)
        assertTrue(app.onNodeWithText(combine).getUnclippedBoundsInRoot().bottom <= app.onNodeWithText(apart).getUnclippedBoundsInRoot().top)
    }

    @Test fun mixedCopiesNameBothReturnPathsWithoutHidingWhoWillSeeTheData() {
        val choice = PhoneCopy(Login(null), "one", Membership("collection", "Drivhus", CollectionRole.Editor),
            keptApart = true, hasFormer = true, hasAnonymous = true)
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PhoneCopyOptions(choice, false, false, R.string.sync_failed) {}
                }
            }
        }
        for (resource in listOf(R.string.phone_copy_audience, R.string.phone_copy_kept, R.string.phone_copy_kept_former)) {
            app.onNodeWithText(app.activity.getString(resource), useUnmergedTree = true).assertExists()
        }
        // It was the explanation of a choice that has been made
        app.onNodeWithText(app.activity.getString(R.string.phone_copy_hint), useUnmergedTree = true).assertDoesNotExist()
        val anonymous = app.onNodeWithText(app.activity.getString(R.string.phone_copy_kept), useUnmergedTree = true)
        val former = app.onNodeWithText(app.activity.getString(R.string.phone_copy_kept_former), useUnmergedTree = true)
        assertTrue(anonymous.getUnclippedBoundsInRoot().bottom <= former.getUnclippedBoundsInRoot().top)
    }

    @Test fun encryptedAccountPayloadPreservesOnlyExplicitAnswersAndLegacyPayloadGrantsNothing() {
        val raw = StoredAccount("test-access", 10L, "test-refresh", null, null, personId = "one")
        val ancient = org.json.JSONObject(raw.toJson()).apply { remove("phoneCopy") }.toString()
        assertTrue(StoredAccount.fromJson(ancient).phoneCopies.isEmpty())
        val choices = listOf(PhoneCopyAnswer("one", "a", true, "Named:Home", true), PhoneCopyAnswer("one", "b", false))
        assertEquals(choices, StoredAccount.fromJson(raw.copy(phoneCopies = choices).toJson()).phoneCopies)
    }
}
