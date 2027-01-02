package app.stikling.core.moving

import app.stikling.core.care.SubjectType
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone

class PlacementChoicesTest {
    private val space = MainSpaces.collection
    private fun id(n: Int) = "ac100000-0000-4000-8000-" + n.toString().padStart(12,'0')
    private fun row(kind: String,n: Int,fields: String) = RawRecord.read(space,kind,"""{"id":"${id(n)}",$fields}""")
    private val ctx = WriteContext(space,Instant.parse("2026-11-01T10:00:00Z"),TimeZone.UTC,null) { id(99) }
    private suspend fun page(plantAt: Int=2, cuttingAt: Int=2, note: String="", destinationLeft: Boolean=false) =
        MovingHousePageLoader { _, k -> when(k) {
            "places" -> listOf(row(k,1,""""name":"Former","leftOn":"2026-10-10""""),
                row(k,2,""""name":"Shelf","roomId":"${id(1)}""""), row(k,3,""""name":"New","leftOn":${if(destinationLeft) "\"2026-10-12\"" else "null"}"""))
            "plants" -> listOf(row(k,11,""""nickname":"Fern","placeId":"${id(plantAt)}","notes":"$note""""))
            "propagations" -> listOf(row(k,11,""""nickname":"Cut","placeId":"${id(cuttingAt)}","startedOn":"2026-09-10""""))
            else -> emptyList()
        } }.load(ctx,CollectionRole.Editor,"en")

    @Test fun anUnrelatedEditKeepsBothChoicesButAMoveDropsOnlyThatSubject() = runTest {
        val seen=page()
        val picked=AfterMoveForm(space).pickAll(seen,id(1),id(3))
        val choices=picked.reviewed(seen)
        assertEquals(2, choices.size) // the plant and cutting deliberately share an id
        assertEquals(picked,page(note="A new note").stillWaiting(choices))
        val after=page(plantAt=3).stillWaiting(choices)
        assertEquals(mapOf(MoveSubjectKey(SubjectType.Propagation,id(11)) to id(3)),after.picks)
    }

    @Test fun movingBetweenOldSpotsOrLosingTheDestinationNeverReusesAChoice() = runTest {
        val seen=page()
        val choices=AfterMoveForm(space).pickAll(seen,id(1),id(3)).reviewed(seen)
        val moved=page(cuttingAt=1)
        val kept=moved.stillWaiting(choices)
        assertEquals(mapOf(MoveSubjectKey(SubjectType.Plant,id(11)) to id(3)),kept.picks)
        assertEquals(kept,seen.stillWaiting(kept.reviewed(moved)))
        assertTrue(page(destinationLeft=true).stillWaiting(choices).picks.isEmpty())
    }
}
