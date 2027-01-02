package app.stikling.today

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.model.Place
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.RecordKey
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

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

    private fun session(current: () -> ActiveRecords = { editor }) = BringInSession(
        store, editor, "en", clock, zone, { current() == editor }, {},
    )

    private suspend fun plant(n: Int): Plant =
        RecordReader(zone).decode(store.find(RecordKey(editor.space, "plants", id(n)))!!.data)!!

    private suspend fun placeIdOf(name: String) = RecordReader(zone).decode<Place>(
        store.list(editor.space, "places").single { it.data.webField("name") == JsonPrimitive(name) }.data,
    )!!.id

    @Test fun movingOneOrTheWholeListSavesThePlaceAndOneHistoryLineEachAsTheMapDoes() = runBlocking {
        seed()
        val one = session().move(listOf(id(1)), "Hall")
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

        val rest = session().move(listOf(id(2)), "Hall")
        assertEquals(1, rest.moved)
        assertEquals(hallId, plant(2).placeId)
        assertEquals(2, store.list(editor.space, "timeline").size)
        // A plant already in that room is left where it is, without a second line
        val again = session().move(listOf(id(1)), "Hall")
        assertEquals(0, again.moved)
        assertTrue(again.receipts.isEmpty())
        assertEquals(2, store.list(editor.space, "timeline").size)
    }

    @Test fun theMovesSavedBeforeOneFailsCanStillBeUndone() = runBlocking {
        seed()
        // The collection is switched right after the first plant is saved, so the second is refused
        var current = true
        val moved = BringInSession(store, editor, "en", clock, zone, { current }, { current = false }).move(listOf(id(1), id(2)), "Hall")
        assertTrue(moved.stopped)
        assertEquals(listOf(id(1)), moved.receipts.map { it.id })
        assertEquals(listOf(id(1)), moved.cameIn)
        assertEquals(patio, plant(2).placeId)
        assertEquals(1, session().undo(moved.receipts))
        assertEquals(patio, plant(1).placeId)
    }

    @Test fun undoPutsThePlantBackAndTakesItsHistoryLineOffAsTheMapUndoDoes() = runBlocking {
        seed()
        val moved = session().move(listOf(id(1), id(2)), "Hall")
        assertEquals(2, moved.moved)
        val again = session()
        assertEquals(2, again.undo(moved.receipts))
        assertEquals(patio, plant(1).placeId)
        assertEquals(patio, plant(2).placeId)
        assertTrue(store.list(editor.space, "timeline").all { it.data.webField("deletedAt")?.takeIf { v -> v != JsonNull } != null })
        // Undone once, so there is nothing left to put back
        assertEquals(0, again.undo(moved.receipts))
    }

    @Test fun quarantineAndACheckSaveOnThePlantsThatCameInAndSkipOneAlreadyInQuarantine() = runBlocking {
        seed()
        val moved = session().move(listOf(id(1), id(2)), "Hall")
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

    @Test fun aRoomThatIsNotThereYetIsMadeAndGoesAgainOnceTheLastPlantIsBackAtThePatio() = runBlocking {
        seed()
        val moved = session().move(listOf(id(1), id(2)), "Kitchen")
        assertEquals(2, moved.moved)
        val kitchen = placeIdOf("Kitchen")
        val placed = store.list(editor.space, "plants").mapNotNull { RecordReader(zone).decode<Plant>(it.data)?.placeId }
        assertTrue(placed.all { it == kitchen })
        // Back with one of them, the new room stays because the other plant is still in it
        assertEquals(1, session().undo(moved.receipts.drop(1)))
        assertEquals(patio, plant(2).placeId)
        assertEquals(kitchen, plant(1).placeId)
        val kitchenRow = store.find(RecordKey(editor.space, "places", kitchen))!!
        assertEquals(JsonNull, kitchenRow.data.webField("deletedAt"))
        // Back with the last one, the room it was made for goes too
        assertEquals(1, session().undo(moved.receipts.take(1)))
        assertEquals(patio, plant(1).placeId)
        assertNotNull(store.find(RecordKey(editor.space, "places", kitchen))!!.data.webField("deletedAt")?.takeIf { it != JsonNull })
    }

    @Test fun onlyAnEditorWritesAndAChangeOfCollectionSavesNothing() = runBlocking {
        seed()
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val other = editor.copy(role = role)
            assertTrue(runCatching {
                BringInSession(store, other, "en", clock, zone, { true }, {}).move(listOf(id(1)), "Hall")
            }.isFailure)
            assertEquals(patio, plant(1).placeId)
        }
        var saves = 0
        assertTrue(runCatching {
            BringInSession(store, editor, "en", clock, zone, { false }, { saves++ }).move(listOf(id(1)), "Hall")
        }.isFailure)
        assertEquals(0, saves)
        assertEquals(patio, plant(1).placeId)
        assertTrue(store.list(editor.copy(collectionId = id(7)).space, "timeline").isEmpty())
    }
}
