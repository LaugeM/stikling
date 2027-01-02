package app.stikling.core.problems

import app.stikling.core.model.PestTreatment
import app.stikling.core.model.PestTreatmentKind
import app.stikling.core.model.Place
import app.stikling.core.model.Plant
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*

class CaseObservationTest {
    private fun id(n: Int) = "f1000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private val today = LocalDate(2026, 12, 17)
    private val space = MainSpaces.collection
    private val role = CollectionRole.Editor
    private var next = 80
    private val ctx = WriteContext(space, Instant.parse("2026-12-17T10:00:00Z"), TimeZone.UTC, null) { id(++next) }

    @Test fun openProblemUsesItsLocalStartDayThroughTodayForOrdinaryChanges() = runTest {
        val plant = id(1)
        fun entry(n: Int, at: String) = """{"id":"${id(n)}","subjectId":"$plant","kind":"Change","occurredAt":"$at",
            "text":"Sample change","lines":[{"key":"WhatHappened","args":[{"text":"Sample"}]}],"photoIds":["${id(15)}"]}"""
        val fixture = TodayStore(Json.parseToJsonElement("""{"plants":[{"id":"$plant","nickname":"Fern"}],
            "problems":[{"id":"${id(2)}","subjectId":"$plant","startedOn":"2026-12-17"}],"timeline":[
            ${entry(3, "2026-12-16T22:59:59Z")},${entry(4, "2026-12-16T23:00:00Z")},
            ${entry(5, "2026-12-17T22:59:59Z")},${entry(6, "2026-12-17T23:00:00Z")}],
            "photos":[{"id":"${id(15)}","subjectId":"$plant","description":"From an ordinary history entry"}]}""").jsonObject)
        val book = ProblemReader(fixture, fixture.space, fixture.person, UtcOffset(hours = 1).asTimeZone()).load(today, "en")
        val problem = book.problems.single()
        val changes = problem.journal.filterIsInstance<ProblemLogLine.Change>()
        assertEquals(listOf(id(4), id(5)), changes.map { it.entry.id })
        assertTrue(changes.all { it.day == today && it.photoIds.isEmpty() })
        assertEquals("WhatHappened", changes.first().lines.single()["key"]?.jsonPrimitive?.content)
        assertTrue(problem.journalPhotos.isEmpty())
    }

    @Test fun labelAndRawDoseComeFromOneSnapshotEvenAfterItIsRestored() {
        val fields = Json.parseToJsonElement("""{"id":"${id(1)}","name":"Earlier spelling","NAME":"Sample A",
            "Method":"Method A","DaysBeforeEating":7,"Ingredients":[{"name":"Sample","amount":7.5,"future":{"unit":2}}],
            "unused":"not a part of this observation"}""").jsonObject
        val copy = RecipeRead.capture(fields).snapshot
        val kept = RecipeRead.capture(Json.parseToJsonElement(copy.toString()).jsonObject)
        assertFalse("unused" in kept.snapshot)
        assertEquals("Sample A", kept.name)
        assertEquals("7.5", kept.ingredients.single().amount)
        val parent = RawRecord.read(space, "pestCases", """{"id":"${id(2)}","status":"Active"}""")
        val wrote = ProblemWrites.log(parent, ctx, role, CaseLogKind.Treated, today, daysBeforeEating = 3,
            recipe = RawRecord.read(space, "treatmentRecipes", kept.snapshot.toString())).record.data
        assertEquals(fields.webField("ingredients"), wrote["ingredients"])
        assertEquals(JsonPrimitive("Sample A"), wrote["what"])
        assertEquals(JsonPrimitive("Method A"), wrote["method"])
        assertEquals(JsonPrimitive(3), wrote["daysBeforeEating"])
    }

    @Test fun wireOrdinalsAndMixedCaseDoseUnitsHaveOnePresentationWithoutChangingTheWire() {
        for ((dose, water) in listOf("1" to "1", "\"gRaMs\"" to "\"millilitres\"", "\"1\"" to "\"1\"")) {
            val raw = Json.parseToJsonElement("""{"name":"Sample","amount":2,"Unit":$dose,"per":500,"PerUnit":$water}""").jsonObject
            assertEquals(IngredientRead("Sample", "2", "Grams", "500", "Millilitres"), readIngredient(raw))
            val snap = RecipeRead.capture(buildJsonObject { put("id", id(1)); put("ingredients", JsonArray(listOf(raw))) })
            assertEquals(JsonArray(listOf(raw)), snap.snapshot["ingredients"])
        }
        val future = Json.parseToJsonElement("""{"name":"Future","amount":2,"unit":71,"perUnit":"litres"}""").jsonObject
        assertNull(readIngredient(future).amount) // Never label a future unit as millilitres.
    }

    @Test fun journalPicturesUseLogOrderEvenWhenPhotoDatesAndRecordIdsSayOtherwise() = runTest {
        val subject = id(1); val problem = id(2)
        fun update(n: Int, line: Int, hour: String) = """{"id":"${id(n)}","problemId":"$problem",
            "occurredOn":"2026-12-12","createdAt":"2026-12-12T${hour}:00:00Z","timelineEntryId":"${id(line)}"}"""
        fun line(n: Int, vararg photos: Int) = """{"id":"${id(n)}","subjectId":"$subject","subjectType":"Plant",
            "occurredAt":"2026-12-12T10:00:00Z","kind":"Event","event":"Problem","photoIds":${JsonArray(photos.map { JsonPrimitive(id(it)) })}}"""
        fun photo(n: Int, day: Int, extra: String = "") = """{"id":"${id(n)}","subjectId":"$subject","subjectType":"Plant",
            "description":"Caption $n","takenAt":"2026-12-${day}T08:00:00Z"$extra}"""
        val fixture = TodayStore(Json.parseToJsonElement("""{
            "plants":[{"id":"$subject","nickname":"Fern"}],"problems":[{"id":"$problem","subjectId":"$subject",
            "startedOn":"2026-12-11","timelineEntryId":"${id(4)}","closedOn":"2026-12-13","closedTimelineEntryId":"${id(7)}"}],
            "problemUpdates":[${update(11,5,"11")},${update(10,6,"12")}],
            "timeline":[${line(4,51,55)},${line(5,52,54,51)},${line(6,53,56,57)},${line(7,50)}],
            "photos":[${photo(50,10)},${photo(51,17)},${photo(52,16)},${photo(53,15)},
            ${photo(54,14,""","isReference":true""")},${photo(55,14,""","deletedAt":"2026-12-15T12:00:00Z"""")},
            {"id":"${id(56)}","subjectId":"${id(99)}"},{"id":"${id(57)}","subjectId":"$subject","subjectType":"Propagation"}]
            }""").jsonObject)
        val journal = ProblemReader(fixture, fixture.space, fixture.person, TimeZone.UTC).load(today, "en").problems.single().journalPhotos
        val order = listOf(51, 52, 53, 50)
        assertEquals(order.map(::id), journal.map { it.id })
        assertEquals(order.map { "Caption $it" }, journal.map { it.description })
        assertEquals(Instant.parse("2026-12-17T08:00:00Z"), journal.first().takenAt)
    }

    @Test fun casePlaceCanFollowAMergedSpotButNeverReturnsAnOrphanCycleOrRemovedAddress() {
        val deleted = Instant.parse("2026-12-16T10:00:00Z")
        val places = Places(listOf(Place(id(1), "Kitchen"), Place(id(2), "Window", id(1)),
            Place(id(3), "Former shelf", id(1), mergedIntoId = id(2), deletedAt = deleted),
            Place(id(4), "Former room", leftOn = today), Place(id(5), "Orphan", id(99)),
            Place(id(6), "Removed", deletedAt = deleted), Place(id(7), "Cycle", mergedIntoId = id(8), deletedAt = deleted),
            Place(id(8), "Cycle", mergedIntoId = id(7), deletedAt = deleted)))
        assertEquals(id(1), places.currentCasePlace(id(1)))
        assertEquals(id(2), places.currentCasePlace(id(3)))
        for (invalid in listOf(4, 5, 6, 7, 8, 99)) assertNull(places.currentCasePlace(id(invalid)))
    }

    @Test fun stopChecksTemplateStartAndASecondRunOfTheSameTemplateOnTheSameDay() {
        fun row(plan: Int = 1, start: String = "2026-12-16", step: Int = 3, notes: String = "") =
            RawRecord.read(space, "pestCases", """{"id":"${id(2)}","PlanId":"${id(plan)}","PlanStartedOn":"$start",
                "planSteps":[{"id":"${id(step)}"}],"notes":"$notes","future":true}""")
        val shown = assertNotNull(CaseWrites.planToStop(row().data))
        for (replacement in listOf(row(plan = 5), row(start = "2026-12-17"), row(step = 4))) {
            assertTrue(CaseWrites.stopShownPlan(replacement, ctx, role, shown).isEmpty())
        }
        val fresh = row(notes = "Other editor")
        val stopped = fresh.editToSave((CaseWrites.stopShownPlan(fresh, ctx, role, shown).single() as RecordWrite.Edit).edits)
        assertEquals(JsonPrimitive(today.toString()), stopped.data.webField("planStoppedOn"))
        assertEquals(fresh.data["notes"], stopped.data["notes"])
        assertEquals(fresh.data["future"], stopped.data["future"])
        assertTrue(CaseWrites.stopShownPlan(stopped, ctx, role, shown).isEmpty())
    }

    @Test fun searchUsesEveryWordAcrossNameTagAndPlaceAndClearingShowsAll() {
        val chosen = Plant(id(1), nickname = "Blåbær", cultivar = "Café", tags = listOf("Rød"))
        val other = Plant(id(2), nickname = "Blåbær", tags = listOf("Grøn"))
        fun result(raw: String) = listOf(chosen, other).filter {
            CasePlantSearch(raw).matches(it, it.nickname.orEmpty(), "Vinduet")
        }
        assertEquals(listOf(chosen), result("ROD blabaer  cafe VIND"))
        assertTrue(result("cafe absent").isEmpty())
        assertEquals(listOf(chosen, other), result(""))
    }

    @Test fun typedRoomAndSpotDoNotDuplicateAnExistingPairAndNeverRecreateARemovedChip() {
        val places = Places(listOf(Place(id(1), "Kitchen"), Place(id(2), "Window", id(1))))
        val typed = CaseTypedPlace(null, "kitchen", "window")
        assertNotNull(typed.marker)
        val matched = typed.resolve(places, role, ctx)
        assertTrue(matched.writes.isEmpty())
        assertEquals(id(2), matched.id)
        assertEquals(id(2), CaseTypedPlace(id(1), null, "window").resolve(places, role, ctx).id)
        assertNull(CaseTypedPlace(null, " ", "window").marker)
        assertFailsWith<IllegalArgumentException> { CaseTypedPlace(id(8), null, "Shelf").resolve(places, role, ctx) }
        assertEquals(2, CaseTypedPlace(null, "Other room", "Shelf").resolve(places, role, ctx).writes.size)
    }

    @Test fun waitFromTheIndividualLabelIsNotTheLongestWaitOfADifferentTreatment() {
        val t = PestTreatment(id(1), occurredOn = today, daysBeforeEating = 3)
        assertEquals(LocalDate(2026, 12, 20), t.eatingWaitUntil)
        assertNull(t.copy(skipped = true).eatingWaitUntil)
        assertNull(t.copy(kind = PestTreatmentKind.Checked).eatingWaitUntil)
        assertNull(t.copy(daysBeforeEating = 0).eatingWaitUntil)
    }
}
