package app.stikling

import app.stikling.account.AccountSession
import app.stikling.account.Login
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.SignInStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.SyncKinds
import kotlinx.datetime.TimeZone

/**
 * Leave the originals usable until every image and file has a copy. Then move the collection's
 * records and their change marks together. If the process stops after that commit, the remaining
 * source marks identify exactly which media to free, even partway through removing a photo.
 */
internal class SignedOutRecords(
    private val store: SignInStore,
    private val media: MediaStore,
    private val session: AccountSession,
    private val login: Login,
    private val zone: TimeZone,
) {
    private val source = MainSpaces.collection

    suspend fun moveTo(target: ActiveRecords) {
        // Settings go to /me/settings whatever the person's role in the collection.
        moveRecords(target.person)
        if (target.role != CollectionRole.Editor) return
        media.withSpaceLock(source) {
            media.withSpaceLock(target.space) {
                for (photo in store.list(source, SyncKinds.PHOTOS)) copyPhoto(target.space, photo.key.id)
                for (file in store.list(source, SyncKinds.FILES)) copyFile(target.space, file.key.id)
                moveRecords(target.space)
                finishRemoval()
            }
        }
    }

    private suspend fun moveRecords(target: RecordSpace) = store.withPullLock {
        session.ifCurrent(login) { store.moveSignedOut(target, zone) }
    }

    // Photo and file ids identify immutable bytes. Fill gaps without replacing a copy already here.
    private suspend fun copyPhoto(target: RecordSpace, id: String) {
        val thumb = if (media.hasPhoto(target, id, PhotoSize.Thumbnail)) null
            else media.photo(source, id, PhotoSize.Thumbnail)
        val full = if (media.hasPhoto(target, id, PhotoSize.Full)) null
            else media.photo(source, id, PhotoSize.Full)
        session.ifCurrent(login) {
            if (full != null) {
                media.putPhoto(target, id, full, thumb)
            } else {
                if (thumb != null) media.putFetchedPhoto(target, id, PhotoSize.Thumbnail, thumb)
                media.queuePhotoUpload(target, id)
            }
        }
    }

    private suspend fun copyFile(target: RecordSpace, id: String) {
        val bytes = if (media.hasFile(target, id)) null else media.file(source, id)
        session.ifCurrent(login) {
            if (bytes != null) media.putFile(target, id, bytes) else media.queueFileUpload(target, id)
        }
    }

    private suspend fun finishRemoval() {
        val kinds = setOf(SyncKinds.PHOTOS, SyncKinds.FILES)
        while (true) {
            val moved = store.pending(source, kinds, 100, null)
            if (moved.isEmpty()) return
            for (entry in moved) {
                check(!entry.unreadable && entry.record == null)
                session.ifCurrent(login) {
                    if (entry.key.kind == SyncKinds.PHOTOS) media.removePhoto(source, entry.key.id)
                    else media.removeFile(source, entry.key.id)
                }
            }
            session.ifCurrent(login) { store.markSent(moved) }
        }
    }
}
