package app.stikling.today

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.model.Place
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.rooms.FrostExposedDestination
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.today
import kotlin.time.Clock
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A store whose saving can be made to fail, as a phone out of space or a database that went away would. */
private class FailingStore(private val inner: RecordStore) : RecordStore by inner {
    var fails = false
    var calls = 0

    override suspend fun saveLocal(records: List<RawRecord>) {
        calls++
        if (fails) error("The database failed")
        inner.saveLocal(records)
    }
}

/**
 * The writes behind the plants to bring in before the frost, against the in-memory store. They are the room
 * map's own move, kept as the map saves them: the plant's place, one line in the history, and the receipt.
 */
class BringInSessionTest {
    private val store = MemoryRecordStore()
    private val zone = TimeZone.UTC
    private val clock = object : Clock { override fun now() = TodayRecords.now }
    private val editor = ActiveRecords(Login(id(9)), id(9), id(8), CollectionRole.Editor)
    private val patio = id(20)
    private val hall = id(21)

    /** Seeded in the signed-in collection the session writes to, not the main one. */
    private suspend fun seed(kind: String, vararg json: String) =
        store.saveLocal(json.map { TodayRecords.record(kind, it, editor.space) })

    private suspend fun seed() {
        seed(
            "places",
            """{"id":"$patio","name":"Patio","outdoors":true}""",
            """{"id":"$hall","name":"Hall"}""",
        )
        seed(
            "plants",
            """{"id":"${id(1)}","nickname":"Lemon","placeId":"$patio"}""",
            """{"id":"${id(2)}","nickname":"Olive","placeId":"$patio"}""",
        )
    }

    private fun session(current: () -> ActiveRecords = { editor }, source: RecordStore = store) = BringInSession(
        source, editor, "en", clock, zone, { current() == editor }, {},
    )

    private suspend fun plant(n: Int): Plant =
        RecordReader(zone).decode(store.find(RecordKey(editor.space, "plants", id(n)))!!.data)!!

    private suspend fun placeIdOf(name: String) = RecordReader(zone).decode<Place>(
        store.list(editor.space, "places").single { it.data.webField("name") == JsonPrimitive(name) }.data,
    )!!.id

    /** The plants as Today's row showed them: at the patio when the list was read. */
    private fun saw(vararg numbers: Int) = numbers.map { BringInPlant(id(it), patio) }

    @Test fun movingOneOrTheWholeListSavesThePlaceAndOneHistoryLineEachAsTheMapDoes() = runBlocking {
        seed()
        val one = session().move(saw(1), "Hall")
        val hallId = placeIdOf("Hall")
        assertEquals(1, one.moved)
        assertEquals(hallId, plant(1).placeId)
        assertEquals(patio, plant(2).placeId)
        val receipt = one.receipts.single()
        assertEquals(id(1), receipt.id)
        assertEquals(patio, receipt.from)
        assertEquals(hallId, receipt.to)
        assertNotNull(receipt.entry)
        val line = store.list(editor.space, "timeline").single()
        assertEquals(receipt.entry, line.key.id)
        assertEquals(JsonPrimitive("Moved from Patio to Hall"), line.data.webField("text"))
        assertEquals(listOf(id(1)), one.cameIn)

        val rest = session().move(saw(2), "Hall")
        assertEquals(1, rest.moved)
        assertEquals(hallId, plant(2).placeId)
        assertEquals(2, store.list(editor.space, "timeline").size)
        // A plant whose row already shows that room is left where it is, without a second line
        val again = session().move(listOf(BringInPlant(id(1), hallId)), "Hall")
        assertEquals(0, again.moved)
        assertTrue(again.receipts.isEmpty())
        assertEquals(2, store.list(editor.space, "timeline").size)
    }

    @Test fun aPlantAnotherDeviceMovedSinceTheRowWasReadStaysWhereThatDevicePutIt() = runBlocking {
        seed()
        // Another device moved Lemon to the Hall after Today read its row at the Patio
        session().move(saw(1), "Hall")
        val hallId = placeIdOf("Hall")

        // Today still shows the row as it was: nothing is moved, and the newer place is left alone
        val stale = session().move(saw(1), "Kitchen")
        assertEquals(0, stale.moved)
        assertEquals(1, stale.elsewhere)
        assertFalse(stale.stopped)
        assertEquals(hallId, plant(1).placeId)
        assertTrue(store.list(editor.space, "timeline").size == 1)

        // It doesn't hold back a plant later in the list that is still where its row said
        val partly = session().move(saw(1, 2), "Kitchen")
        assertFalse(partly.stopped)
        assertEquals(1, partly.elsewhere)
        assertEquals(listOf(id(2)), partly.receipts.map { it.id })
        assertEquals(placeIdOf("Kitchen"), plant(2).placeId)
        assertEquals(hallId, plant(1).placeId)
    }

    @Test fun aPlantAnotherEditorPutInThePickedRoomCountsAsElsewhereUnlessThePersonMovedIt() = runBlocking {
        seed()
        // Another device moved Lemon to the Hall after Today read its row at the Patio
        session().move(saw(1), "Hall")
        val hallId = placeIdOf("Hall")

        // The room picked is the one the plant is already in, but the person did not put it there
        val stale = session().move(saw(1), "Hall")
        assertEquals(0, stale.moved)
        assertEquals(1, stale.elsewhere)
        assertEquals(hallId, plant(1).placeId)

        // A second tap on the person's own batch says nothing about it
        val own = session().move(saw(1), "Hall", justMoved = mapOf(id(1) to hallId))
        assertEquals(0, own.moved)
        assertEquals(0, own.elsewhere)

        // Once someone else has moved it on from there, it is counted
        val moved = session().move(saw(1), "Hall", justMoved = mapOf(id(1) to id(99)))
        assertEquals(0, moved.moved)
        assertEquals(1, moved.elsewhere)

        // A row that already shows the room is left alone in silence
        val quiet = session().move(listOf(BringInPlant(id(1), hallId)), "Hall")
        assertEquals(0, quiet.moved)
        assertEquals(0, quiet.elsewhere)
        assertEquals(1, store.list(editor.space, "timeline").size)
    }

    @Test fun aPlantTheLastBatchMovedCanBeBroughtInAgainOnceItIsBackOutside() = runBlocking {
        seed()
        val first = session().move(saw(1), "Hall")
        assertEquals(1, session().undo(first.receipts))

        val again = session().move(saw(1), "Kitchen", justMoved = first.receipts.associate { it.id to it.to })
        assertEquals(listOf(id(1)), again.receipts.map { it.id })
        assertEquals(placeIdOf("Kitchen"), plant(1).placeId)
    }

    @Test fun aPlantStillOnAPatioThatWasLeftBehindIsBroughtInWithTheRest() = runBlocking {
        seed()
        seed("places", """{"id":"$patio","name":"Patio","outdoors":true,"leftOn":"2026-01-01"}""")

        val moved = session().move(saw(1, 2), "Kitchen")
        assertFalse(moved.stopped)
        assertEquals(listOf(id(1), id(2)), moved.receipts.map { it.id })
        assertEquals(2, session().undo(moved.receipts))
        assertEquals(patio, plant(1).placeId)
    }

    @Test fun aPlantPutInARoomThatWasLeftBehindCountsAsMovedAndTheRestOfTheListGoes() = runBlocking {
        seed()
        // Another device moved Lemon to the Hall, and the Hall was left behind afterwards
        session().move(saw(1), "Hall")
        seed("places", """{"id":"$hall","name":"Hall","leftOn":"2026-01-01"}""")

        // Today still shows Lemon on the Patio, so it is counted and not what stops the list
        val moved = session().move(saw(1, 2), "Kitchen")
        assertFalse(moved.stopped)
        assertEquals(1, moved.elsewhere)
        assertEquals(listOf(id(2)), moved.receipts.map { it.id })
        assertEquals(hall, plant(1).placeId)
        assertEquals(placeIdOf("Kitchen"), plant(2).placeId)
    }

    @Test fun aPlantTakenFromAPlaceThatIsNowDeletedStaysWhereItWasPut() = runBlocking {
        seed()
        // Another device took Lemon off the patio, moved Olive too, and then deleted the empty patio
        seed(
            "plants",
            """{"id":"${id(1)}","nickname":"Lemon","placeId":null}""",
            """{"id":"${id(2)}","nickname":"Olive","placeId":"$hall"}""",
        )
        seed("places", """{"id":"$patio","name":"Patio","outdoors":true,"deletedAt":"2026-01-01T00:00:00Z"}""")

        val moved = session().move(saw(1, 2), "Kitchen")
        assertEquals(0, moved.moved)
        assertEquals(2, moved.elsewhere)
        assertEquals(null, plant(1).placeId)
        assertEquals(hall, plant(2).placeId)
        assertTrue(store.list(editor.space, "timeline").isEmpty())
    }

    @Test fun theMovesSavedBeforeOneFailsCanStillBeUndone() = runBlocking {
        seed()
        seed("plants", """{"id":"${id(3)}","nickname":"Fig","placeId":"$patio"}""")
        // Switching collection after two saves stops the third move.
        var saves = 0
        val moved = BringInSession(store, editor, "en", clock, zone, { saves < 2 }, { saves++ }).move(saw(1, 2, 3), "Hall")
        assertTrue(moved.stopped)
        assertEquals(listOf(id(1), id(2)), moved.receipts.map { it.id })
        assertEquals(listOf(id(1), id(2)), moved.cameIn)
        assertEquals(patio, plant(3).placeId)
        assertEquals(2, session().undo(moved.receipts))
        assertEquals(patio, plant(1).placeId)
        assertEquals(patio, plant(2).placeId)
    }

    @Test fun undoPutsThePlantBackAndTakesItsHistoryLineOffAsTheMapUndoDoes() = runBlocking {
        seed()
        val moved = session().move(saw(1, 2), "Hall")
        assertEquals(2, moved.moved)
        val again = session()
        assertEquals(2, again.undo(moved.receipts))
        assertEquals(patio, plant(1).placeId)
        assertEquals(patio, plant(2).placeId)
        assertTrue(store.list(editor.space, "timeline").all { it.data.webField("deletedAt")?.takeIf { v -> v != JsonNull } != null })
        // Undone once, so there is nothing left to put back
        assertEquals(0, again.undo(moved.receipts))
    }

    @Test fun undoSavesTheWholeBatchOnceOrLeavesEveryPlantAndHistoryLineAlone() = runBlocking {
        seed()
        val receipts = session().move(saw(1, 2), "Hall").receipts
        val flaky = FailingStore(store)
        flaky.fails = true
        val moves = session(source = flaky)
        assertTrue(runCatching { moves.undo(receipts) }.isFailure)
        assertEquals(listOf(hall, hall), listOf(plant(1).placeId, plant(2).placeId))
        assertTrue(store.list(editor.space, "timeline").all { it.data.webField("deletedAt") == JsonNull })
        flaky.fails = false
        flaky.calls = 0
        assertEquals(2, moves.undo(receipts))
        assertEquals(1, flaky.calls)
    }

    @Test fun oneStaleReceiptRefusesTheWholeUndo() = runBlocking {
        seed()
        val receipts = session().move(saw(1, 2), "Hall").receipts
        session().move(listOf(BringInPlant(id(2), hall)), "Kitchen")
        assertEquals(0, session().undo(receipts))
        assertEquals(hall, plant(1).placeId)
        assertEquals(placeIdOf("Kitchen"), plant(2).placeId)
        assertTrue(store.list(editor.space, "timeline").all { it.data.webField("deletedAt") == JsonNull })
    }

    @Test fun typedDestinationsAreCheckedAfterResolvingTheRoomAndSpot() = runBlocking {
        seed()
        seed("places",
            """{"id":"${id(22)}","name":"Garden","outdoors":true}""",
            """{"id":"${id(23)}","roomId":"$hall","name":"Outside","outdoors":true}""",
            """{"id":"${id(24)}","name":"Glasshouse","outdoors":true,"frostFree":true}""",
        )
        for (name in listOf("Garden", "Garden / New spot", "Hall / Outside")) {
            val failure = runCatching { session().move(saw(1), name) }.exceptionOrNull()
            assertTrue(failure is FrostExposedDestination)
        }
        assertEquals(5, store.list(editor.space, "places").size)
        assertEquals(patio, plant(1).placeId)
        assertTrue(store.list(editor.space, "timeline").isEmpty())
        assertEquals(1, session().move(saw(1), "Glasshouse").moved)
    }

    @Test fun quarantineAndACheckSaveOnThePlantsThatCameInAndSkipOneAlreadyInQuarantine() = runBlocking {
        seed()
        val moved = session().move(saw(1, 2), "Hall")
        assertEquals(2, moved.cameIn.size)
        var saves = 0
        val again = BringInSession(store, editor, "en", clock, zone, { true }, { saves++ })
        assertEquals(2, again.inspect(listOf(id(1), id(2)), quarantine = true))
        for (n in 1..2) {
            assertEquals(JsonPrimitive("$today"), store.find(RecordKey(editor.space, "plants", id(n)))!!.data.webField("quarantinedSince"))
            assertEquals(JsonPrimitive(14), store.find(RecordKey(editor.space, "plants", id(n)))!!.data.webField("quarantineDays"))
        }
        // One already in quarantine is not answered again
        assertEquals(0, again.inspect(listOf(id(1)), quarantine = true))
        assertTrue(store.list(editor.space, "pestTreatments").isEmpty())
        // A check for pests counts as a treatment with nothing found
        assertEquals(2, again.inspect(listOf(id(1), id(2)), quarantine = false))
        val checks = store.list(editor.space, "pestTreatments")
        assertEquals(2, checks.size)
        assertEquals(setOf(id(1), id(2)), checks.map { it.data.webField("plantId")!!.let { v -> (v as JsonPrimitive).content } }.toSet())
        assertTrue(saves > 0)
    }

    @Test fun inspectionRechecksEveryPlantInsideTheLockAndAllowsAnotherIndoorRoom() = runBlocking {
        seed()
        val moved = session().move(saw(1, 2), "Hall")
        session().move(listOf(BringInPlant(id(2), hall)), "Kitchen")
        assertEquals(0, session().undo(moved.receipts))
        val afterPull = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T = store.withPullLock {
                // A pull finishes just before the check is allowed to write.
                seed("plants", """{"id":"${id(1)}","nickname":"Lemon","placeId":"$patio"}""")
                block()
            }
        }
        val again = session(source = afterPull)
        assertEquals(1, again.inspect(moved.cameIn, quarantine = false))
        val check = store.list(editor.space, "pestTreatments").single()
        assertEquals(JsonPrimitive(id(2)), check.data.webField("plantId"))
        assertEquals(1, again.inspect(moved.cameIn, quarantine = true))
        assertEquals(null, plant(1).quarantinedSince)
        assertEquals(today, plant(2).quarantinedSince)
    }

    @Test fun aFailedInspectionAnswersNoneAndTryingAgainChecksEachPlantOnce() = runBlocking {
        seed()
        session().move(saw(1, 2), "Hall")
        val flaky = FailingStore(store)
        flaky.fails = true

        val failed = runCatching { session(source = flaky).inspect(listOf(id(1), id(2)), quarantine = false) }
        assertTrue(failed.isFailure)
        assertTrue(store.list(editor.space, "pestTreatments").isEmpty())

        // The database works again, and the same call writes one check for each plant
        flaky.fails = false
        flaky.calls = 0
        assertEquals(2, session(source = flaky).inspect(listOf(id(1), id(2)), quarantine = false))
        // Both are saved together, so there is no point where one is answered and the other is not
        assertEquals(1, flaky.calls)
        assertEquals(2, store.list(editor.space, "pestTreatments").size)
    }

    @Test fun aRoomThatIsNotThereYetIsMadeAndGoesAgainOnceTheLastPlantIsBackAtThePatio() = runBlocking {
        seed()
        val moved = session().move(saw(1, 2), "Kitchen")
        assertEquals(2, moved.moved)
        val kitchen = placeIdOf("Kitchen")
        val placed = store.list(editor.space, "plants").mapNotNull { RecordReader(zone).decode<Plant>(it.data)?.placeId }
        assertTrue(placed.all { it == kitchen })
        // The room is empty once the whole batch goes back.
        assertEquals(2, session().undo(moved.receipts))
        assertEquals(patio, plant(1).placeId)
        assertEquals(patio, plant(2).placeId)
        val kitchenRow = store.find(RecordKey(editor.space, "places", kitchen))!!
        assertNotNull(kitchenRow.data.webField("deletedAt")?.takeIf { it != JsonNull })
        // Nothing is left to put back
        assertEquals(0, session().undo(moved.receipts))
    }

    @Test fun onePlantBackLeavesTheRoomTheMovesMadeWhileTheOtherIsStillInIt() = runBlocking {
        seed()
        val moved = session().move(saw(1, 2), "Kitchen")
        val kitchen = placeIdOf("Kitchen")
        // Undoing one plant's move alone leaves the room, since the other plant is still in it
        assertEquals(1, session().undo(moved.receipts.asReversed().take(1)))
        assertEquals(patio, plant(2).placeId)
        assertEquals(kitchen, plant(1).placeId)
        assertEquals(JsonNull, store.find(RecordKey(editor.space, "places", kitchen))!!.data.webField("deletedAt"))
    }

    @Test fun onlyAnEditorWritesAndAChangeOfCollectionSavesNothing() = runBlocking {
        seed()
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val other = editor.copy(role = role)
            assertTrue(runCatching {
                BringInSession(store, other, "en", clock, zone, { true }, {}).move(saw(1), "Hall")
            }.isFailure)
            assertEquals(patio, plant(1).placeId)
        }
        var saves = 0
        assertTrue(runCatching {
            BringInSession(store, editor, "en", clock, zone, { false }, { saves++ }).move(saw(1), "Hall")
        }.isFailure)
        assertEquals(0, saves)
        assertEquals(patio, plant(1).placeId)
        assertTrue(store.list(editor.copy(collectionId = id(7)).space, "timeline").isEmpty())
    }
}
