package app.stikling.core.care

import app.stikling.core.goldenVectors
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.hasValue
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Instant

/** Runs tests/golden-vectors/away-writes.json: each change must write what Stikling.Core writes. */
class AwayWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "collection")
    private val zone = TimeZone.UTC
    private val kind = "awayStretches"

    private fun JsonObject.value(key: String) = getValue(key).jsonPrimitive.contentOrNull

    @Test
    fun comingBackDoesNotShortenATripAlreadyDeletedOnAnotherDevice() {
        val trip = away(31, """"from":"2026-12-16","until":"2026-12-21","kind":"Away","deletedAt":null,"DeletedAt":"2026-12-17T10:00:00Z"""")
        assertTrue(AwayWrites.imBack(listOf(trip), LocalDate(2026, 12, 18), today(), CollectionRole.Editor).isEmpty())
        assertTrue(AwayWrites.delete(trip, today(), CollectionRole.Editor).isEmpty())
    }

    @Test
    fun comingBackShortensEverySpellingOfTheEndDate() {
        val trip = away(31, """"from":"2026-12-16","until":"2026-12-17","Until":"2026-12-21","kind":"Away","other":7""")
        val change = AwayWrites.imBack(listOf(trip), LocalDate(2026, 12, 18), today(), CollectionRole.Editor)
        val result = trip.edit((change.single() as RecordWrite.Edit).edits).data
        assertEquals(JsonPrimitive("2026-12-18"), result["until"])
        assertEquals(JsonPrimitive("2026-12-18"), result["Until"])
        assertEquals(JsonPrimitive(7), result["other"])
    }

    @Test
    fun comingBackRefusesAStretchWithAConflictingIdentity() {
        val trip = away(31, """"Id":"abcdef00-1234-4567-89ab-000000000032","from":"2026-12-16","until":"2026-12-21","kind":"Away","deletedAt":null""")
        val unrelatedTrip = away(32, """"from":"2027-01-03","until":"2027-01-10","kind":"Away","deletedAt":null""")

        // The last matching Id describes a different record; a trip in January must not be changed.
        assertFailsWith<IllegalArgumentException> {
            AwayWrites.imBack(listOf(trip, unrelatedTrip), LocalDate(2026, 12, 18), today(), CollectionRole.Editor)
        }
    }

    @Test
    fun comingBackLeavesAConflictingIdentityAloneWhenThatStretchIsNotOnNow() {
        val trip = away(31, """"from":"2026-12-16","until":"2026-12-21","kind":"Away"""")
        val other = away(32, """"Id":"abcdef00-1234-4567-89ab-000000000031","from":"2027-01-03","until":"2027-01-10","kind":"Away"""")

        val writes = AwayWrites.imBack(listOf(trip, other), LocalDate(2026, 12, 18), today(), CollectionRole.Editor)

        assertEquals(listOf(trip.key), writes.map { (it as RecordWrite.Edit).key })
    }

    @Test
    fun comingBackIsNotStoppedByAnEndedStretchWithAConflictingIdentity() {
        val ended = away(31, """"Id":"abcdef00-1234-4567-89ab-000000000039","from":"2026-12-10","until":"2026-12-17","kind":"Away"""")
        val trip = away(32, """"from":"2026-12-17","until":"2026-12-21","kind":"Away"""")

        val writes = AwayWrites.imBack(listOf(ended, trip), LocalDate(2026, 12, 18), today(), CollectionRole.Editor)

        assertEquals(listOf(trip.key), writes.map { (it as RecordWrite.Edit).key })
    }

    @Test
    fun everyWriteSaysTheSameInEverySpelling() {
        // The pages read the last spelling and sync the exact name. Here the exact one is ahead of the clock.
        val raw = RawRecord.read(space, kind,
            """{"id":"abcdef00-1234-4567-89ab-000000000031","from":"2026-12-18","From":"2026-12-18","until":"2026-12-21",
                "Until":"2026-12-21","kind":"Away","Kind":"Away","createdAt":"2026-12-08T07:15:42Z",
                "updatedAt":"2026-12-18T07:17:00Z","UpdatedAt":"2026-12-10T10:00:00Z","deletedAt":null,"DeletedAt":null}""")
        val next = JsonPrimitive("2026-12-18T07:17:00.0000001+00:00")
        fun after(write: RecordWrite) = raw.edit((write as RecordWrite.Edit).edits).data
        fun JsonObject.both(name: String) = listOf(this[name], this[name.replaceFirstChar(Char::uppercase)])

        val edited = after(AwayWrites.edit(raw, LocalDate(2026, 12, 19), LocalDate(2026, 12, 25), AwayKind.Quiet,
            today(), CollectionRole.Editor))
        assertEquals(List(2) { JsonPrimitive("2026-12-19") }, edited.both("from"))
        assertEquals(List(2) { JsonPrimitive("2026-12-25") }, edited.both("until"))
        assertEquals(List(2) { JsonPrimitive("Quiet") }, edited.both("kind"))
        assertEquals(List(2) { next }, edited.both("updatedAt"))

        val deleted = after(AwayWrites.delete(raw, today(), CollectionRole.Editor).single())
        assertEquals(List(2) { next }, deleted.both("updatedAt"))
        assertEquals(List(2) { next }, deleted.both("deletedAt"))

        // Back on the day of leaving, so the trip is left with no days and goes
        val back = after(AwayWrites.imBack(listOf(raw), LocalDate(2026, 12, 18), today(), CollectionRole.Editor).single())
        assertEquals(List(2) { JsonPrimitive("2026-12-18") }, back.both("until"))
        assertEquals(List(2) { next }, back.both("updatedAt"))
        assertEquals(List(2) { next }, back.both("deletedAt"))
    }

    @Test
    fun aStretchThatIsShownIsNotLeftDeletedInAnotherSpelling() {
        val raw = away(31, """"from":"2026-12-16","until":"2026-12-21","deletedAt":"2026-12-17T10:00:00Z","DeletedAt":null""")
        val writes = AwayWrites.imBack(listOf(raw), LocalDate(2026, 12, 18), today(), CollectionRole.Editor) +
            AwayWrites.edit(raw, LocalDate(2026, 12, 17), LocalDate(2026, 12, 21), AwayKind.Away, today(), CollectionRole.Editor)
        assertEquals(2, writes.size)
        for (write in writes) {
            val after = raw.edit((write as RecordWrite.Edit).edits).data
            assertEquals(listOf<JsonElement?>(JsonNull, JsonNull), listOf(after["deletedAt"], after["DeletedAt"]))
        }
    }

    @Test
    fun aDeleteStoredOnlyInAnotherSpellingGetsTheExactNameToo() {
        val raw = RawRecord.read(space, kind,
            """{"id":"abcdef00-1234-4567-89ab-000000000031","from":"2026-12-16","until":"2026-12-21",
                "UpdatedAt":"2026-12-10T10:00:00Z","DeletedAt":null}""")
        val gone = raw.edit((AwayWrites.delete(raw, today(), CollectionRole.Editor).single() as RecordWrite.Edit).edits).data
        assertEquals(JsonPrimitive("2026-12-18T07:15:42.1234567+00:00"), gone["deletedAt"])
        assertEquals(setOf(gone["deletedAt"]), setOf(gone["DeletedAt"], gone["updatedAt"], gone["UpdatedAt"]))
    }

    @Test
    fun aStretchIsReadByTheLastSpellingOfItsFields() {
        val reader = RecordReader(zone)
        val moved = away(31, """"from":"2026-12-16","From":"2026-12-17","until":"2026-12-20","Until":"2026-12-21","Kind":"Quiet"""")
        val gone = away(32, """"from":"2026-12-16","until":"2026-12-21","deletedAt":null,"DeletedAt":"2026-12-17T10:00:00Z"""")

        val read = reader.decode<AwayStretch>(moved.data)!!
        assertEquals(LocalDate(2026, 12, 17), read.from)
        assertEquals(LocalDate(2026, 12, 21), read.until)
        assertEquals(AwayKind.Quiet, read.kind)
        assertNull(reader.decode<AwayStretch>(gone.data))
    }

    @Test
    fun comingBackAcceptsTwoSpellingsOfTheSameGuid() {
        val trip = away(31, """"Id":"ABCDEF00-1234-4567-89AB-000000000031","from":"2026-12-16","until":"2026-12-17","Until":"2026-12-21","kind":"Away","other":7""")
        val change = AwayWrites.imBack(listOf(trip), LocalDate(2026, 12, 18), today(), CollectionRole.Editor)
        val edit = change.single() as RecordWrite.Edit

        assertEquals(trip.key, edit.key)
        val result = trip.edit(edit.edits).data
        assertEquals(JsonPrimitive("abcdef00-1234-4567-89ab-000000000031"), result["id"])
        assertEquals(JsonPrimitive("ABCDEF00-1234-4567-89AB-000000000031"), result["Id"])
        assertEquals(JsonPrimitive("2026-12-18"), result["until"])
        assertEquals(JsonPrimitive("2026-12-18"), result["Until"])
        assertEquals(JsonPrimitive(7), result["other"])
    }

    @Test
    fun everyCaseWritesWhatCoreWrites() {
        val vectors = wireJson.parseToJsonElement(goldenVectors("away-writes"))
            .jsonObject.getValue("cases").jsonArray
        assertTrue(vectors.size >= 20)
        for (vector in vectors) {
            val case = vector.jsonObject
            val name = case.value("name")!!
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            val action = input.value("action")!!
            val role = enumValueOf<CollectionRole>(input.value("role")!!)
            val now = Instant.parse(input.value("now")!!)
            val personId = input.value("personId")
            val ids = input.getValue("newIds").jsonArray.map { it.jsonPrimitive.content }
            var idIndex = 0
            val stored = input.getValue("stored").jsonObject.getValue("awayStretches").jsonArray
                .map { RawRecord.read(space, kind, it.toString()) }
            val context = WriteContext(space, now, zone, personId) { ids[idIndex++] }

            val expectAccepted = expected.getValue("accepted").jsonPrimitive.boolean
            val expectWrites = expected.getValue("writes").jsonArray

            // The page offers the action only to a role that may send the kind, and loads
            // non-deleted stretches for edit and delete
            val first = stored.firstOrNull()?.json ?: "{}"
            val maySend = HelperSync.maySend(kind, first, personId.orEmpty(), role)
            val live = stored.filter { !it.data.hasValue("deletedAt") }
            val attempted = maySend && when (action) {
                "create", "imBack" -> true
                "edit", "delete" -> live.isNotEmpty()
                else -> fail("$name: unknown action $action")
            }

            if (!attempted) {
                assertFalse(expectAccepted, name)
                assertEquals(0, expectWrites.size, name)
                assertEquals(0, idIndex, "$name: no new id was used")
                continue
            }

            val writes: List<RecordWrite> = try {
                when (action) {
                    "create" -> listOf(AwayWrites.create(
                        LocalDate.parse(input.value("from")!!),
                        LocalDate.parse(input.value("until")!!),
                        enumValueOf<AwayKind>(input.value("kind")!!),
                        context, role))
                    "edit" -> listOf(AwayWrites.edit(
                        live.first(),
                        LocalDate.parse(input.value("from")!!),
                        LocalDate.parse(input.value("until")!!),
                        enumValueOf<AwayKind>(input.value("kind")!!),
                        context, role))
                    "delete" -> AwayWrites.delete(live.first(), context, role)
                    "imBack" -> AwayWrites.imBack(
                        stored,
                        LocalDate.parse(input.value("today")!!),
                        context, role)
                    else -> fail("$name: unknown action $action")
                }
            } catch (e: IllegalArgumentException) {
                assertFalse(expectAccepted, "$name: expected refusal, got ${e.message}")
                assertEquals(0, expectWrites.size, name)
                assertEquals(0, idIndex, "$name: no new id was used")
                continue
            }

            assertTrue(expectAccepted, name)
            assertEquals(expectWrites.size, writes.size, name)
            val byId = stored.associateBy { it.key.id }
            writes.forEachIndexed { index, write ->
                val record = when (write) {
                    is RecordWrite.New -> write.record
                    is RecordWrite.Edit -> {
                        val original = byId[write.key.id] ?: fail("$name: no stored record ${write.key.id}")
                        original.edit(write.edits)
                    }
                }
                val row = expectWrites[index].jsonObject
                assertEquals(kind, row.value("kind"), name)
                val expectedRecord = row.getValue("record").jsonObject
                assertEquals(expectedRecord, record.data, name)
                if (write is RecordWrite.New)
                    assertEquals(expectedRecord.keys.toList(), record.data.keys.toList(), "$name: field order")
            }
            assertEquals(ids.size, idIndex, "$name: every new id was used")
        }
    }

    private fun away(n: Int, fields: String) = RawRecord.read(
        space, kind,
        """{"id":"abcdef00-1234-4567-89ab-0000000000$n",$fields,"createdAt":"2026-12-08T07:15:42.1234567+00:00","updatedAt":"2026-12-08T07:15:42.1234567+00:00"}""",
    )

    private fun today() = WriteContext(space, Instant.parse("2026-12-18T07:15:42.1234567Z"), zone,
        "abcdef00-1234-4567-89ab-000000000007") { error("These writes allocate no id.") }

    @Test
    fun editRefusesAStretchOfAnUnknownKind() {
        val raw = away(31, """"from":"2026-12-16","until":"2026-12-21","kind":"Fortnight","deletedAt":null""")
        assertFailsWith<IllegalArgumentException> {
            AwayWrites.edit(raw, LocalDate(2026, 12, 17), LocalDate(2026, 12, 20), AwayKind.Away,
                today(), CollectionRole.Editor)
        }
    }

    @Test
    fun imBackEndsTheStretchesItCanReadAndLeavesTheRest() {
        val stored = listOf(
            away(31, """"from":"2026-12-16","until":"2026-12-21","kind":"Fortnight","deletedAt":null"""),
            away(32, """"from":"2026-12-16","until":"2026-12-21","kind":"Fortnight","deletedAt":"2026-12-09T07:15:42+00:00""""),
            away(33, """"from":"2026-12-01","until":"2026-12-05","kind":"Fortnight","deletedAt":null"""),
            away(34, """"from":"soon","until":"2026-12-21","kind":"Away","deletedAt":null"""),
            away(35, """"from":"2026-12-16","until":"2026-12-22","kind":"Away","deletedAt":null"""),
        )

        val writes = AwayWrites.imBack(stored, LocalDate(2026, 12, 18), today(), CollectionRole.Editor)

        assertEquals(stored[4].key, (writes.single() as RecordWrite.Edit).key)
    }

    @Test
    fun aKindInAnyLetterCaseIsReadAsTheWebReadsIt() {
        val raw = away(31, """"from":"2026-12-16","until":"2026-12-21","kind":"qUIET","deletedAt":null""")

        val back = AwayWrites.imBack(listOf(raw), LocalDate(2026, 12, 18), today(), CollectionRole.Editor)
        assertEquals(JsonPrimitive("2026-12-18"), raw.edit((back.single() as RecordWrite.Edit).edits).data["until"])

        fun kindAfter(picked: AwayKind) = raw.edit(AwayWrites.edit(raw, LocalDate(2026, 12, 16), LocalDate(2026, 12, 22),
            picked, today(), CollectionRole.Editor).edits).data["kind"]
        // The same kind is left as it was written
        assertEquals(JsonPrimitive("qUIET"), kindAfter(AwayKind.Quiet))
        assertEquals(JsonPrimitive("Away"), kindAfter(AwayKind.Away))
    }

    @Test
    fun aStretchFromAnotherCollectionIsNeverWritten() {
        val raw = RawRecord.read(space, kind,
            """{"id":"abcdef00-1234-4567-89ab-000000000031","from":"2026-12-16","until":"2026-12-21","kind":"Away","createdAt":"2026-12-08T07:15:42.1234567+00:00","updatedAt":"2026-12-08T07:15:42.1234567+00:00","deletedAt":null}""")
        val context = WriteContext(RecordSpace(RecordOwner.Collection, "different"),
            Instant.parse("2026-12-18T07:15:42.1234567Z"), zone, null) { error("Refused writes do not allocate an id.") }
        assertFailsWith<IllegalArgumentException> {
            AwayWrites.edit(raw, LocalDate(2026, 12, 17), LocalDate(2026, 12, 20), AwayKind.Away,
                context, CollectionRole.Editor)
        }
        assertFailsWith<IllegalArgumentException> {
            AwayWrites.delete(raw, context, CollectionRole.Editor)
        }
    }

    @Test
    fun anOffsetLessStampIsReadInTheContextZone() {
        // Copenhagen is an hour ahead of UTC in January, so the stored text reads as 09:00 there.
        // The clock is two minutes before the UTC reading, inside the five-minute skew, so without
        // the zone the stamp would advance one tick past 10:00 instead of taking the clock.
        val raw = RawRecord.read(space, kind,
            """{"id":"abcdef00-1234-4567-89ab-000000000031","from":"2026-01-10","until":"2026-01-20","kind":"Away",
                "createdAt":"2026-01-08T09:00:00+00:00","updatedAt":"2026-01-15T10:00:00","deletedAt":null}""")
        val copenhagen = WriteContext(space, Instant.parse("2026-01-15T09:58:00Z"), TimeZone.of("+01:00"),
            "abcdef00-1234-4567-89ab-000000000007") { error("A delete allocates no id.") }
        val edit = AwayWrites.delete(raw, copenhagen, CollectionRole.Editor).single() as RecordWrite.Edit
        val after = raw.edit(edit.edits).data
        assertEquals(JsonPrimitive("2026-01-15T09:58:00.0000000+00:00"), after["updatedAt"])
        assertEquals(after["updatedAt"], after["deletedAt"])
    }
}
