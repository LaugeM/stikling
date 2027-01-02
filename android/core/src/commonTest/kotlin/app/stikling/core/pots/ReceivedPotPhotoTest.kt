package app.stikling.core.pots

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.datetime.TimeZone

class ReceivedPotPhotoTest {
    @Test fun warningAndDeletionOnlyIncludeTheOrdinaryPhotoEvenWhenAnUnreadableWishPhotoSharesThePotId() {
        val space = RecordSpace(RecordOwner.Collection, "invented")
        fun id(n: Int) = "af000000-0000-4000-8000-" + n.toString().padStart(12, '0')
        val ctx = WriteContext(space, Instant.parse("2026-03-01T10:00:00Z"), TimeZone.UTC, null) { error("No new ids") }
        val role = CollectionRole.Editor
        val pot = RawRecord.read(space, "pots", """{"id":"${id(1)}","name":"Paperleaf jar"}""")
        fun picture(n: Int, extra: String) = RawRecord.read(space, "photos", """{"id":"${id(n)}","subjectId":"${id(1)}",$extra}""")
        val kept = picture(2, """"subjectType":"Pot","receivedHistoryId":"${id(22)}","takenAt":"2026-01-02T00:00:00Z"""")
        val own = picture(3, """"subjectType":"Pot","takenAt":"2026-01-01T00:00:00Z"""")
        val wish = picture(4, """"subjectType":"Wish","takenAt":"no date"""")
        val all = listOf(kept, own, wish)
        val library = checkNotNull(PotsLibraryLoader.read(listOf(pot), emptyList(), emptyList(), all, emptyList(),
            ctx, role, "en", null, null, false) { "Synthetic pot" })
        val row = library.families.values.flatten().single().rows.single()
        assertEquals(listOf(kept.key.id, own.key.id), row.photos)
        assertEquals(setOf(kept.key.id), row.keptPhotos)
        assertEquals(1, row.deletePrompt().photoCount)
        assertEquals(PotDeleteMessage.JustPot, row.copy(photos = listOf(kept.key.id)).deletePrompt().message)
        val deletion = PotWrites.delete(pot.key.id, pot, all, ctx, role)
        assertEquals(listOf(own.key.id), deletion.photoIds)
        assertEquals(listOf(own.key, pot.key), deletion.writes.filterIsInstance<RecordWrite.Edit>().map { it.key })
    }
}
