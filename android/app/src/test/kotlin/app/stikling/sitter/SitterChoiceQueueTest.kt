package app.stikling.sitter

import app.stikling.ActiveRecords
import app.stikling.core.care.*
import app.stikling.core.edits.*
import app.stikling.core.model.SITTER_SHEET_ID
import app.stikling.core.storage.*
import app.stikling.storage.contract.MemoryRecordStore
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SitterChoiceQueueTest {
    @get:Rule val temp = TemporaryFolder()
    private val store = MemoryRecordStore()
    private val owner = ActiveRecords()
    private val notes by lazy { SitterNotes(temp.root, owner.space) }
    private val journal by lazy { SitterChoiceJournal(SitterNotes.folder(temp.root, owner.space)) }
    private val session by lazy { SitterSession(store, owner, { true }, {}, notes) }
    private val plant = "f31f0000-0000-4000-8000-000000000001"
    private val otherPlant = "f31f0000-0000-4000-8000-000000000002"
    private val page = Any()
    private fun sheet(layout: String) = RawRecord.read(owner.space, "sitterSheets",
        """{"id":"$SITTER_SHEET_ID","layout":"$layout","futureField":7}""")
    private fun live(id: String) = RawRecord.read(owner.space, "plants",
        """{"id":"$id","nickname":"Synthetic fern","waterBy":"Bottom","futureField":"kept"}""")
    private fun gone(row: RawRecord) = RawRecord.read(owner.space, row.key.kind,
        """{"id":"${row.key.id}","updatedAt":"2026-01-01T11:00:00Z","deletedAt":"2026-01-01T11:00:00Z"}""")
    private suspend fun CoroutineScope.queue(data: SitterData) =
        SitterChoiceQueue(journal, this) { true }.also { it.restore(); assertTrue(it.loaded(page, 0, data)) }
    private suspend fun CoroutineScope.settle() = coroutineContext.job.children.toList().joinAll()

    @Test fun aSlowWriteThenATapBackToTheOriginalCommitsTheLastTapOnce() = runBlocking {
        val open = session.load()
        val q = queue(open)
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        var attempts = 0
        val write: WriteSitterChoice = { pick, answers ->
            if (++attempts == 1) { entered.complete(Unit); resume.await() }
            session.saveChoice(pick, answers)
        }
        q.choose("layout", "Visits", open, write)
        entered.await()
        q.choose("layout", "Labels", open, write)
        assertEquals(SitterLayout.Labels, q.paper(open).choices.layout)
        resume.complete(Unit)
        settle()
        assertEquals(2, attempts)
        assertEquals(SitterLayout.Labels, session.load().choices.layout)
        assertTrue(q.pending.items.isEmpty())
        assertFalse(q.failed)
        assertTrue(journal.read().items.isEmpty())
        assertFalse(q.loaded(page, 0, open)) // old read finished after both successful writes
    }

    @Test fun theRowAtOpeningNotTheOneFromAReloadIsUsedToAskBeforeOverwriting() = runBlocking {
        store.saveLocal(listOf(sheet("Labels")))
        val open = session.load()
        val q = queue(open)
        store.saveLocal(listOf(sheet("Visits")))
        val other = session.load()
        assertTrue(q.loaded(page, q.writes, other))
        q.choose("layout", "Chart", other, session::saveChoice)
        settle()
        val ask = checkNotNull(q.question)
        val conflict = (ask.form.question as EditQuestion.Newer).conflicts.single()
        assertEquals("Visits", conflict.newer["value"]?.jsonPrimitive?.content)
        assertEquals("Chart", conflict.mine["value"]?.jsonPrimitive?.content)
        assertEquals(SitterLayout.Visits, session.load().choices.layout)
        assertEquals(open.sheetRecord!!.json, journal.read().items.single().before.row)
        ask.form.pick(conflict, EditChoice.Newer)
        q.retry(session::saveChoice, ask)
        settle()
        assertFalse(q.failed)
        assertTrue(q.pending.items.isEmpty())
        assertEquals(SitterLayout.Visits, session.load().choices.layout)
    }

    @Test fun oneYesDoesNotRestoreAnotherDeletedPlantOrTheSamePlantAfterItWasSaved() = runBlocking {
        val a = live(plant)
        val b = live(otherPlant)
        store.saveLocal(listOf(a, b))
        val open = session.load()
        val q = queue(open)
        store.saveLocal(listOf(gone(a), gone(b)))
        q.choose("water:$plant", "Top", open, session::saveChoice)
        q.choose("water:$otherPlant", "Soak", open, session::saveChoice)
        settle()
        val yes = checkNotNull(q.question)
        assertEquals(EditQuestion.Deleted, yes.form.question)
        assertEquals("water:$plant", yes.pick.field)
        yes.form.bringBack()
        q.retry(session::saveChoice, yes)
        settle()
        val next = checkNotNull(q.question)
        assertEquals(EditQuestion.Deleted, next.form.question)
        assertEquals("water:$otherPlant", next.pick.field)
        assertFalse(next.form.answers.bringBack)
        assertTrue(store.find(b.key)!!.isDeleted())
        val broughtBack = store.find(a.key)!!
        assertFalse(broughtBack.isDeleted())
        assertEquals("Top", broughtBack.data.webField("waterBy")?.jsonPrimitive?.content)
        assertEquals("kept", broughtBack.data.webField("futureField")?.jsonPrimitive?.content)
        q.leaveDeleted(next, session::saveChoice)
        settle()
        store.saveLocal(listOf(gone(broughtBack)))
        q.choose("water:$plant", "Soak", open, session::saveChoice)
        settle()
        assertEquals(EditQuestion.Deleted, q.question?.form?.question)
        assertFalse(q.question!!.form.answers.bringBack)
        assertTrue(store.find(a.key)!!.isDeleted())
        q.retry(session::saveChoice, yes) // stale button callback after another question opened
        settle()
        assertTrue(store.find(a.key)!!.isDeleted())
        assertTrue(store.find(b.key)!!.isDeleted())
    }

    @Test fun aFullTombstoneCanAskBothQuestionsBeforeThatOneWrite() = runBlocking {
        store.saveLocal(listOf(sheet("Labels")))
        val open = session.load()
        val q = queue(open)
        val changed = sheet("Visits")
        store.saveLocal(listOf(RawRecord.read(owner.space, changed.key.kind,
            changed.json.dropLast(1) + ""","deletedAt":"2026-01-03T08:00:00Z"}""")))
        q.choose("layout", "Chart", open, session::saveChoice)
        settle()
        val deleted = checkNotNull(q.question)
        assertEquals(EditQuestion.Deleted, deleted.form.question)
        deleted.form.bringBack()
        q.retry(session::saveChoice, deleted)
        settle()
        val conflict = checkNotNull(q.question)
        assertTrue(conflict.form.question is EditQuestion.Newer)
        q.retry(session::saveChoice, conflict) // saving without choosing should say what is missing
        settle()
        val missing = checkNotNull(q.question)
        assertTrue("value" in missing.form.skipped)
        missing.form.pick((missing.form.question as EditQuestion.Newer).conflicts.single(), EditChoice.Mine)
        q.retry(session::saveChoice, missing)
        settle()
        assertFalse(q.failed)
        assertFalse(store.find(changed.key)!!.isDeleted())
        assertEquals(SitterLayout.Chart, session.load().choices.layout)
    }

    @Test fun failedClearAndWarningSurviveAnotherReloadAndAFreshQueueUntilRetried() = runBlocking {
        val a = live(plant)
        store.saveLocal(listOf(a))
        val open = session.load()
        val q = queue(open)
        q.choose("water:$plant", null, open) { _, _ -> error("synthetic storage failure") }
        settle()
        assertTrue(q.failed)
        assertTrue(q.loaded(page, q.writes, session.load()))
        assertTrue(q.failed)
        assertNull(q.paper(open).sourceFor("water:$plant")!!.value)
        val fresh = queue(session.load())
        assertTrue(fresh.failed)
        assertEquals(a.json, fresh.pending.items.single().before.row)
        assertNull(fresh.pending.items.single().value)
        fresh.retry(session::saveChoice, null)
        settle()
        assertFalse(fresh.failed)
        assertTrue(fresh.pending.items.isEmpty())
        assertTrue(journal.read().items.isEmpty())
        assertNull(store.find(a.key)!!.data.webField("waterBy")?.jsonPrimitive?.contentOrNull)
    }
    @Test fun aChoiceCanBeRecoveredWhileTheVeryFirstJournalCheckpointIsHeld() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val held = object : SitterPickJournal by journal {
            override suspend fun checkpoint() { entered.complete(Unit); awaitCancellation() }
        }
        val open = session.load()
        val process = SupervisorJob(coroutineContext.job)
        val q = SitterChoiceQueue(held, CoroutineScope(coroutineContext + process)) { true }
        try {
            q.restore()
            q.loaded(page, 0, open)
            q.choose("places", "false", open) { _, _ -> error("database must not run before checkpoint") }
            assertTrue(q.paper(open).choices.hidePlaces)
            withTimeout(15_000) { entered.await() }
        } finally { process.cancelAndJoin() }
        // No saved-instance state or ViewModel: only the private files survive the stopped process.
        val fresh = SitterChoiceQueue(SitterChoiceJournal(SitterNotes.folder(temp.root, owner.space)), this) { true }
        fresh.restore()
        assertTrue(fresh.failed)
        assertTrue(fresh.paper(open).choices.hidePlaces)
        assertEquals("true", fresh.pending.items.single().before.value)
    }

    @Test fun aFailedJournalCheckpointKeepsTheAlreadyShownPickInItsRecoveryReceipt() = runBlocking {
        val broken = object : SitterPickJournal by journal {
            override suspend fun checkpoint() { throw IOException("synthetic checkpoint failure") }
        }
        val open = session.load()
        val q = SitterChoiceQueue(broken, this) { true }
        q.restore(); q.loaded(page, 0, open)
        q.choose("places", "false", open, session::saveChoice)
        settle()
        assertTrue(q.failed)
        assertFalse(q.receiptFailed)
        assertTrue(q.paper(open).choices.hidePlaces)
        assertFalse(session.load().choices.hidePlaces)
        val fresh = queue(open)
        assertTrue(fresh.paper(open).choices.hidePlaces)
        fresh.retry(session::saveChoice, null)
        settle()
        assertTrue(session.load().choices.hidePlaces)
        assertTrue(journal.read().items.isEmpty())
    }

    @Test fun refusalAtAdmissionDoesNotPretendAnUnrecoverablePickWasShown() = runBlocking {
        var failReceipt = true
        val broken = object : SitterPickJournal by journal {
            override fun admit(picks: SitterPicks) {
                if (failReceipt) throw IOException("synthetic receipt failure")
                journal.admit(picks)
            }
        }
        val open = session.load()
        val q = SitterChoiceQueue(broken, this) { true }
        q.restore(); q.loaded(page, 0, open)
        q.choose("places", "false", open, session::saveChoice)
        assertTrue(q.receiptFailed)
        assertTrue(q.failed)
        assertFalse(q.paper(open).choices.hidePlaces) // previous controls, public paper blocked
        assertEquals(q.pending, journal.read())
        assertFalse(q.saving)
        failReceipt = false
        q.retry(session::saveChoice, null)
        settle()
        assertFalse(q.receiptFailed)
        assertFalse(q.failed)
        assertTrue(session.load().choices.hidePlaces)
    }

    @Test fun aTurnKeepsTheLogicalOpeningButNotAPreviousRestoreAnswer() = runBlocking {
        val first = sheet("Labels")
        store.saveLocal(listOf(first))
        val open = session.load()
        val old = Any(); val turned = Any()
        val q = SitterChoiceQueue(journal, this) { true }
        q.restore(); q.loaded(old, 0, open, "same visit")
        store.saveLocal(listOf(gone(first)))
        q.choose("places", "false", open, session::saveChoice)
        settle()
        val previous = checkNotNull(q.question)
        previous.form.bringBack()
        q.left(old)
        q.loaded(turned, q.writes, session.load(), "same visit")
        q.retry(session::saveChoice, previous)
        settle()
        assertTrue(store.find(first.key)!!.isDeleted())
        q.retry(session::saveChoice, null)
        settle()
        assertEquals(EditQuestion.Deleted, q.question?.form?.question)
        assertFalse(q.question!!.form.answers.bringBack)
    }

}
