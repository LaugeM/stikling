package app.stikling.core.problems

import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class CaseNeighboursTest {
    private fun id(n: Int) = "90000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private val now = Instant.parse("2027-01-01T10:11:12Z")
    private val earlier = LocalDate(2026, 12, 14)
    private val later = LocalDate(2026, 12, 21)
    private val places = Places(listOf(Place(id(10), "Kitchen"), Place(id(11), "Shelf", id(10)), Place(id(12), "Hall")))
    private val focus = PestCase(id(80), scope = PestScope.PickedPlants, plantIds = listOf(id(1)))
    private fun plant(n: Int, room: Int, name: String = "P"+n) = Plant(id(n), nickname=name, placeId=id(room))

    @Test fun activePickedScopeOnlyAndShelvesCountButGonePlantsDoNot() {
        val n = CaseNeighbourhood(listOf(plant(1,11), plant(2,10), plant(3,11), plant(4,12),
            plant(5,11).copy(status=PlantStatus.Died), plant(6,11).copy(deletedAt=now)), places, listOf(focus), emptyList(), "en")
        assertEquals(listOf(id(2),id(3)), n.of(focus).map { it.plant.id })
        listOf(focus.copy(scope=PestScope.Everywhere),focus.copy(scope=PestScope.Room),focus.copy(status=PestCaseStatus.Monitoring),
            focus.copy(status=PestCaseStatus.Resolved),focus.copy(deletedAt=now),focus.copy(plantIds=listOf(id(9)))).forEach {
            assertTrue(n.of(it).isEmpty())
        }
    }

    @Test fun neverCheckedThenOldestDayThenNameWithPlantAndCaseInspections() {
        val others = focus.copy(id=id(81), plantIds=listOf(id(4)))
        val t = PestTreatment(id(41), kind=PestTreatmentKind.Checked, plantId=id(3), occurredOn=earlier)
        val trap = t.copy(id=id(42), kind=PestTreatmentKind.TrapCount, caseId=others.id,plantId=null,onTrap=0,occurredOn=later)
        val treatments=listOf(t,trap,t.copy(id=id(44),plantId=id(5),deletedAt=now),trap.copy(id=id(45),caseId=focus.id,onTrap=null),
            t.copy(id=id(46),plantId=id(5),kind=PestTreatmentKind.Treated))
        val n=CaseNeighbourhood(listOf(plant(1,10),plant(2,10,"Z"),plant(3,10),plant(4,10),plant(5,10,"A")),
            places,listOf(focus,others),treatments,"en")
        assertEquals(listOf(id(5) to null,id(2) to null,id(3) to earlier,id(4) to later),
            n.of(focus).map { it.plant.id to it.lastChecked })
    }

    @Test fun addingIsNotASightingAndKeepsTheNewestFieldsAndArrayWhenCaseHasMixedCasing() {
        val space=RecordSpace(RecordOwner.Collection,"synthetic")
        val row=RawRecord.read(space,"pestCases","""{"id":"${id(80)}","PlantIds":["${id(1)}","${id(3)}"],"foundOnPlantIds":["${id(1)}"],"future":{"choice":8}}""")
        val ctx=WriteContext(space,now,TimeZone.UTC,null){error("No new record or history")}
        val fresh=listOf(CaseNeighbour(plant(2,10),null))
        val writes=addCaseNeighbour(row,ctx,CollectionRole.Editor,fresh,id(2))
        val result=row.edit((writes.single() as RecordWrite.Edit).edits)
        assertEquals(listOf(id(1),id(3),id(2)),result.data.webField("plantIds")!!.jsonArray.map{it.jsonPrimitive.content})
        assertEquals(row.data["future"],result.data["future"])
        assertEquals(row.data["foundOnPlantIds"],result.data["foundOnPlantIds"])
        assertTrue(addCaseNeighbour(result,ctx,CollectionRole.Editor,fresh,id(2)).isEmpty())
        assertTrue(addCaseNeighbour(row,ctx,CollectionRole.Editor,emptyList(),id(2)).isEmpty())
        assertFailsWith<IllegalArgumentException>{addCaseNeighbour(row,ctx,CollectionRole.Viewer,fresh,id(2))}
    }
}
