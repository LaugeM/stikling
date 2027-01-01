package app.stikling.core.photos

import kotlinx.serialization.Serializable

/** Camera and gallery use a new inbox draft on every retake. A failed or cancelled replacement
 * never consumes the accepted photo. The entry form owns the note and measurements. No subject history is written by these steps. */
@Serializable
data class ProfileAngleDraft(
    val subject: String,
    val kept: String? = null,
    val next: String? = null,
    val camera: Boolean = false,
    val picking: Boolean = false,
    /** Only an id for showing why the replacement didn't arrive, never used to authorise Save. */
    val failed: String? = null,
) {
    val open: Boolean get() = kept != null || next != null || failed != null

    fun aim(token: String) = copy(next = token, camera = true, picking = false)

    fun usePicker() = copy(camera = false, picking = true)

    fun captured() = copy(camera = false, picking = false)

    /** The on-disk photo has reached the inbox, including after process death. */
    fun accept(token: String) = if (token == next) copy(kept = token, next = null, camera = false, picking = false, failed = null) else this

    /** A returned picker/shutter always notes its work before captured(). Once the inbox
     * has recovered and no file, worker or deferred read remains for this token, the
     * replacement failed. The accepted version is usable even with no in-memory receipt. */
    fun afterInbox(token: String, recovered: Boolean, busy: Boolean, later: Boolean, hasPhoto: Boolean): ProfileAngleDraft {
        if (token != next || !recovered || busy || later) return this
        if (hasPhoto) return accept(token)
        return if (!camera && !picking) copy(next = null, failed = token) else this
    }

    /** Abandon only this candidate *before* forgetting it. A late capture is then
     * rejected by the same inbox that owns its JPEG, across rotation or a process stop. */
    fun cancelCamera(abandon: (String) -> Unit): ProfileAngleDraft {
        next?.takeUnless { it == kept }?.let(abandon)
        return copy(next = null, camera = false, picking = false)
    }

    fun maySave(canLogHere: Boolean, loaded: Boolean, busy: Boolean, ownPhotos: Int) =
        canLogHere && loaded && !busy && next == null && kept != null && ownPhotos > 0
}

fun canOfferProfileAngle(canLogHere: Boolean, hasCamera: Boolean, hasEarlier: Boolean) =
    canLogHere && hasCamera && hasEarlier
