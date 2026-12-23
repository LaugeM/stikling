package app.stikling.core.propagations

import app.stikling.core.plantform.PlantFlag
import app.stikling.core.plantform.PlantVerdict
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

/** What an action from a propagation's page does when it isn't as it was when the page was read. The writes have vectors. */
class BatchActionPlanTest {
    private val space = RecordSpace(RecordOwner.Collection, "sample")
    private val now = Instant.parse("2026-12-17T09:00:00Z")
    private val today = LocalDate(2026, 12, 17)
    private var made = 0
    private fun id(n: Int) = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"

    /** One of the five failed, so four are left. */
    private fun batch(more: String = "", stage: String = "Rooting", failed: Int = 1) = RawRecord.read(space, "propagations",
        """{"id":"${id(1)}","nickname":"Fern","type":"Cutting","medium":"Water","stage":"$stage","initialCount":5,"failedCount":$failed,
            "startedOn":"2026-12-01","future":{"kept":[1,null]}$more}""")

    private fun plan(action: BatchAction, row: RawRecord, role: CollectionRole = CollectionRole.Editor) =
        BatchActionPlan.plan(action, row, role, WriteContext(space, now, TimeZone.UTC, null) { id(900 + ++made) })

    private fun after(action: BatchAction, row: RawRecord): JsonObject = assertNotNull(plan(action, row)).filterIsInstance<RecordWrite.Edit>()
        .filter { it.key == row.key }.fold(row) { stored, write -> stored.edit(write.edits) }.data

    private fun standing(row: RawRecord) = assertNotNull(BatchStanding.read(row.data, CollectionRole.Editor, today, null, TimeZone.UTC))
    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.part(key: String) = this[key] as? JsonObject

    @Test
    fun anActionChangesItsOwnFieldsAndKeepsTheRest() {
        val row = batch()
        fun changed(action: BatchAction): Set<String> {
            val after = after(action, row)
            return (row.data.keys + after.keys).filter { row.data[it] != after[it] && after[it] != JsonNull }.toSet() - setOf("updatedAt", "createdAt")
        }
        assertEquals(setOf("dormantSince"), changed(BatchAction.Rest(today)))
        assertEquals(setOf("spareCount"), changed(BatchAction.Spares(0, 2)))
        assertEquals(setOf("hiddenFromPublicPage"), changed(BatchAction.Hide(true)))
        assertEquals(setOf("attention"), changed(BatchAction.Flag(null, PlantFlag("Change the water"))))
        assertEquals(setOf("attention", "attentionLater"), changed(BatchAction.Flag(null, PlantFlag("Change the water", "2027-03"))))
        assertEquals(setOf("verdict", "verdictReason", "verdictRating"), changed(BatchAction.Verdict(PlantVerdict(), PlantVerdict("Keep", "Dark leaves", 4))))
        assertEquals(setOf("deletedAt"), changed(BatchAction.Delete))
    }

    @Test
    fun whatIsAlreadySoIsNotDoneTwice() {
        assertNull(plan(BatchAction.Rest(today), batch(""","dormantSince":"2026-12-05"""")))
        // Once the day from elsewhere was shown it can be replaced, and the same day needs nothing
        val resting = batch(""","dormantSince":"2026-12-05"""")
        assertEquals("$today", after(BatchAction.Rest(today, LocalDate(2026, 12, 5)), resting).text("dormantSince"))
        assertEquals(emptyList(), plan(BatchAction.Rest(LocalDate(2026, 12, 5)), resting))
        assertEquals(emptyList(), plan(BatchAction.WakeUp, batch()))
        assertEquals(emptyList(), plan(BatchAction.ClearFlag(today, "Look closer"), batch()))
        assertEquals(emptyList(), plan(BatchAction.Hide(false), batch()))
        assertEquals(emptyList(), plan(BatchAction.Spares(2, 2), batch(""","spareCount":2""")))
        assertFailsWith<IllegalArgumentException> { plan(BatchAction.Rest(LocalDate(2026, 12, 18)), batch()) }
    }

    @Test
    fun aFlagKeepsWhatWasNotTouchedHereAndChangedElsewhere() {
        val was = PlantFlag("Look closer", "2027-01")
        val moved = batch(""","attention":{"reason":"Look closer","since":"2026-12-10"},"attentionLater":{"flagSince":"2026-12-10","from":"2027-03"}""")
        val reworded = after(BatchAction.Flag(was, PlantFlag("Spots on a leaf", "2027-01"), LocalDate(2026, 12, 10)), moved)
        assertEquals("Spots on a leaf", reworded.part("attention")?.text("reason"))
        assertEquals("2027-03", reworded.part("attentionLater")?.text("from"))
        // Both reworded it, so the other one is shown first
        val both = batch(""","attention":{"reason":"New roots","since":"2026-12-10"}""")
        assertNull(plan(BatchAction.Flag(PlantFlag("Look closer"), PlantFlag("Spots on a leaf"), LocalDate(2026, 12, 10)), both))
        // Another flag, or none, is there now
        assertNull(plan(BatchAction.Flag(PlantFlag("New roots"), PlantFlag("Spots"), LocalDate(2026, 12, 9)), both))
        assertNull(plan(BatchAction.Flag(null, PlantFlag("Spots")), both))
        assertNull(plan(BatchAction.Flag(PlantFlag("New roots"), PlantFlag("Spots"), LocalDate(2026, 12, 10)), batch()))
        assertNull(plan(BatchAction.ClearFlag(LocalDate(2026, 12, 9), "New roots"), both))
        // Another device reworded it before Done was tapped here
        assertNull(plan(BatchAction.ClearFlag(LocalDate(2026, 12, 10), "Look closer"), both))
        assertEquals(JsonNull, after(BatchAction.ClearFlag(LocalDate(2026, 12, 10), "New roots"), both)["attention"])
    }

    @Test
    fun aVerdictKeepsWhatWasNotTouchedHereAndChangedElsewhere() {
        val stored = batch(""","verdict":"Undecided","verdictReason":"Weak roots","verdictRating":2""")
        val was = PlantVerdict("Undecided", "Small", 2)
        val kept = after(BatchAction.Verdict(was, was.copy(verdict = "Keep")), stored)
        assertEquals(listOf("Keep", "Weak roots", "2"), listOf("verdict", "verdictReason", "verdictRating").map { kept.text(it) })
        assertNull(plan(BatchAction.Verdict(was, was.copy(reason = "Dark leaves")), stored))
        // The other device gave another answer
        assertNull(plan(BatchAction.Verdict(PlantVerdict("Keep"), PlantVerdict("Pass")), stored))
        assertEquals(null, after(BatchAction.Verdict(was, PlantVerdict()), stored).text("verdict"))
    }

    @Test
    fun aDayAFlagWaitsForThatBothChangedIsShownBeforeItIsReplaced() {
        val raised = LocalDate(2026, 12, 10)
        fun waiting(from: String) = batch(""","attention":{"reason":"Look closer","since":"$raised"},"attentionLater":{"flagSince":"$raised","from":"$from"}""")
        fun flag(was: String?, now: String?) = BatchAction.Flag(PlantFlag("Look closer", was), PlantFlag("Look closer", now), raised)
        fun JsonObject.from() = part("attentionLater")?.text("from")

        assertNull(plan(flag("2027-01", "2027-03"), waiting("2027-02")))
        assertNull(plan(flag("2027-01", null), waiting("2027-02")))
        assertEquals("2027-03", after(flag("2027-02", "2027-03"), waiting("2027-02")).from())
        assertNull(after(flag("2027-02", null), waiting("2027-02")).from())
        // The sheet shows a flag whose day has come as one that doesn't wait
        assertEquals("2027-03", after(flag(null, "2027-03"), waiting("2026-12-15")).from())
        assertNull(plan(flag("2027-01", "2027-03"), waiting("2026-12-15")))
    }

    @Test
    fun aRatingThatBothChangedIsShownBeforeItIsReplaced() {
        val stored = batch(""","verdict":"Keep","verdictReason":"Weak roots","verdictRating":2""")
        val was = PlantVerdict("Keep", "Weak roots", 4)
        assertNull(plan(BatchAction.Verdict(was, was.copy(rating = 5)), stored))
        assertEquals("5", after(BatchAction.Verdict(was.copy(rating = 2), was.copy(rating = 5)), stored).text("verdictRating"))
        assertEquals(emptyList(), plan(BatchAction.Verdict(was, was.copy(rating = 2)), stored))
        // One that wasn't touched here follows what is stored
        assertEquals("2", after(BatchAction.Verdict(was, was.copy(verdict = "Pass")), stored).text("verdictRating"))
    }

    @Test
    fun noMoreAreOfferedThanAreLeft() {
        assertEquals("4", after(BatchAction.Spares(0, 4), batch()).text("spareCount"))
        assertNull(plan(BatchAction.Spares(0, 5), batch()))
        assertNull(plan(BatchAction.Spares(0, 3), batch(""","spareCount":2""")))
        assertEquals(null, after(BatchAction.Spares(2, 0), batch(""","spareCount":2""")).text("spareCount"))
        assertFailsWith<IllegalArgumentException> { plan(BatchAction.Spares(0, -1), batch()) }
    }

    @Test
    fun aFinishedOneCanStillBeJudgedAndDeleted() {
        for ((stage, failed) in listOf("Done" to 1, "Failed" to 5)) {
            val row = batch(""","givenAwayCount":${5 - failed},"finishedOn":"2026-12-10"""", stage, failed)
            for (action in listOf(BatchAction.Rest(today), BatchAction.WakeUp, BatchAction.Spares(0, 1), BatchAction.Hide(true), BatchAction.Flag(null, PlantFlag("Look closer"))))
                assertNull(plan(action, row), "$stage $action")
            assertEquals("Pass", after(BatchAction.Verdict(PlantVerdict(), PlantVerdict("Pass")), row).text("verdict"))
            assertNotNull(after(BatchAction.Delete, row).text("deletedAt"))
        }
    }

    @Test
    fun onlySomeoneWhoCanChangePropagationsMayUseThem() {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer))
            for (action in listOf(BatchAction.Delete, BatchAction.WakeUp, BatchAction.ClearFlag(today, "Look closer")))
                assertFailsWith<IllegalArgumentException>("$role $action") { plan(action, batch(), role) }
    }

    @Test
    fun theStandingSaysWhatThePageShows() {
        val row = standing(batch(""","attention":{"reason":"Look closer","since":"2026-12-10"},"attentionLater":{"flagSince":"2026-12-10","from":"2027-01"},
            "verdict":"Keep","verdictRating":4"""))
        assertEquals(PlantFlag("Look closer", "2027-01"), row.flag)
        assertEquals("2027-01", row.waitsFor(today))
        assertNull(row.waitsFor(LocalDate(2027, 1, 1)))
        assertEquals(PlantVerdict("Keep", null, 4), row.verdict)
        assertTrue(row.canBePublic)
        assertFalse(standing(batch(stage = "Failed", failed = 5)).canBePublic)
        // A later that was set for another flag doesn't count
        assertNull(standing(batch(""","attention":{"reason":"Look closer","since":"2026-12-11"},"attentionLater":{"flagSince":"2026-12-10","from":"2027-01"}""")).waitsFor(today))
    }
}
