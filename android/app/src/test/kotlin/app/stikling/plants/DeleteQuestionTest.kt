package app.stikling.plants

import app.stikling.R
import app.stikling.core.care.TimelineKind
import org.junit.Assert.assertEquals
import org.junit.Test

class DeleteQuestionTest {
    @Test
    fun onlyANoteCanBePutBack() {
        assertEquals(R.string.plant_page_delete_confirm_note, deleteQuestion(TimelineKind.Note, hasPhotos = false))
        assertEquals(R.string.plant_page_delete_confirm_note_photos, deleteQuestion(TimelineKind.Note, hasPhotos = true))
        for (kind in TimelineKind.entries - TimelineKind.Note + null) {
            assertEquals(R.string.plant_page_delete_confirm, deleteQuestion(kind, hasPhotos = false))
            assertEquals(R.string.plant_page_delete_confirm_photos, deleteQuestion(kind, hasPhotos = true))
        }
    }
}
