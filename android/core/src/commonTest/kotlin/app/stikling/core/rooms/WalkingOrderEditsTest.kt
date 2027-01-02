package app.stikling.core.rooms

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.storage.webField
import app.stikling.core.sync.SyncRules
import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.WriteContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class WalkingOrderEditsTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val now = Instant.parse("2026-11-01T12:00:00.1234567+00:00")

    private fun context(newId: String = id(81)) = WriteContext(space, now, TimeZone.UTC, null) { newId }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun record(kind: String, json: String) = RawRecord.read(space, kind, json)

    private fun place(n: Int, name: String, extra: String = "") =
        record("places", """{"id":"${id(n)}","name":"$name"$extra,"updatedAt":"2026-10-01T12:00:00+00:00"}""")

    private fun writes(places: List<RawRecord>, role: CollectionRole = CollectionRole.Editor) =
        PlaceWrites(places, role, context())

    private fun order(vararg n: Int) = n.map { id(it) }
    private fun fresh(vararg n: Int): RawRecord {
        val a = JsonArray(order(*n).map(::JsonPrimitive))
        return place(1, "Hall", ""","roundOrder":$a,"future":{"text":"keep"}""")
    }
    @Test fun bothReordersAskAndOnlyTheChosenFieldChanges() {
        val newer = fresh(3, 5, 4)
        val from = order(3,4,5)
        val mine = order(4,3,5)
        fun save(answers: EditAnswers) = writes(listOf(newer)).saveWalkingOrder(id(1), from, mine, answers)
        val question = assertFailsWith<AskFirst> { save(EditAnswers()) }.question as EditQuestion.Newer
        val conflict = question.conflicts.single()
        assertEquals("roundOrder",conflict.unit.name)
        assertTrue(save(EditAnswers().pick(conflict,EditChoice.Newer)).isEmpty())
        val saved = save(EditAnswers().pick(conflict,EditChoice.Mine)).single()
        assertEquals(JsonArray(mine.map(::JsonPrimitive)),saved.data.webField("roundOrder"))
        assertEquals(newer.data["future"],saved.data["future"])
    }
    @Test fun staleRestoreUsualCannotClearARemoteOrderOrTouchAMergedRoom() {
        val old = order(3,4)
        val newer = fresh(4,3)
        assertFailsWith<AskFirst> { writes(listOf(newer)).saveWalkingOrder(id(1),old,null,EditAnswers()) }
        val merged = place(1,"Old", ""","deletedAt":"2026-10-25T10:00:00Z","mergedIntoId":"${id(2)}" """)
        assertFailsWith<PlaceRefused> { writes(listOf(merged,place(2,"New"))).saveWalkingOrder(id(1),old,null,EditAnswers()) }
        assertFailsWith<PlaceRefused> { writes(listOf(newer),CollectionRole.Helper).saveWalkingOrder(id(1),old,null,EditAnswers()) }
    }
}
