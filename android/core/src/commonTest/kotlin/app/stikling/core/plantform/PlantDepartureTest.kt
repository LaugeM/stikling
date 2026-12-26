package app.stikling.core.plantform

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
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
    fun howItLeftIsAskedAboutAsOneWhenAnotherDeviceSaidSomethingElse() {
        val opened = PlantDeparture.read(plant())!!
        val form = opened.to(PlantStatus.GivenAway).write("leftTo", "A neighbour")
        assertEquals(form.changes, form.changesOnto(opened, EditAnswers()))

        val newer = PlantDeparture.read(plant(""","status":"Died","causeOfDeath":"Rot""""))!!
        val asked = assertFailsWith<AskFirst> { form.changesOnto(newer, EditAnswers()) }.question as EditQuestion.Newer
        val conflict = asked.conflicts.single()
        assertEquals(setOf("status", "causeOfDeath", "leftTo"), conflict.fields.toSet())
        assertEquals(wire("""{"status":"Died"}"""), form.changesOnto(newer, EditAnswers().pick(conflict, EditChoice.Newer)))
        assertEquals(wire("""{"status":"GivenAway","causeOfDeath":null,"leftTo":"A neighbour"}"""),
            form.changesOnto(newer, EditAnswers().pick(conflict, EditChoice.Mine)))
        // The same in two places is the same change, and nothing to ask about
        val alike = PlantDeparture.read(plant(""","status":"GivenAway","leftTo":"A neighbour""""))!!
        assertEquals(wire("""{"status":"GivenAway"}"""), form.changesOnto(alike, EditAnswers()))
    }

    @Test
    fun thePriceIsCheckedAsItIsTypedAndOnlyWhenItWasSold() {
        val form = PlantDeparture.read(plant())!!.to(PlantStatus.Sold)
        assertNull(form.priceProblem)
        val typed = form.price("12,5", danish = true)
        assertNull(typed.priceProblem)
        assertEquals("12,5", typed.priceBox(danish = true))
        assertEquals(12.5, typed.changes.getValue("soldPrice").jsonPrimitive.double)
        assertEquals(PlantFormProblem.NotANumber, form.price("ten", danish = false).priceProblem)
        assertEquals("ten", form.price("ten", danish = false).priceBox(danish = false))
        assertEquals(PlantFormProblem.SoldPriceNegative, form.price("-1", danish = false).priceProblem)
        assertNull(form.price("ten", danish = false).to(PlantStatus.GivenAway).priceProblem)
        assertEquals(JsonNull, typed.price("", danish = false).changes["soldPrice"] ?: JsonNull)
    }

    @Test
    fun theSoldPriceIsReadInThePersonsLanguage() {
        val form = PlantDeparture.read(plant())!!.to(PlantStatus.Sold)
        for ((typed, danish, expected) in listOf(Triple("1.500", true, 1500.0), Triple("1,500", false, 1500.0),
            Triple("1.500,50", true, 1500.5), Triple("1,5", true, 1.5), Triple("1.5", false, 1.5))) {
            val sold = form.price(typed, danish)
            assertNull(sold.priceProblem, typed)
            assertEquals(expected, sold.changes.getValue("soldPrice").jsonPrimitive.double, typed)
        }
        val stored = PlantDeparture.read(plant(""","status":"Sold","soldPrice":12.5"""))!!
        assertEquals("12,5", stored.priceBox(danish = true))
        assertEquals("12.5", stored.priceBox(danish = false))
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
