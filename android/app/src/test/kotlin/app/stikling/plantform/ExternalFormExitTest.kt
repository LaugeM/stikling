package app.stikling.plantform

import app.stikling.core.care.SubjectType
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ExternalFormExitTest {
    private val wish = UnsavedForm("00000000-0000-0000-0000-000000000001", FormPlace.More, "home", SubjectType.Wish, photos = true, opening = "first")
    private val note = UnsavedForm("note", FormPlace.Plants, "home", null, photos = false, opening = "underneath")
    private val link = "https://stikling.app/received/short"

    private fun snapshot(guard: UnsavedForms) = guard.coveredTabs("home", { f, drawn -> f.place == FormPlace.More || drawn },
        { _, drawn -> drawn })
    private fun restore(guard: UnsavedForms) = UnsavedForms({}, Json.decodeFromString<List<UnsavedForm>>(guard.save()))
    private fun restore(exit: ExternalFormExit) = Json.decodeFromString<ExternalFormExit>(Json.encodeToString(exit))

    @Test fun oneAnswerIsOnlyForTheDraftsThisTapWouldActuallyLose() {
        var dropped = 0
        var opened = 0
        val guard = UnsavedForms({ dropped++ })
        guard.draw(note, true) { fail("A link should keep the earlier page in Plants") }
        guard.cover(note.id)
        guard.draw(wish, true) { fail("The tab was still covered") }
        var exit = ExternalFormExit(snapshot(guard))
        guard.cover(wish.id)
        val lost = guard.remaining(exit.tabs, "home", forLink = true)
        assertEquals(listOf(wish), lost)
        exit = exit.tap("home", link, dirty = true, saving = false) { opened++ }
        assertEquals(0, opened)
        assertEquals(0, dropped)
        exit = restore(exit)
        assertEquals("home", exit.questionIn)
        assertNull(exit.approved("home", "link:$link"))
        exit = exit.stay()
        assertTrue(guard.knows(wish.id))
        assertTrue(guard.knows(note.id))
        assertEquals(0, dropped)
        exit = exit.tap("home", link, true, false) { opened++ }
        exit = exit.leave("home", link, lost, false) { opened++ }
        exit = exit.leave("home", link, lost, false) { opened++ } // A second click can't open it twice.
        assertEquals(1, opened)
        assertEquals(0, exit.today)
        assertNull(exit.approved("other", "link:$link"))
        assertNull(exit.approved("home", "today:1"))
        assertNull(exit.approved("home", "link:other"))
        assertNull(exit.handled("link:$link").approved("home", "link:$link"))
        guard.draw(wish, true) { dropped++ }
        var arrived = 0
        guard.ask(restore(exit).approved("home", "link:$link"), { _, drawn -> drawn }) { arrived++ }
        assertEquals(1, arrived)
        assertEquals(1, dropped)
        assertTrue(guard.asked.isEmpty())
        assertTrue(guard.knows(note.id))
        assertFalse(guard.knows(wish.id))
    }

    @Test fun aSaveBlocksBothTheInitialQuestionAndAnAlreadyDrawnLeaveButton() {
        var closed = 0
        val submission = FormSubmission()
        val draft = note.copy(submission = submission)
        val guard = UnsavedForms({})
        guard.draw(draft, true) {}
        val start = ExternalFormExit(snapshot(guard))
        submission.phase = FormSubmission.Phase.Writing
        for (destination in listOf(null, link)) {
            assertEquals(start, start.tap("home", destination, true, guard.isSaving) { closed++ })
        }
        val pending = start.tap("home", null, true, false) { closed++ }
        assertEquals(pending, pending.leave("home", null, listOf(draft), guard.isSaving) { closed++ })
        assertEquals(0, closed)
        val disk = restore(guard)
        assertFalse(disk.isSaving)
        assertEquals(listOf(note.id), disk.remaining(restore(pending).tabs, "home", false).map { it.id })
        submission.phase = FormSubmission.Phase.Saved
        assertTrue(guard.remaining(pending.tabs, "home", false).isEmpty())
        assertEquals(1, pending.leave("home", null, emptyList(), guard.isSaving) { closed++ }.today)
        assertEquals(1, closed)
    }

    @Test fun aDifferentCollectionNeverUsesOrConsumesTheOldDeclineOrApproval() {
        val guard = UnsavedForms({})
        guard.draw(wish, true) {}
        val pending = ExternalFormExit(snapshot(guard)).tap("home", null, true, false) { fail() }
        assertTrue(guard.remaining(pending.tabs, "other", false).isEmpty())
        assertEquals(pending, pending.leave("other", null, emptyList(), false) { fail("Wrong collection") })
        guard.draw(wish.copy(space = "other", opening = "second"), true) {}
        assertTrue(guard.remaining(pending.tabs, "home", true).isEmpty())
        assertNull(pending.stay().approved("other", "today:1"))
    }

    @Test fun acceptingBeforeRedrawDoesNotApproveANewOpeningWithTheSameFormId() {
        val guard = UnsavedForms({})
        guard.draw(note, true) {}
        val confirmed = snapshot(guard).today
        val newer = note.copy(opening = "next visit")
        guard.draw(newer, true) { fail("A different visit was never confirmed") }
        guard.ask(confirmed, { _, drawn -> drawn }) { fail("The new draft must be protected") }
        assertEquals(listOf(newer), guard.asked)
    }

    @Test fun aSlowPageDropsTheAgreedNoteButNotANewSheetThatReusesItsFormId() {
        val before = UnsavedForms({})
        before.draw(note, true) { fail() }
        val seen = snapshot(before)
        before.cover(note.id)
        var moved = false
        before.ask(seen.today, { _, drawn -> drawn }) { moved = true }
        assertTrue(moved)
        assertFalse(before.knows(note.id))
        for (same in listOf(false, true)) {
            val guard = restore(before)
            var left = 0
            val form = if (same) note else note.copy(opening = "new visit")
            guard.draw(form, null) { left++ } // Loading isn't another edit.
            assertEquals(0, left)
            guard.draw(form, true) { left++ }
            assertEquals(if (same) 1 else 0, left)
            assertEquals(!same, guard.knows(form.id))
        }
    }
}
