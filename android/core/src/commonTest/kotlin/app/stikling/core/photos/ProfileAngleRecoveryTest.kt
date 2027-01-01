package app.stikling.core.photos

import kotlinx.serialization.json.Json
import kotlin.test.*

class ProfileAngleRecoveryTest {
    private val first = ProfileAngleDraft("Propagation|pip|space")
    private val kept = first.aim("first").accept("first")
    private fun restart(draft: ProfileAngleDraft) = Json.decodeFromString<ProfileAngleDraft>(Json.encodeToString(draft))

    @Test fun unreadableRetakeWithNoReceiptAfterProcessDeathKeepsAUsableOriginal() {
        val token = "replacement"
        val returned = restart(kept.aim(token).usePicker().captured())
        // Don't mistake startup, a slow copy or a retry scheduled by the inbox for failure.
        assertEquals(returned, returned.afterInbox(token, recovered = false, busy = false, later = false, hasPhoto = false))
        assertEquals(returned, returned.afterInbox(token, recovered = true, busy = true, later = false, hasPhoto = false))
        assertEquals(returned, returned.afterInbox(token, recovered = true, busy = false, later = true, hasPhoto = false))
        // The recovered inbox has only the old file; the previous process's button receipt is gone.
        val restored = restart(returned.afterInbox(token, recovered = true, busy = false, later = false, hasPhoto = false))
        assertNull(restored.next)
        assertEquals(kept.kept, restored.kept)
        assertTrue(restored.maySave(canLogHere = true, loaded = true, busy = false, ownPhotos = 1))
    }

    @Test fun explicitCloseAfterRotationAbandonsOnlyTheInflightToken() {
        for (original in listOf(first, kept)) {
            val camera = restart(original.aim("inflight"))
            val abandoned = mutableListOf<String>()
            val closed = camera.cancelCamera { abandoned += it }
            assertEquals(listOf("inflight"), abandoned)
            assertEquals(original, closed)
            assertEquals(closed, closed.afterInbox("inflight", true, false, false, true))
        }
    }
}
