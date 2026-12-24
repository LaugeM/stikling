package app.stikling

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performScrollToNode

/** The main looper is paused under Robolectric, and only a semantics query idles it. */
internal fun ComposeTestRule.settle() {
    onAllNodes(isRoot()).fetchSemanticsNodes()
    waitForIdle()
}

internal fun ComposeTestRule.awaitNode(what: SemanticsMatcher) =
    waitUntil(15_000) { onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }

/**
 * Scrolls to whichever of the two isn't on screen, so it doesn't matter which way the list is sorted, and returns it
 * for the test to look for again.
 */
internal fun ComposeTestRule.scrollFar(first: SemanticsMatcher, last: SemanticsMatcher = first): SemanticsMatcher {
    val far = listOf(first, last).first { runCatching { onNode(it).assertIsDisplayed() }.isFailure }
    onNode(hasScrollToNodeAction()).performScrollToNode(far)
    onNode(far).assertIsDisplayed()
    return far
}

/** For after a restart: the same row is on screen again. */
internal fun ComposeTestRule.assertKept(far: SemanticsMatcher) {
    awaitNode(far)
    settle()
    onNode(far).assertIsDisplayed()
}
