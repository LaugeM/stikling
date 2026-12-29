package app.stikling.core.plants

data class PreparedStory(val paper: StoryPaper, val missing: Int)

/** A print job only uses the paper the owner saw when pressing Print. */
class StoryPrintRequest(
    private val reviewed: StoryPaper,
    private val stillChosen: () -> Boolean = { true },
    private val approved: suspend (StoryPaper) -> Boolean,
) {
    suspend fun isCurrent(): Boolean = stillChosen() && approved(reviewed) && stillChosen()

    suspend fun prepare(readable: suspend (String) -> Boolean): PreparedStory? {
        if (!isCurrent()) return null
        val present = mutableListOf<StoryPhoto>()
        for (photo in reviewed.photos) {
            if (!stillChosen()) return null
            if (readable(photo.id)) present += photo
        }
        // A slow decode can outlive a choice, a move or a deletion.
        if (!isCurrent()) return null
        return PreparedStory(reviewed.copy(photos = present), reviewed.photos.size - present.size)
    }
}
