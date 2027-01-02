package app.stikling.problems

import app.stikling.ActiveRecords
import app.stikling.core.edits.*
import app.stikling.core.model.PestScope
import app.stikling.core.model.PestTreatmentKind
import app.stikling.core.problems.CaseTypedPlace
import app.stikling.core.storage.*
import app.stikling.core.today.CaseWrites
import app.stikling.core.today.CloseOutcome
import app.stikling.problems.ProblemRecords.collection
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlin.time.Clock
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CaseObservationSessionTest {
    private val space = MainSpaces.collection
    private val store = MemoryRecordStore()
    private var next = 8000
    private val session = ProblemsSession(store, ActiveRecords(), object : Clock {
        override fun now() = TodayRecords.now
    }, TimeZone.UTC, "en", newId = { id(++next) })
    private val caseId = ProblemRecords.thrips
    private suspend fun row(kind: String, key: String) = requireNotNull(store.find(RecordKey(space, kind, key)))

    @Test fun aChangedOrDeletedRecipeDoesNotReplaceTheInstructionsAlreadyChosen() = runBlocking {
        store.collection()
        val recipeId = id(400)
        for (removed in listOf(false, true)) {
            store.put("treatmentRecipes", """{"id":"$recipeId","name":"A","method":"Method A","daysBeforeEating":7,
                "ingredients":[{"name":"Synthetic","amount":2.5,"future":[7]}]}""")
            val picked = session.load().recipes.single()
            val changes = if (removed) """"deletedAt":"2026-12-17T09:00:00Z"""" else """"name":"B","method":"Different","daysBeforeEating":20,"ingredients":[]"""
            store.put("treatmentRecipes", """{"id":"$recipeId",$changes}""")
            val before = row("treatmentRecipes", recipeId)
            val wrote = session.treat(caseId, TreatInput(PestTreatmentKind.Treated, day(0),
                recipe = picked.snapshot, daysBeforeEating = 5))
            val log = row("pestTreatments", wrote).data
            assertEquals(JsonPrimitive(recipeId), log["recipeId"])
            assertEquals(JsonPrimitive("A"), log["what"])
            assertEquals(JsonPrimitive("Method A"), log["method"])
            assertEquals(picked.snapshot["ingredients"], log["ingredients"])
            assertEquals(JsonPrimitive(5), log["daysBeforeEating"])
            assertEquals(before, row("treatmentRecipes", recipeId))
        }
    }

    @Test fun typingARoomCreatesNothingOnConflictAndOnlyTheChosenSideOnRetry() = runBlocking {
        store.collection()
        val opened = row("pestCases", caseId)
        val base = CaseWrites.form(opened.data, TimeZone.UTC)
        val remote = base.copy(scope = PestScope.Room, placeId = ProblemRecords.room, plantIds = emptyList())
        session.editCase(opened.json, remote)
        val typed = CaseTypedPlace(null, "Sample room", "Sample shelf")
        val mine = remote.copy(placeId = typed.marker, notes = "Mine")
        val oldPlaces = store.list(space, "places")
        val asked = runCatching { session.editCase(opened.json, mine, typedPlace = typed) }.exceptionOrNull() as AskFirst
        val conflict = (asked.question as EditQuestion.Newer).conflicts.single()
        assertEquals(oldPlaces, store.list(space, "places"))
        session.editCase(opened.json, mine, EditAnswers().pick(conflict, EditChoice.Newer), typed)
        assertEquals(oldPlaces, store.list(space, "places"))
        assertEquals(JsonPrimitive(ProblemRecords.room), row("pestCases", caseId).data["placeId"])

        val newer = row("pestCases", caseId)
        session.editCase(newer.json, mine, typedPlace = typed)
        val rooms = store.list(space, "places")
        val shelf = rooms.single { it.data.webField("name") == JsonPrimitive("Sample shelf") }
        val room = rooms.single { it.data.webField("name") == JsonPrimitive("Sample room") }
        assertEquals(JsonPrimitive(room.key.id), shelf.data["roomId"])
        assertEquals(JsonPrimitive(shelf.key.id), row("pestCases", caseId).data["placeId"])
        assertEquals(JsonPrimitive(true), row("pestCases", caseId).data["fromNewerVersion"])
    }

    @Test fun newlySelectedRoomOrSpotCannotDisappearBetweenSelectionAndCreatingOrEditingTheCase() = runBlocking {
        store.collection()
        val opened = row("pestCases", caseId)
        val before = CaseWrites.form(opened.data, TimeZone.UTC)
        val cases = store.list(space, "pestCases")
        val history = store.list(space, "timeline")
        val oldRoom = id(401); val oldSpot = id(402)
        for ((target, remove) in listOf(oldRoom to oldRoom, oldSpot to oldSpot, oldSpot to oldRoom)) {
            store.put("places", """{"id":"$oldRoom","name":"Small room"}""",
                """{"id":"$oldSpot","name":"Window","roomId":"$oldRoom"}""")
            assertEquals(target, session.load().places.find(target)?.id)
            val chosen = before.copy(scope = PestScope.Room, placeId = target, plantIds = emptyList(), notes = "Keep this")
            store.put("places", """{"id":"$remove","deletedAt":"2026-12-17T09:00:00Z"}""")
            assertTrue(runCatching { session.openCase(chosen, null) }.exceptionOrNull() is CasePlaceGone)
            assertTrue(runCatching { session.editCase(opened.json, chosen) }.exceptionOrNull() is CasePlaceGone)
            assertEquals(cases, store.list(space, "pestCases"))
            assertEquals(history, store.list(space, "timeline"))
        }
    }

    @Test fun aNewCaseUsesTheLivingMergeTargetAndAnUntouchedOldPlaceIsNotRewritten() = runBlocking {
        store.collection()
        val room = id(401); val shelf = id(402); val kept = id(403)
        store.put("places", """{"id":"$room","name":"Small room"}""",
            """{"id":"$shelf","name":"Window","roomId":"$room"}""",
            """{"id":"$kept","name":"Window by chair","roomId":"$room"}""")
        val opened = row("pestCases", caseId)
        val chosen = CaseWrites.form(opened.data, TimeZone.UTC).copy(scope = PestScope.Room, placeId = shelf, plantIds = emptyList())
        store.put("places", """{"id":"$shelf","roomId":"$room","deletedAt":"2026-12-17T09:00:00Z","mergedIntoId":"$kept"}""")
        val made = session.openCase(chosen, null)
        assertEquals(JsonPrimitive(kept), row("pestCases", made).data["placeId"])
        session.editCase(opened.json, chosen)
        val accepted = row("pestCases", caseId)
        assertEquals(JsonPrimitive(kept), accepted.data["placeId"])
        // Editing only notes must not substitute a room or create an old address again.
        store.put("places", """{"id":"$kept","deletedAt":"2026-12-17T10:00:00Z"}""")
        session.editCase(accepted.json, CaseWrites.form(accepted.data, TimeZone.UTC).copy(notes = "New note"))
        assertEquals(JsonPrimitive(kept), row("pestCases", caseId).data["placeId"])
    }

    @Test fun onlyAnActualCloseMayOfferToMarkThePlantDead() = runBlocking {
        store.collection()
        val problem = ProblemRecords.yellow
        val plant = row("plants", ProblemRecords.fern)
        assertNull(session.close(problem, day(0), CloseOutcome.GotBetter))
        val kept = row("problems", problem)
        val history = store.list(space, "timeline")
        assertEquals(ProblemsSession.KeptEnding(CloseOutcome.GotBetter), session.close(problem, day(0), CloseOutcome.Died))
        assertEquals(kept, row("problems", problem))
        assertEquals(history, store.list(space, "timeline"))
        assertEquals(plant, row("plants", ProblemRecords.fern))
    }
}
