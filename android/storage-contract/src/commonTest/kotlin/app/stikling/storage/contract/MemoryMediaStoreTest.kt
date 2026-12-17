package app.stikling.storage.contract

import app.stikling.core.media.MediaStore
import kotlin.time.Instant

class MemoryMediaStoreTest : MediaStoreContract() {

    override fun newStore(now: () -> Instant): MediaStore = MemoryMediaStore(now)
}
