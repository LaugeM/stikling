package app.stikling.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.jsonObject

class SyncRulesTest {
    private val zone = TimeZone.UTC
    private val id = "a0000000-0000-0000-0000-000000000001"
    private val other = "70000000-0000-0000-0000-000000000002"
    private val time = "2026-11-01T12:00:00.1234567Z"
    private val now = Instant.parse(time)

    private fun record(at: String = time, data: String = "null") =
        """{"id":"$id","updatedAt":"$at","data":$data}"""

    @Test
    fun stampsKeepDotNetTicksAndNormaliseGuids() {
        val raw = record("2026-11-01T13:00:00.1234567999999999+01:00").replace(id, id.uppercase())
        assertEquals(RecordStamp(id, now, null), RecordStamp.read(raw, zone))
        assertEquals(Instant.parse("2026-11-01T12:00:00Z"), timestamp("2026-11-01T13:00+01", zone))
        assertTrue(SyncRules.replaces(record("2026-11-01T12:00:00.1234568Z", "0"), record(data = "9"), zone))
        assertFalse(SyncRules.replaces(record("2026-11-01T12:00:00.1234566Z", "9"), record(data = "0"), zone))
    }

    @Test
    fun readsATimeWithoutAnOffsetInTheGivenZone() {
        val east = UtcOffset(hours = 2).asTimeZone()
        assertEquals(Instant.parse("2026-11-01T12:00:00Z"), timestamp("2026-11-01T12:00:00", zone))
        assertEquals(Instant.parse("2026-11-01T10:00:00Z"), timestamp("2026-11-01T12:00:00", east))
        assertEquals(Instant.parse("2026-06-30T22:00:00Z"), timestamp("2026-07-01", east))
        assertEquals(Instant.parse("2026-11-01T12:00:00Z"), timestamp("2026-11-01T12:00:00Z", east))
        val later = record("2026-11-01T12:30:00")
        val earlier = record("2026-11-01T12:00:00Z")
        assertTrue(SyncRules.replaces(later, earlier, zone))
        assertFalse(SyncRules.replaces(later, earlier, east))
    }

    @Test
    fun rejectsMissingOrInvalidStamps() {
        for (invalid in listOf(
            "0000-01-01T00:00:00Z", "0001-01-01T00:00:00+01:00", "9999-12-31T23:59:59-01:00",
            "2026-11-01T12:00:00.", "2026-11-01T12:00:00+13:60", "2026-02-29", "2026-11-01T24:00:00Z", "2026-11-01T12:00:60Z", "2026-11-01T12:00+14:01",
            "2026-11-01T12:00:00.12345678901234567Z", "2026-11-01 12:00:00Z", "2026-11-01T12:00:00z",
        )) assertNull(RecordStamp.read(record(invalid), zone), invalid)
        for (invalid in listOf(
            "{", "null", "[]", "{}", record().replace(id, id.replace("-", "")), record().replace(id, "{$id}"),
            record().replace(id, "00000000-0000-0000-0000-000000000000"), record().replace("updatedAt", "UpdatedAt"),
            record().replace(""""data":null""", """"deletedAt":42"""),
        )) assertNull(RecordStamp.read(invalid, zone), invalid)
        assertNotNull(RecordStamp.read(record("2024-02-29T12:00:00+14:00"), zone))
        assertNotNull(RecordStamp.read(record("2026-11-01T12:00:00.Z"), zone))
    }

    @Test
    fun recordDepthIncludesTheRootObject() {
        fun nested(count: Int) = record(data = "[".repeat(count) + "0" + "]".repeat(count))
        assertNotNull(RecordStamp.read(nested(63), zone))
        assertNull(RecordStamp.read(nested(64), zone))
    }

    @Test
    fun tiesUseTheCanonicalJsonNotTheDecodedNumberOrTheRawOrder() {
        val first = record(data = """[{"b":"\u0065","a":0,"a":1},true,null]""")
        val second = record(data = """[ { "a" : 1, "b" : "e" }, true, null ]""")
        assertFalse(SyncRules.replaces(first, second, zone))
        assertFalse(SyncRules.replaces(second, first, zone))
        assertTrue(SyncRules.replaces(record(data = "9"), record(data = "10"), zone))
        assertTrue(SyncRules.replaces(record(data = "[2,1]"), record(data = "[1,2]"), zone))
        assertTrue(SyncRules.replaces(record(data = "1.0"), record(data = "1"), zone))
        assertTrue(SyncRules.replaces(record("2026-11-01T13:00:00.1234567+01:00"), record(), zone))
    }

    @Test
    fun onlyBooleanTrueMarksAnInferredContainer() {
        assertEquals(10, SyncRules.containerCount(wireJson.parseToJsonElement("""{"forPropagation":true,"owned":10}""").jsonObject))
        assertNull(SyncRules.containerCount(wireJson.parseToJsonElement("""{"forPropagation":"true","owned":10}""").jsonObject))
    }

    @Test
    fun halvesOfSurrogatePairsAreRepairedInTheTextAndNothingElseIs() {
        for ((json, expected) in listOf(
            """{"\ud800":1,"\udC00":"\ud800\ud83c\udf31"}""" to """{"\ufffd":1,"\ufffd":"\ufffd\ud83c\udf31"}""",
            """["\\ud800","\\\ud800","\ud800\\udc00"]""" to """["\\ud800","\\\ufffd","\ufffd\\udc00"]""",
            """["\ud800\n\udc00"]""" to """["\ufffd\n\ufffd"]""",
            // Made here, since the JavaScript compiler can write half a pair in a literal as a question mark.
            "[\"${Char(0xD800)}\",\"${Char(0xDF31)}x\"]" to """["\ufffd","\ufffdx"]""",
        )) {
            assertEquals(expected, repairedJson(json))
            assertEquals(expected, repairedJson(expected))
        }
        for (whole in listOf("""["🌱","\ud83c\udf31","\\ud800","\"\\\u0000\uffff"]""", "[\"\\ud83c${Char(0xDF31)}\"]")) {
            assertTrue(repairedJson(whole) === whole)
        }
    }

    @Test
    fun canonicalEncoderMatchesUtf8JsonWriter() {
        val raw = """{"æ":-0,"<":"\"&'+>/\u0060\\\b\t\n\f\r\u001b\u007f🚲","a":[2E-006,1.00,1e+0004]}"""
        val expected = """{"\u003C":"\u0022\u0026\u0027\u002B\u003E/\u0060\\\b\t\n\f\r\u001B\u007F\uD83D\uDEB2","a":[2E-006,1.00,1e+0004],"\u00E6":-0}"""
        assertEquals(expected, canonical(wireJson.parseToJsonElement(raw)))
        val ordered = """{"\uD800\uDC00":1,"\uE000":2}"""
        assertEquals(ordered, canonical(wireJson.parseToJsonElement("""{"\uE000":2,"𐀀":1}""")))
    }

    @Test
    fun limitsCountUtf16UnitsAndAllowExactlyOneDayAhead() {
        assertEquals(500, SyncRules.BATCH_SIZE)
        assertNull(SyncRules.problem(record("2026-11-02T12:00:00.1234567Z"), now, zone))
        assertEquals(
            "The record was changed in the future. Check the date and time on the device.",
            SyncRules.problem(record("2026-11-02T12:00:00.1234568Z"), now, zone),
        )
        val small = record(data = "\"🚲\"")
        val exact = small.replace("🚲", "🚲" + "x".repeat(100_000 - small.length))
        assertNull(SyncRules.problem("\n $exact\t", now, zone))
        assertEquals(
            "A record can be at most 100000 characters of JSON.",
            SyncRules.problem(exact.replace("🚲", "🚲x"), now, zone),
        )
        assertEquals(
            "A record needs to be an object with an id and an updatedAt.",
            SyncRules.problem(exact.replace("updatedAt", "UpdatedAtX"), now, zone),
        )
    }

    @Test
    fun serverProjectionDropsPrivateFieldsExceptOnActualMergeKinds() {
        val deleted = """{"id":"$id","createdAt":null,"updatedAt":"$time","deletedAt":"$time","name":"Fern","mergedIntoId":"$other"}"""
        val expected = """{"id":"$id","updatedAt":"$time","deletedAt":"$time"}"""
        for (kind in listOf("plants", "Places", "anything")) {
            assertEquals(expected, SyncRules.asStored(kind, deleted, zone))
        }
        for (kind in listOf("places", "sellers")) {
            assertEquals(deleted, SyncRules.asStored(kind, deleted, zone))
            assertEquals(expected, SyncRules.asStored(kind, deleted.replace("\"$other\"", "null"), zone))
        }
        assertEquals(
            expected.replace("Z", "\\u002B00:00"),
            SyncRules.asStored("plants", deleted.replace("Z", "+00:00"), zone),
        )
        val live = record(data = """{ "future": "\u0061", "unknown": 2.00 }""")
        assertEquals(live, SyncRules.asStored("plants", live, zone))
    }

    @Test
    fun aRemovedOwnKindKeepsOnlyANameThatCanBeShown() {
        val stamps = """"id":"$id","updatedAt":"$time","deletedAt":"$time""""
        fun kept(fields: String) = SyncRules.asStored("ownCareKinds", """{$stamps,"color":1,$fields}""", zone)
        val named = """{$stamps,"name":"Fogged"}"""
        for (fields in listOf(
            """"name":"Fogged"""", """"NAME":"Fogged"""", """"name":"Misted","Name":"Fogged"""",
            """"name":"Misted","name":"Fogged"""", """"\ud800":1,"name":"Fogged"""",
        )) assertEquals(named, kept(fields), fields)
        for (fields in listOf(
            """"name":null""", """"name":"Misted","Name":null""", """"name":" \u00a0"""", """"name":42""",
            """"name":["Fogged"]""", """"name":"\ud800"""", """"name":"${"x".repeat(61)}"""", """"notes":"Fogged"""",
        )) assertEquals("{$stamps}", kept(fields), fields)
        assertEquals(named, SyncRules.asStored("ownMeasureKinds", named, zone))
        assertEquals("{$stamps}", SyncRules.asStored("ownFields", named, zone))

        // Without a name it wins the tie in either order, so the two never replace each other in turn
        assertTrue(SyncRules.replaces("{$stamps}", named, zone))
        assertFalse(SyncRules.replaces(named, "{$stamps}", zone))
        assertFalse(SyncRules.shouldApplyPull("{$stamps}", named, zone))
    }

    @Test
    fun pullPreservesLocalDetailsOnlyForTheSameDeletion() {
        val local = """{"id":"$id","updatedAt":"$time","deletedAt":"$time","nickname":"Fern"}"""
        val remote = SyncRules.asStored("plants", local, zone)
        assertTrue(SyncRules.replaces(remote, local, zone))
        assertFalse(SyncRules.shouldApplyPull(remote, local, zone))
        assertFalse(SyncRules.shouldApplyPull(remote.replace(time, "2026-11-01T14:00:00.1234567+02:00"), local, zone))
        assertTrue(SyncRules.shouldApplyPull(remote.replace(time, "2026-11-01T12:00:00.1234568Z"), local, zone))
        assertTrue(SyncRules.shouldApplyPull(remote, null, zone))
        assertFalse(SyncRules.shouldApplyPull(remote, local.replace(id, other), zone))
        assertFalse(SyncRules.shouldApplyPull("[]", null, zone))
    }

    @Test
    fun helperChecksTheOriginalTopLevelNamesAndCreator() {
        fun canSend(fields: String) = HelperSync.maySend(
            "timeline", """{"createdBy":"$id",$fields}""", id.uppercase(), CollectionRole.Helper,
        )
        assertTrue(canSend(""""kind":"Note","meta":{"kind":"Change"}"""))
        assertTrue(canSend(""""kind":"Note","Kind":"Change""""))
        assertTrue(canSend(""""deletedAt":"$time""""))
        assertFalse(canSend(""""kind":"Note","kind":"Note""""))
        assertFalse(canSend(""""kind":"Change","\u006Bind":"Note""""))
        assertFalse(canSend(""""Kind":"Change","kind":"Note""""))
        assertFalse(canSend(""""kind":null,"deletedAt":"$time""""))
        assertFalse(canSend(""""kind":"Note","createdBy":"$other""""))
        assertFalse(HelperSync.maySend("photos", "[]", id, CollectionRole.Helper))
        assertFalse(HelperSync.maySend("photos", """{"createdBy":"$id"}""", id, CollectionRole.Viewer))
        assertTrue(HelperSync.maySend("unknown", "null", id, CollectionRole.Editor))
    }

    @Test
    fun onlyTheTwoWireRefusalsArePermanentHelperReasons() {
        assertTrue(HelperSync.isHelperReason("A helper can't change this kind of record."))
        assertTrue(HelperSync.isHelperReason("Only the person who added it can change it."))
        assertFalse(HelperSync.isHelperReason("Only the person who added it can change it"))
        assertFalse(HelperSync.isHelperReason(null))
    }

    @Test
    fun onlyCycleMembersCompeteAndGuidOrderingIsUnsigned() {
        val from = "00000000-0000-0000-0000-000000000001"
        val links = listOf(
            MergeLink(from, Instant.DISTANT_PAST, true, id),
            MergeLink(id.uppercase(), now, true, other),
            MergeLink(other, now, true, id),
        )
        assertEquals(other, MergeTargets(links).find(from))
        assertEquals(other, MergeTargets(links.reversed()).find(id))
        assertEquals(id, MergeTargets(links + MergeLink(id, now, false, other)).find(from))
        assertNull(MergeTargets(links.take(2)).find(from))
        assertNull(MergeTargets(links).find(null))
    }
}
