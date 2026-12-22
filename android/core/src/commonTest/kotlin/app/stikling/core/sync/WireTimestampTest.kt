package app.stikling.core.sync

import app.stikling.core.model.RecordReader
import app.stikling.core.care.TimelineEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** The quick way to read a timestamp gives what the full one does, also for days and times that don't exist. */
class WireTimestampTest {
    private val zone = TimeZone.UTC

    @Test
    fun theQuickWayAgreesWithTheFullOne() {
        val days = listOf("2026-12-22", "2024-02-29", "2023-02-29", "2026-13-01", "2026-00-10", "0001-01-01", "9999-12-31", "0000-05-05")
        val times = listOf("09:00:00", "23:59:59", "24:00:00", "23:59:60", "12:61:00")
        val offsets = listOf("Z", "+00:00", "-00:00", "+02:00", "-05:30", "+14:00", "-14:00", "+14:01", "+15:00", "+02:75")
        for (day in days) for (time in times) for (digits in listOf("1", "0000000", "1234567")) for (offset in offsets) {
            // With more than seven digits the text goes the full way, where the ones after the seventh are dropped.
            val quick = "${day}T$time.$digits$offset"
            val full = "${day}T$time.${digits.padEnd(8, '0')}$offset"
            assertFalse(isWireTimestamp(full))
            assertEquals(timestamp(full, zone), timestamp(quick, zone), quick)
            assertEquals(decoded(full), decoded(quick), quick)
        }
    }

    // What a record ends up with, or null when it can't be read
    private fun decoded(at: String) = runCatching {
        val fields = """{"id":"550e8400-e29b-41d4-a716-446655440000","occurredAt":"$at"}"""
        RecordReader(zone).decode<TimelineEntry>(Json.parseToJsonElement(fields).jsonObject)?.occurredAt
    }.getOrNull()

    @Test
    fun onlyWhatStiklingWritesGoesTheQuickWay() {
        for (text in listOf("2026-12-22T09:00:00Z", "2026-12-22T09:00:00.1+02:00", "2026-12-22T09:00:00.0000000-11:30")) {
            assertTrue(isWireTimestamp(text), text)
        }
        for (text in listOf("", "2026-12-22", "2026-12-22T09:00Z", "2026-12-22T09:00:00", "2026-12-22T09:00:00.Z", "2026-12-22T09:00:00+02",
            "2026-12-22t09:00:00Z", " 2026-12-22T09:00:00Z", "2026-12-22T09:00:00.0000000+0200", "+2026-12-22T09:00:00Z")) {
            assertFalse(isWireTimestamp(text), text)
        }
    }
}
