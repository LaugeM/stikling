package app.stikling.core.today

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.problems.ProblemReader
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class ProblemHistoryOwnershipTest {
    private val space = MainSpaces.collection
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private val context = WriteContext(space, Instant.parse("2026-12-17T10:00:00Z"), TimeZone.UTC, null) { error("No new record") }
    private val role = CollectionRole.Editor
    private val problem = RawRecord.read(space, "problems", """{"id":"${id(1)}","subjectId":"${id(10)}","startedOn":"2026-12-01",
        "signs":["Spots"],"timelineEntryId":"${id(20)}","futureInfo":{"keep":true}}""")
    // A stale pointer in an imported problem now points at a line on a different plant.
    private val foreign = RawRecord.read(space, "timeline", """{"id":"${id(20)}","subjectId":"${id(10)}","SubjectId":"${id(11)}",
        "text":"Fig's new leaf","photoIds":["${id(30)}"],"futureInfo":{"keep":true}}""")

    private fun historyOnSameId(subject: String) = RawRecord.read(space, "timeline",
        """{"id":"${id(20)}","subjectId":"${id(10)}","subjectType":"Plant","SubjectType":$subject,
            "text":"Independent history","photoIds":["${id(30)}"]}""")

    @Test
    fun aSharedIdInTwoTablesNeverShowsPhotosFromTheOtherSubject() = runTest {
        suspend fun photos(line: RawRecord): List<String> {
            val store = TodayStore(Json.parseToJsonElement("""{"plants":[{"id":"${id(10)}","nickname":"Fig"}],
                "propagations":[{"id":"${id(10)}","nickname":"Cutting"}],"problems":[${problem.data}],"timeline":[${line.data}]}""").jsonObject)
            return ProblemReader(store, store.space, store.person, TimeZone.UTC).load(LocalDate(2026, 12, 17), "da")
                .problems.single().openedPhotoIds
        }
        // A missing problem type is Plant. Both spelling and number have C#'s meaning.
        assertEquals(listOf(id(30)), photos(historyOnSameId("\"plant\"")))
        assertEquals(listOf(id(30)), photos(historyOnSameId("0")))
        assertEquals(emptyList(), photos(historyOnSameId("1"))) // Propagation
    }

    @Test
    fun deletingThePlantProblemLeavesThePropagationHistoryAndPhotoAlone() {
        val history = historyOnSameId("1")
        val edits = ProblemUpdateWrites.removeProblem(problem, emptyList(), context, role, listOf(history))
        assertEquals(listOf(problem.key), edits.map { (it as RecordWrite.Edit).key })
    }

    @Test
    fun theForeignPhotoIsNotOfferedAsOneOfThisProblemsPhotos() = runTest {
        val store = TodayStore(Json.parseToJsonElement("""{"problems":[${problem.data}],"timeline":[${foreign.data}]}""").jsonObject)
        val beforeDelete = ProblemReader(store, store.space, store.person, TimeZone.UTC).load(LocalDate(2026, 12, 17), "da")
        assertEquals(emptyList(), beforeDelete.problems.single().openedPhotoIds)
    }

    @Test
    fun changingWhatWasSeenCannotOverwriteAnotherPlantsHistory() {
        val form = ProblemUpdateWrites.problemForm(problem.data)
        val edits = ProblemUpdateWrites.editProblem(EditBase.of(problem, problem, EditAnswers(), context), context, role,
            form, form.copy(note = "One more spot"), EditAnswers(), listOf(foreign))
        assertEquals(listOf(problem.key), edits.map { (it as RecordWrite.Edit).key })
    }

    @Test
    fun deletingTheProblemCannotStripAnotherPlantsHistoryOrItsPhotos() {
        val edits = ProblemUpdateWrites.removeProblem(problem, emptyList(), context, role, listOf(foreign))
        assertEquals(listOf(problem.key), edits.map { (it as RecordWrite.Edit).key })
    }
}
