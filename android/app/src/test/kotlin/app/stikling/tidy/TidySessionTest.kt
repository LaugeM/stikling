package app.stikling.tidy

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.tidy.TidyRemoval
import app.stikling.core.tidy.TidyRemovalKind
import app.stikling.storage.contract.MemoryRecordStore
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.*
import org.junit.Test

class TidySessionTest {
    private val space = MainSpaces.collection
    private val memory = MemoryRecordStore()
    private var current = true
    private var reads = 0
    private var saves = 0
    private var signals = 0
    private var failBefore = false
    private var loseAcknowledgement = false
    private var switchInsideWrite = false
    private var beforeCommit: (suspend () -> Unit)? = null
    private var afterCommit: (() -> Unit)? = null
    private var locked = false
    private val store = object : RecordStore by memory {
        override suspend fun <T> withPullLock(block: suspend () -> T): T = memory.withPullLock {
            check(!locked)
            locked = true
            try { block() } finally { locked = false }
        }
        override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
            reads++
            return memory.list(space, kind)
        }
        override suspend fun saveRestore(records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
            batch: RestoreBatch?, checkActive: () -> Unit) {
            saves++
            beforeCommit?.invoke()
            if (failBefore) throw IOException("Synthetic failure")
            memory.saveRestore(records, originals, batch) {
                if (switchInsideWrite) current = false
                checkActive()
            }
            afterCommit?.invoke()
            if (loseAcknowledgement) throw IOException("Synthetic receipt loss")
        }
    }
    private val clock = object : Clock { override fun now() = Instant.parse("2026-12-19T12:00:00Z") }
    private fun session(owner: ActiveRecords = ActiveRecords()) =
        TidySession(store, owner, clock, TimeZone.UTC, { current }, { assertFalse("Save is signalled outside the pull lock", locked); signals++ })
    private fun id(n: Int) = "12340000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private fun row(kind: String, n: Int, fields: String) = RawRecord.read(space, kind,
        """{"id":"${id(n)}","createdAt":"2026-12-01T12:00:00Z","updatedAt":"2026-12-01T12:00:00Z",$fields}""")
    private fun product() = row("products", 1, """"name":"Leaf food","future":{"colour":"blue"}""")
    private suspend fun food(s: TidySession) = s.load("en").removals.getValue(TidyRemoval(TidyRemovalKind.Product, id(1)))

    @Test fun anEmptyReportOnlyReadsTheElevenCollectionStoresOnce() = runBlocking {
        assertTrue(session().load("en").report.isEmpty)
        assertEquals(11, reads)
        assertEquals(0, saves)
    }

    @Test fun readersAndHelpersCannotReadOrRemoveEvenWithAnOldChoice() = runBlocking {
        memory.saveLocal(listOf(product()))
        val choice = food(session())
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            val s = session(ActiveRecords(login = Login(null), role = role))
            val before = reads
            assertTrue(runCatching { s.load("da") }.isFailure)
            assertTrue(runCatching { s.remove(choice, "da") }.isFailure)
            assertEquals(before, reads)
        }
        assertEquals(0, saves)
    }

    @Test fun removingTwiceTombstonesOneProductAndPreservesFutureFields() = runBlocking {
        val p = product(); memory.saveLocal(listOf(p))
        val s = session()
        val choice = food(s)
        assertEquals(TidyOutcome.Removed, s.remove(choice, "en"))
        assertEquals(TidyOutcome.Kept, s.remove(choice, "en"))
        val after = memory.find(p.key)!!
        assertNotNull(after.data["deletedAt"])
        assertNotEquals(JsonNull, after.data["deletedAt"])
        assertEquals(p.data["future"], after.data["future"])
        assertEquals(1, saves); assertEquals(1, signals)
    }

    @Test fun aProductThatWasUsedAfterTheFirstTapStays() = runBlocking {
        val p = product(); memory.saveLocal(listOf(p))
        val s = session(); val choice = food(s)
        memory.saveLocal(listOf(row("supplies", 2, """"productId":"${id(1)}" """)))
        assertEquals(TidyOutcome.Kept, s.remove(choice, "en"))
        assertEquals(p, memory.find(p.key)); assertEquals(0, saves)
    }

    @Test fun aProductThatChangedEvenWithTheSameNameNeedsAnotherConfirmation() = runBlocking {
        memory.saveLocal(listOf(product()))
        val s = session(); val choice = food(s)
        val changed = row("products", 1, """"name":"Leaf food","note":"Changed after the list opened" """)
        memory.saveLocal(listOf(changed))
        assertEquals(TidyOutcome.Changed, s.remove(choice, "en"))
        assertEquals(changed, memory.find(changed.key)); assertEquals(0, saves)
    }

    @Test fun aCommitThatLosesItsReceiptIsStillReportedOnlyOnce() = runBlocking {
        memory.saveLocal(listOf(product()))
        val s = session(); val choice = food(s)
        loseAcknowledgement = true
        assertEquals(TidyOutcome.Removed, s.remove(choice, "en"))
        assertEquals(TidyOutcome.Kept, session().remove(choice, "en"))
        assertEquals(1, saves); assertEquals(1, signals)
    }

    @Test fun aFailureBeforeCommitCanRetryTheSameChoice() = runBlocking {
        val p = product(); memory.saveLocal(listOf(p))
        val s = session(); val choice = food(s)
        failBefore = true
        assertTrue(runCatching { s.remove(choice, "da") }.isFailure)
        assertEquals(p, memory.find(p.key)); assertEquals(0, signals)
        failBefore = false
        assertEquals(TidyOutcome.Removed, s.remove(choice, "da")); assertEquals(1, signals)
    }

    @Test fun aCollectionSwitchInsideTheCommitLeavesTheOriginalUntouched() = runBlocking {
        val p = product(); memory.saveLocal(listOf(p))
        val s = session(); val choice = food(s)
        switchInsideWrite = true
        assertTrue(runCatching { s.remove(choice, "en") }.isFailure)
        assertEquals(p, memory.find(p.key)); assertEquals(0, signals)
    }

    @Test fun aMixThatIsNowOnACuttingCannotBeRemoved() = runBlocking {
        val mix = row("soilMixes", 3, """"name":"Coarse mix" """); memory.saveLocal(listOf(mix))
        val s = session(); val choice = s.load("en").removals.getValue(TidyRemoval(TidyRemovalKind.Mix, id(3)))
        memory.saveLocal(listOf(row("propagations", 4, """"nickname":"Test cutting","soilMixId":"${id(3)}" """)))
        assertEquals(TidyOutcome.Kept, s.remove(choice, "en"))
        assertEquals(mix, memory.find(mix.key)); assertEquals(0, saves)
    }

    @Test fun decliningTheSamePairTwiceOnlyCreatesOnePutOff() = runBlocking {
        memory.saveLocal(listOf(row("places", 1, """"name":"Desk" """),
            row("plants", 2, """"nickname":"Fern","placeId":"${id(1)}" """),
            row("plants", 3, """"nickname":"Fern","placeId":"${id(1)}" """)))
        val s = session(); val choice = s.load("en").pairs.values.single()
        assertEquals(TidyOutcome.Dismissed, s.dismiss(choice, "en"))
        assertEquals(TidyOutcome.Changed, s.dismiss(choice, "en"))
        assertEquals(1, memory.list(space, "putOffs").size); assertEquals(1, saves)
    }

    @Test fun aTagNowUsedByAnActivePlantDoesNotChangeTheOldPlants() = runBlocking {
        val old = row("plants", 2, """"nickname":"Fern","livesElsewhere":true,"tags":["Old"] """)
        memory.saveLocal(listOf(old)); val s = session()
        val choice = s.load("en").removals.getValue(TidyRemoval(TidyRemovalKind.Tag,"Old"))
        memory.saveLocal(listOf(row("plants", 3, """"nickname":"Seedling","tags":["Old"] """)))
        assertEquals(TidyOutcome.Kept, s.remove(choice,"en"))
        assertEquals(old, memory.find(old.key)); assertEquals(0,saves)
    }

    @Test fun anUnreadableProductCannotBeListedOrDeletedByAnOlderConfirmation() = runBlocking {
        val s = session()
        memory.saveLocal(listOf(product()))
        val choice = food(s)
        val unreadable = row("products", 1, """"name":"Leaf food","per":null,"future":2""")
        memory.saveLocal(listOf(unreadable))
        assertTrue(runCatching { s.load("en") }.isFailure)
        assertTrue(runCatching { s.remove(choice, "en") }.isFailure)
        assertEquals(unreadable.json, memory.find(unreadable.key)!!.json)
        assertEquals(0, saves); assertEquals(0, signals)
    }

    @Test fun anUnreadableMixCannotBeListedOrDeletedByAnOlderConfirmation() = runBlocking {
        val s = session()
        memory.saveLocal(listOf(row("soilMixes", 3, """"name":"Mix","ingredients":[]""")))
        val choice = s.load("en").removals.getValue(TidyRemoval(TidyRemovalKind.Mix,id(3)))
        val unreadable = row("soilMixes", 3, """"name":"Mix","ingredients":"unreadable","future":2""")
        memory.saveLocal(listOf(unreadable))
        assertTrue(runCatching { s.load("en") }.isFailure)
        assertTrue(runCatching { s.remove(choice, "en") }.isFailure)
        assertEquals(unreadable.json, memory.find(unreadable.key)!!.json)
        assertEquals(0, saves); assertEquals(0, signals)
    }

    @Test fun cancellingTheCallerAfterCommitStillSignalsTheOriginalCollectionExactlyOnce() = runBlocking {
        val p = product(); memory.saveLocal(listOf(p))
        val s = session(); val choice = food(s)
        var returnedToOldScreen = false
        val call = launch(start = CoroutineStart.LAZY) { s.remove(choice, "en"); returnedToOldScreen = true }
        afterCommit = {
            current = false
            val cancelled = CancellationException("Synthetic return from committed write")
            call.cancel(cancelled)
            throw cancelled
        }
        call.start(); call.join()
        assertTrue(call.isCancelled); assertFalse(returnedToOldScreen)
        assertNotNull(memory.find(p.key)!!.data["deletedAt"])
        assertEquals(1, saves); assertEquals(1, signals)
        current = true
        assertEquals(TidyOutcome.Kept, s.remove(choice, "en"))
        assertEquals(1, saves); assertEquals(1, signals)
    }

    @Test fun cancellationBeforeCommitDoesNotSignalOrChangeData() = runBlocking {
        val p = product(); memory.saveLocal(listOf(p))
        val s = session(); val choice = food(s)
        val call = launch(start = CoroutineStart.LAZY) { s.remove(choice, "en"); fail("The old screen received a result") }
        beforeCommit = {
            val cancelled = CancellationException("Synthetic cancellation before commit")
            call.cancel(cancelled); throw cancelled
        }
        call.start(); call.join()
        assertTrue(call.isCancelled); assertEquals(p, memory.find(p.key)); assertEquals(0, signals)
    }

    @Test fun changingOneOfTwoOldPlantsInsideTheTransactionDoesNotRemoveEitherTag() = runBlocking {
        val a = row("plants", 2, "\"nickname\":\"Fern\",\"livesElsewhere\":true,\"tags\":[\"Old\",\"Keep A\"],\"future\":27")
        val b = row("plants", 3, "\"nickname\":\"Palm\",\"livesElsewhere\":true,\"tags\":[\"Old\",\"Keep B\"],\"future\":29")
        memory.saveLocal(listOf(a,b))
        val s = session()
        val choice = s.load("en").removals.getValue(TidyRemoval(TidyRemovalKind.Tag,"Old"))
        val newer = RawRecord.read(space,"plants",b.json.replace("Keep B", "Added elsewhere"))
        beforeCommit = { memory.saveLocal(listOf(newer)) }
        assertTrue(runCatching { s.remove(choice, "en") }.isFailure)
        assertEquals(a, memory.find(a.key)); assertEquals(newer, memory.find(b.key)); assertEquals(0, signals)
        beforeCommit = null
        assertEquals(TidyOutcome.Changed, s.remove(choice, "en"))
        val confirmed = s.load("en").removals.getValue(choice.removal)
        assertEquals(TidyOutcome.Removed, s.remove(confirmed, "en"))
        for ((key, kept) in listOf(a.key to "Keep A", b.key to "Added elsewhere")) {
            val after = memory.find(key)!!
            assertEquals("[\"$kept\"]", after.data.webField("tags").toString())
        }
        assertEquals(a.data["future"], memory.find(a.key)!!.data["future"])
        assertEquals(b.data["future"], memory.find(b.key)!!.data["future"])
        assertEquals(1, signals)
    }

    @Test fun byteIdenticalDataInAnotherCollectionCannotUseTheOldConfirmation() = runBlocking {
        val p = product(); memory.saveLocal(listOf(p)); val old = food(session())
        val owner = ActiveRecords(Login("synthetic-person"),"synthetic-person","synthetic-room",CollectionRole.Editor)
        val other = RawRecord.read(owner.space,"products",p.json); memory.saveLocal(listOf(other))
        val s = session(owner)
        assertEquals(TidyOutcome.Changed, s.remove(old, "en"))
        val otherChoice = food(s)
        assertNotEquals(old.confirmationId, otherChoice.confirmationId)
        assertEquals(other,memory.find(other.key)); assertEquals(p,memory.find(p.key)); assertEquals(0,saves)
        assertEquals(TidyOutcome.Removed, s.remove(otherChoice, "en"))
        assertNotNull(memory.find(other.key)!!.data.webField("deletedAt")); assertEquals(p,memory.find(p.key)); assertEquals(1,saves)
    }

    @Test fun anAmbiguousPlantIdCannotCauseAChangeToTheWrongTaggedPlant() = runBlocking {
        val old = row("plants",2, "\"nickname\":\"Fern\",\"livesElsewhere\":true,\"tags\":[\"Old\"]")
        memory.saveLocal(listOf(old)); val s = session()
        val choice = s.load("en").removals.getValue(TidyRemoval(TidyRemovalKind.Tag,"Old"))
        val ambiguous = RawRecord.read(space,"plants",old.json.dropLast(1) + ",\"Id\":\"${id(9)}\"}")
        memory.saveLocal(listOf(ambiguous))
        assertTrue(runCatching { s.remove(choice,"en") }.isFailure)
        assertEquals(ambiguous,memory.find(old.key)); assertEquals(0,saves); assertEquals(0,signals)
    }

    @Test fun aLongTagStoresOnlyAnOwnerBoundFixedSizeConfirmationToken() {
        val tag = "A".repeat(60_000)
        val a = TidyChoice(TidyRemovalKind.Tag,tag,tag,"source one")
        assertEquals(64, a.confirmationId.length)
        assertNotEquals(a.confirmationId, a.copy(witness="source two").confirmationId)
        assertNotEquals(a.confirmationId, a.copy(item="A").confirmationId)
    }


    @Test fun nullPlantTagsDoNotHideOtherSuggestionsOrChangeTheNullPlant() = runBlocking {
        val retained = row("plants", 2, """ "nickname":"Current","tags":null,"future":{"legacy":true} """)
        val edited = row("plants", 3, """ "nickname":"Not here","livesElsewhere":true,"tags":["Old","Keep"] """)
        memory.saveLocal(listOf(retained, edited))
        val s = session()
        val snapshot = s.load("da")
        assertEquals(listOf("Keep", "Old"), snapshot.report.unusedTags)
        val choice = snapshot.removals.getValue(TidyRemoval(TidyRemovalKind.Tag,"Old"))
        assertEquals(TidyOutcome.Removed, s.remove(choice, "da"))
        assertEquals(retained.json, memory.find(retained.key)!!.json)
        assertEquals("""["Keep"]""", memory.find(edited.key)!!.data.webField("tags").toString())
        assertEquals(1, saves); assertEquals(1, signals)
    }

    private suspend fun unreadableRefMustRefuseBothVisits(referrer: RawRecord, kind: TidyRemovalKind) {
        val target = if (kind == TidyRemovalKind.Product) product() else row("soilMixes", 1, """ "name":"Loose mix" """)
        memory.saveLocal(listOf(target)); val s = session()
        val choice = s.load("en").removals.getValue(TidyRemoval(kind, id(1)))
        memory.saveLocal(listOf(referrer))
        val refusedRead = runCatching { s.load("da") }.isFailure
        val refusedWrite = runCatching { s.remove(choice, "en") }.isFailure
        assertTrue("An unreadable earlier reference must refuse the initial report and the old confirmation " +
            "without changing the original bytes or signalling: read=$refusedRead, write=$refusedWrite, signals=$signals",
            refusedRead && refusedWrite && target.json == memory.find(target.key)!!.json &&
                referrer.json == memory.find(referrer.key)!!.json && saves == 0 && signals == 0)
    }

    @Test fun unreadableEarlierInventoryProductIdCannotEnableAProductDeletion() = runBlocking {
        unreadableRefMustRefuseBothVisits(row("supplies", 2, """ "productId":"bad-guid","ProductId":null """), TidyRemovalKind.Product)
    }

    @Test fun unreadableEarlierDoseProductIdCannotEnableAProductDeletion() = runBlocking {
        unreadableRefMustRefuseBothVisits(row("careLogs", 2, """ "products":[{"productId":"bad-guid","ProductId":null}] """), TidyRemovalKind.Product)
    }

    @Test fun unreadableEarlierPlantSoilMixIdCannotEnableAMixDeletion() = runBlocking {
        unreadableRefMustRefuseBothVisits(row("plants", 2, """ "soilMixId":"bad-guid","SoilMixId":null """), TidyRemovalKind.Mix)
    }

    @Test fun aMisTypedNonNullTagsListIsStillRefused() = runBlocking {
        val row = row("plants", 2, """ "tags":{"no":"array"} """)
        memory.saveLocal(listOf(row))
        assertTrue(runCatching { session().load("da") }.isFailure)
        assertEquals(row.json, memory.find(row.key)!!.json); assertEquals(0, signals)
    }

}
