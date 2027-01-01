package app.stikling.core.plants

import app.stikling.core.plantform.LineageNotes
import app.stikling.core.propagations.PropagationLoader
import app.stikling.core.propagations.history
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

class ProfileCollectorOriginTest {
    private val source = TodayStore(JsonObject(emptyMap()))
    private val here = source.space
    private val there = RecordSpace(RecordOwner.Collection, "second-synthetic")
    private val records = mutableListOf<RawRecord>()
    private val store = object : RecordStore by source {
        override suspend fun list(space: RecordSpace, kind: String) =
            records.filter { it.key.space == space && it.key.kind == kind }
        override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
            list(space, kind).filter { it.key.id in ids }
        override suspend fun find(key: RecordKey) = records.singleOrNull { it.key == key }
    }
    private fun id(n: Int) = "90000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private fun put(n: Int, fields: String, kind: String = "plants", space: RecordSpace = here) {
        records += RawRecord.read(space, kind, """{"id":"${id(n)}",$fields}""")
    }
    private val date = LocalDate(2026,12,31)
    private fun fixtures() {
        put(1, """"nameNote":"K 9","nickname":"Æble","raisedAs":"WildCollected"""")
        put(2, """"parentPlantId":"${id(1)}","nickname":"Bee"""")
        put(3, """"nameNote":"k 9","nickname":"Aloe","status":"Died"""")
        put(4, """"nameNote":"K 9","livesElsewhere":true""")
        put(5, """"nameNote":"K 9","deletedAt":"2026-12-01T00:00:00Z"""")
        put(1, """"nickname":"Other parent"""", space = there)
        put(2, """"nickname":"Other child","parentPlantId":"${id(1)}"""", space = there)
        put(6, """"parentPlantId":"${id(1)}","type":"Cutting","startedOn":"2026-06-05"""", "propagations")
    }
    @Test fun bothRealProfilesComputeFromLocalRecordsForEveryRole() = runTest {
        fixtures()
        val reader = PlantReader(store, here, TimeZone.UTC)
        val loader = PropagationLoader(store, here, TimeZone.UTC)
        val batch = loader.load(date, "da").all.single()
        for (role in CollectionRole.entries) {
            val p = assertNotNull(reader.page(id(2), "da", null, role, date)?.collectorOrigin)
            assertEquals(LineageNotes.Fact(true, "K 9"), p.fact)
            assertEquals(listOf(id(3),id(1)), p.others.map { it.plant.id })
            assertEquals("K 9", p.code)
            assertEquals(p.fact, loader.history(batch, true, null, role).origin)
        }
    }

    @Test fun sameIdsInDifferentSpaceCannotProvideAnOriginOrACode() = runTest {
        fixtures()
        val other = PlantReader(store, there, TimeZone.UTC)
        assertNull(other.page(id(2), "da", null, CollectionRole.Viewer, date)?.collectorOrigin?.fact)
        assertTrue(LineageNotes.read(store, there).sharing("K 9").isEmpty())
    }

    /** Names only (no picked ids in the cross), as in the control's reproduction and Cross.IsSelf. */
    private fun namedSelfCross(pollenName: String) {
        records.clear()
        put(1, """"nameNote":"K-17","nickname":"Mother","raisedAs":"WildCollected"""")
        put(2, """"parentPlantId":"${id(1)}","fromPropagationId":"${id(3)}","nickname":"Child"""")
        put(3, """"parentPlantId":"${id(1)}","seedLotId":"${id(4)}","type":"Seed","startedOn":"2026-06-05"""", "propagations")
        put(4, """"crossId":"${id(5)}"""", "seedLots")
        put(5, """"podParentName":"Åse","pollenParentName":"$pollenName"""", "crosses")
    }

    private val namedSelfCases = listOf("A\u030Ase" to true, " åse " to true, "Ase" to false, "Bente" to false)

    @Test fun namedSelfCrossPlantProfileDanish() = runTest { namedSelfCrossPlantProfile("da-DK") }
    @Test fun namedSelfCrossPlantProfileEnglish() = runTest { namedSelfCrossPlantProfile("en-US") }

    private suspend fun namedSelfCrossPlantProfile(language: String) {
        val reader = PlantReader(store, here, TimeZone.UTC)
        for ((pollen, identical) in namedSelfCases) {
            namedSelfCross(pollen)
            val actual = assertNotNull(reader.page(id(2), language, null, CollectionRole.Viewer, date)?.collectorOrigin)
            assertEquals(if (identical) LineageNotes.Fact(true, "K-17") else null, actual.fact, "$language / $pollen")
            assertEquals(if (identical) "K-17" else null, actual.code, "$language / $pollen")
            assertEquals(if (identical) listOf(id(1)) else emptyList(), actual.others.map { it.plant.id }, "$language / $pollen")
        }
    }

    @Test fun namedSelfCrossBatchProfileDanish() = runTest { namedSelfCrossBatchProfile("da") }
    @Test fun namedSelfCrossBatchProfileEnglish() = runTest { namedSelfCrossBatchProfile("en") }

    private suspend fun namedSelfCrossBatchProfile(language: String) {
        val loader = PropagationLoader(store, here, TimeZone.UTC)
        for ((pollen, identical) in namedSelfCases) {
            namedSelfCross(pollen)
            val batch = loader.load(date, language).all.single()
            assertEquals(if (identical) LineageNotes.Fact(true, "K-17") else null,
                loader.history(batch, language == "da", null, CollectionRole.Viewer).origin, "$language / $pollen")
        }
    }

    @Test fun namedSelfCrossCodeFilterDanish() = runTest { namedSelfCrossCodeFilter("da-DK") }
    @Test fun namedSelfCrossCodeFilterEnglish() = runTest { namedSelfCrossCodeFilter("en-US") }

    private suspend fun namedSelfCrossCodeFilter(language: String) {
        for ((pollen, identical) in namedSelfCases) {
            namedSelfCross(pollen)
            val all = PlantReader(store, here, TimeZone.UTC).load(language, date).filter(PlantQuery(status = PlantGroup.All))
            val picked = LineageNotes.read(store, here, language).sharing(" k-17 ")
            assertEquals(if (identical) setOf(id(1), id(2)) else setOf(id(1)),
                all.filter { it.plant.id in picked }.map { it.plant.id }.toSet(), "$language / $pollen")
        }
        // CodeKey is invariant rather than culturally compared, even for canonically equivalent spellings.
        assertNotEquals(LineageNotes.codeKey("Å7"), LineageNotes.codeKey("A\u030A7"))
    }

    @Test fun filteredListIncludesItsSourceAndAllStatusesButNeverGuestPlants() = runTest {
        fixtures()
        val all = PlantReader(store, here, TimeZone.UTC).load("en", date).filter(PlantQuery(status = PlantGroup.All))
        val picked = LineageNotes.read(store, here).sharing(" k  9")
        assertEquals(setOf(id(1),id(2),id(3)), all.filter { it.plant.id in picked }.map { it.plant.id }.toSet())
    }
}
