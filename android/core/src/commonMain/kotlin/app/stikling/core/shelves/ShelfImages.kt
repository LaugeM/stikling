package app.stikling.core.shelves

import app.stikling.core.sync.PhotoSize

/** A list tile reads locally. Opening the detail can fetch the full picture. */
suspend fun <T : Any> showShelfImage(size: PhotoSize, read: suspend (PhotoSize) -> T?,
    fetchFull: suspend () -> Boolean, show: (T?) -> Unit) {
    if (size == PhotoSize.Thumbnail) {
        show(read(size) ?: read(PhotoSize.Full))
        return
    }
    read(PhotoSize.Full)?.let { show(it); return }
    // Leave the thumbnail visible while loading or whenever the phone is offline.
    show(read(PhotoSize.Thumbnail))
    if (fetchFull()) read(PhotoSize.Full)?.let(show)
}
