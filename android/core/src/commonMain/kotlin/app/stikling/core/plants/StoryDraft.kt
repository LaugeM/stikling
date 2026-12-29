package app.stikling.core.plants

import app.stikling.core.today.PutOffs
import kotlinx.serialization.Serializable

/** Private screen state. No history text, record, sync field or file is written. */
@Serializable
data class SavedStoryChoice(
    val photos: Set<String>, val noteKeys: Set<String>, val words: String, val showPhotos: Boolean,
    val showNotes: Boolean, val showAbout: Boolean, val showOrigin: Boolean, val showOffspring: Boolean,
)

fun PrintablePlantStory.saveChoice(choice: StorySelection): SavedStoryChoice {
    val keys = noteKeys()
    return SavedStoryChoice(choice.photos, choice.notes.mapNotNullTo(mutableSetOf()) { keys[it] },
        choice.words, choice.showPhotos, choice.showNotes, choice.showAbout, choice.showOrigin, choice.showOffspring)
}

fun PrintablePlantStory.restoreChoice(saved: SavedStoryChoice): StorySelection {
    val photoIds = photos.mapNotNullTo(mutableSetOf()) { it.id.takeIf(saved.photos::contains) }
    val noteIds = noteKeys().filterValues { it in saved.noteKeys }.keys
    return StorySelection(photoIds, noteIds, saved.words, saved.showPhotos, saved.showNotes,
        saved.showAbout, saved.showOrigin, saved.showOffspring)
}

/** A received note's position isn't its identity. Bind a check to the history/diary it came
 * from and the date and words that were actually shown. Don't put long private notes into
 * Android's saved state. Legacy raw ids/indices intentionally never match these receipts. */
private fun PrintablePlantStory.noteKeys(): Map<String, String> {
    val groups = notes.groupBy { note ->
        val source = if (':' in note.pickId) "history:${note.pickId.substringBefore(':')}" else "diary:${note.pickId}"
        PutOffs.id("story-note:$source:${note.day}:${note.text}")
    }
    return buildMap {
        for ((key, group) in groups) group.forEachIndexed { i, note ->
            // Two identical notes have no other identity. If their number changes, require
            // a fresh choice instead of assigning the tick to an ambiguous survivor.
            put(note.pickId, "reviewed:$key:${group.size}:$i")
        }
    }
}
