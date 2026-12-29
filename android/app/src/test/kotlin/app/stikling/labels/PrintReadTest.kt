package app.stikling.labels

import org.junit.Assert.*
import org.junit.Test

class PrintReadTest {
    @Test fun hidingAnOptionBeforeReloadDoesNotReleaseTheOldSitterSheet() {
        val printed = PrintRead(22, 7)
        assertTrue(printed.canHandOff(PrintRead(22, 7), sameCollection = true, stillChosen = true))
        // Same collection, but the owner has just saved a private choice. That new sheet is not loaded.
        assertFalse(printed.canHandOff(PrintRead(22, 8), sameCollection = true, stillChosen = true))
    }

    @Test fun finishingPicturesAfterThePreviewChangesDoesNotShareTheOldSet() {
        val printed = PrintRead(22, 7)
        assertFalse(printed.canHandOff(PrintRead(22, 7), sameCollection = true, stillChosen = false))
        assertFalse(printed.canHandOff(PrintRead(23, 7), sameCollection = true, stillChosen = true))
        assertFalse(printed.canHandOff(printed, sameCollection = false, stillChosen = true))
        assertFalse(null.canHandOff(printed, sameCollection = true, stillChosen = true))
    }
}
