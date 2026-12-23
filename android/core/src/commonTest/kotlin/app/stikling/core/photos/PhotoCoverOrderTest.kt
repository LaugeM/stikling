package app.stikling.core.photos

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.serialization.json.jsonPrimitive

/** Guards which photo becomes the first cover. It does not show a fault that was fixed. */
class PhotoCoverOrderTest {
    @Test
    fun settingTheFirstCoverUsesTheNewerInstantWithinTheSameMillisecond() {
        val space = RecordSpace(RecordOwner.Collection, "synthetic-collection")
        val plant = RawRecord.read(space, "plants", """{"id":"abcdef00-1234-4567-89ab-000000000001"}""")
        val old = StoredPhoto("abcdef00-1234-4567-89ab-000000000011", 120, 80, null, null,
            Instant.parse("2026-01-01T10:00:00.0000001+00:00"))
        val newer = old.copy(id = "abcdef00-1234-4567-89ab-000000000022",
            fileDate = Instant.parse("2026-01-01T11:00:00.0000002+01:00"))
        val writes = PhotoWrites(WriteContext(space, Instant.parse("2026-02-01T12:00:00Z"), vectorZone, null) {
            "abcdef00-1234-4567-89ab-000000000033"
        }, CollectionRole.Editor).add(plant, listOf(old, newer))
        val cover = plant.edit(writes.filterIsInstance<RecordWrite.Edit>().single().edits).data
        assertEquals(newer.id, cover.getValue("coverPhotoId").jsonPrimitive.content)
    }
}
