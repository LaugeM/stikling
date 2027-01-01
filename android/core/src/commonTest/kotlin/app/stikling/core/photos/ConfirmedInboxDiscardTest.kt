package app.stikling.core.photos

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConfirmedInboxDiscardTest {
    @Test fun anIncomingPhotoIsNotCoveredByAnEarlierQuestion() {
        val requested = setOf("leaf")
        assertTrue(confirmedInboxDiscard(requested, setOf("leaf", "new-camera-original")).isEmpty())
    }

    @Test fun theSameNumberOfDifferentPhotosNeedsAnotherQuestion() {
        assertTrue(confirmedInboxDiscard(setOf("old"), setOf("new")).isEmpty())
        assertTrue(confirmedInboxDiscard(setOf("a", "b"), setOf("b")).isEmpty())
    }

    @Test fun aReorderedSelectionStillDiscardsOnlyWhatWasAskedFor() {
        assertEquals(setOf("a", "b"), confirmedInboxDiscard(linkedSetOf("b", "a"), linkedSetOf("a", "b")))
        assertTrue(confirmedInboxDiscard(emptySet(), setOf("a")).isEmpty())
    }
}
