package app.stikling.growing

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.care.SubjectType
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.flowering.FlowerStage
import app.stikling.core.leaves.LeafForm
import app.stikling.core.leaves.LeafTrend
import app.stikling.core.model.FloweringStage
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.shelves.Variegation
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.isDeleted
import app.stikling.core.sync.CollectionRole
import app.stikling.photos.PhotoTarget
import app.stikling.storage.contract.MemoryRecordStore
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val space = MainSpaces.collection
private const val STAMPS = """"createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00""""

private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

class GrowingSessionTest {
    private val store = MemoryRecordStore()
    private var sent = 0
    private var time = Instant.parse("2026-12-21T12:00:00Z")
    private val clock = object : Clock {
        override fun now() = time
    }
    private val plant = id(1)
    private val batch = id(2)

    init {
        put("plants", 1, """"nickname":"Fern","status":"Active","fromTheFuture":{"kept":true}""")
        put("propagations", 2, """"nickname":"Cuttings","stage":"Rooted","type":"Cutting"""")
    }

    private fun session(role: CollectionRole? = null, photos: List<StoredPhoto> = emptyList()) = GrowingSession(
        store, if (role == null) ActiveRecords() else ActiveRecords(Login("Helper"), id(7), null, role), clock, TimeZone.UTC, isCurrent = { true }, saved = { sent++ },
        saveWithPhotos = { _, _, plan -> store.saveLocal(plan(store, photos)) },
    )

    private fun put(kind: String, n: Int, json: String, deleted: String = "null") = runBlocking {
        store.saveLocal(listOf(RawRecord.read(space, kind, """{"id":"${id(n)}",$json,$STAMPS,"deletedAt":$deleted}""")))
    }

    private fun live(kind: String) = runBlocking { store.list(space, kind) }.filterNot { it.isDeleted() }
    private fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.contentOrNull
    private fun read(type: SubjectType = SubjectType.Plant, of: String = plant) = runBlocking { session().read(type, of) }
    private inline fun <reified T : Throwable> fails(crossinline work: suspend () -> Unit): T {
        try {
            runBlocking { work() }
        } catch (error: Throwable) {
            if (error is T) return error
            throw error
        }
        throw AssertionError("Nothing was thrown.")
    }

    @Test
    fun aMarkIsReadBackAndWritesItsLine() {
        runBlocking { session().mark(plant, FlowerStage.Buds, LocalDate(2026, 12, 20), "one") }

        val now = checkNotNull(read().now)
        assertEquals(FloweringStage.Buds, now.stage)
        assertEquals("2026-12-20", live("floweringMarks").single().data.text("on"))
        assertEquals(live("timeline").single().key.id, live("floweringMarks").single().data.text("timelineEntryId"))
        assertEquals(1, sent)
    }

    @Test
    fun theSameFormSavedTwiceMakesOneMark() {
        runBlocking {
            repeat(2) { session().mark(plant, FlowerStage.Buds, LocalDate(2026, 12, 20), "one") }
            repeat(2) { session().addPast(plant, "2024-01", "2024-02", null, "two") }
            repeat(2) { session().addLeaf(SubjectType.Plant, plant, LeafForm("2026-12-20", Variegation.Low), "three") }
        }

        assertEquals(3, live("floweringMarks").size)
        assertEquals(1, live("leaves").size)
        assertEquals(3, sent)
    }

    @Test
    fun removingAMarkTakesItsLineAndTheFloweringFollows() {
        runBlocking {
            session().mark(plant, FlowerStage.Buds, LocalDate(2026, 12, 1), "one")
            session().mark(plant, FlowerStage.InFlower, LocalDate(2026, 12, 20), "two")
        }
        val newest = read().flowerings.single().marks.last().id

        runBlocking { session().removeMark(newest) }

        assertEquals(FloweringStage.Buds, read().now?.stage)
        assertEquals(1, live("timeline").size)
        // Another tap, or the same mark removed on another device
        runBlocking { session().removeMark(newest) }
        assertEquals(3, sent)
    }

    @Test
    fun aPastFloweringKeepsWhatIsKnown() {
        runBlocking { session().addPast(plant, null, "2024-05", "2024-06", "one") }

        val period = read().flowerings.single()
        assertEquals("2024-05", period.inFlower?.text)
        assertEquals("2024-06", period.done?.text)
        assertTrue(live("timeline").isEmpty())
    }

    @Test
    fun budsFlowersAndEndInTheSameMonthStayOneFinishedFloweringAfterRestart() {
        val token = "a6290895-da0b-4000-ab55-000000000311"
        repeat(2) { runBlocking { session().addPast(plant, "2026-12", "2026-12", "2026-12", token) } }
        val periods = read().flowerings
        assertEquals(1, periods.size)
        assertEquals(listOf(FloweringStage.Buds, FloweringStage.InFlower, FloweringStage.Done),
            periods.single().marks.map { it.stage })
        assertEquals(null, read().now)
        assertEquals(3, live("floweringMarks").size)
    }

    @Test
    fun stillWritesNoLine() {
        put("floweringMarks", 20, """"plantId":"$plant","stage":"Buds","on":"2026-05-01"""")
        val shown = checkNotNull(read().now)
        assertTrue(shown.stale)

        repeat(2) { runBlocking { session().still(plant, FlowerStage.Buds, shown.period.marks.last().id) } }
        assertEquals(2, live("floweringMarks").size)

        assertEquals(false, read().now?.stale)
        assertTrue(live("timeline").isEmpty())
    }

    @Test
    fun answeringAnOldBudsQuestionCannotReopenAFinishedFlowering() {
        put("floweringMarks", 20, """"plantId":"$plant","stage":"Buds","on":"2026-05-01"""")
        val shown = checkNotNull(read().now)
        assertTrue(shown.stale)
        put("floweringMarks", 21, """"plantId":"$plant","stage":"Done","on":"2026-12-20"""")
        runBlocking { session().still(plant, FlowerStage.Buds, shown.period.marks.last().id) }
        assertNull(read().now)
        assertEquals(2, live("floweringMarks").size)
        assertEquals(0, sent)
    }

    @Test
    fun anOldConfirmationCannotConfirmAnotherStaleFloweringAtTheSameStage() {
        put("floweringMarks", 20, """"plantId":"$plant","stage":"Buds","on":"2026-03-01"""")
        val first = checkNotNull(read().now)
        put("floweringMarks", 21, """"plantId":"$plant","stage":"Done","on":"2026-04-01"""")
        put("floweringMarks", 22, """"plantId":"$plant","stage":"Buds","on":"2026-06-01"""")
        assertTrue(checkNotNull(read().now).stale)
        runBlocking { session().still(plant, FlowerStage.Buds, first.period.marks.last().id) }
        val fresh = checkNotNull(read().now)
        assertTrue(fresh.stale)
        assertEquals(3, live("floweringMarks").size)
        runBlocking { session().still(plant, FlowerStage.Buds, fresh.period.marks.last().id) }
        assertEquals(false, checkNotNull(read().now).stale)
        assertEquals(4, live("floweringMarks").size)
    }

    @Test
    fun nothingNewGoesOnWhatIsDeleted() {
        put("plants", 3, """"nickname":"Gone"""", deleted = "\"2026-12-02T00:00:00.0000000+00:00\"")

        for (of in listOf(id(3), id(4))) {
            fails<GrowingGoneException> { session().mark(of, FlowerStage.Buds, LocalDate(2026, 12, 20), "a") }
            fails<GrowingGoneException> { session().still(of, FlowerStage.Buds, id(20)) }
            fails<GrowingGoneException> { session().addPast(of, null, "2024", null, "b") }
            fails<GrowingGoneException> { session().addLeaf(SubjectType.Plant, of, LeafForm("2026-12-20", Variegation.Low), "c") }
        }
        assertEquals(0, sent)
    }

    @Test
    fun aHelperAndAViewerOnlyRead() {
        put("leaves", 30, """"subjectType":"Plant","subjectId":"$plant","on":"2026-12-10","rating":"High"""")
        val form = LeafForm("2026-12-20", Variegation.Low)
        val opened = runBlocking { store.find(RecordKey(space, "leaves", id(30))) }!!.json

        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            fails<GrowingRefusedException> { session(role).mark(plant, FlowerStage.Buds, LocalDate(2026, 12, 20), "a") }
            fails<GrowingRefusedException> { session(role).addLeaf(SubjectType.Plant, plant, form, "b") }
            fails<GrowingRefusedException> { session(role).addLeaf(SubjectType.Plant, plant, form, "b", PhotoTarget(space, SubjectType.Plant, id(50), draft = true)) }
            fails<GrowingRefusedException> { session(role).editLeaf(opened, form) }
            fails<GrowingRefusedException> { session(role).removeLeaf(id(30)) }
            assertEquals(1, runBlocking { session(role).read(SubjectType.Plant, plant) }.leaves.size)
        }
        assertEquals(0, sent)
    }

    @Test
    fun aLeafIsSavedWithItsPhotos() {
        val photo = StoredPhoto(id(40), 100, 200, null, null, time)
        val target = PhotoTarget(space, SubjectType.Propagation, id(50), draft = true)

        runBlocking { session(photos = listOf(photo)).addLeaf(SubjectType.Propagation, batch, LeafForm("2026-12-20", Variegation.High, " Big "), id(50), target) }

        val read = read(SubjectType.Propagation, batch)
        val leaf = read.leaves.single().leaf
        assertEquals("Big", leaf.note)
        assertEquals(id(40), read.photos[leaf.id])
        // The photos stand on the leaf's own line and not on one more
        assertEquals(1, live("timeline").size)
        assertEquals(1, sent)

        runBlocking { session().removeLeaf(leaf.id) }
        assertTrue(read(SubjectType.Propagation, batch).leaves.isEmpty())
        assertEquals("Photo", live("timeline").single().data.text("kind"))
        assertEquals(1, (live("timeline").single().data["photoIds"] as JsonArray).size)
    }

    @Test
    fun aLeafChangedElsewhereIsAskedAbout() {
        put("leaves", 30, """"subjectType":"Plant","subjectId":"$plant","on":"2026-12-10","rating":"High","note":null,"later":[1]""")
        val opened = read().leafRows.getValue(id(30))
        put("leaves", 30, """"subjectType":"Plant","subjectId":"$plant","on":"2026-12-10","rating":"Low","note":"Theirs","later":[1]""")
        val mine = LeafForm("2026-12-10", Variegation.Medium)

        val question = fails<AskFirst> { session().editLeaf(opened, mine) }.question as EditQuestion.Newer
        val answers = EditAnswers().pick(question.conflicts.single(), EditChoice.Mine)
        runBlocking { session().editLeaf(opened, mine, answers) }

        val saved = live("leaves").single().data
        assertEquals("Medium", saved.text("rating"))
        assertEquals("Theirs", saved.text("note"))
        assertEquals("[1]", saved["later"].toString())
    }

    @Test
    fun aLeafDeletedElsewhereCanComeBack() {
        runBlocking { session().addLeaf(SubjectType.Plant, plant, LeafForm("2026-12-10", Variegation.High), "one") }
        val before = read()
        val opened = before.leafRows.values.single()
        runBlocking { session().removeLeaf(before.leaves.single().leaf.id) }
        val mine = LeafForm("2026-12-10", Variegation.Reverted)

        assertEquals(EditQuestion.Deleted, fails<AskFirst> { session().editLeaf(opened, mine) }.question)
        runBlocking { session().editLeaf(opened, mine, EditAnswers(bringBack = true)) }

        assertEquals(LeafTrend.NewestReverted, read().trend)
        assertEquals(1, live("timeline").size)
    }

    @Test
    fun aLeafThatComesBackFromAnotherDevicesDeletionKeepsItsPhotos() {
        put("photos", 40, """"plantId":"$plant","width":100,"height":200""")
        put("timeline", 41, """"subjectType":"Plant","subjectId":"$plant","kind":"Change","photoIds":["${id(40)}"],"occurredAt":"2026-12-10T12:00:00Z"""")
        put("leaves", 30, """"subjectType":"Plant","subjectId":"$plant","on":"2026-12-10","rating":"High","timelineEntryId":"${id(41)}"""")
        val before = read()
        assertEquals(id(40), before.photos[id(30)])
        // What the server sends of a deleted record is only its id and dates
        runBlocking {
            store.saveLocal(listOf(RawRecord.read(space, "leaves",
                """{"id":"${id(30)}",$STAMPS,"deletedAt":"2026-12-11T00:00:00.0000000+00:00"}""")))
        }

        runBlocking {
            session().editLeaf(before.leafRows.getValue(id(30)), LeafForm("2026-12-10", Variegation.Low), EditAnswers(bringBack = true))
        }

        assertEquals(id(40), read().photos[id(30)])
        assertEquals(id(41), live("timeline").single().key.id)
    }

    @Test
    fun aPlantShowsTheLeavesOfItsCutting() {
        put("plants", 5, """"nickname":"New","fromPropagationId":"$batch","acquiredOn":"2026-12-15"""")
        put("leaves", 31, """"subjectType":"Propagation","subjectId":"$batch","on":"2026-12-10","rating":"High"""")
        put("leaves", 32, """"subjectType":"Propagation","subjectId":"$batch","on":"2026-12-18","rating":"High"""")
        put("leaves", 33, """"subjectType":"Plant","subjectId":"${id(5)}","on":"2026-12-20","rating":"Glowing"""")

        val leaves = read(of = id(5)).leaves

        assertEquals(listOf(id(33) to false, id(31) to true), leaves.map { it.leaf.id to it.asCutting })
        assertNull(leaves.first().leaf.rating)
    }
}
