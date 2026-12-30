package app.stikling.core.today

import app.stikling.core.goldenVectors
import app.stikling.core.model.Pest
import app.stikling.core.model.PestCase
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.model.PestScope
import app.stikling.core.model.PestTreatment
import app.stikling.core.model.Plant
import app.stikling.core.model.Problem
import app.stikling.core.model.ProblemUpdate
import app.stikling.core.model.ProblemSign
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Instant

class CaseWritesGoldenVectorsTest {
    private val zone = UtcOffset(hours = 1).asTimeZone()
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val caseId = "abcdef00-1234-4567-89ab-000000000022"

    private fun JsonObject.value(key: String) = get(key)?.jsonPrimitive?.contentOrNull
    private fun JsonObject.day(key: String) = value(key)?.let(LocalDate::parse)
    private fun JsonObject.strings(key: String) = get(key)?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()

    /** The stored records of one case, and the ids the writes take. */
    private inner class World(input: JsonObject) {
        val records: Map<RecordKey, RawRecord> = input.getValue("stored").jsonObject.flatMap { (kind, rows) ->
            rows.jsonArray.map { RawRecord.read(space, kind, it.toString()) }
        }.associateBy { it.key }
        private val ids = input.strings("newIds")
        var taken = 0
        val context = WriteContext(
            space, Instant.parse(input.value("now")!!), zone, input.value("personId"),
        ) { ids[taken++] }

        fun of(kind: String) = records.values.filter { it.key.kind == kind }
        fun find(kind: String, id: String) = records.getValue(RecordKey(space, kind, id))
        val case get() = find("pestCases", caseId)
        val treatments get() = of("pestTreatments")
    }

    private fun form(args: JsonObject, from: CaseForm) = from.copy(
        status = args.value("status")?.let { PestCaseStatus.valueOf(it) } ?: from.status,
        plantIds = if ("plantIds" in args) args.strings("plantIds") else from.plantIds,
        foundOnPlantIds = if ("found" in args) args.strings("found") else from.foundOnPlantIds,
        intervalDays = args["intervalDays"]?.jsonPrimitive?.int ?: from.intervalDays,
        notes = args.value("notes") ?: from.notes,
        resolvedOn = from.resolvedOn.takeIf { (args.value("status") ?: from.status.name) == "Resolved" },
    )

    private fun stored(case: RawRecord): CaseForm {
        val data = case.data
        return CaseForm(
            Pest.valueOf(data.value("pest")!!), data.day("startedOn")!!, PestCaseStatus.valueOf(data.value("status")!!),
            data.day("resolvedOn"), PestScope.valueOf(data.value("scope")!!), data.value("placeId"),
            data.strings("plantIds"), data.strings("foundOnPlantIds"), data.getValue("intervalDays").jsonPrimitive.int,
            data.value("notes"),
        )
    }

    private fun run(action: String, world: World, args: JsonObject, day: LocalDate): List<RecordWrite> {
        val role = CollectionRole.Editor
        val context = world.context
        val knownPlants = setOf("abcdef00-1234-4567-89ab-000000000001", "abcdef00-1234-4567-89ab-000000000002")
        val lines = world.of("timeline")
        return when (action) {
            "treat" -> listOf(
                ProblemWrites.log(
                    world.case, context, role, CaseLogKind.Treated, args.day("occurred") ?: day,
                    note = args.value("note"), what = args.value("what"), nextDueOn = args.day("due"),
                    daysBeforeEating = args["eating"]?.jsonPrimitive?.intOrNull,
                    recipe = args.value("recipe")?.let { world.find("treatmentRecipes", it) },
                    release = args["release"]?.jsonPrimitive?.boolean == true,
                    step = args.value("step"), round = args["round"]?.jsonPrimitive?.intOrNull ?: 0,
                ),
            )
            "skip" -> listOf(
                CaseWrites.skip(world.case, context, role, args.value("step")!!, args.getValue("round").jsonPrimitive.int),
            )
            "trap" -> listOf(
                CaseWrites.trapCount(
                    world.case, context, role, LocalDate.fromEpochDays(day.toEpochDays() - 2), args["onTrap"]?.jsonPrimitive?.intOrNull,
                    args.getValue("newTrap").jsonPrimitive.boolean, args.value("note"),
                ),
            )
            "follow" -> listOf(
                CaseWrites.followPlan(
                    world.case, context, role, world.find("treatmentPlans", args.value("plan")!!), args.day("on")!!,
                ),
            )
            "stop" -> listOf(CaseWrites.stopPlan(world.case, context, role))
            "resolve" -> listOf(CaseWrites.resolve(world.case, context, role))
            "treatAgain" -> listOf(CaseWrites.treatAgain(world.case, context, role, world.treatments))
            "mark" -> CaseWrites.seen(
                world.case, context, role, listOf(args.value("plant")!!), emptyList(), lines, world.treatments,
            )
            "unmark" -> CaseWrites.seen(
                world.case, context, role, emptyList(), listOf(args.value("plant")!!), lines, world.treatments,
            )
            "remove" -> CaseWrites.removeTreatment(
                world.find("pestTreatments", args.value("treatment")!!), context, role, lines,
            )
            "delete" -> CaseWrites.deleteCase(world.case, context, role, world.of("pestTreatments"), lines)
            "open" -> CaseWrites.openCase(
                context, role,
                CaseForm(
                    Pest.valueOf(args.value("pest")!!), args.day("startedOn")!!, PestCaseStatus.Active, null,
                    PestScope.valueOf(args.value("scope")!!), args.value("placeId"), args.strings("plantIds"),
                    args.strings("found"), args.getValue("intervalDays").jsonPrimitive.int, args.value("notes"),
                ),
                knownPlants, args.value("plan")?.let { world.find("treatmentPlans", it) },
                args.value("photoPlant"), args.strings("photos"),
            )
            "edit" -> CaseWrites.editCase(
                world.case, context, role, form(args, stored(world.case)), knownPlants, lines, world.treatments,
            )
            "openProblem" -> {
                val plant = RawRecord.read(space, "plants", """{"id":"${args.value("plant")}"}""")
                ProblemWrites.open(
                    plant, context, role, day, args.strings("signs").map { ProblemSign.valueOf(it) },
                    args.value("note"), args.day("lookAgain"),
                )
            }
            "checkPlant" -> {
                val plant = RawRecord.read(space, "plants", """{"id":"${args.value("plant")}"}""")
                listOf(CaseWrites.checkPlant(plant, context, role, args.day("on")!!, args.value("note")))
            }
            "reopen" -> ProblemWrites.reopen(world.find("problems", "abcdef00-1234-4567-89ab-000000000080"), context, role)
            else -> error("Unknown action: $action")
        }
    }

    private fun describe(input: JsonObject, expected: JsonObject, name: String) {
        val reader = RecordReader(zone)
        val stored = input.getValue("stored").jsonObject
        val data = TodayData(
            plants = listOf(Plant("abcdef00-1234-4567-89ab-000000000001")),
            pestCases = stored.getValue("pestCases").jsonArray.mapNotNull { reader.decode<PestCase>(it.jsonObject) },
            pestTreatments = stored.getValue("pestTreatments").jsonArray
                .mapNotNull { reader.decode<PestTreatment>(it.jsonObject) },
        )
        val day = input.day("day")!!
        val view = PestService.describe(data, day, "en", closed = true).single()
        assertEquals(expected.day("nextDue"), view.nextDue, name)
        assertEquals(expected["daysUntilDue"]?.jsonPrimitive?.intOrNull, view.daysUntilDue, name)
        assertEquals(expected["cleanDays"]?.jsonPrimitive?.intOrNull, view.cleanDays, name)
        assertEquals(expected["stepNumber"]?.jsonPrimitive?.int, view.stepNumber, name)
        assertEquals(expected["stepCount"]?.jsonPrimitive?.int, view.stepCount, name)
        assertEquals(expected["plants"]?.jsonPrimitive?.int, view.plants.size, name)
        // Today only asks for the open ones
        assertEquals(data.pestCases.count { it.isOpen }, PestService.describe(data, day, "en").size, name)
    }

    @Test
    fun aResolvedCaseCannotReceiveAnotherTreatment() {
        val ctx = WriteContext(space, Instant.parse("2026-03-01T10:00:00Z"), zone, null) { caseId }
        val row = RawRecord.read(space, "pestCases", """{"id":"$caseId","Status":2,"PlanStartedOn":"2026-02-01"}""")
        assertTrue(!CaseWrites.planRunning(row.data))
        assertFailsWith<IllegalArgumentException> {
            ProblemWrites.log(row, ctx, CollectionRole.Editor, CaseLogKind.Checked, LocalDate(2026, 3, 1))
        }
    }

    @Test
    fun aCheckOfAPlantIsForAnEditorAndNotForTomorrow() {
        val ctx = WriteContext(space, Instant.parse("2026-03-01T10:00:00Z"), zone, null) { caseId }
        fun plant(more: String = "") = RawRecord.read(space, "plants", """{"id":"abcdef00-1234-4567-89ab-000000000001"$more}""")
        val today = LocalDate(2026, 3, 1)
        assertFailsWith<IllegalArgumentException> { CaseWrites.checkPlant(plant(), ctx, CollectionRole.Helper, today, null) }
        assertFailsWith<IllegalArgumentException> { CaseWrites.checkPlant(plant(), ctx, CollectionRole.Editor, LocalDate(2026, 3, 2), null) }
        assertFailsWith<IllegalArgumentException> {
            CaseWrites.checkPlant(plant(""","deletedAt":"2026-02-01T10:00:00Z"""), ctx, CollectionRole.Editor, today, null)
        }
    }

    @Test
    fun noSignsCannotBeRecordedAfterThePlantLeftTheCollection() {
        val ctx = WriteContext(space, Instant.parse("2026-03-01T10:00:00Z"), zone, null) { caseId }
        for (fields in listOf(
            """"status":"Active","Status":"Sold"""", """"livesElsewhere":true""",
            """"pottedWithPlantId":"abcdef00-1234-4567-89ab-000000000033"""",
        )) {
            val plant = RawRecord.read(space, "plants", """{"id":"abcdef00-1234-4567-89ab-000000000001",$fields}""")
            assertFailsWith<IllegalArgumentException>(fields) {
                CaseWrites.checkPlant(plant, ctx, CollectionRole.Editor, LocalDate(2026, 3, 1), "No signs")
            }
        }
    }

    @Test
    fun watchedCasesCanResumeAndResolvedCasesStayClosed() {
        val ctx = WriteContext(space, Instant.parse("2026-03-01T10:00:00Z"), zone, null) { error("Unexpected id") }
        fun case(status: String) = RawRecord.read(space, "pestCases", """{"id":"$caseId","Status":$status}""")
        for (status in listOf("1", "\"monitoring\"")) {
            val row = case(status)
            val write = CaseWrites.treatAgain(row, ctx, CollectionRole.Editor, emptyList()) as RecordWrite.Edit
            assertEquals(PestCaseStatus.Active, RecordReader(zone).decode<PestCase>(row.editToSave(write.edits).data)?.status)
        }
        assertFailsWith<IllegalArgumentException> { CaseWrites.resolve(case("2"), ctx, CollectionRole.Editor) }
    }

    @Test
    fun theCasePagesWriteTheRecordsTheWebWrites() {
        val vectors = wireJson.parseToJsonElement(goldenVectors("case-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(vectors.size >= 30)
        for (vector in vectors) {
            val name = vector.jsonObject.value("name")!!
            val input = vector.jsonObject.getValue("input").jsonObject
            val action = input.value("action")!!
            if (action == "describe") {
                describe(input, vector.jsonObject.getValue("expected").jsonObject, name)
                continue
            }
            if (action == "lookAgain") {
                val reader = RecordReader(zone)
                val stored = input.getValue("stored").jsonObject
                val problem = reader.decode<Problem>(stored.getValue("problems").jsonArray.single().jsonObject)!!
                val updates = stored.getValue("problemUpdates").jsonArray
                    .mapNotNull { reader.decode<ProblemUpdate>(it.jsonObject) }
                val expected = vector.jsonObject.getValue("expected").jsonObject["gap"]?.jsonPrimitive?.intOrNull
                assertEquals(expected, lookAgainGap(problem, updates), name)
                continue
            }
            val world = World(input)
            val writes = run(action, world, input.getValue("args").jsonObject, input.day("day")!!)

            val records = world.records.toMutableMap()
            val written = linkedMapOf<RecordKey, RawRecord>()
            val made = mutableSetOf<RecordKey>()
            for (write in writes) {
                val record = when (write) {
                    is RecordWrite.New -> write.record.also { made += it.key }
                    is RecordWrite.Edit -> records.getValue(write.key).edit(write.edits)
                }
                records[record.key] = record
                written[record.key] = record
            }

            val wanted = vector.jsonObject.getValue("expected").jsonObject.getValue("written").jsonArray
            assertEquals(wanted.size, written.size, name)
            for (row in wanted) {
                val expected = row.jsonObject.getValue("record").jsonObject
                val key = RecordKey(space, row.jsonObject.value("kind")!!, expected.value("id")!!)
                assertEquals(expected, written[key]?.data, name)
                if (key in made) assertEquals(expected.keys.toList(), written.getValue(key).data.keys.toList(), name)
            }
        }
    }

    @Test
    fun onlyAnEditorWritesToACaseAndOnlyInItsOwnCollection() {
        val case = RawRecord.read(space, "pestCases", """{"id":"$caseId","status":"Active","startedOn":"2026-01-01"}""")
        val context = WriteContext(space, Instant.parse("2026-01-03T03:00:00Z"), zone, null) {
            error("Refused writes do not take an id.")
        }
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertFailsWith<IllegalArgumentException> { CaseWrites.resolve(case, context, role) }
            assertFailsWith<IllegalArgumentException> { CaseWrites.trapCount(case, context, role, LocalDate(2026, 1, 2), 1, false) }
            assertFailsWith<IllegalArgumentException> { CaseWrites.deleteCase(case, context, role, emptyList(), emptyList()) }
        }
        val elsewhere = context.copy(space = RecordSpace(RecordOwner.Collection, "other"))
        assertFailsWith<IllegalArgumentException> { CaseWrites.resolve(case, elsewhere, CollectionRole.Editor) }
    }

    @Test
    fun whatTheWebRefusesIsRefused() {
        val context = WriteContext(space, Instant.parse("2026-01-03T03:00:00Z"), zone, null) {
            error("Refused writes do not take an id.")
        }
        val role = CollectionRole.Editor
        fun case(extra: String) =
            RawRecord.read(space, "pestCases", """{"id":"$caseId","startedOn":"2026-01-01"$extra}""")
        // A deleted case, a plan on a case that is not being treated, and a plan from before the case
        assertFailsWith<IllegalArgumentException> {
            CaseWrites.resolve(case(""","deletedAt":"2026-01-02T00:00:00+00:00""""), context, role)
        }
        assertFailsWith<IllegalArgumentException> { CaseWrites.stopPlan(case(""), context, role) }
        val plan = RawRecord.read(space, "treatmentPlans", """{"id":"abcdef00-1234-4567-89ab-000000000040","steps":[]}""")
        assertFailsWith<IllegalArgumentException> {
            CaseWrites.followPlan(case(""","status":"Monitoring""""), context, role, plan, LocalDate(2026, 1, 2))
        }
        assertFailsWith<IllegalArgumentException> {
            CaseWrites.followPlan(case(""), context, role, plan, LocalDate(2025, 12, 31))
        }
        assertFailsWith<IllegalArgumentException> {
            CaseWrites.trapCount(case(""), context, role, LocalDate(2026, 1, 2), null, false)
        }
        assertFailsWith<IllegalArgumentException> {
            CaseWrites.trapCount(case(""), context, role, LocalDate(2026, 1, 4), 3, false)
        }
        val form = CaseForm(
            Pest.Thrips, LocalDate(2026, 1, 4), PestCaseStatus.Resolved, LocalDate(2026, 1, 2), PestScope.PickedPlants,
            null, emptyList(), emptyList(), 0, null,
        )
        assertEquals(
            listOf(
                CaseFormError.StartInFuture, CaseFormError.IntervalTooShort, CaseFormError.PickPlant,
                CaseFormError.ResolvedBeforeStart,
            ),
            CaseWrites.errors(form, LocalDate(2026, 1, 3)),
        )
        assertEquals(
            listOf(CaseFormError.PickRoom),
            CaseWrites.errors(
                form.copy(startedOn = LocalDate(2026, 1, 1), resolvedOn = null, scope = PestScope.Room, intervalDays = 4),
                LocalDate(2026, 1, 3),
            ),
        )
    }
}
