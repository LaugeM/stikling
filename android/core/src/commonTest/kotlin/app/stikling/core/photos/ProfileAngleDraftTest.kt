package app.stikling.core.photos

import kotlinx.serialization.json.Json
import kotlin.test.*

class ProfileAngleDraftTest {
    @Test fun noCameraNoHistoryOrNoLogAccessNeverOffersIt() {
        for (access in listOf(false, true)) for (camera in listOf(false, true)) for (ref in listOf(false, true)) {
            assertEquals(access && camera && ref, canOfferProfileAngle(access, camera, ref))
        }
    }

    @Test fun unopenedAndCancelledFirstCaptureWriteNothingForEitherSubject() {
        for (subject in listOf("Plant|p|s", "Propagation|p|s")) {
            val empty = ProfileAngleDraft(subject)
            val aim = empty.aim("first")
            assertFalse(aim.maySave(true, true, false, 1))
            assertEquals(empty, aim.cancelCamera {})
            assertFalse(aim.cancelCamera {}.open)
        }
    }

    @Test fun retakeCancellationKeepsAcceptedPhotoThroughRecreation() {
        val accepted = ProfileAngleDraft("Plant|p|s").aim("one").captured().accept("one")
        val paused = accepted.aim("two")
        assertEquals(accepted, Json.decodeFromString<ProfileAngleDraft>(Json.encodeToString(paused)).cancelCamera {})
        assertEquals(paused, paused.accept("other draft"))
        val replacement = paused.accept("two")
        assertEquals("two", replacement.kept)
        assertNull(replacement.next)
    }

    @Test fun cancellingTheNormalPickerResumesThePreviousShotWithoutSavingEitherCandidate() {
        val accepted = ProfileAngleDraft("Propagation|p|s").aim("one").accept("one")
        val picker = accepted.aim("replacement").usePicker()
        assertTrue(Json.decodeFromString<ProfileAngleDraft>(Json.encodeToString(picker)).picking)
        assertFalse(picker.maySave(true, true, false, 1))
        assertEquals(accepted, picker.cancelCamera {})
        assertFalse(ProfileAngleDraft("Plant|p|s").aim("a").usePicker().cancelCamera {}.open)
        val returned = picker.captured()
        assertFalse(returned.maySave(true, true, false, 1))
        assertTrue(returned.afterInbox("replacement", true, false, false, false).maySave(true, true, false, 1))
    }

    @Test fun onlyOwnReadyPhotoCanBeSubmittedAndNotDuringAnotherWrite() {
        val ready = ProfileAngleDraft("Propagation|p|space").aim("one").accept("one")
        assertFalse(ready.maySave(false, true, false, 1))
        assertFalse(ready.maySave(true, false, false, 1))
        assertFalse(ready.maySave(true, true, true, 1))
        assertFalse(ready.maySave(true, true, false, 0))
        assertTrue(ready.maySave(true, true, false, 1))
    }
}
