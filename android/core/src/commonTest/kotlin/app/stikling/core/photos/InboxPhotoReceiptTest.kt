package app.stikling.core.photos

import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.MeasureDraft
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
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonPrimitive

class InboxPhotoReceiptTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic-inbox")
    private fun id(n: Int) = "00000000-0000-0000-0000-" + n.toString().padStart(12, '0')
    private val stamp = Instant.parse("2026-03-08T12:00:00Z")
    private val photos = listOf(2, 3).map {
        StoredPhoto(id(it), 10, 10, null, null, Instant.parse("2026-03-0${it}T10:00:00Z"))
    }
    private fun planned(role: CollectionRole, note: String?, receipt: String): List<RawRecord> {
        var next = 30
        val context = WriteContext(space, stamp, TimeZone.UTC, id(90)) { id(next++) }
        val subject = RawRecord.read(space, "plants", """{"id":"${id(1)}","nickname":"Pip"}""")
        return PhotoWrites(context, role).add(subject, photos, note, firstEntryId = receipt)
            .filterIsInstance<RecordWrite.New>().map { it.record }
    }
    private fun recorded(rows: List<RawRecord>, receipt: String, subject: String = id(1), photosHere: List<String> = photos.map { it.id }) =
        photoEntrySaved(space, SubjectType.Plant, subject, photosHere, MeasureDraft(), receipt,
            rows.filter { it.key.kind == "photos" }, rows.filter { it.key.kind == "timeline" }, emptyList(), TimeZone.UTC)

    @Test fun anOrdinaryPhotoOnTheSamePlantDoesNotProveThisNoteWasStored() {
        val wanted = id(80)
        val mine = planned(CollectionRole.Helper, "Synthetic note", wanted)
        val other = planned(CollectionRole.Helper, "Other note", id(81))
        assertTrue(recorded(mine, wanted))
        assertFalse(recorded(other, wanted))
        assertFalse(recorded(mine, wanted, subject = id(99)))
        assertFalse(recorded(mine.filterNot { it.key.id == id(3) }, wanted))
        assertFalse(recorded(mine, wanted, photosHere = listOf(id(2))))
        val entry = mine.single { it.key.id == wanted }
        assertEquals("Note", entry.data.getValue("kind").jsonPrimitive.content)
        assertEquals("Synthetic note", entry.data.getValue("text").jsonPrimitive.content)
        assertEquals(0, mine.count { it.key.kind == "measurements" })
    }

    @Test fun theReceiptIsOneOfTheNormalDatedHistoryLinesNotAnExtraRecord() {
        val rows = planned(CollectionRole.Editor, null, id(80))
        assertEquals(setOf(id(80), id(30)), rows.filter { it.key.kind == "timeline" }.map { it.key.id }.toSet())
        assertEquals(2, rows.count { it.key.kind == "photos" })
        assertTrue(recorded(rows, id(80)))
        assertFalse(recorded(rows.filterNot { it.key.id == id(80) }, id(80)))
    }
}
