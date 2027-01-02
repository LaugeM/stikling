package app.stikling.core.plantform

import app.stikling.core.propagations.BatchFormDraft
import app.stikling.core.propagations.BatchFormRequest
import app.stikling.core.propagations.BatchFormSave
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.WriteContext
import app.stikling.core.wishes.WishFallbacks
import app.stikling.core.wishes.WishScreenLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive

class WishAcquisitionGuardTest {
    private val space = RecordSpace(RecordOwner.Collection, "invented")
    private val now = Instant.parse("2026-03-01T10:00:00Z")
    private val role = CollectionRole.Editor
    private var next = 200
    private fun id(n: Int) = "af000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private val ctx = WriteContext(space, now, TimeZone.UTC, null) { id(next++) }
    private val wish = RawRecord.read(space, "wishes", """{"id":"${id(1)}","name":"Paperleaf","later":17}""")
    private fun photo(n: Int, date: String) = RawRecord.read(space, "photos",
        """{"id":"${id(n)}","subjectType":"Wish","subjectId":"${id(1)}","TakenAt":$date,"future":17}""")
    private val kinds = listOf("plants", "propagations", "places", "pots", "soilMixes", "soilBatches", "batchMixings", "feeds",
        "sellers", "ownFields", "growLights", "wishes", "seedLots", "crosses", "photos")
    private fun records(vararg rows: RawRecord) = PlantFormRecords(space, ctx.zone,
        kinds.associateWith { kind -> rows.filter { it.key.kind == kind } }, null)

    private fun plant(source: PlantFormRecords, n: Int) = source.startFromWish(source.new(id(n), null, now), wish.key.id)
    private fun batch(source: PlantFormRecords): BatchFormDraft {
        val request = BatchFormRequest(wishId = wish.key.id)
        return source.newBatch(id(41), checkNotNull(source.batch(request, now, "en")), request, now)
    }

    private fun save(source: PlantFormRecords, draft: PlantFormDraft, offer: String?) = source.withGotWish(
        PlantFormSave.plan(draft, source, emptyList(), role, ctx, false) { "" }, draft, offer, role, ctx)
    private fun save(source: PlantFormRecords, draft: BatchFormDraft, offer: String?) =
        BatchFormSave.plan(draft, source, emptyList(), role, ctx, { "" }, offeredWishId = offer)

    @Test fun anExplicitWishConsumedOnAnotherDeviceStopsASecondPlantOrCuttingUntilThePersonChooses() {
        val source = records(wish, photo(4, """"2026-02-24T11:00:00Z""""))
        val otherPlant = plant(source, 40).write("nickname", "My typed plant")
        val cutting = batch(source).edit { it.write("nickname", "My typed cutting") }
        val firstWrites = assertIs<PlantFormOutcome.Save>(save(source, plant(source, 39), wish.key.id)).records
        assertEquals(JsonPrimitive(id(39)), firstWrites.single { it.key == wish.key }.data.webField("plantId"))
        val pulled = records(*firstWrites.toTypedArray())
        for (offered in listOf(wish.key.id, null)) {
            for (outcome in listOf(save(pulled, otherPlant, offered), save(pulled, cutting, offered))) {
                assertEquals(listOf(PlantFormError(PlantFormProblem.WishNoLongerOpen)), assertIs<PlantFormOutcome.Refused>(outcome).errors)
            }
        }
        val separate = assertIs<PlantFormOutcome.Save>(save(pulled, cutting.copy(markWishGot = false), null)).records
        assertEquals(JsonPrimitive("My typed cutting"), separate.single { it.key.kind == "propagations" }.data.webField("nickname"))
        assertTrue(separate.none { it.key.kind == "photos" || it.key.kind == "wishes" })
    }

    @Test fun anUnreadablePhotoDateSortsLastInTheListAndAllPhotosMoveToTheCuttingUnchangedOtherwise() {
        val bad = photo(2, """"not a date"""")
        val old = photo(3, """"2026-01-21T11:00:00Z"""")
        val recent = photo(4, """"2026-02-24T11:00:00Z"""")
        val absent = photo(5, "null")
        val photos = listOf(bad, old, absent, recent)
        val listed = WishScreenLoader.read(mapOf("wishes" to listOf(wish.data), "photos" to photos.map { it.data }),
            ctx.zone, "en", WishFallbacks("Unnamed", "Unknown")).wishes.single()
        val order = listOf(recent, old, bad, absent).map { it.key.id }
        assertEquals(order, listed.photoIds)
        assertEquals(recent.key.id, listed.thumbnail)

        val source = records(wish, *photos.toTypedArray())
        val made = assertIs<PlantFormOutcome.Save>(save(source, batch(source), wish.key.id)).records
        val id = made.single { it.key.kind == "propagations" }.key.id
        assertEquals(JsonPrimitive(id), made.single { it.key == wish.key }.data.webField("propagationId"))
        val moved = made.filter { it.key.kind == "photos" }
        assertEquals(order, moved.map { it.key.id })
        for (photo in moved) {
            assertEquals(JsonPrimitive(id), photo.data.webField("subjectId"))
            assertEquals(JsonPrimitive("Propagation"), photo.data.webField("subjectType"))
            assertEquals(JsonPrimitive(true), photo.data.webField("isReference"))
            assertEquals(photos.single { it.key == photo.key }.data.webField("takenAt"), photo.data.webField("takenAt"))
            assertEquals(JsonPrimitive(17), photo.data.webField("future"))
        }
    }

    @Test fun anUnreadableWriteStampRefusesAllRecordsIncludingThePropagationAndItsNewSeller() {
        val opened = records(wish)
        val draft = batch(opened).edit { it.copy(seller = "Synthetic stall") }
        val damaged = RawRecord.read(space, "wishes", """{"id":"${id(1)}","name":"Paperleaf","UpdatedAt":"not a clock"}""")
        val refused = assertIs<PlantFormOutcome.Refused>(save(records(damaged), draft, wish.key.id))
        assertEquals(listOf(PlantFormError(PlantFormProblem.WishNotUpdated)), refused.errors)
        // The same draft can be retried after the record is repaired, without a second cutting.
        val retried = assertIs<PlantFormOutcome.Save>(save(opened, draft, wish.key.id)).records
        assertEquals(1, retried.count { it.key.kind == "propagations" })
        assertEquals(1, retried.count { it.key.kind == "sellers" })
        assertEquals(1, retried.count { it.key == wish.key })
    }
}
