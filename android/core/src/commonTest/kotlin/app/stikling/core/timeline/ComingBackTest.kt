package app.stikling.core.timeline

import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineEntry
import app.stikling.core.care.TimelineKind
import app.stikling.core.model.Plant
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.Propagation
import app.stikling.core.model.PropagationStage
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.PlantLogWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.TodayData
import app.stikling.core.today.WriteContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray

class ComingBackTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val zone: TimeZone = UtcOffset.ZERO.asTimeZone()
    private val today = LocalDate(2026, 12, 17)
    private val me = id(90)

    private fun id(number: Int) = "00000000-0000-4000-8000-${number.toString().padStart(12, '0')}"
    private fun context(person: String? = me) =
        WriteContext(space, Instant.parse("2026-12-17T12:00:00Z"), zone, person) { id(999) }
    private fun writes(role: CollectionRole = CollectionRole.Editor) = HistoryWrites(context(), role)

    private fun note(fields: String = """"comesBackOn":"2026-12-17"""", by: String = me) = RawRecord.read(
        space, "timeline",
        """{"id":"${id(1)}","subjectType":"Plant","subjectId":"${id(2)}","kind":"Note","text":"Repot me",
            "occurredAt":"2025-12-17T12:00:00Z","createdBy":"$by",$fields}""",
    )

    private fun RawRecord.after(write: List<RecordWrite>) = editToSave((write.single() as RecordWrite.Edit).edits)
    private fun RawRecord.text(name: String) = (data[name] as? JsonPrimitive)?.takeIf { it != JsonNull }?.content

    @Test
    fun aLeapDayComesRoundOnTheTwentyEighthAndStaysThere() {
        assertEquals(LocalDate(2027, 2, 28), nextYear(LocalDate(2024, 2, 29), today))
        assertEquals(LocalDate(2025, 2, 28), nextYear(LocalDate(2024, 2, 29), LocalDate(2024, 3, 1)))
    }

    @Test
    fun anOldNoteComesBackTheNextTimeItsDayComesRound() {
        val choice = BringBackChoice(BringBack.SameDayNextYear)
        assertEquals(LocalDate(2027, 5, 1), choice.resolve(LocalDate(2020, 5, 1), today))
        // Today itself is not after today
        assertEquals(LocalDate(2027, 12, 17), choice.resolve(LocalDate(2025, 12, 17), today))
        assertTrue(choice.isValid(today, today))
    }

    @Test
    fun aStoredDayStaysValidAfterItHasPassedAndANewOneMustLieAhead() {
        val past = LocalDate(2026, 3, 1)
        val choice = BringBackChoice.of(past)
        assertTrue(choice.isValid(today, today, stored = past))
        assertFalse(choice.isValid(today, today))
        assertFalse(BringBackChoice(BringBack.OnADay, today).isValid(today, today))
        assertFalse(BringBackChoice(BringBack.OnADay).isValid(today, today))
        assertTrue(BringBackChoice().isValid(today, today))
    }

    @Test
    fun onADayStartsFromTheSameDayNextYearAndKeepsAPickedDay() {
        val picked = BringBackChoice().picking(BringBack.OnADay, today, today)
        assertEquals(LocalDate(2027, 12, 17), picked.picked)
        val same = picked.picking(BringBack.SameDayNextYear, today, today)
        assertEquals(picked.picked, same.picking(BringBack.OnADay, today, today).picked)
        assertNull(BringBackChoice().picking(BringBack.SameDayNextYear, today, today).picked)
    }

    @Test
    fun doneAndAgainAnswerOnlyTheDayTheNoteStillWaitsFor() {
        val row = note()
        val done = row.after(writes().answerComingBack(row, zone, today, again = false))
        assertEquals("2026-12-17", done.text("cameBackDoneOn"))
        assertEquals("2026-12-17", done.text("comesBackOn"))
        assertEquals("Repot me", done.text("text"))
        assertTrue(writes().answerComingBack(done, zone, today, again = false).isEmpty())
        assertTrue(writes().answerComingBack(done, zone, today, again = true).isEmpty())

        val again = row.after(writes().answerComingBack(row, zone, today, again = true))
        assertEquals("2027-12-17", again.text("comesBackOn"))
        assertNull(again.text("cameBackDoneOn"))
        // Today showed the day before it was moved
        assertTrue(writes().answerComingBack(again, zone, today, again = false).isEmpty())
        assertTrue(writes().answerComingBack(again, zone, today, again = true).isEmpty())
    }

    @Test
    fun theSpellingThePagesReadIsAnsweredAndSyncGetsItsDate() {
        val row = note(""""comesBackOn":"2027-01-01","ComesBackOn":"2026-12-17","UpdatedAt":"2026-01-01T00:00:00Z"""")
        val again = row.after(writes().answerComingBack(row, zone, today, again = true))
        assertEquals("2027-12-17", again.text("ComesBackOn"))
        // The one no page reads goes, so the two can't disagree
        assertFalse("comesBackOn" in again.data)
        assertEquals(again.text("updatedAt"), again.text("UpdatedAt"))
        assertTrue(again.text("updatedAt")!!.startsWith("2026-12-17"))
    }

    @Test
    fun aHelperAnswersTheirOwnNoteAndNotAnothers() {
        val own = note()
        assertEquals(1, writes(CollectionRole.Helper).answerComingBack(own, zone, today, again = false).size)
        val other = note(by = id(91))
        assertFailsWith<IllegalArgumentException> {
            writes(CollectionRole.Helper).answerComingBack(other, zone, today, again = false)
        }
        assertFailsWith<IllegalArgumentException> {
            writes(CollectionRole.Viewer).answerComingBack(own, zone, today, again = false)
        }
    }

    @Test
    fun correctingTheTextOfANoteThatIsDoneDoesNotBringItBack() {
        val row = note(""""comesBackOn":"2026-12-01","cameBackDoneOn":"2026-12-02"""")
        val written = LocalDate(2025, 12, 17)
        val write = PlantLogWrites(context(), CollectionRole.Editor).correctEntry(
            id(2), row, "Repotted", written, listOf(row), bringBack = BringBackChoice.of(LocalDate(2026, 12, 1)),
        )
        val after = row.after(write)
        assertEquals("Repotted", after.text("text"))
        assertEquals("2026-12-01", after.text("comesBackOn"))
        assertEquals("2026-12-02", after.text("cameBackDoneOn"))
    }

    @Test
    fun aNewDayInACorrectionIsOneWriteThatBringsTheNoteBack() {
        val row = note(""""comesBackOn":"2026-12-01","cameBackDoneOn":"2026-12-02"""")
        val written = LocalDate(2025, 12, 17)
        val write = PlantLogWrites(context(), CollectionRole.Editor).correctEntry(
            id(2), row, "Repotted", written, listOf(row), bringBack = BringBackChoice(BringBack.OnADay, LocalDate(2027, 3, 1)),
        )
        val after = row.after(write)
        assertEquals("Repotted", after.text("text"))
        assertEquals("2027-03-01", after.text("comesBackOn"))
        assertNull(after.text("cameBackDoneOn"))
        assertEquals(1, after.data.getValue("edits").jsonArray.size)

        // Only the day to come back changed, so there is no earlier version to keep
        val only = row.after(PlantLogWrites(context(), CollectionRole.Editor).correctEntry(
            id(2), row, "Repot me", written, listOf(row), bringBack = BringBackChoice(),
        ))
        assertNull(only.text("comesBackOn"))
        assertNull(only.data["edits"])
    }

    @Test
    fun aNoteOfOnlyPhotosKeepsItsDayAndTakesANewOneUntilItIsCorrected() {
        // A helper's photos without text are saved as a note
        val photo = RawRecord.read(space, "photos",
            """{"id":"${id(3)}","subjectType":"Plant","subjectId":"${id(2)}","takenAt":"2025-12-17T12:00:00Z"}""")
        val row = RawRecord.read(space, "timeline",
            """{"id":"${id(1)}","subjectType":"Plant","subjectId":"${id(2)}","kind":"Note","photoIds":["${id(3)}"],
                "occurredAt":"2025-12-17T12:00:00Z","createdBy":"$me","comesBackOn":"2026-12-24","cameBackDoneOn":null}""")
        val written = LocalDate(2025, 12, 17)
        fun correct(day: LocalDate, choice: BringBackChoice) = PlantLogWrites(context(), CollectionRole.Editor)
            .correctEntry(id(2), row, "", day, listOf(row, photo), bringBack = choice)
        val stored = BringBackChoice.of(LocalDate(2026, 12, 24))

        assertTrue(correct(written, stored).isEmpty())
        val moved = row.after(correct(written, BringBackChoice(BringBack.OnADay, LocalDate(2027, 3, 1))))
        assertEquals("2027-03-01", moved.text("comesBackOn"))
        assertEquals("Note", moved.text("kind"))

        // Corrected without text it is an entry of photos, which has no day, as on the web
        val edits = correct(LocalDate(2025, 12, 16), stored).filterIsInstance<RecordWrite.Edit>().first { it.key == row.key }
        val corrected = row.editToSave(edits.edits)
        assertEquals("Photo", corrected.text("kind"))
        assertNull(corrected.text("comesBackOn"))
    }

    @Test
    fun aReturningNoteNamesAndOpensItsOwnKindEvenWhenTheIdsMatch() {
        val plant = Plant(id(1), nickname = "A fern")
        val cutting = Propagation(id(1), nickname = "B cutting")
        val note = TimelineEntry(id(21), plant.id, SubjectType.Plant, TimelineKind.Note, comesBackOn = today)
        val other = note.copy(id = id(22), subjectType = SubjectType.Propagation)
        val pot = note.copy(id = id(23), subjectType = SubjectType.Pot)
        val data = TodayData(plants = listOf(plant), propagations = listOf(cutting), comingBack = listOf(other, pot, note))

        assertEquals(listOf(ComingNote(note, plant), ComingNote(other, cutting)), data.notesComingBack(today, "en"))
        assertEquals(listOf(ComingNote(other, cutting)), data.copy(plants = emptyList()).notesComingBack(today, "da"))
        assertEquals(listOf(ComingNote(note, plant)), data.copy(propagations = emptyList()).notesComingBack(today, "da"))
    }

    @Test
    fun todayHasTheWaitingNotesWhoseDayHasComeOldestDayFirst() {
        fun entry(number: Int, on: LocalDate?, subject: Int = 1, done: LocalDate? = null,
            kind: TimelineKind = TimelineKind.Note, deleted: Boolean = false, type: SubjectType = SubjectType.Plant,
        ) = TimelineEntry(
            id = id(number), subjectId = id(subject), subjectType = type, kind = kind, comesBackOn = on, cameBackDoneOn = done,
            deletedAt = if (deleted) Instant.parse("2026-01-01T00:00:00Z") else null,
        )
        val data = TodayData(
            plants = listOf(
                Plant(id = id(1), nickname = "Fern"), Plant(id = id(2), nickname = "Aloe"),
                Plant(id = id(3), nickname = "Gone", status = PlantStatus.Died),
            ),
            propagations = listOf(
                Propagation(id = id(4), nickname = "Basil"),
                Propagation(id = id(5), nickname = "Finished", stage = PropagationStage.Failed),
            ),
            comingBack = listOf(
                entry(10, today), entry(11, today, subject = 2), entry(12, LocalDate(2026, 12, 1)),
                entry(13, today, subject = 4, type = SubjectType.Propagation), entry(14, LocalDate(2026, 12, 18)), entry(15, today, done = today),
                entry(16, today, kind = TimelineKind.Photo), entry(17, today, deleted = true),
                entry(18, today, subject = 3), entry(19, today, subject = 5, type = SubjectType.Propagation), entry(20, null),
            ),
        )
        assertEquals(listOf(12, 11, 13, 10).map(::id), data.notesComingBack(today, "en").map { it.entry.id })
    }
}
