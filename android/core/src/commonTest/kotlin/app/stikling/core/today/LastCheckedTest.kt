package app.stikling.core.today

import app.stikling.core.model.PestCase
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.model.PestScope
import app.stikling.core.model.PestTreatment
import app.stikling.core.model.PestTreatmentKind
import app.stikling.core.model.Plant
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

/** The same examples as PestCheckTests in Core. */
class LastCheckedTest {
    private val plant = Plant("monstera")
    private val places = Places(emptyList())
    private val deleted = Instant.parse("2026-09-20T10:00:00Z")

    private fun day(n: Int) = LocalDate(2026, 9, n)
    private fun case(vararg plants: String, status: PestCaseStatus = PestCaseStatus.Monitoring) =
        PestCase("case", scope = PestScope.PickedPlants, plantIds = plants.toList(), status = status)
    private fun onCase(day: Int, kind: PestTreatmentKind, onTrap: Int? = null) =
        PestTreatment("on case $day", "case", kind = kind, occurredOn = day(day), onTrap = onTrap)
    private fun own(day: Int, plantId: String = "monstera") =
        PestTreatment("own $day", plantId = plantId, kind = PestTreatmentKind.Checked, occurredOn = day(day))
    private fun last(cases: List<PestCase>, vararg treatments: PestTreatment) =
        PestService.lastChecked(plant, cases, treatments.toList(), places)

    @Test
    fun aPlantNeverCheckedHasNoDay() = assertNull(last(emptyList()))

    @Test
    fun itsNewestOwnCheckCountsAndNotThatOfAnotherPlant() =
        assertEquals(day(17), last(emptyList(), own(11), own(17), own(20, "basil")))

    @Test
    fun aCheckAndATrapCountOnACaseThatCoversItCount() {
        assertEquals(day(18), last(listOf(case("monstera")), onCase(18, PestTreatmentKind.Checked)))
        assertEquals(
            day(19),
            last(listOf(case("monstera")), onCase(19, PestTreatmentKind.TrapCount, 3), onCase(20, PestTreatmentKind.TrapCount)),
        )
        assertEquals(
            day(18), last(listOf(case("monstera", status = PestCaseStatus.Resolved)), onCase(18, PestTreatmentKind.Checked)),
        )
    }

    @Test
    fun aTreatmentAndACaseOnAnotherPlantDoNotCount() {
        assertNull(last(listOf(case("monstera")), onCase(20, PestTreatmentKind.Treated)))
        assertNull(last(listOf(case("basil")), onCase(20, PestTreatmentKind.Checked)))
    }

    @Test
    fun whatIsDeletedDoesNotCount() {
        assertNull(last(emptyList(), own(20).copy(deletedAt = deleted)))
        assertNull(last(listOf(case("monstera").copy(deletedAt = deleted)), onCase(20, PestTreatmentKind.Checked)))
    }
}
