package app.stikling.sharing

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The public page settings form, in the real theme, with the pages the server would send. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageFormTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private var saved: PublicPage? = null
    private var savedName: String? = null
    private var nameCalled = false

    private fun wholePage(
        name: String? = null,
        title: String? = null,
        line: String? = null,
        layout: String = PageLayouts.Shelves,
        order: String = PageOrders.Newest,
        showPropagations: Boolean = true,
        showSwap: Boolean = false,
        showWishlist: Boolean = false,
        showStories: Boolean = true,
        searchable: Boolean = false,
        swapRequests: Boolean = false,
        swapContact: String? = null,
    ) = PublicPage(
        id = "page-1",
        url = "https://share.stikling.app/abc123",
        namedUrl = name?.let { "https://share.stikling.app/@$it" },
        name = name,
        title = title,
        line = line,
        layout = layout,
        order = order,
        showPropagations = showPropagations,
        showSwap = showSwap,
        showWishlist = showWishlist,
        showStories = showStories,
        searchable = searchable,
        language = "en",
        createdAt = "2025-01-01T00:00:00Z",
        swapRequests = swapRequests,
        swapContact = swapContact,
        filter = null,
    )

    private fun filteredPage(kind: String, value: String? = null) = wholePage().copy(
        id = "page-2",
        filter = PageFilter(kind, value),
    )

    private fun show(page: PublicPage) {
        saved = null
        savedName = null
        nameCalled = false
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PageForm(page, { saved = it }, { savedName = it; nameCalled = true })
                    }
                }
            }
        }
        app.waitForIdle()
    }

    /** The page as the server has it, which changes under the form. */
    private fun showChanging(first: PublicPage): (PublicPage) -> Unit {
        var page by mutableStateOf(first)
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PageForm(page, { saved = it }, { savedName = it; nameCalled = true })
                    }
                }
            }
        }
        app.waitForIdle()
        return { next -> app.runOnIdle { page = next }; app.waitForIdle() }
    }

    private fun tap(text: String) = app.onNodeWithText(text).performScrollTo().performClick()

    private fun box(label: String) = app.onNode(hasSetTextAction() and hasText(label))

    @Test
    fun aWholePageShowsEverySection() {
        show(wholePage(name = "hoyas"))
        for (text in listOf(
            "Name", "@hoyas", "Title", "Line", "Look", "Layout", "Order",
            "On the page", "Cuttings", "Plant stories", "Up for swap", "Wishlist",
            "Open to swap requests", "Search engines", "Let search engines list it",
        )) {
            app.onNodeWithText(text).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun aFilteredPageHasNoNameAndNoSwapRequests() {
        show(filteredPage(FilterKinds.Genus, "Hoya"))
        app.onNodeWithText("Name").assertDoesNotExist()
        app.onNodeWithText("Open to swap requests").assertDoesNotExist()
        app.onNodeWithText("Up for swap").assertDoesNotExist()
        app.onNodeWithText("Wishlist").assertDoesNotExist()
        app.onNodeWithText("Title").performScrollTo().assertIsDisplayed()
        app.onNodeWithText("On the page").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aTagPageHasNoCuttingsSwitch() {
        show(filteredPage(FilterKinds.Tag, "Variegated"))
        app.onNodeWithText("Cuttings").assertDoesNotExist()
        app.onNodeWithText("Plant stories").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aGenusPageShowsCuttingsWithItsOwnHint() {
        show(filteredPage(FilterKinds.Genus, "Hoya"))
        app.onNodeWithText("Cuttings of this genus that are still going.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aSwapPageShowsCuttingsWithItsOwnHint() {
        show(filteredPage(FilterKinds.Swap))
        app.onNodeWithText("Cuttings you have some of to spare.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aSwitchSavesThePageWithTheNewValue() {
        show(wholePage(showStories = true))
        tap("Plant stories")
        tap("Save page settings")
        assertEquals(false, saved?.showStories)
        assertEquals("page-1", saved?.id)
    }

    @Test
    fun pickingALayoutSavesThePage() {
        show(wholePage(layout = PageLayouts.Shelves))
        tap("Photo wall")
        tap("Save page settings")
        assertEquals(PageLayouts.PhotoWall, saved?.layout)
    }

    @Test
    fun pickingAnOrderSavesThePage() {
        show(wholePage(order = PageOrders.Newest))
        tap("A to Z")
        tap("Save page settings")
        assertEquals(PageOrders.Name, saved?.order)
    }

    @Test
    fun theTitleIsSavedOnRequest() {
        show(wholePage(title = "My plants"))
        box("Title").performScrollTo().performTextReplacement("My Hoya collection")
        tap("Save page settings")
        assertEquals("My Hoya collection", saved?.title)
    }

    @Test
    fun anUnchangedTitleIsNotSavedAgain() {
        show(wholePage(title = "My plants"))
        box("Title").performScrollTo().performClick()
        tap("Save page settings")
        assertNull(saved)
    }

    @Test
    fun pickingANameAsksForOneAndSavesIt() {
        show(wholePage(name = null))
        tap("Pick a name")
        box("Name").performScrollTo().performTextReplacement("my-hoyas")
        tap("Save")
        assertEquals("my-hoyas", savedName)
        assertEquals(true, nameCalled)
    }

    @Test
    fun savingTheNameKeepsUnsavedSettings() {
        val change = showChanging(wholePage())
        box("Title").performScrollTo().performTextReplacement("My Hoya collection")
        tap("Plant stories")
        tap("Pick a name")
        box("Name").performScrollTo().performTextReplacement("my-hoyas")
        tap("Save")
        change(wholePage(name = "my-hoyas"))
        app.onNodeWithText("@my-hoyas").performScrollTo().assertIsDisplayed()
        app.onNodeWithText("Change name").performScrollTo().assertIsDisplayed()
        tap("Save page settings")
        assertEquals("My Hoya collection", saved?.title)
        assertEquals(false, saved?.showStories)
        assertEquals("my-hoyas", saved?.name)
        // Removing it is a change to the name too.
        change(wholePage())
        box("Title").performScrollTo().assertTextContains("My Hoya collection")
    }

    @Test
    fun savingTheSettingsKeepsATypedName() {
        val change = showChanging(wholePage())
        tap("Pick a name")
        box("Name").performScrollTo().performTextReplacement("my-hoyas")
        box("Title").performScrollTo().performTextReplacement("My Hoya collection ")
        tap("Save page settings")
        change(checkNotNull(saved))
        box("Name").performScrollTo().assertTextContains("my-hoyas")
        app.onNodeWithText("Save page settings").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun whatAnotherDeviceChangedIsFollowedUnlessItWasChangedHere() {
        val before = wholePage(title = "Old", searchable = true)
        val now = before.copy(line = "From the other phone", searchable = false, title = "Theirs")
        val draft = before.copy(title = "Mine", showWishlist = true)
        assertEquals(now.copy(title = "Mine", showWishlist = true), now.keepingEdits(before, draft))
    }

    @Test
    fun theKeptFormFollowsThePageAndNotItsSettings() {
        val space = ActiveRecords().space
        val page = wholePage()
        assertEquals(sharingDraftKey(space, null, page, null),
            sharingDraftKey(space, null, page.copy(name = "hoyas", title = "New"), null))
        assertNotEquals(sharingDraftKey(space, null, page, null), sharingDraftKey(space, null, page.copy(id = "page-2"), null))
    }

    @Test
    fun aNameThatIsTooShortSaysSoAndIsNotSaved() {
        show(wholePage(name = null))
        tap("Pick a name")
        box("Name").performScrollTo().performTextReplacement("ab")
        app.onNodeWithText("Use at least 3 characters.").performScrollTo().assertIsDisplayed()
        // The save button is disabled, so tapping it does nothing
        tap("Save")
        assertEquals(false, nameCalled)
    }

    @Test
    fun aNameWithBadCharactersSaysSo() {
        show(wholePage(name = null))
        tap("Pick a name")
        box("Name").performScrollTo().performTextReplacement("my hoyas")
        app.onNodeWithText("Use only the letters a to z, digits and hyphens.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aReservedNameSaysSo() {
        show(wholePage(name = null))
        tap("Pick a name")
        box("Name").performScrollTo().performTextReplacement("admin")
        app.onNodeWithText("That name is reserved. Try another.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun removingANameAsksFirst() {
        show(wholePage(name = "hoyas"))
        tap("Remove name")
        app.onNodeWithText("Remove the name @hoyas?", substring = true).performScrollTo().assertIsDisplayed()
        tap("Remove name")
        assertNull(savedName)
        assertEquals(true, nameCalled)
    }

    @Test
    fun cancellingTheRemovalKeepsTheName() {
        show(wholePage(name = "hoyas"))
        tap("Remove name")
        app.onNodeWithText("Remove the name @hoyas?", substring = true).performScrollTo().assertIsDisplayed()
        tap("Cancel")
        assertEquals(false, nameCalled)
        app.onNodeWithText("@hoyas").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun changingTheNameStartsFromTheCurrentOne() {
        show(wholePage(name = "hoyas"))
        tap("Change name")
        box("Name").performScrollTo().assertTextContains("hoyas")
    }

    @Test
    fun turningOnSwapRequestsWithoutAContactShowsTheField() {
        show(wholePage(swapRequests = false, swapContact = null))
        tap("Open to swap requests")
        assertNull(saved)
        app.onNodeWithText("How to reach you").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun turningOffSwapRequestsSavesIt() {
        show(wholePage(swapRequests = true, swapContact = "you@example.com"))
        tap("Open to swap requests")
        tap("Save page settings")
        assertEquals(false, saved?.swapRequests)
    }

    @Test
    fun anInvalidContactSaysSo() {
        show(wholePage(swapRequests = true, swapContact = "you@example.com"))
        box("How to reach you").performScrollTo().performTextReplacement("not a contact")
        tap("Save page settings")
        app.onNodeWithText("Use an email address or a link that starts with https://").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aValidContactIsSaved() {
        show(wholePage(swapRequests = true, swapContact = null))
        box("How to reach you").performScrollTo().performTextReplacement("me@example.com")
        tap("Save page settings")
        assertEquals("me@example.com", saved?.swapContact)
    }

    @Test
    fun theSearchSwitchSavesThePage() {
        show(wholePage(searchable = false))
        tap("Let search engines list it")
        tap("Save page settings")
        assertEquals(true, saved?.searchable)
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun thePageIsInDanish() {
        show(wholePage(name = "hoyas"))
        for (text in listOf(
            "Navn", "Titel", "Undertekst", "Udseende", "Layout", "Rækkefølge",
            "På siden", "Stiklinger", "Plantehistorier", "Til bytte", "Ønskeliste",
            "Åben for bytte", "Søgemaskiner", "Lad søgemaskiner vise den",
        )) {
            app.onNodeWithText(text).performScrollTo().assertIsDisplayed()
        }
    }
}
