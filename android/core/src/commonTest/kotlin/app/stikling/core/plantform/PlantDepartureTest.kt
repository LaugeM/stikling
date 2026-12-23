package app.stikling.core.plantform

import app.stikling.core.model.PlantStatus
import kotlinx.serialization.json.*
import kotlin.test.*

class PlantDepartureTest {
    private fun plant(fields: String = "") = wire("""{"nickname":"Fern","future":7$fields}""")
    private fun wire(json: String) = Json.parseToJsonElement(json).jsonObject

    @Test
    fun onlyWhatWasChangedIsSavedAndAlwaysTheStatus() {
        val form = PlantDeparture.read(plant(""","leftTo":"A neighbour","getAgain":"Yes""""))!!
        assertEquals(wire("""{"status":"GivenAway"}"""), form.to(PlantStatus.GivenAway).changes)
        assertEquals(wire("""{"status":"Died","causeOfDeath":"Rot"}"""), form.to(PlantStatus.Died).write("causeOfDeath", "Rot").changes)
        assertEquals(wire("""{"status":"Died","getAgain":null}"""), form.to(PlantStatus.Died).pick("getAgain", null).changes)
        assertEquals(wire("""{"status":"Active"}"""), PlantDeparture.back)
    }

    @Test
    fun thePriceIsCheckedAsItIsTypedAndOnlyWhenItWasSold() {
        val form = PlantDeparture.read(plant())!!.to(PlantStatus.Sold)
        assertNull(form.priceProblem)
        val typed = form.price("12,5")
        assertNull(typed.priceProblem)
        assertEquals("12,5", typed.price)
        assertEquals(12.5, typed.changes.getValue("soldPrice").jsonPrimitive.double)
        assertEquals(PlantFormProblem.NotANumber, form.price("ten").priceProblem)
        assertEquals("ten", form.price("ten").price)
        assertEquals(PlantFormProblem.SoldPriceNegative, form.price("-1").priceProblem)
        assertNull(form.price("ten").to(PlantStatus.GivenAway).priceProblem)
        assertEquals(JsonNull, typed.price("").changes["soldPrice"] ?: JsonNull)
    }

    @Test
    fun theCauseIsAskedForWhenItDiedOrHadPests() {
        val died = PlantDeparture.read(plant())!!.to(PlantStatus.Died)
        assertTrue(died.asksCause)
        assertTrue(died.pick("leftBecause", "Pests").asksCause)
        assertFalse(died.pick("leftBecause", "LostTrack").asksCause)
        assertFalse(died.to(PlantStatus.Sold).asksCause)
    }

    @Test
    fun thePotsToPickBetweenAreTheOnesItStandsIn() {
        val inner = ""","innerPotId":"00000000-0000-4000-8000-000000000001""""
        val outer = ""","outerPotId":"00000000-0000-4000-8000-000000000002""""
        fun form(pots: String) = PlantDeparture.read(plant(pots))!!
        assertEquals(emptyList(), form("").potChoices)
        assertEquals(listOf("None", "Inner"), form(inner).potChoices)
        assertEquals(listOf("None", "All"), form(outer).potChoices)
        assertEquals(listOf("None", "Inner", "All"), form(inner + outer).potChoices)
        assertEquals("Inner", form("$inner,\"potsTaken\":\"All\"").potsTaken)
        assertEquals("None", form(""","potsTaken":"All"""").potsTaken)
    }

    @Test
    fun aPlantThisVersionCantReadIsNotChangedHere() = assertNull(PlantDeparture.read(plant(""","status":["Sold"]""")))
}
