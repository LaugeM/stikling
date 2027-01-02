package app.stikling.core.photos

import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.timestamp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

class PhotoDatesNamedZonesJvmTest {
    @Test
    fun everyCaseMatchesTheWebAlsoAroundTheClockChanges() {
        assertEquals(photoCases("photo-dates").size, checkPhotoDates { TimeZone.of(it) })
    }

    private val zone = TimeZone.of("Europe/Copenhagen")
    private val afterBothChanges = Instant.parse("2027-01-02T00:00:00Z")

    @Test
    fun skippedHourKeepsTheOldOffsetWhenWrittenAndTheShiftedHourWhenDisplayed() {
        val instant = Instant.parse("2026-03-29T01:30:00Z")
        val (photo, source) = PhotoDates.pick("2026:03:29 02:30:00", null, afterBothChanges, afterBothChanges, zone)
        assertEquals(PhotoDateSource.Camera, source)
        assertEquals(instant, photo.instant)
        assertEquals("2026-03-29T02:30:00+01:00", photo.wire())
        assertEquals(instant, timestamp("2026-03-29T02:30:00", zone))
        assertEquals(instant, timestamp(photo.wire(), zone))
        assertEquals(LocalDateTime(2026, 3, 29, 3, 30), instant.toLocalDateTime(zone))
        assertEquals("2026-03-29T03:30:00.0000000+02:00", RecordStamp.text(instant, zone.offsetAt(instant)))
    }

    @Test
    fun repeatedHourKeepsTheFirstOccurrenceForOffsetlessRecordsAndTheSecondForCameraPhotos() {
        val earlier = Instant.parse("2026-10-25T00:30:00Z")
        val later = Instant.parse("2026-10-25T01:30:00Z")
        val (photo, source) = PhotoDates.pick("2026:10:25 02:30:00", null, afterBothChanges, afterBothChanges, zone)
        assertEquals(PhotoDateSource.Camera, source)
        assertEquals(later, photo.instant)
        assertEquals("2026-10-25T02:30:00+01:00", photo.wire())
        assertEquals(earlier, timestamp("2026-10-25T02:30:00", zone))
        assertEquals(later, timestamp(photo.wire(), zone))
        assertEquals(LocalDateTime(2026, 10, 25, 2, 30), earlier.toLocalDateTime(zone))
        assertEquals(earlier.toLocalDateTime(zone), later.toLocalDateTime(zone))
        assertEquals("2026-10-25T02:30:00.0000000+02:00", RecordStamp.text(earlier, zone.offsetAt(earlier)))
    }
}
