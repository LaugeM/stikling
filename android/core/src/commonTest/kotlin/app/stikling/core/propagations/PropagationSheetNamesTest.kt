package app.stikling.core.propagations

import app.stikling.core.model.PropagationCareKind
import app.stikling.core.storage.*
import app.stikling.core.storedRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

/** What the sheets of a batch offer, from records as they are and with their field names spelled another way. */
open class PropagationSheetNamesTest {
    protected open val respelled = false

    private val rows = mutableMapOf<String, MutableList<String>>()
    private val space = RecordSpace(RecordOwner.Collection, "synthetic-collection")
    private val person = RecordSpace(RecordOwner.Person, "synthetic-person")
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun put(kind: String, n: Int, fields: String) {
        rows.getOrPut(kind) { mutableListOf() } += """{"id":"${id(n)}",$fields}"""
    }

    private val store: RecordStore = object : RecordStore by TodayStore(JsonObject(emptyMap())) {
        override suspend fun list(space: RecordSpace, kind: String) =
            rows[kind].orEmpty().map { storedRecord(space, kind, it, respelled) }

        override suspend fun find(key: RecordKey) = list(key.space, key.kind).firstOrNull { it.key.id == key.id }
    }

    private suspend fun sheet(): PropagationSheetData {
        put("propagations", 1, """"startedOn":"2026-01-03","stage":"Started","parentPlantId":"${id(10)}"""")
        return assertNotNull(PropagationSheetLoader(store, space, person, TimeZone.UTC)
            .load(id(1), CollectionRole.Editor, null, "en"))
    }

    @Test
    fun theSheetKeepsAnImportedRootDate() = runTest {
        put("propagations", 1, """"startedOn":"2026-01-03","FirstRootOn":"2026-01-05"""")
        val loader = PropagationSheetLoader(store, space, person, TimeZone.UTC)
        val data = assertNotNull(loader.load(id(1), CollectionRole.Editor, null, "en"))
        assertEquals("2026-01-05", data.firstRootOn.toString())
        assertEquals(2, loader.daysTo(store.list(space, "propagations").single(), "firstRootOn"))
    }

    @Test
    fun careCanBeStoredByNumber() = runTest {
        put("propagationCareLogs", 50, """"propagationId":"${id(1)}","occurredOn":"2026-01-05","kind":1""")
        assertEquals(PropagationCareKind.ChangedWater, sheet().care.single().kind)
    }

    @Test
    fun theRoomCountsABatchStandingInIt() = runTest {
        put("places", 20, """"name":"Kitchen"""")
        put("propagations", 2, """"placeId":"${id(20)}"""")

        assertEquals(1, sheet().rooms.single().propagations)
    }

    @Test
    fun plantsOfTheParentsGenusAreMarked() = runTest {
        put("plants", 10, """"nickname":"Mother","genus":"Hoya"""")
        put("plants", 11, """"nickname":"Fern","genus":"Nephrolepis"""")

        assertEquals(mapOf(id(10) to true, id(11) to false), sheet().plants.associate { it.id to it.sameGenus })
    }

    @Test
    fun aRetiredMixIsShownAsRetired() = runTest {
        put("soilMixes", 30, """"name":"Old mix","retiredOn":"2026-01-01"""")
        put("soilMixes", 31, """"name":"New mix"""")

        assertEquals(mapOf(id(30) to true, id(31) to false), sheet().mixes.associate { it.id to it.retired })
    }

    @Test
    fun potsForPropagationAndOuterPotsAreNotOffered() = runTest {
        put("pots", 40, """"name":"Plain"""")
        put("pots", 41, """"name":"Nursery","forPropagation":true""")
        put("pots", 42, """"name":"Cover","group":"Outer"""")

        assertEquals(listOf(id(40)), sheet().pots.map { it.id })
    }

    @Test
    fun theCareHistoryIsReadInFull() = runTest {
        put("propagationCareLogs", 50, """"propagationId":"${id(1)}","occurredOn":"2026-01-05",
            "createdAt":"2026-01-05T08:00:00Z","kind":"ChangedWater"""")
        put("propagationCareLogs", 51, """"propagationId":"${id(1)}","occurredOn":"2026-01-05",
            "createdAt":"2026-01-05T09:00:00Z","kind":"Watered","moisture":3,"feedName":"Feed",
            "products":[{"name":"Booster"}]""")

        val care = sheet().care
        assertEquals(listOf(id(51), id(50)), care.map { it.id })
        assertEquals(PropagationCareKind.ChangedWater, care[1].kind)
        assertEquals(3, care[0].moisture)
        assertEquals("Feed", care[0].feed)
        assertEquals(listOf("Booster"), care[0].products)
    }

    @Test
    fun anEntryOfANewerKindIsNotTakenForAWatering() = runTest {
        put("propagationCareLogs", 50, """"propagationId":"${id(1)}","occurredOn":"2026-01-05","kind":"Misted"""")
        put("propagationCareLogs", 51, """"propagationId":"${id(1)}","occurredOn":"2026-01-04"""")

        assertEquals(listOf(null, PropagationCareKind.Watered), sheet().care.map { it.kind })
    }

    @Test
    fun theNewestSettingsDecideTheLengths() = runTest {
        put("settings", 60, """"updatedAt":"2026-01-01T00:00:00Z","lengths":"Centimetres"""")
        // The newer one is spelled as an import can leave it
        rows.getValue("settings") += """{"id":"${id(61)}","UpdatedAt":"2026-02-01T00:00:00Z","lengths":"Inches"}"""

        assertTrue(store.usesInches(person))
    }
}

/** The same with every field name spelled another way, so a read by an exact name shows. */
class RespelledPropagationSheetNamesTest : PropagationSheetNamesTest() {
    override val respelled = true
}
