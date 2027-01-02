package app.stikling.treatments

import app.stikling.ActiveRecords
import app.stikling.core.edits.*
import app.stikling.problems.ProblemsSession
import kotlinx.datetime.LocalDate
import app.stikling.account.Login
import app.stikling.core.problems.TreatmentPlanDraft
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

internal fun tid(n: Int) = "abcd0000-0000-0000-0000-" + n.toString().padStart(12, '0')
internal val fixedClock = object : Clock { override fun now() = Instant.parse("2026-12-17T10:00:00Z") }
internal fun draft(name: String = "Sample") = TreatmentPlanDraft.start(tid(21)).let {
    it.copy(name = name, steps = listOf(it.steps.first().copy(what = "Check")))
}
internal fun raw(k: String, n: Int, content: String, space: RecordSpace = MainSpaces.collection) =
    RawRecord.read(space, k, """{"id":"${tid(n)}",$content}""")
internal suspend fun seedRound(store: RecordStore, space: RecordSpace = MainSpaces.collection) {
    store.saveLocal(listOf(
        raw("pestCases", 1, """"pest":"Other","startedOn":"2026-12-12","status":"Active","scope":"Everywhere"""".trimIndent(), space),
        raw("plants", 2, """"nickname":"Fern"""", space),
        raw("plants", 3, """"nickname":"Fig"""", space),
    ))
}
private class Failable(private val memory: MemoryRecordStore) : RecordStore by memory {
    var fail = false
    var lost = false
    var afterCommit: () -> Unit = {}
    var saves = 0
    override suspend fun saveLocal(records: List<RawRecord>) {
        if (fail) error("Synthetic failure")
        memory.saveLocal(records)
        saves++
        afterCommit()
        if (lost) error("Synthetic lost acknowledgement")
    }
}

class TreatmentSessionTest {
    private val memory = MemoryRecordStore()
    private val store = Failable(memory)
    private var current = true
    private var signals = 0
    private fun session(owner: ActiveRecords = ActiveRecords()) =
        TreatmentSession(store, owner, "en", { current }, { signals++ }, fixedClock, TimeZone.UTC)
    private suspend fun all(k: String) = memory.list(MainSpaces.collection, k)
    private suspend fun stored(id: Int) = all("treatmentPlans").single { it.key.id == tid(id) }

    @Test fun retryingANewPlanAfterLostAcknowledgementKeepsOneRecordAndOneSignal() = runBlocking {
        val s = session()
        store.lost = true
        assertTrue(s.savePlan(tid(20), null, draft()))
        assertFalse(s.savePlan(tid(20), null, draft()))
        assertEquals(1, all("treatmentPlans").size)
        assertEquals(1, signals)
        assertEquals(1, store.saves)
    }

    @Test fun failureBeforeTheTransactionCanBeRetriedWithoutLosingAField() = runBlocking {
        val s = session()
        store.fail = true
        assertTrue(runCatching { s.savePlan(tid(20), null, draft()) }.isFailure)
        assertTrue(all("treatmentPlans").isEmpty())
        store.fail = false
        assertTrue(s.savePlan(tid(20), null, draft()))
        assertEquals("Sample", stored(20).data.field("name")?.jsonPrimitive?.content)
        assertEquals(1, signals)
    }

    @Test fun changingAPlanKeepsLaterNotesAndUnknownFields() = runBlocking {
        val s = session()
        val p = raw("treatmentPlans", 20, """"name":"Was","notes":"Original","steps":[{"id":"${tid(21)}","daysAfter":0,"what":"Check","futureStep":{"n":1}}],"futurePlan":42""")
        memory.saveLocal(listOf(p))
        val form = s.plans().plans.single()
        memory.saveLocal(listOf(RawRecord.read(p.key.space, p.key.kind, p.json.replace("Original", "Synced"))))
        assertTrue(s.savePlan(p.key.id, p.json, form.draft.copy(name = "New")))
        val saved = stored(20).data
        assertEquals("Synced", saved.field("notes")?.jsonPrimitive?.content)
        assertEquals("42", saved.field("futurePlan").toString())
        assertEquals("""{"n":1}""", saved.field("steps")!!.jsonArray.single().jsonObject.field("futureStep").toString())
    }

    @Test fun editingTheSameFieldElsewhereDoesNotSilentlyClobberIt() = runBlocking {
        val s = session()
        s.savePlan(tid(20), null, draft())
        val open = s.plans().plans.single()
        s.savePlan(tid(20), open.raw.json, open.draft.copy(name = "From elsewhere"))
        assertTrue(runCatching { s.savePlan(tid(20), open.raw.json, open.draft.copy(name = "Conflicting")) }.isFailure)
        assertEquals("From elsewhere", stored(20).data.field("name")?.jsonPrimitive?.content)
    }

    @Test fun deletingAPlanDoesNotReviveOrDeleteANewerEdit() = runBlocking {
        val s = session()
        s.savePlan(tid(20), null, draft())
        val first = stored(20)
        s.savePlan(tid(20), first.json, draft("Another"))
        assertTrue(runCatching { s.deletePlan(tid(20), first.json) }.isFailure)
        val current = stored(20)
        assertTrue(s.deletePlan(tid(20), current.json))
        assertFalse(s.deletePlan(tid(20), current.json))
        assertTrue(runCatching { s.savePlan(tid(20), null, draft()) }.isFailure)
        assertTrue(s.plans().plans.isEmpty())
    }

    @Test fun switchingBeforeTheSaveDoesNotWriteAndSwitchingAfterItStillSignalsTheWriter() = runBlocking {
        val s = session()
        current = false
        assertTrue(runCatching { s.savePlan(tid(20), null, draft()) }.isFailure)
        assertTrue(all("treatmentPlans").isEmpty())
        current = true
        store.afterCommit = { current = false }
        s.savePlan(tid(20), null, draft())
        assertEquals(1, all("treatmentPlans").size)
        assertEquals(1, signals)
    }

    @Test fun helpersAndViewersReadButCannotChangeEitherScreen() = runBlocking {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val owner = ActiveRecords(Login(null), tid(45), tid(50 + role.ordinal), role)
            seedRound(memory, owner.space)
            val s = session(owner)
            assertFalse(s.plans().canEdit)
            val page = checkNotNull(s.round(tid(1), null, tid(11)))
            assertFalse(page.canEdit)
            assertEquals(2, page.progress.second)
            assertTrue(runCatching { s.savePlan(tid(12), null, draft()) }.isFailure)
            assertTrue(runCatching { s.changeRound(page.entry, false, null, null, false, null, TickChange(listOf(tid(2)), true)) }.isFailure)
            assertTrue(memory.list(owner.space, "treatmentPlans").isEmpty())
            assertTrue(memory.list(owner.space, "pestTreatments").isEmpty())
        }
    }

    @Test fun aNewRoundIsNotSavedUntilItsFirstTickAndRetryDoesNotUntickIt() = runBlocking {
        seedRound(memory)
        val s = session()
        val original = checkNotNull(s.round(tid(1), null, tid(11))).entry
        assertNull(s.changeRound(original, false, null, null, true, "Only a draft", null))
        assertTrue(all("pestTreatments").isEmpty())
        store.lost = true
        val tick = TickChange(listOf(tid(2)), true)
        assertEquals(tid(11), s.changeRound(original, true, null, "Look", true, "Checked", tick))
        assertEquals(tid(11), s.changeRound(original, true, null, "Look", true, "Checked", tick))
        val reread = checkNotNull(s.round(tid(1), null, tid(11)))
        assertEquals(1 to 2, reread.progress)
        assertEquals("Checked", reread.entry.notes)
        assertEquals("Look", reread.entry.typedWhat)
        assertEquals(1, signals)
        assertEquals(1, store.saves)
    }

    @Test fun groupTicksKeepHiddenPlantsAndSyncedNotes() = runBlocking {
        seedRound(memory)
        val r = raw("pestTreatments", 11, """"caseId":"${tid(1)}","kind":"Treated","occurredOn":"2026-12-17","TreatedPlantIds":["${tid(99)}"],"future":7,"notes":"Before"""")
        memory.saveLocal(listOf(r))
        val s = session()
        val original = checkNotNull(s.round(tid(1), tid(11), tid(77))).entry
        memory.saveLocal(listOf(RawRecord.read(r.key.space, r.key.kind, r.json.replace("Before", "From elsewhere"))))
        s.changeRound(original, false, null, null, false, null, TickChange(listOf(tid(2), tid(3)), true))
        val final = checkNotNull(s.round(tid(1), tid(11), tid(77))).entry
        assertEquals(listOf(tid(99), tid(2), tid(3)), final.ticks)
        assertEquals("From elsewhere", final.notes)
        assertEquals("7", final.fields["future"].toString())
        assertTrue(all("pestTreatments").single().data.containsKey("TreatedPlantIds"))
    }

    @Test fun aDeletedRoundOrAPlantThatLeftCannotBeTickedFromAnOldScreen() = runBlocking {
        seedRound(memory)
        val s = session()
        val opened = checkNotNull(s.round(tid(1), null, tid(11))).entry
        memory.saveLocal(listOf(raw("plants", 2, """"deletedAt":"2026-12-17T10:15:00Z"""")))
        assertTrue(runCatching { s.changeRound(opened, false, null, null, false, null, TickChange(listOf(tid(2)), true)) }.isFailure)
        assertTrue(all("pestTreatments").isEmpty())
        s.changeRound(opened, false, null, null, false, null, TickChange(listOf(tid(3)), true))
        val old = checkNotNull(s.round(tid(1), tid(11), tid(77))).entry
        memory.saveLocal(listOf(raw("pestTreatments", 11, """"deletedAt":"2026-12-17T10:16:00Z"""")))
        assertNull(s.round(tid(1), null, tid(11)))
        assertTrue(runCatching { s.changeRound(old, false, null, null, true, "Stale", null) }.isFailure)
    }

    @Test fun savingACasePlanCreatesItsOwnStepsAndNeverLeavesHalfASave() = runBlocking {
        seedRound(memory)
        val session = ProblemsSession(store, ActiveRecords(), fixedClock, TimeZone.UTC, "en")
        val today = LocalDate.parse("2026-12-17")
        session.makePlan(tid(1), tid(20), draft(), today)
        val case = all("pestCases").single().data
        assertEquals(tid(20), case.field("planId")!!.jsonPrimitive.content)
        assertNotEquals(tid(21), case.field("planSteps")!!.jsonArray.single().jsonObject.field("id")!!.jsonPrimitive.content)
        assertTrue(runCatching { session.makePlan(tid(1), tid(22), draft(), today) }.isFailure)
        assertEquals(1, all("treatmentPlans").size)
    }

    @Test fun planAnswersApplyOnlyToTheVersionTheEditorSaw() = runBlocking {
        val s = session()
        s.savePlan(tid(20), null, draft())
        val open = stored(20)
        s.savePlan(tid(20), open.json, draft("Elsewhere"))
        suspend fun save(answers: EditAnswers) = s.savePlan(tid(20), open.json, draft("Mine"), answers)
        val ask = runCatching { save(EditAnswers()) }.exceptionOrNull() as AskFirst
        val conflict = (ask.question as EditQuestion.Newer).conflicts.single()
        assertFalse(save(EditAnswers().pick(conflict, EditChoice.Newer)))
        val mine = EditAnswers().pick(conflict, EditChoice.Mine)
        assertTrue(save(mine))
        assertEquals("Mine", stored(20).data.field("name")!!.jsonPrimitive.content)
        s.savePlan(tid(20), stored(20).json, draft("Another edit"))
        assertTrue(runCatching { save(mine) }.exceptionOrNull() is AskFirst)
    }

    @Test fun editingRoundNotesKeepsTheUnrelatedLongSField() = runBlocking {
        seedRound(memory)
        val round = raw("pestTreatments", 11,
            """"caseId":"${tid(1)}","kind":"Treated","occurredOn":"2026-12-17","NOTES":"Before","noteſ":"Keep me"""")
        memory.saveLocal(listOf(round))
        val s = session()
        val opened = checkNotNull(s.round(tid(1), tid(11), tid(77))).entry
        assertEquals("Before", opened.notes)
        s.changeRound(opened, false, null, null, true, "After", null)
        val saved = checkNotNull(memory.find(round.key)).data
        assertEquals(JsonPrimitive("After"), saved.webField("notes"))
        assertEquals(JsonPrimitive("Keep me"), saved["noteſ"])
    }

    @Test fun choosingTheNewerNoteStillSavesTheTick() = runBlocking {
        seedRound(memory)
        val s = session()
        val r = raw("pestTreatments", 11, """"caseId":"${tid(1)}","kind":"Treated","occurredOn":"2026-12-17","treatedPlantIds":[],"notes":"Before"""")
        memory.saveLocal(listOf(r))
        val opened = checkNotNull(s.round(tid(1), tid(11), tid(77))).entry
        s.changeRound(opened, false, null, null, true, "Elsewhere", null)
        suspend fun tick(answers: EditAnswers) = s.changeRound(opened, false, null, null, true, "Mine",
            TickChange(listOf(tid(2)), true), answers = answers)
        val ask = runCatching { tick(EditAnswers()) }.exceptionOrNull() as AskFirst
        val conflict = (ask.question as EditQuestion.Newer).conflicts.single()
        tick(EditAnswers().pick(conflict, EditChoice.Newer))
        val saved = checkNotNull(s.round(tid(1), tid(11), tid(77))).entry
        assertEquals("Elsewhere", saved.notes)
        assertEquals(listOf(tid(2)), saved.ticks)
    }

    @Test fun restoringADeletedRoundRequiresAnExplicitAnswerAndKeepsUnknownFields() = runBlocking {
        seedRound(memory)
        val s = session()
        val r = raw("pestTreatments", 11, """"caseId":"${tid(1)}","kind":"Treated","occurredOn":"2026-12-17","treatedPlantIds":[],"future":73""")
        memory.saveLocal(listOf(raw("pestTreatments", 11, """"deletedAt":"2026-12-17T10:16:00Z"""")))
        val restored = checkNotNull(s.round(tid(1), tid(11), tid(77), r.json)).entry
        suspend fun save(answers: EditAnswers) = s.changeRound(restored, false, null, null, true, "Kept", null, answers = answers)
        val ask = runCatching { save(EditAnswers()) }.exceptionOrNull() as AskFirst
        assertEquals(EditQuestion.Deleted, ask.question)
        assertNull(s.round(tid(1), tid(11), tid(77)))
        save(EditAnswers(bringBack = true))
        val saved = checkNotNull(s.round(tid(1), tid(11), tid(77))).entry
        assertEquals("Kept", saved.notes)
        assertEquals("73", saved.fields["future"].toString())
    }

    @Test fun bringingBackAnUnchangedNoteIsNewerThanTheDeletion() = runBlocking {
        seedRound(memory)
        val s = session()
        memory.saveLocal(listOf(raw("pestTreatments", 11,
            """"caseId":"${tid(1)}","kind":"Treated","occurredOn":"2026-12-17","treatedPlantIds":[],"notes":"Before"""")))
        val opened = checkNotNull(s.round(tid(1), tid(11), tid(77))).entry
        val deleted = "2026-12-17T10:16:00Z"
        memory.saveLocal(listOf(raw("pestTreatments", 11, """"deletedAt":"$deleted","updatedAt":"$deleted"""")))
        s.changeRound(opened, false, null, null, true, "Before ", null, answers = EditAnswers(bringBack = true))
        val saved = checkNotNull(s.round(tid(1), tid(11), tid(77))).entry
        assertTrue(Instant.parse(saved.fields.field("updatedAt")!!.jsonPrimitive.content) > Instant.parse(deleted))
        assertEquals("Before", saved.notes)
    }

    @Test fun aRoundNoteKeepsThePlantsItNamesAndDropsTheOnesTakenOutOfTheWords() = runBlocking {
        seedRound(memory)
        val s = session()
        val opened = checkNotNull(s.round(tid(1), null, tid(11))).entry
        val fern = """{"kind":"Plant","id":"${tid(2)}","name":"Fern"}"""
        val fig = """{"kind":"Plant","id":"${tid(3)}","name":"Fig"}"""
        val picked = Json.parseToJsonElement("[$fern,$fig]").jsonArray.map { it.jsonObject }
        // The first tick saves the round with the words and the picked plants
        s.changeRound(opened, false, null, null, true, "Spray on @Fern and @Fig", TickChange(listOf(tid(2)), true), picked = picked)
        val saved = checkNotNull(memory.list(MainSpaces.collection, "pestTreatments").singleOrNull()).data
        assertEquals(JsonPrimitive("Spray on @Fern and @Fig"), saved.webField("notes"))
        assertEquals(listOf(tid(2), tid(3)), saved.webField("mentions")!!.jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        // Taking a name out of the words takes its mention away with it, and the tick stays as it was
        val round = checkNotNull(s.round(tid(1), tid(11), tid(77))).entry
        s.changeRound(round, false, null, null, true, "Spray on @Fern only", null)
        val edited = checkNotNull(memory.list(MainSpaces.collection, "pestTreatments").singleOrNull()).data
        assertEquals(JsonPrimitive("Spray on @Fern only"), edited.webField("notes"))
        assertEquals(listOf(tid(2)), edited.webField("mentions")!!.jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content })
        assertEquals(listOf(tid(2)), edited.webField("treatedPlantIds")!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun editingTheNoteHereAsksWhenAnotherDeviceChangedWhoItNames() = runBlocking {
        seedRound(memory)
        val s = session()
        val fern = """{"kind":"Plant","id":"${tid(2)}","name":"Fern"}"""
        val otherFern = """{"kind":"Plant","id":"${tid(51)}","name":"Fern"}"""
        val opened = checkNotNull(s.round(tid(1), null, tid(11))).entry
        s.changeRound(opened, false, null, null, true, "Spray on @Fern", TickChange(listOf(tid(2)), true),
            picked = Json.parseToJsonElement("[$fern]").jsonArray.map { it.jsonObject })
        val round = checkNotNull(s.round(tid(1), tid(11), tid(77))).entry
        // Another device names the other plant called Fern in the note, with the words left as they are
        val stored = memory.list(MainSpaces.collection, "pestTreatments").single()
        memory.saveLocal(listOf(RawRecord.read(stored.key.space, stored.key.kind,
            JsonObject(stored.data + ("mentions" to Json.parseToJsonElement("[$otherFern]"))).toString())))
        val before = memory.find(stored.key)!!.data
        val asked = runCatching {
            s.changeRound(round, false, null, null, true, "Spray on @Fern today", null)
        }.exceptionOrNull()
        assertTrue(asked is AskFirst)
        // The note and the names it mentions both stay as the newer version left them
        val after = memory.find(stored.key)!!.data
        assertEquals(before, after)
        assertEquals(JsonPrimitive("Spray on @Fern"), after.webField("notes"))
        assertEquals(
            listOf(tid(51)),
            after.webField("mentions")!!.jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content },
        )
    }

    @Test fun anotherDeviceStartingTodaysRoundDoesNotReplaceTheOpenDraft() = runBlocking {
        seedRound(memory)
        val s = session()
        val opened = checkNotNull(s.round(tid(1), null, tid(11))).entry
        val other = raw("pestTreatments", 12,
            """"caseId":"${tid(1)}","kind":"Treated","occurredOn":"2026-12-17","treatedPlantIds":["${tid(3)}"],"notes":"Elsewhere"""")
        memory.saveLocal(listOf(other))
        s.changeRound(opened, false, null, null, true, "Here", TickChange(listOf(tid(2)), true))
        assertEquals(other, memory.find(other.key))
        val here = checkNotNull(s.round(tid(1), tid(11), tid(77))).entry
        assertEquals("Here", here.notes)
        assertEquals(listOf(tid(2)), here.ticks)
    }
}
