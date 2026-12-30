package app.stikling.core.problems

import app.stikling.core.today.TodayStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class OpenCountTest {
    private fun id(number: Int) = "abcdef00-1234-4567-89ab-${number.toString().padStart(12, '0')}"

    private suspend fun count(json: String): Int {
        val store = TodayStore(Json.parseToJsonElement(json).jsonObject)
        return openCount(store, store.space, TimeZone.UTC)
    }

    @Test
    fun openCasesAndOpenProblemsOnPlantsInTheCollectionCount() = runTest {
        assertEquals(3, count("""
            {"plants":[{"id":"${id(1)}"},{"id":"${id(2)}","status":"Died"},{"id":"${id(3)}","deletedAt":"2026-12-01T00:00:00Z"}],
             "pestCases":[{"id":"${id(10)}","status":"Active"},{"id":"${id(11)}","status":"Monitoring"},{"id":"${id(12)}","status":"Resolved"},
               {"id":"${id(13)}","status":"Active","deletedAt":"2026-12-01T00:00:00Z"}],
             "problems":[{"id":"${id(20)}","subjectId":"${id(1).uppercase()}"},{"id":"${id(21)}","subjectId":"${id(1)}","closedOn":"2026-12-02"},
               {"id":"${id(22)}","subjectId":"${id(2)}"},{"id":"${id(23)}","subjectId":"${id(3)}"},
               {"id":"${id(24)}","subjectId":"${id(1)}","deletedAt":"2026-12-01T00:00:00Z"}]}
        """))
    }

    @Test
    fun webReadablePlantListsDoNotHideTheOpenProblemBadge() = runTest {
        val records = """{"plants":[{"id":"${id(1)}","tags":[null,"keep"],"NeedsAHand":null,
            "goodMonths":{"Repotted":[null,7]},"notLogged":[null],"future":{"keep":true}}],
            "problems":[{"id":"${id(20)}","subjectId":"${id(1)}"}]}"""
        assertEquals(1, count(records))
    }

    @Test
    fun aDeletedUnreadablePlantNeverBlanksTheBadgeForAnotherPlant() = runTest {
        val records = """{"plants":[{"id":"${id(1)}"},{"id":"${id(2)}",
            "deletedAt":"2026-04-02T03:00:00Z","notLogged":{"unknown":true}}],
            "problems":[{"id":"${id(20)}","subjectId":"${id(1)}"}]}"""
        assertEquals(1, count(records))
    }

    @Test
    fun nothingOpenIsZero() = runTest {
        assertEquals(0, count("""{"pestCases":[{"id":"${id(12)}","status":"Resolved"}]}"""))
    }
}
