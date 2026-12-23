package app.stikling.core.photos

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.serialization.json.jsonPrimitive

class PhotoCoverWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic-collection")
    private val now = Instant.parse("2026-02-01T12:00:00Z")
    private val photoId = "abcdef00-1234-4567-89ab-000000000022"
    private val oldCover = "abcdef00-1234-4567-89ab-000000000011"
    private val file = StoredPhoto(photoId, 120, 80, null, null, now)

    private fun subject(cover: String) = RawRecord.read(space, "plants",
        """{"id":"abcdef00-1234-4567-89ab-000000000001","coverPhotoId":null,"CoverPhotoId":$cover,"futureField":"kept"}""")

    private fun writes(plant: RawRecord) = PhotoWrites(
        WriteContext(space, now, vectorZone, null) { "abcdef00-1234-4567-89ab-000000000033" }, CollectionRole.Editor,
    ).add(plant, listOf(file))

    @Test
    fun addingAPhotoDoesNotReplaceTheExistingCoverWhenTheLastSpellingIsPopulated() {
        val added = writes(subject("\"$oldCover\""))
        assertTrue(added.none { it is RecordWrite.Edit }, "An already chosen cover must not be changed.")
    }

    @Test
    fun assigningTheFirstCoverWritesEverySpelling() {
        val plant = subject("null")
        val edited = plant.edit(writes(plant).filterIsInstance<RecordWrite.Edit>().single().edits).data
        assertEquals(photoId, edited.getValue("CoverPhotoId").jsonPrimitive.content)
        assertEquals(photoId, edited.getValue("coverPhotoId").jsonPrimitive.content, "Sync reads the exact name.")
        assertEquals("kept", edited.getValue("futureField").jsonPrimitive.content)
    }
}
