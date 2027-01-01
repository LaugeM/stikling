package app.stikling.core.photos

import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class PhotoMeasurementsTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private fun id(n: Int) = "00000000-0000-0000-0000-" + n.toString().padStart(12, '0')
    private var next = 100
    private val c = WriteContext(space, Instant.parse("2026-09-10T09:00:00Z"), TimeZone.UTC, id(50)) { id(next++) }
    private fun subject(kind: String) = RawRecord.read(space, kind, """{"id":"${id(1)}","nickname":"Pip","future":42}""")
    private val photos = listOf("2026-09-08", "2026-09-06", "2026-09-08").mapIndexed { i, day ->
        StoredPhoto(id(i + 2), 8, 8, null, null, Instant.parse("${day}T08:00:00Z"))
    }
    private fun draft(kind: MeasureKind = MeasureKind.Height, value: String = "7,5", inches: Boolean = false): MeasureDraft {
        val field = MeasurementForm.fields(emptyList(), emptyList(), MeasureDraft()).single { it.kind == kind }
        return MeasurementForm.type(field, value, emptyList(), MeasureDraft(), inches, true)
    }
    private fun rows(writes: List<RecordWrite>, kind: String) =
        writes.filterIsInstance<RecordWrite.New>().map { it.record }.filter { it.key.kind == kind }
    private fun RawRecord.text(name: String) = data.getValue(name).jsonPrimitive.content

    @Test fun photosOnDifferentDaysAttachExactlyOnceToNewestAndKeepThePhotoDates() {
        for (kind in listOf("plants", "propagations")) {
            val p = PhotoWrites(c, CollectionRole.Editor).add(subject(kind), photos)
            val all = p.withPhotoMeasurements(c, CollectionRole.Editor, draft(), emptyList())
            assertEquals(3, rows(all, "photos").size)
            val history = rows(all, "timeline")
            assertEquals(2, history.size)
            val m = rows(all, "measurements").single()
            val latest = history.single { it.text("occurredAt").startsWith("2026-09-08") }
            assertEquals(latest.key.id, m.text("entryId"))
            assertEquals(latest.text("occurredAt"), m.text("measuredAt"))
            assertEquals(latest.text("subjectType"), m.text("subjectType"))
            assertEquals(id(1), m.text("subjectId"))
            assertEquals("7.5", m.text("value"))
            assertEquals(p, all.take(p.size))
        }
    }

    @Test fun aBackdatedPhotoNoteAndItsInchesUseTheSameDayAndCentimetres() {
        val p = PhotoWrites(c, CollectionRole.Editor).add(subject("plants"), photos, "new leaf", LocalDate(2026, 8, 31))
        val all = p.withPhotoMeasurements(c, CollectionRole.Editor, draft(value = "2,5", inches = true), emptyList())
        val m = rows(all, "measurements").single()
        assertEquals("6.4", m.text("value"))
        val note = rows(all, "timeline").single()
        assertEquals("Note", note.text("kind"))
        assertEquals(note.key.id, m.text("entryId"))
        assertTrue(m.text("measuredAt").startsWith("2026-08-31"))
    }

    @Test fun invalidLengthFractionalCountAndAnAbsentPhotoCannotLeavePartialWrites() {
        val p = PhotoWrites(c, CollectionRole.Editor).add(subject("plants"), photos)
        for (d in listOf(draft(value = "x"), draft(value = "-4"), draft(MeasureKind.Leaves, "2,5"))) {
            assertFailsWith<IllegalArgumentException> { p.withPhotoMeasurements(c, CollectionRole.Editor, d, emptyList()) }
        }
        assertFailsWith<IllegalArgumentException> { emptyList<RecordWrite>().withPhotoMeasurements(c, CollectionRole.Editor, draft(), emptyList()) }
        val count = rows(p.withPhotoMeasurements(c, CollectionRole.Editor, draft(MeasureKind.Leaves, "0"), emptyList()), "measurements").single()
        assertEquals("0", count.text("value"))
    }

    @Test fun helperCanStillAddAnUnmeasuredPhotoButNeitherHelperNorViewerCanWriteMeasurements() {
        val plan = PhotoWrites(c, CollectionRole.Helper).add(subject("plants"), photos)
        assertSame(plan, plan.withPhotoMeasurements(c, CollectionRole.Helper, MeasureDraft(), emptyList()))
        assertTrue(rows(plan, "timeline").all { it.text("kind") == "Note" })
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertFailsWith<IllegalArgumentException> { plan.withPhotoMeasurements(c, role, draft(), emptyList()) }
        }
    }

    @Test fun removedOrChangedCustomUnitIsRecheckedBeforeSaving() {
        val kind = id(90)
        fun row(length: Boolean) = RawRecord.read(space, "ownMeasureKinds", """{"id":"$kind","name":"Stem","isLength":$length}""")
        val own = MeasurementForm.ownKinds(listOf(row(true)), false)
        val field = MeasurementForm.fields(own, emptyList(), MeasureDraft()).single { it.ownKindId == kind }
        val draft = MeasurementForm.type(field, "1,5", emptyList(), MeasureDraft(), false, true)
        val p = PhotoWrites(c, CollectionRole.Editor).add(subject("plants"), photos)
        assertFailsWith<IllegalArgumentException> { p.withPhotoMeasurements(c, CollectionRole.Editor, draft, emptyList()) }
        assertFailsWith<IllegalArgumentException> { p.withPhotoMeasurements(c, CollectionRole.Editor, draft, listOf(row(false))) }
        assertEquals(kind, rows(p.withPhotoMeasurements(c, CollectionRole.Editor, draft, listOf(row(true))), "measurements").single().text("ownKindId"))
    }

    @Test fun aRestoredReadingNeedsItsOriginalKindAndUnitEvenWhenTheNumberIsTheSame() {
        val kind = id(90)
        val row = RawRecord.read(space, "ownMeasureKinds", """{"id":"$kind","name":"Stem","isLength":true}""")
        val own = MeasurementForm.ownKinds(listOf(row), false)
        val field = MeasurementForm.fields(own, emptyList(), MeasureDraft()).single { it.ownKindId == kind }
        val typed = MeasurementForm.type(field, "2,0", emptyList(), MeasureDraft(), false, false)
        val plan = PhotoWrites(c, CollectionRole.Editor).add(subject("plants"), photos)
        assertFailsWith<IllegalArgumentException> {
            plan.withPhotoMeasurements(c, CollectionRole.Editor, typed.copy(kinds = emptyMap()), listOf(row))
        }
        val receipt = id(402)
        val all = plan.withPhotoMeasurements(c, CollectionRole.Editor, typed, listOf(row), receipt)
        val reading = rows(all, "measurements").single()
        fun saved(value: RawRecord) = photoEntrySaved(
            space, SubjectType.Plant, id(1), photos.map { it.id }, typed, receipt,
            rows(all, "photos"), rows(all, "timeline"), listOf(value), c.zone,
        )
        assertTrue(saved(reading))
        val count = JsonObject(reading.data + ("ownKindIsLength" to JsonPrimitive(false)))
        assertFalse(saved(RawRecord.read(space, "measurements", count.toString())))
    }

    @Test fun anUnknownOrFailedInboxAlwaysGuardsLeavingEvenWithoutTypedText() {
        assertTrue(photoEntryNeedsConfirmation(loaded = false, readFailed = false, hasPhotos = false, changed = false))
        assertTrue(photoEntryNeedsConfirmation(loaded = true, readFailed = true, hasPhotos = false, changed = false))
        assertTrue(photoEntryNeedsConfirmation(loaded = false, readFailed = true, hasPhotos = false, changed = false))
        assertTrue(photoEntryNeedsConfirmation(loaded = true, readFailed = false, hasPhotos = true, changed = false))
        assertTrue(photoEntryNeedsConfirmation(loaded = true, readFailed = false, hasPhotos = false, changed = true))
        assertFalse(photoEntryNeedsConfirmation(loaded = true, readFailed = false, hasPhotos = false, changed = false))
    }

    @Test fun recoveryRequiresTheActualMeasurementReceiptNotJustAPhotoOnTheSamePlant() {
        val expected = draft(value = "7,5")
        val receipt = id(401)
        val photoWrites = PhotoWrites(c, CollectionRole.Editor).add(subject("plants"), photos)
        val exact = photoWrites.withPhotoMeasurements(c, CollectionRole.Editor, expected, emptyList(), receipt)
        fun saved(writes: List<RecordWrite>, subjectId: String = id(1), wantedReceipt: String? = receipt) = photoEntrySaved(
            space, SubjectType.Plant, subjectId, photos.map { it.id }, expected, wantedReceipt,
            rows(writes, "photos"), rows(writes, "timeline"), rows(writes, "measurements"), c.zone,
        )
        assertEquals(receipt, rows(exact, "measurements").single().key.id)
        assertTrue(saved(exact))
        assertFalse(saved(photoWrites)) // the same photos went to the same plant without measurements
        assertFalse(saved(photoWrites.withPhotoMeasurements(c, CollectionRole.Editor, draft(value = "7,5"), emptyList(), id(402))))
        assertFalse(saved(photoWrites.withPhotoMeasurements(c, CollectionRole.Editor, draft(value = "8,5"), emptyList(), receipt)))
        assertFalse(saved(exact, subjectId = id(99)))
        assertFalse(saved(exact, wantedReceipt = null))
        assertFalse(saved(exact.filterNot { it is RecordWrite.New && it.record.key.kind == "timeline" }))
        assertEquals(1, rows(exact, "measurements").size)
    }


    @Test fun receiptAlsoNeedsEveryReadingWithItsOriginalUnitAndTheExactPhotoLink() {
        val expectedHeight = draft(value = "2,5", inches = true)
        val leafField = MeasurementForm.fields(emptyList(), emptyList(), expectedHeight).single { it.kind == MeasureKind.Leaves }
        val both = MeasurementForm.type(leafField, "3", emptyList(), expectedHeight, false, false)
        val receipt = id(401)
        val plan = PhotoWrites(c, CollectionRole.Editor).add(subject("plants"), photos)
            .withPhotoMeasurements(c, CollectionRole.Editor, both, emptyList(), receipt)
        val readings = rows(plan, "measurements")
        val kept = readings.single { it.key.id == receipt }
        val history = rows(plan, "timeline")
        fun saved(actual: List<RawRecord>, entries: List<RawRecord> = history) = photoEntrySaved(
            space, SubjectType.Plant, id(1), photos.map { it.id }, both, receipt,
            rows(plan, "photos"), entries, actual, c.zone,
        )
        assertTrue(saved(readings))
        assertFalse(saved(listOf(kept))) // the receipt exists, but the other reading is absent
        val line = history.single { it.key.id == kept.text("entryId") }
        val wrongLine = RawRecord.read(space, "timeline",
            JsonObject(line.data + ("photoIds" to JsonArray(
                listOf(JsonPrimitive(id(900)))))).toString())
        assertFalse(saved(readings, listOf(wrongLine)))
        assertEquals(setOf("6.4", "3"), readings.map { it.text("value") }.toSet())
    }

}
