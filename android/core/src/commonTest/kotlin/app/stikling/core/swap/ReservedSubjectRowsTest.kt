package app.stikling.core.swap

import app.stikling.core.model.PropagationStage
import app.stikling.core.model.PropagationType
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ReservedSubjectRowsTest {
    @Test fun onlyAReservationOfThisSubjectChangesItsClickableListRow() = runTest {
        val batch = swapRow("propagations", 5, """"genus":"Aloe","type":"Seed","stage":"Rooted","spareCount":1""")
        val cutting = swapRow("propagations", 6, """"genus":"Aloe","stage":"Rooting","spareCount":1""")
        // A plant and batch can even have the same id: the subject kind still counts.
        val plant = plant(5, """"genus":"Aloe","spare":"UpForSwap"""")
        fun promise(n: Int, of: String, state: String, to: String, extra: String = "") = swapRow("promises", n,
            """"of":"$of","subjectId":"${batch.key.id}","state":"$state","to":"$to"$extra""")
        val rows = arrayOf(batch, cutting, plant,
            promise(21, "Propagation", "Reserved", "Bo"),
            promise(22, "Propagation", "Asked", "Question"),
            promise(23, "Propagation", "Sold", "Past"),
            promise(24, "Propagation", "Reserved", "Deleted", ""","deletedAt":"2026-03-19T12:00:00Z""""),
            promise(25, "Plant", "Reserved", "Pia"))
        for ((language, seed, stem) in listOf(Triple("en", "Seeds of Aloe", "Cutting of Aloe"), Triple("da", "Frø af Aloe", "Stikling af Aloe"))) {
            val shown = swapList(*rows, language = language).rows
            assertEquals(3, shown.size)
            val reserved = shown.single { it.listName == seed }
            assertEquals(batch.key.id, reserved.id)
            assertEquals(0, reserved.count)
            assertEquals(PropagationType.Seed, reserved.type)
            assertEquals(PropagationStage.Rooted, reserved.stage)
            assertEquals(listOf("Bo"), reserved.held.map { it.name })
            val available = shown.single { it.listName == stem }
            assertEquals(cutting.key.id, available.id)
            assertEquals(1, available.count)
            assertEquals(emptyList(), available.held)
            assertEquals(listOf("Pia"), shown.single { it.kind == Offer.Plant && it.listName == "Aloe" }.held.map { it.name })
        }
    }

    @Test fun listNamesDoNotReorderTheOffersOrChangeTheSharedNames() = runTest {
        val later = swapRow("propagations", 1, """"genus":"Zinnia","type":"Cutting","spareCount":1""")
        val first = swapRow("propagations", 2, """"genus":"Aloe","type":"Seed","spareCount":1""")
        val list = swapList(later, first)
        assertEquals(listOf("Seeds of Aloe", "Cutting of Zinnia"), list.rows.map { it.listName })
        assertEquals(listOf("Aloe", "Zinnia"), list.text("Unnamed", false, false).map { it.name })
    }
}
