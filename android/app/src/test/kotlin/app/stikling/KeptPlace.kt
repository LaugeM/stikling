package app.stikling

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.printToString

/** The main looper is paused under Robolectric, and only a semantics query idles it. */
internal fun ComposeTestRule.settle() {
    onAllNodes(isRoot()).fetchSemanticsNodes()
    waitForIdle()
}

/** A deferred or callback does not pump a paused Robolectric looper. Drive the real UI while waiting for it. */
internal fun ComposeTestRule.awaitUiSignal(description: String, timeoutMillis: Long, done: () -> Boolean) {
    waitUntil(description, timeoutMillis) {
        onAllNodes(isRoot()).fetchSemanticsNodes()
        done()
    }
}

/** Wait for the loaded lazy grid/list to own this real item, then materialise it even below the fold. */
internal fun ComposeTestRule.reachItem(key: String, timeoutMillis: Long) {
    val index = SemanticsProperties.IndexForKey
    val contains = SemanticsMatcher("Contains the item $key") { index in it.config && it.config[index](key) >= 0 }
    waitUntil("A list has the item $key", timeoutMillis) { onAllNodes(contains).fetchSemanticsNodes().isNotEmpty() }
    onNode(contains).performScrollToKey(key)
}

internal fun ComposeTestRule.awaitNode(what: SemanticsMatcher) = try {
    waitUntil(15_000) { onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }
} catch (timeout: ComposeTimeoutException) {
    val shown = try {
        onAllNodes(isRoot(), useUnmergedTree = false).printToString(maxDepth = Int.MAX_VALUE)
    } catch (_: AssertionError) {
        "(no tree)"
    } catch (_: IllegalArgumentException) {
        "(no tree)"
    } catch (_: IllegalStateException) {
        "(no tree)"
    }
    throw AssertionError("Missing ${what.description} on screen:\n" + shown, timeout)
}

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
