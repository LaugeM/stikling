package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.RecordStamp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class RoundWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "collection")
    private val now = Instant.parse("2026-12-18T07:15:42.1234567Z")
    private val day = LocalDate(2026, 12, 18)
    private val plantId = "abcdef00-1234-4567-89ab-000000000001"
    private val context = WriteContext(space, now, TimeZone.UTC, null) { "abcdef00-1234-4567-89ab-000000000101" }

    private fun stored(kind: String, vararg fields: Pair<String, JsonElement>, updatedAt: String = "2026-12-18T07:00:00.0000000+00:00") =
        RawRecord.read(space, kind, JsonObject(linkedMapOf<String, JsonElement>(
            "id" to JsonPrimitive("abcdef00-1234-4567-89ab-000000000203"),
            "createdAt" to JsonPrimitive("2026-12-18T06:00:00.0000000+00:00"),
            "updatedAt" to JsonPrimitive(updatedAt),
            "deletedAt" to JsonNull,
            "futureField" to buildJsonObject { put("a", 1) },
        ).apply { putAll(fields) }).toString())

    private fun apply(write: RecordWrite, record: RawRecord): RawRecord =
        (write as RecordWrite.Edit).let { record.edit(it.edits) }

    private fun reading(updatedAt: String) = stored(
        "careLogs", "plantId" to JsonPrimitive(plantId), "kind" to JsonPrimitive("MoistureReading"), "moisture" to JsonPrimitive(2),
        updatedAt = updatedAt)

    @Test
    fun aReadingStoredByNumberCanBeCorrected() {
        val record = stored("careLogs", "PlantId" to JsonPrimitive(plantId.uppercase()),
            "Kind" to JsonPrimitive(CareKind.MoistureReading.ordinal), "Moisture" to JsonPrimitive(2))
        val write = assertIs<RecordWrite.Edit>(RoundWrites.reading(plantId, 7, record, day, context))
        val saved = record.editToSave(write.edits).data
        assertEquals(JsonPrimitive(7), saved.webField("moisture"))
        assertEquals(record.data["Kind"], saved["Kind"])
    }

    @Test
    fun replacingAReadingKeepsFieldsItDoesNotKnow() {
        val record = reading("2026-12-18T07:00:00.0000000+00:00")
        val edited = apply(RoundWrites.reading(plantId, 7, record, day, context), record).data
        assertEquals(JsonPrimitive(7), edited["moisture"])
        assertEquals(buildJsonObject { put("a", 1) }, edited["futureField"])
        assertEquals(JsonPrimitive("2026-12-18T07:15:42.1234567+00:00"), edited["updatedAt"])
    }

    @Test
    fun aPutOffDeletedUnderAnotherSpellingIsStartedAnew() {
        val gone = stored("putOffs", "key" to JsonPrimitive("water"), "until" to JsonPrimitive("2026-12-19"),
            "DeletedAt" to JsonPrimitive("2026-12-18T06:30:00.0000000+00:00"))

        assertIs<RecordWrite.New>(RoundWrites.putOff("water", day, gone, context))
    }

    @Test
    fun aReadingWithImportedNamesIsReplaced() {
        val record = stored("careLogs", "PlantId" to JsonPrimitive(plantId), "Kind" to JsonPrimitive("MoistureReading"),
            "Moisture" to JsonPrimitive(2))
        val edited = apply(RoundWrites.reading(plantId, 7, record, day, context), record).data
        assertEquals(JsonPrimitive(7), edited["Moisture"])
        assertEquals(JsonPrimitive(7), edited["moisture"])
    }

    @Test
    fun aReadingThatCannotBeReplacedIsAddedInstead() {
        val live = reading("2026-12-18T07:00:00.0000000+00:00")
        val deleted = RawRecord.read(space, "careLogs", JsonObject(live.data + ("deletedAt" to JsonPrimitive("2026-12-18T07:01:00.0000000+00:00"))).toString())
        val watered = RawRecord.read(space, "careLogs", JsonObject(live.data + ("kind" to JsonPrimitive("Watered"))).toString())
        val other = RawRecord.read(space, "careLogs", JsonObject(live.data + ("plantId" to JsonPrimitive("abcdef00-1234-4567-89ab-000000000002"))).toString())
        for (record in listOf(deleted, watered, other)) {
            val write = RoundWrites.reading(plantId, 7, record, day, context)
            assertIs<RecordWrite.New>(write)
            assertEquals(JsonPrimitive(7), write.record.data["moisture"])
        }
        assertFailsWith<IllegalArgumentException> { RoundWrites.reading(plantId, 11, null, day, context) }
    }

    @Test
    fun deleteKeepsFieldsItDoesNotKnow() {
        val record = stored("timeline", "kind" to JsonPrimitive("Change"))
        val write = RoundWrites.delete(record, context).single()
        val deleted = apply(write, record).data
        assertEquals(JsonPrimitive("2026-12-18T07:15:42.1234567+00:00"), deleted["deletedAt"])
        assertEquals(deleted["updatedAt"], deleted["deletedAt"])
        assertEquals(buildJsonObject { put("a", 1) }, deleted["futureField"])
        assertEquals(setOf("updatedAt", "deletedAt"), (write as RecordWrite.Edit).edits.map { (it.path.single() as JsonStep.Field).name }.toSet())
    }

    @Test
    fun deletingADeletedRecordWritesNothing() {
        val record = stored("careLogs", "deletedAt" to JsonPrimitive("2026-12-18T07:01:00.0000000+00:00"))
        assertEquals(emptyList(), RoundWrites.delete(record, context))
    }

    @Test
    fun anExistingPutOffChangesOnlyItsDayAndStamp() {
        val key = PutOffs.water(plantId, LocalDate(2026, 12, 10))
        val record = RawRecord.read(space, "putOffs", """{"key":"$key","until":"2026-12-12","id":"${PutOffs.id(key)}",
            "createdAt":"2026-12-10T07:00:00.0000000+00:00","updatedAt":"2026-12-10T07:00:00.0000000+00:00","deletedAt":null,"futureField":{"a":1}}""")
        val write = RoundWrites.putOff(key, LocalDate(2026, 12, 20), record, context)
        val edited = apply(write, record).data
        assertEquals(JsonPrimitive("2026-12-20"), edited["until"])
        assertEquals(buildJsonObject { put("a", 1) }, edited["futureField"])
        assertEquals(JsonPrimitive("2026-12-10T07:00:00.0000000+00:00"), edited["createdAt"])
        assertEquals(setOf("until", "updatedAt"), (write as RecordWrite.Edit).edits.map { (it.path.single() as JsonStep.Field).name }.toSet())
    }

    @Test
    fun aStampAheadOfTheClockByLessThanADayAdvancesOneTick() {
        val record = stored("careLogs", "kind" to JsonPrimitive("Watered"), updatedAt = RecordStamp.text(now + 23.hours))
        val deleted = apply(RoundWrites.delete(record, context).single(), record).data
        assertEquals(JsonPrimitive("2026-12-19T06:15:42.1234568+00:00"), deleted["updatedAt"])
    }

    @Test
    fun aStampAheadByMoreThanADayTakesTheClock() {
        val record = stored("careLogs", "kind" to JsonPrimitive("Watered"), updatedAt = RecordStamp.text(now + 2.days))
        val deleted = apply(RoundWrites.delete(record, context).single(), record).data
        assertEquals(JsonPrimitive("2026-12-18T07:15:42.1234567+00:00"), deleted["updatedAt"])
    }

    @Test
    fun anOffsetLessStampIsReadInTheContextZone() {
        // Copenhagen is an hour ahead of UTC in January, so the stored text reads as 09:00 there.
        // The clock is two minutes before the UTC reading, so it is less than a day behind, and without
        // the zone the stamp would advance one tick past 10:00 instead of taking the clock.
        val copenhagen = WriteContext(space, Instant.parse("2026-01-15T09:58:00Z"), TimeZone.of("+01:00"), null) {
            "abcdef00-1234-4567-89ab-000000000101"
        }
        val record = stored("careLogs", "kind" to JsonPrimitive("Watered"), updatedAt = "2026-01-15T10:00:00")
        val deleted = apply(RoundWrites.delete(record, copenhagen).single(), record).data
        assertEquals(JsonPrimitive("2026-01-15T09:58:00.0000000+00:00"), deleted["updatedAt"])
        assertEquals(deleted["updatedAt"], deleted["deletedAt"])
    }

    @Test
    fun aReadingKindInAnotherLetterCaseIsStillReplaced() {
        val record = RawRecord.read(space, "careLogs", """{"id":"abcdef00-1234-4567-89ab-000000000203",
            "plantId":"$plantId","kind":"moisturereading","moisture":2,
            "createdAt":"2026-12-18T06:00:00.0000000+00:00","updatedAt":"2026-12-18T07:00:00.0000000+00:00","deletedAt":null}""")
        val write = RoundWrites.reading(plantId, 7, record, day, context)
        assertIs<RecordWrite.Edit>(write)
        assertEquals(JsonPrimitive(7), apply(write, record).data["moisture"])
    }

    @Test
    fun stampTextHasSevenDigitsAndTheOffset() {
        val at = Instant.parse("2026-12-18T07:15:42.12345678Z")
        assertEquals("2026-12-18T07:15:42.1234567+00:00", RecordStamp.text(at))
        assertEquals("2026-12-18T08:15:42.1234567+01:00", RecordStamp.text(at, UtcOffset(hours = 1)))
        assertEquals("2026-12-18T01:45:42.1234567-05:30", RecordStamp.text(at, UtcOffset(hours = -5, minutes = -30)))
        assertEquals("2026-12-18T07:00:00.0000000+00:00", RecordStamp.text(Instant.parse("2026-12-18T07:00:00Z")))
    }

    @Test
    fun putOffIdsAreVersion5NameBasedIds() {
        val id = PutOffs.id("round")
        assertEquals(36, id.length)
        assertEquals('5', id[14])
        assertTrue(id[19] in "89ab")
        assertEquals(id, PutOffs.id("round"))
        assertNotEquals(id, PutOffs.id("round "))
    }

    @Test
    fun feedIsDueByTheWateringsSinceTheLastFeed() {
        fun log(id: String, daysAgo: Int, kind: CareKind) = CareLog(id, plantId, day.plusDays(-daysAgo), kind)
        assertTrue(FeedWithWatering.isDue(emptyList(), day, 3))
        val fed = log("a", 5, CareKind.Fertilised)
        assertFalse(FeedWithWatering.isDue(listOf(fed, log("b", 2, CareKind.Watered)), day, 3))
        assertTrue(FeedWithWatering.isDue(listOf(fed, log("b", 2, CareKind.Watered), log("c", 1, CareKind.ToppedUp)), day, 3))
        assertTrue(FeedWithWatering.isDue(listOf(fed), day, null))
    }
}
