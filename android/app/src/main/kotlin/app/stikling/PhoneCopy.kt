package app.stikling

import app.stikling.account.Login
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.SignInStore
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Me
import app.stikling.core.sync.Membership

/** The UI hands back the exact sign-in, person and destination it displayed, not a global yes/no. */
internal data class PhoneCopy(
    val login: Login, val person: String, val destination: Membership, val keptApart: Boolean = false,
    val hasFormer: Boolean = false, val hasAnonymous: Boolean = true,
)

/** Use presence, not plant count. Unknown kinds, tombstones, damaged rows and attachment queues count.
 * Signed-out settings alone are unclaimed, as in prepareSync; they do not bring up a question.
 */
internal suspend fun SignInStore.hasPhoneCopy(space: RecordSpace, files: MediaStore): Boolean =
    space in recordSpaces() || onlyHere(space).records.isNotEmpty() || holdsMovedMedia(space) ||
        files.photoUploads(space, null, 1).isNotEmpty() || files.fileUploads(space, null, 1).isNotEmpty()

/** Cache the verified directory even if the answer is left open. It is local metadata, never a record push. */
internal suspend fun SignInStore.rememberCopyDestination(me: Me) {
    val old = directory(me.personId)?.collections.orEmpty()
    val present = me.collections.map { it.id }.toSet()
    val gone = old.filter { it.id !in present }.map {
        it.copy(gone = true, role = CollectionRole.Viewer, managesPeople = false, isOwner = false)
    }
    saveDirectory(CollectionDirectory(me.personId, me.collections + gone, me.name))
}
