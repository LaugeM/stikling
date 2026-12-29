package app.stikling.account

import androidx.activity.compose.setContent
import app.stikling.problems.Page
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.core.sync.CollectionRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The member list and the role picker, as the web's People page shows them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w393dp-h852dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MemberRowsTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val changes = mutableListOf<Triple<String, CollectionRole, Boolean>>()
    private val removals = mutableListOf<String>()
    private val handOvers = mutableListOf<String>()

    // Sam owns the collection; Bo only logs care.
    private val sam = PersonRow(id = "sam", name = "Sam", role = CollectionRole.Editor, manages = true, owner = true)
    private val bo = PersonRow(id = "bo", name = "Bo", role = CollectionRole.Helper, manages = false, owner = false)

    private fun show(content: @Composable () -> Unit) {
        app.activityRule.scenario.onActivity { it.setContent { StiklingTheme { Page { content() } } } }
    }

    private fun showMembers(me: PersonRow, members: List<PersonRow>, busy: Boolean = false) = show {
        MemberRows(
            me, members, busy,
            onChange = { target, role, manages -> changes.add(Triple(target.id, role, manages)) },
            onRemove = { removals.add(it.id) },
            onHandOver = { handOvers.add(it.id) },
        )
    }

    private fun SemanticsNodeInteraction.layout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        check(fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results))
        return results.single()
    }

    @Test
    fun everyRoleIsNamedAsOnTheWeb() {
        // A viewer can change nobody, so every row shows its role as words, with no controls.
        val me = PersonRow(id = "me", name = "Mie", role = CollectionRole.Viewer, manages = false, owner = false)
        showMembers(
            me,
            listOf(
                me,
                PersonRow(id = "h", name = "Hanne", role = CollectionRole.Helper, manages = false, owner = false),
                PersonRow(id = "e", name = "Egon", role = CollectionRole.Editor, manages = false, owner = false),
                PersonRow(id = "m", name = "Mads", role = CollectionRole.Editor, manages = true, owner = false),
                PersonRow(id = "o", name = "Oda", role = CollectionRole.Editor, manages = true, owner = true),
            ),
        )

        app.onNodeWithText("Members").assertExists()
        app.onNodeWithText("(you)").assertExists()
        app.onNodeWithText("Can view").assertExists()
        app.onNodeWithText("Can log care").assertExists()
        app.onNodeWithText("Can edit").assertExists()
        app.onNodeWithText("Can edit and add people").assertExists()
        app.onNodeWithText("Owner, can edit and add people").assertExists()
        app.onNodeWithText("Remove").assertDoesNotExist()
        app.onAllNodes(hasContentDescription("Role for", substring = true)).assertCountEquals(0)
    }

    @Test
    fun theOwnerIsOfferedEveryRole() {
        show {
            RolePicker(role = CollectionRole.Helper, manages = false, owner = true, enabled = true, onPick = { _, _ -> })
        }

        app.onNodeWithText("Can log care").performClick()
        app.onNode(hasText("Can view") and hasAnyAncestor(isPopup())).assertExists()
        app.onNode(hasText("Can log care") and hasAnyAncestor(isPopup())).assertIsSelected()
        app.onNode(hasText("Can edit") and hasAnyAncestor(isPopup())).assertExists()
        app.onNode(hasText("Can edit and add people") and hasAnyAncestor(isPopup())).assertExists()
    }

    @Test
    fun onlyTheOwnerIsOfferedTheRightToAddPeople() {
        show {
            RolePicker(role = CollectionRole.Editor, manages = false, owner = false, enabled = true, onPick = { _, _ -> })
        }

        app.onNodeWithText("Can edit").performClick()
        app.onNode(hasText("Can view") and hasAnyAncestor(isPopup())).assertExists()
        app.onNode(hasText("Can log care") and hasAnyAncestor(isPopup())).assertExists()
        app.onNode(hasText("Can edit") and hasAnyAncestor(isPopup())).assertIsSelected()
        app.onNode(hasText("Can edit and add people") and hasAnyAncestor(isPopup())).assertDoesNotExist()
    }

    @Test
    fun addingPeopleOnlyGoesWithEditing() {
        show {
            RolePicker(role = CollectionRole.Viewer, manages = true, owner = true, enabled = true, onPick = { _, _ -> })
        }

        // The setting means nothing except on an editor, so the button says what the person can actually do.
        app.onNodeWithText("Can view").assertExists()
        app.onNodeWithText("Can edit and add people").assertDoesNotExist()
    }

    @Test
    fun pickingARoleChangesItAtOnce() {
        showMembers(sam, listOf(sam, bo))

        app.onNodeWithContentDescription("Role for Bo").performClick()
        app.onNode(hasText("Can edit") and hasAnyAncestor(isPopup())).performClick()

        assertEquals(listOf(Triple("bo", CollectionRole.Editor, false)), changes)
    }

    @Test
    fun givingTheRightToAddPeopleAsksFirst() {
        showMembers(sam, listOf(sam, bo))

        app.onNodeWithContentDescription("Role for Bo").performClick()
        app.onNode(hasText("Can edit and add people") and hasAnyAncestor(isPopup())).performClick()

        val question = "Let Bo edit and add people? They can invite others and change who can do what."
        app.onNodeWithText(question).assertExists()
        assertTrue(changes.isEmpty())

        app.onNodeWithText("Cancel").performClick()
        app.onNodeWithText(question).assertDoesNotExist()
        assertTrue(changes.isEmpty())

        app.onNodeWithContentDescription("Role for Bo").performClick()
        app.onNode(hasText("Can edit and add people") and hasAnyAncestor(isPopup())).performClick()
        app.onNodeWithText("Yes, let them").performClick()

        assertEquals(listOf(Triple("bo", CollectionRole.Editor, true)), changes)
    }

    @Test
    fun removingAsksFirstAndSaysWhatGoes() {
        showMembers(sam, listOf(sam, bo))

        app.onNodeWithText("Remove").performClick()
        val question = "Remove Bo? They will lose access. Their entries stay in the collection. Open invitations they made will stop working."
        app.onNodeWithText(question).assertExists()
        assertTrue(removals.isEmpty())

        app.onNodeWithText("Cancel").performClick()
        app.onNodeWithText(question).assertDoesNotExist()
        assertTrue(removals.isEmpty())

        app.onNodeWithText("Remove").performClick()
        app.onAllNodesWithText("Remove").onLast().performClick()

        assertEquals(listOf("bo"), removals)
    }

    @Test
    fun onlyTheOwnerIsOfferedTheHandOver() {
        showMembers(bo, listOf(sam, bo))
        app.onNodeWithText("Hand over the collection").assertDoesNotExist()

        showMembers(sam, listOf(sam, bo))
        app.onNodeWithText("Hand over the collection").assertExists()
    }

    @Test
    fun handingOverAsksWhoAndSaysWhatChanges() {
        showMembers(sam, listOf(sam, bo))

        app.onNodeWithText("Hand over the collection").performClick()
        app.onNodeWithText("Who takes over?").assertExists()
        app.onNodeWithText("Hand over").assertIsNotEnabled()

        // The one radio row in the question; the list behind it says "Bo" too.
        app.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton) and hasClickAction(),
        ).performClick()
        app.onNodeWithText("Bo becomes the owner. You stay as an editor who adds people.").assertExists()
        app.onNodeWithText("Hand over").performClick()

        assertEquals(listOf("bo"), handOvers)
    }

    @Test
    fun busyDisablesEveryControl() {
        showMembers(sam, listOf(sam, bo), busy = true)

        app.onNodeWithContentDescription("Role for Bo").assertIsNotEnabled()
        app.onNodeWithText("Remove").assertIsNotEnabled()
        app.onNodeWithText("Hand over the collection").assertIsNotEnabled()
    }

    @Test
    fun aMemberWithoutANameGetsTheFallback() {
        val nameless = PersonRow(id = "n", name = null, role = CollectionRole.Viewer, manages = false, owner = false)
        showMembers(sam, listOf(sam, nameless))

        app.onNodeWithText("No name yet").assertExists()
        app.onNodeWithContentDescription("Role for No name yet").assertExists()
    }

    @Test
    @Config(qualifiers = "da-rDK-w393dp-h852dp")
    fun danishSaysTheSameThings() {
        showMembers(sam, listOf(sam, bo))

        app.onNodeWithText("Medlemmer").assertExists()
        app.onNodeWithText("(dig)").assertExists()
        app.onNodeWithText("Kan logge pleje").assertExists()
        app.onNodeWithText("Giv samlingen videre").assertExists()
    }

    @Test
    @Config(fontScale = 2f)
    fun largeTextKeepsControlsBigAndNothingCutOff() {
        val longName = PersonRow(
            id = "l", name = "Bo Margrethe Hansen",
            role = CollectionRole.Helper, manages = false, owner = false,
        )
        showMembers(sam, listOf(sam, longName))

        app.onNodeWithText("Remove").performScrollTo().assertHeightIsAtLeast(48.dp)
        app.onNodeWithContentDescription("Role for Bo Margrethe Hansen").performScrollTo().assertHeightIsAtLeast(48.dp)
        val layout = app.onNodeWithText("Bo Margrethe Hansen", useUnmergedTree = true).layout()
        assertFalse(layout.didOverflowHeight)
        for (line in 0 until layout.lineCount) {
            assertFalse(layout.isLineEllipsized(line))
            assertTrue(layout.getLineRight(line) - layout.getLineLeft(line) <= layout.size.width + 1)
        }
    }
}
