package app.stikling.comingback

import app.stikling.core.care.TimelineKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BringItBackTest {
    @Test
    fun aNoteWithoutTextOnlyKeepsItsDayWhenItIsNotCorrectedOrAHelperCorrectsIt() {
        assertTrue(staysNote(TimelineKind.Note, "Repot.", corrected = true, isEditor = true))
        assertTrue(staysNote(TimelineKind.Note, "", corrected = false, isEditor = true))
        assertTrue(staysNote(TimelineKind.Note, " ", corrected = true, isEditor = false))
        assertFalse(staysNote(TimelineKind.Note, " ", corrected = true, isEditor = true))
        assertFalse(staysNote(TimelineKind.Photo, "Repot.", corrected = true, isEditor = true))
    }
}
