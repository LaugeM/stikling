package app.stikling.photos

import androidx.compose.runtime.saveable.SaverScope
import app.stikling.core.photos.confirmedInboxDiscard
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InboxDiscardRestoreTest {
    @Test fun afterProcessDeathTheQuestionRemembersWhichPhotosNotJustTheirCount() = with(PhotoChoices.Saver) {
        val asked = PhotoChoices(discardAsked = setOf("leaf", "stem"), note = "keep my note")
        val saved = requireNotNull(SaverScope { true }.save(asked))
        val restored = requireNotNull(restore(saved))
        assertEquals("keep my note", restored.note)
        assertEquals(setOf("stem", "leaf"), confirmedInboxDiscard(restored.discardAsked, setOf("stem", "leaf")))
        assertTrue(confirmedInboxDiscard(restored.discardAsked, setOf("stem", "new")).isEmpty())
        restored.saved()
        assertTrue(restored.discardAsked.isEmpty())
    }

    @Test fun aPreviousVersionWithOnlyABooleanCannotApproveDeletion() = with(PhotoChoices.Saver) {
        val saved = requireNotNull(SaverScope { true }.save(PhotoChoices(note = "keep my note"))) as List<*>
        val legacy = saved.toMutableList().apply { set(5, true) }
        val restored = requireNotNull(restore(legacy))
        assertTrue(restored.discardAsked.isEmpty())
        assertEquals("keep my note", restored.note)
    }
}
