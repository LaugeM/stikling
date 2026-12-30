package app.stikling.core.swap

import app.stikling.core.model.RecordReader
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.names.PlantDictionary
import app.stikling.core.quickadd.quickPlants
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.*

class SwapStoredPlantsTest {
    private val reader = RecordReader(TimeZone.UTC)
    private val names = EverydayNameBook(emptyList(), "en")

    @Test fun offersAndConversionStillLoadWithOldNullLists() = runTest {
        val first = plant(1, """"nickname":"Mint","spare":"UpForSwap","tags":["old"],"Tags":null,"needsAHand":null,"future":{"x":7}""")
        val second = plant(2, """"nickname":"Fern","TAGS":[null,"For swap"],"notLogged":[null]""")
        val list = swapList(first, second)
        assertEquals(listOf("Mint"), list.pictures("Unnamed", false).map { it.name })
        assertEquals(listOf("Mint"), list.text("Unnamed", false, false).map { it.name })
        // Conversion receives the original record, not a cleaned replacement.
        assertEquals(second.json, list.tagged.single().json)
    }

    @Test fun quickAddRecognizesAnExistingPlantDespiteNullListsInABackup() {
        val plants = listOf(plant(1, """"nickname":"Mint","tags":[null,"keep"],"notLogged":null,"goodMonths":{"Repotted":[6,null,7],"old":null}"""))
        val preview = quickPlants("Mint; Fern", PlantDictionary.read("""{"genera":[]}"""),
            emptyMap(), names, "en", plants, reader)
        assertEquals(listOf("Mint" to true, "Fern" to false), preview.map { it.name to it.alreadyHave })
    }

    @Test fun nonListTagDataIsNotMistakenForAnEmptyCollection() {
        val broken = plant(1, """"tags":{}""")
        assertFails { quickPlants("Mint", PlantDictionary.read("""{"genera":[]}"""),
            emptyMap(), names, "en", listOf(broken), reader) }
    }
}
