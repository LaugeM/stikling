package app.stikling.core.today

import app.stikling.core.goldenVectors
import app.stikling.core.model.PestCase
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class ProblemWritesGoldenVectorsTest {
    private val zone = UtcOffset(hours = 1).asTimeZone()
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private fun JsonObject.value(key: String) = getValue(key).jsonPrimitive.contentOrNull
    private fun JsonObject.day(key: String) = value(key)?.let(LocalDate::parse)
    private fun JsonObject.strings(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun openCasesAndWritesMatchTheRecordsMadeByCore() {
        val vectors = wireJson.parseToJsonElement(goldenVectors("problem-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(vectors.size >= 40)
        for (vector in vectors) {
            val name = vector.jsonObject.value("name")!!
            val data = vector.jsonObject.getValue("input").jsonObject
            val action = data.value("action")!!
            val expected = vector.jsonObject.getValue("expected")
            val day = data.day("day")!!
            if (action == "describe") {
                val reader = RecordReader(zone)
                val cases = data.getValue("casesToRead").jsonArray.map { row ->
                    val raw = row.jsonObject
                    // The reader normally drops tombstones. Keep one here to exercise Describe itself.
                    val live = checkNotNull(reader.decode<PestCase>(JsonObject(raw - "deletedAt")))
                    live.copy(deletedAt = raw.value("deletedAt")?.let(Instant::parse))
                }
                val views = PestService.describe(TodayData(pestCases = cases), day, "en")
                assertEquals(expected, JsonArray(views.map {
                    buildJsonObject { put("id", it.case.id); put("nextDue", it.nextDue?.let { d -> JsonPrimitive(d.toString()) } ?: JsonNull)
                        put("cleanDays", it.cleanDays?.let(::JsonPrimitive) ?: JsonNull) }
                }), name)
                continue
            }
            val pest = action == "treat" || action == "check"
            val source = RawRecord.read(space, if (pest) "pestCases" else "problems", data.getValue("source").toString())
            val before = source.json
            var idIndex = 0
            val ids = data.strings("newIds")
            // The C# records contain typed GUIDs; their wire spelling is lowercase regardless of input casing.
            val context = WriteContext(space, Instant.parse(data.value("now")!!), zone, data.value("personId")?.uppercase()) {
                ids[idIndex++].uppercase()
            }
            val role = enumValueOf<CollectionRole>(data.value("role")!!)
            fun run(): List<RecordWrite> = when (action) {
                "treat", "check" -> listOf(ProblemWrites.log(source, context, role,
                    if (action == "check") CaseLogKind.Checked else CaseLogKind.Treated, day,
                    data.value("note"), data.value("what"), data.day("due"), data["eatingWait"]?.jsonPrimitive?.intOrNull))
                "update" -> ProblemWrites.addUpdate(source, context, role, day, data.value("trend")?.let { enumValueOf<UpdateTrend>(it) },
                    data.strings("did").map { enumValueOf<UpdateAction>(it) }, data.value("note"), data.day("due"), data.strings("photos"))
                "close" -> ProblemWrites.close(source, context, role, day, enumValueOf<CloseOutcome>(data.value("outcome")!!))
                else -> error("Unknown action: " + action)
            }
            val expect = expected.jsonObject
            if (!expect.getValue("accepted").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(name) { run() }
                assertEquals(0, idIndex, name)
            } else {
                val writes = run()
                val want = expect.getValue("writes").jsonArray
                assertEquals(want.size, writes.size, name)
                var parentAfter = source
                writes.forEachIndexed { index, write ->
                    val record = when (write) {
                        is RecordWrite.New -> write.record
                        is RecordWrite.Edit -> {
                            assertEquals(source.key, write.key, name)
                            source.edit(write.edits).also { parentAfter = it }
                        }
                    }
                    val row = want[index].jsonObject
                    val expectedRecord = row.getValue("record").jsonObject
                    assertEquals(space, record.key.space, name)
                    assertEquals(row.value("kind"), record.key.kind, name)
                    assertEquals(expectedRecord, record.data, name)
                    if (write is RecordWrite.New) assertEquals(expectedRecord.keys.toList(), record.data.keys.toList(), name)
                }
                assertEquals(expect.getValue("parentAfter"), parentAfter.data, name)
            }
            assertEquals(before, source.json, name)
        }
    }

    @Test
    fun aCaseFromAnotherCollectionIsNeverWritten() {
        val parent = RawRecord.read(space, "pestCases", """{"id":"abcdef00-1234-4567-89ab-000000000022","status":"Active"}""")
        val context = WriteContext(RecordSpace(RecordOwner.Collection, "different"), Instant.parse("2026-01-03T03:00:00Z"),
            zone, null) { error("Refused writes do not allocate an id.") }
        assertFailsWith<IllegalArgumentException> {
            ProblemWrites.log(parent, context, CollectionRole.Editor, CaseLogKind.Checked, LocalDate(2026, 1, 3))
        }
    }

    private fun atNoon() = WriteContext(space, Instant.parse("2026-01-15T12:00:00Z"), zone, null) {
        "abcdef00-1234-4567-89ab-000000000101"
    }

    @Test
    fun aProblemWithTwoSpellingsIsClosedInBoth() {
        val source = RawRecord.read(space, "problems", """{"id":"abcdef00-1234-4567-89ab-000000000022",
            "subjectId":"abcdef00-1234-4567-89ab-000000000001","startedOn":"2026-01-03","signs":["YellowLeaves"],
            "closedOn":null,"ClosedOn":null,"outcome":null,"Outcome":null,"updatedAt":"2026-01-03T09:00:00+00:00"}""")
        val writes = ProblemWrites.close(source, atNoon(), CollectionRole.Editor, LocalDate(2026, 1, 15), CloseOutcome.GotBetter)
        val after = source.edit(writes.filterIsInstance<RecordWrite.Edit>().single().edits).data
        assertEquals(JsonPrimitive("2026-01-15"), after["ClosedOn"])
        assertEquals(JsonPrimitive("GotBetter"), after["Outcome"])
        assertEquals(JsonPrimitive("2026-01-15"), after["closedOn"])
    }

    @Test
    fun aCaseWithTwoSpellingsIsResolvedInTheOneThatIsRead() {
        val source = RawRecord.read(space, "pestCases", """{"id":"abcdef00-1234-4567-89ab-000000000022",
            "startedOn":"2026-01-03","status":"Active","Status":"Active","updatedAt":"2026-01-03T09:00:00+00:00"}""")
        val write = CaseWrites.resolve(source, atNoon(), CollectionRole.Editor) as RecordWrite.Edit
        val after = source.edit(write.edits).data
        assertEquals(PestCaseStatus.Resolved, RecordReader(zone).decode<PestCase>(after)?.status)
    }

    @Test
    fun aPhotoLineLinkedInAnotherLetterCaseIsUnlinkedFromARemovedTreatment() {
        val case = "abcdef00-1234-4567-89ab-000000000022"
        val treatment = RawRecord.read(space, "pestTreatments", """{"id":"abcdef00-1234-4567-89ab-000000000033",
            "caseId":"$case","updatedAt":"2026-01-03T09:00:00+00:00"}""")
        val line = RawRecord.read(space, "timeline", """{"id":"abcdef00-1234-4567-89ab-000000000044",
            "subjectId":"abcdef00-1234-4567-89ab-000000000001","subjectType":"Plant","kind":"Event","event":"Pest",
            "pestCaseId":null,"PestCaseId":"$case","pestTreatmentId":"${treatment.key.id}",
            "photoIds":["abcdef00-1234-4567-89ab-000000000055"],"updatedAt":"2026-01-03T09:00:00+00:00"}""")

        val edit = CaseWrites.removeTreatment(treatment, atNoon(), CollectionRole.Editor, listOf(line))
            .filterIsInstance<RecordWrite.Edit>().single { it.key == line.key }
        val after = line.edit(edit.edits).data

        assertEquals(JsonNull, after["PestCaseId"])
        assertEquals(JsonNull, after["pestCaseId"])
    }

    @Test
    fun anOffsetLessStampIsReadInTheContextZone() {
        // Copenhagen is an hour ahead of UTC in January, so the stored text reads as 09:00 there.
        // The clock is two minutes before the UTC reading, so it is less than a day behind, and without
        // the zone the stamp would advance one tick past 10:00 instead of taking the clock.
        val source = RawRecord.read(space, "problems", """{"id":"abcdef00-1234-4567-89ab-000000000022",
            "subjectId":"abcdef00-1234-4567-89ab-000000000001","subjectType":"Plant","startedOn":"2026-01-03",
            "signs":["YellowLeaves"],"createdAt":"2026-01-03T09:00:00+00:00",
            "updatedAt":"2026-01-15T10:00:00","deletedAt":null}""")
        val copenhagen = WriteContext(space, Instant.parse("2026-01-15T09:58:00Z"), TimeZone.of("+01:00"),
            "abcdef00-1234-4567-89ab-000000000007") { "abcdef00-1234-4567-89ab-000000000101" }
        val writes = ProblemWrites.close(source, copenhagen, CollectionRole.Editor, LocalDate(2026, 1, 15), CloseOutcome.GotBetter)
        val edit = writes.filterIsInstance<RecordWrite.Edit>().single()
        val after = source.edit(edit.edits).data
        assertEquals(JsonPrimitive("2026-01-15T09:58:00+00:00"), after["updatedAt"])
    }
}
