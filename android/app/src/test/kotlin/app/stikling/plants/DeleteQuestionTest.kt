package app.stikling.plants

import app.stikling.R
import app.stikling.core.care.TimelineKind
import org.junit.Assert.assertEquals
import org.junit.Test

class DeleteQuestionTest {
    @Test
    fun onlyANoteCanBePutBack() {
        assertEquals(R.string.plant_page_delete_confirm_note, deleteQuestion(TimelineKind.Note, hasPhotos = false, canEdit = true))
        assertEquals(R.string.plant_page_delete_confirm_note_photos, deleteQuestion(TimelineKind.Note, hasPhotos = true, canEdit = true))
        for (kind in TimelineKind.entries - TimelineKind.Note + null) {
            assertEquals(R.string.plant_page_delete_confirm, deleteQuestion(kind, hasPhotos = false, canEdit = true))
            assertEquals(R.string.plant_page_delete_confirm_photos, deleteQuestion(kind, hasPhotos = true, canEdit = true))
        }
    }

    @Test
    fun aHelperIsNotSentToRecentlyRemoved() {
        for (kind in TimelineKind.entries) {
            assertEquals(R.string.plant_page_delete_confirm_helper, deleteQuestion(kind, hasPhotos = false, canEdit = false))
            assertEquals(R.string.plant_page_delete_confirm_helper_photos, deleteQuestion(kind, hasPhotos = true, canEdit = false))
        }
    }
}
