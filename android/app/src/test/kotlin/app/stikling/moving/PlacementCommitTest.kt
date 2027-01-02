package app.stikling.moving

import app.stikling.ActiveRecords
import app.stikling.core.moving.AfterMoveForm
import app.stikling.core.moving.reviewed
import app.stikling.core.names.PlantDictionary
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class PlacementCommitTest {
    @Test fun changingOneOfTwoPicksAfterDisplayStopsTheEntireWrite() = runBlocking {
        val store = MemoryRecordStore()
        val space = MainSpaces.collection
        fun id(n: Int) = "ac300000-0000-4000-8000-" + n.toString().padStart(12,'0')
        fun row(type: String,n: Int,fields: String) = RawRecord.read(space,type,"""{"id":"${id(n)}",$fields}""")
        fun plant(n: Int,room: Int) = row("plants",n,""""nickname":"Trial $n","placeId":"${id(room)}","otherClient":$n""")
        val kept = plant(3,1)
        store.saveLocal(listOf(row("places",1,""""name":"Former","leftOn":"2020-06-01""""),
            row("places",2,""""name":"New""""), kept, plant(4,1)))
        var notified = 0
        val s = TransferSession(store,ActiveRecords(),"en",PlantDictionary.Empty,{true},{notified++})
        val page = s.moveRead().page
        val picks = AfterMoveForm(space).pickAll(page,id(1),id(2)).reviewed(page)
        assertEquals(2,picks.size)
        val moved = plant(4,2)
        store.saveLocal(listOf(moved))
        assertTrue(runCatching { s.commitPlacement(picks) }.exceptionOrNull() is IllegalStateException)
        assertEquals(0,notified)
        assertEquals(kept.json,store.find(kept.key)!!.json)
        assertEquals(moved.json,store.find(moved.key)!!.json)
        val fresh = s.moveRead().page
        val reviewed = AfterMoveForm(space).pickAll(fresh,id(1),id(2)).reviewed(fresh)
        assertEquals(1,s.commitPlacement(reviewed))
        assertEquals(JsonPrimitive(id(2)),store.find(kept.key)!!.data.webField("placeId"))
        assertEquals(JsonPrimitive(3),store.find(kept.key)!!.data.webField("otherClient"))
    }
}
