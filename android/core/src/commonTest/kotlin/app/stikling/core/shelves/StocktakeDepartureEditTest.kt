package app.stikling.core.shelves

import app.stikling.core.edits.*
import app.stikling.core.model.PlantStatus
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class StocktakeDepartureEditTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic-walk")
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private fun row(n: Int, vararg fields: Pair<String, String>) = RawRecord.read(space, "plants",
        JsonObject((mapOf("id" to id(n), "nickname" to "Mint") + fields.toMap()).mapValues { JsonPrimitive(it.value) }).toString())
    private fun card(vararg rows: RawRecord) = StocktakePageLoader.build(LocalDate(2026, 12, 21), "en", TimeZone.UTC,
        rows.toList(), emptyList(), emptyList(), emptyList()).rooms.single().cards.single()
    private fun sold(c: StocktakeCard) = StocktakePageRules.openGone(c, false)!!.to(PlantStatus.Sold).write("leftTo", "A")
    private fun save(c: StocktakeCard, current: List<RawRecord>, answers: EditAnswers = EditAnswers(),
                     role: CollectionRole = CollectionRole.Editor): StocktakeDepartureResult {
        var next = 99
        val ctx = WriteContext(space, Instant.parse("2026-12-29T12:00:00Z"), TimeZone.UTC, null) { id(next++) }
        return StocktakeDepartureEdit.plan(c.raw, c.companions, sold(c), current, answers, role, ctx)
    }

    @Test fun conflictingDepartureAsksWithoutWritingAndNewerCanKeepThePlant() {
        val c = card(row(1))
        val current = listOf(row(1, "leftTo" to "B"))
        val question = assertFailsWith<AskFirst> { save(c, current) }.question as EditQuestion.Newer
        val conflict = question.conflicts.single()
        assertTrue("leftTo" in conflict.fields)
        val newer = save(c, current, EditAnswers().pick(conflict, EditChoice.Newer))
        assertTrue(newer.writes.isEmpty())
        assertFalse(newer.left)
        assertTrue(save(c, current, EditAnswers().pick(conflict, EditChoice.Mine)).left)
        val newerAgain = listOf(row(1, "leftTo" to "C"))
        assertFailsWith<AskFirst> { save(c, newerAgain, EditAnswers().pick(conflict, EditChoice.Mine)) }
    }

    @Test fun keepingMineSettlesAStatusChangedElsewhereOnAnEarlierDay() {
        val c = card(row(1))
        val current = listOf(row(1, "status" to "Died", "statusSince" to "2026-12-28"))
        val conflict = (assertFailsWith<AskFirst> { save(c, current) }.question as EditQuestion.Newer).conflicts.single()
        val result = save(c, current, EditAnswers().pick(conflict, EditChoice.Mine))
        val saved = current.single().editToSave(result.writes.filterIsInstance<RecordWrite.Edit>().single().edits)
        assertEquals(JsonPrimitive("Sold"), saved.data["status"])
        assertEquals(JsonPrimitive("2026-12-29"), saved.data["statusSince"])
    }

    @Test fun keepingMineTakesACompanionThatWentAlongElsewhereWithIt() {
        val c = card(row(1), row(2, "pottedWithPlantId" to id(1)))
        fun elsewhere(cause: String) = listOf(
            row(1, "status" to "Died", "statusSince" to "2026-12-28", "causeOfDeath" to "Pests"),
            row(2, "pottedWithPlantId" to id(1), "status" to "Died", "statusSince" to "2026-12-28", "causeOfDeath" to cause))
        fun keepMine(current: List<RawRecord>): StocktakeDepartureResult {
            val question = assertFailsWith<AskFirst> { save(c, current) }.question as EditQuestion.Newer
            return save(c, current, question.conflicts.fold(EditAnswers()) { a, conflict -> a.pick(conflict, EditChoice.Mine) })
        }
        val current = elsewhere("Pests")
        val edits = keepMine(current).writes.filterIsInstance<RecordWrite.Edit>()
        current.forEach { original ->
            val saved = original.editToSave(edits.single { it.key == original.key }.edits)
            assertEquals(JsonPrimitive("Sold"), saved.data["status"])
            assertEquals(JsonPrimitive("2026-12-29"), saved.data["statusSince"])
        }
        assertFailsWith<StocktakeChanged> { keepMine(elsewhere("Cold")) }
    }

    @Test fun aNewerStatusDayWithoutANewerStatusStillStopsTheWrite() {
        val c = card(row(1))
        assertFailsWith<StocktakeChanged> { save(c, listOf(row(1, "statusSince" to "2026-12-28"))) }
    }

    @Test fun deletedOwnerIsNotBroughtBackWithoutChoiceAndNewerSourceFieldsAreKept() {
        val c = card(row(1, "futureValue" to "preserved"))
        val stripped = RawRecord.read(space, "plants", """{"id":"${id(1)}","deletedAt":"2026-12-29T13:00:00Z"}""")
        assertEquals(EditQuestion.Deleted, assertFailsWith<AskFirst> { save(c, listOf(stripped)) }.question)
        val writes = save(c, listOf(stripped), EditAnswers(bringBack = true)).writes
        val back = writes.filterIsInstance<RecordWrite.New>().single { it.record.key == c.raw.key }.record
        assertEquals(JsonNull, back.data.webField("deletedAt"))
        assertEquals(JsonPrimitive("preserved"), back.data["futureValue"])
        assertEquals(JsonPrimitive("Sold"), back.data["status"])
    }

    @Test fun anotherPlantOrChangedCareAlertCannotBeOverwrittenByAnOldForm() {
        val host = row(1)
        val other = row(2, "pottedWithPlantId" to id(1))
        val c = card(host)
        assertFailsWith<StocktakeChanged> { save(c, listOf(host, other)) }
        val both = card(host, other)
        val newValue = row(2, "pottedWithPlantId" to id(1), "quarantinedSince" to "2026-12-29")
        assertFailsWith<StocktakeChanged> { save(both, listOf(host, newValue)) }
        assertFailsWith<StocktakeChanged> { save(both, listOf(row(1, "dormantSince" to "2026-12-29"), other)) }
    }

    @Test fun unrelatedNewFieldsOnThePlantAndItsCompanionSurviveThePlannedEdit() {
        val c = card(row(1), row(2, "pottedWithPlantId" to id(1)))
        val rows = listOf(row(1, "futureThing" to "A"), row(2, "pottedWithPlantId" to id(1), "futureThing" to "B"))
        val writes = save(c, rows).writes.filterIsInstance<RecordWrite.Edit>()
        assertEquals(rows.map { it.key }.toSet(), writes.map { it.key }.toSet())
        rows.forEach { original ->
            val saved = original.editToSave(writes.single { it.key == original.key }.edits)
            assertEquals(original.data["futureThing"], saved.data["futureThing"])
            assertEquals(JsonPrimitive("Sold"), saved.data["status"])
        }
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer))
            assertFailsWith<IllegalArgumentException> { save(c, rows, role = role) }
    }
    @Test fun restoredCompanionRequiresNewDepartureEvenWithAnOlderSavedSnapshot() {
        val host = row(1)
        val deleted = row(2, "pottedWithPlantId" to id(1), "deletedAt" to "2026-12-29T08:00:00Z")
        val restored = row(2, "pottedWithPlantId" to id(1))
        val opened = card(host, deleted)
        assertTrue(opened.companions.isEmpty())
        assertFailsWith<StocktakeChanged> { save(opened, listOf(host, restored)) }
        // Previously saved sheets could still contain the deleted raw companion.
        assertFailsWith<StocktakeChanged> { save(opened.copy(companions = listOf(deleted)), listOf(host, restored)) }
        val fresh = card(host, restored)
        val writes = save(fresh, listOf(host, restored)).writes
        assertEquals(setOf(host.key, restored.key), writes.filterIsInstance<RecordWrite.Edit>().map { it.key }.toSet())
    }

    @Test fun companionThatRegainedHostsStatusAlsoRequiresNewDeparture() {
        val host = row(1)
        val other = row(2, "pottedWithPlantId" to id(1), "status" to "GivenAway")
        val broughtBack = row(2, "pottedWithPlantId" to id(1), "status" to "Active")
        assertFailsWith<StocktakeChanged> { save(card(host, other), listOf(host, broughtBack)) }
        assertEquals(2, save(card(host, broughtBack), listOf(host, broughtBack)).writes.filterIsInstance<RecordWrite.Edit>().size)
    }


    @Test fun anOldDepartureCannotTakeAPlantThatHasMovedSinceTheWalk() {
        val original = card(row(1, "placeId" to id(10)))
        val moved = row(1, "PLACEID" to id(20))
        assertFailsWith<StocktakeChanged> { save(original, listOf(moved)) }
        val fresh = card(moved)
        assertTrue(save(fresh, listOf(moved)).left)
        val same = row(1, "PLACEID" to id(10).uppercase(), "notes" to "New note")
        assertTrue(save(original, listOf(same)).left)
    }

    @Test fun aDeletionVisibleToSyncNeedsPermissionBeforeDepartureCanRestoreIt() {
        val original = card(row(1))
        val hidden = RawRecord.read(space, "plants",
            """{"id":"${id(1)}","nickname":"New name","deletedAt":"2026-12-29T11:00:00Z","DeletedAt":null,"future":7}""")
        assertEquals(EditQuestion.Deleted, assertFailsWith<AskFirst> { save(original, listOf(hidden)) }.question)
        val writes = save(original, listOf(hidden), EditAnswers(bringBack = true)).writes
        val back = writes.filterIsInstance<RecordWrite.New>().single { it.record.key == hidden.key }.record
        assertEquals(JsonNull, back.data.webField("deletedAt"))
        assertFalse(back.data.isDeletedByNameOnly())
        assertEquals(JsonPrimitive("New name"), back.data["nickname"])
        assertEquals(JsonPrimitive(7), back.data["future"])
    }

}
