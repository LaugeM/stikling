package app.stikling.core.plants

import app.stikling.core.propagations.PropagationLoader
import app.stikling.core.propagations.history
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

class ProfileGenerationTest {
    private val space = RecordSpace(RecordOwner.Collection, "first")
    private val other = RecordSpace(RecordOwner.Collection, "second")
    private val records = mutableListOf<RawRecord>()
    private val root = TodayStore(JsonObject(emptyMap()))
    private val store = object : RecordStore by root {
        override suspend fun list(space: RecordSpace, kind: String) =
            records.filter { it.key.space == space && it.key.kind == kind }
        override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
            list(space, kind).filter { it.key.id in ids }
        override suspend fun find(key: RecordKey) = records.singleOrNull { it.key == key }
    }
    private val today = LocalDate(2026, 12, 31)
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private fun put(n: Int, parent: Int? = null, name: String = "Sample", kind: String = "plants",
                    extra: String = "", where: RecordSpace = space) {
        val link = parent?.let { ""","ParentPlantId":"${id(it).uppercase()}"""" }.orEmpty()
        records += RawRecord.read(where, kind, """{"id":"${id(n)}","nickname":"$name"$link$extra}""")
    }
    private suspend fun plant(n: Int, where: RecordSpace = space) = assertNotNull(
        PlantReader(store, where, TimeZone.UTC).page(id(n), "en", null, CollectionRole.Viewer, today)
    ).generation
    private suspend fun batch(n: Int, where: RecordSpace = space): ProfileGeneration? {
        val loader = PropagationLoader(store, where, TimeZone.UTC)
        val cutting = loader.load(today, "en").all.single { it.id == id(n) }
        return loader.history(cutting).generation
    }

    @Test fun unknownAndDirectParentsDoNotShowAGenerationOnEitherProfile() = runTest {
        put(1); put(2, 1); put(3, 99)
        put(1, kind = "propagations"); put(2, 1, kind = "propagations"); put(3, 99, kind = "propagations")
        for (n in 1..3) { assertNull(plant(n)); assertNull(batch(n)) }
    }

    @Test fun bothProfilesOpenTheOldestKnownPlantWithoutFilteringHistoricalOrElsewherePlants() = runTest {
        put(1, 2); put(2, 3, extra = ""","livesElsewhere":true""")
        put(3, 4, extra = ""","status":"Died""""); put(4, name = "Window fern")
        put(1, 1, kind = "propagations")
        assertEquals(ProfileGeneration(3, id(4), "Window fern"), plant(1))
        assertEquals(ProfileGeneration(4, id(4), "Window fern"), batch(1))
    }

    @Test fun deletedLinksStopAtTheLastKnownPlantAndCannotBeFilledFromAnotherCollection() = runTest {
        put(1, 2); put(2, 3); put(3, 4, "Remaining"); put(4, name = "Removed", extra = ""","deletedAt":"2026-12-01T10:00:00Z"""")
        put(1, 2, kind = "propagations")
        put(1, where = other); put(4, name = "Other room", where = other)
        put(1, 2, kind = "propagations", where = other)
        assertEquals(ProfileGeneration(2, id(3), "Remaining"), plant(1))
        assertEquals(ProfileGeneration(2, id(3), "Remaining"), batch(1))
        assertNull(plant(1, other)); assertNull(batch(1, other))
        assertNull(plant(2))
    }

    private fun conflictingAncestor() {
        put(1, 2, name = "A")
        put(2, 3, name = "B")
        put(3, name = "Window fern", extra = ""","Id":"${id(4)}"""")
        put(1, 2, kind = "propagations")
    }

    @Test fun plantDoesNotFollowAStoredIdWhichTheWebReadsAsAnotherPlant() = runTest {
        conflictingAncestor()
        assertNull(plant(1), "C is not a known web ancestor, and a link to D cannot open a plant")
    }

    @Test fun cuttingDoesNotFollowAStoredIdWhichTheWebReadsAsAnotherPlant() = runTest {
        conflictingAncestor()
        assertNull(batch(1), "Only B belongs to the cutting's known ancestry")
    }

    @Test fun laterSpellingsOfTheSameGuidStillCountAndLaterParentFieldsWin() = runTest {
        put(1, 2)
        put(2, 99, extra = ""","parentPlantId":"${id(3)}"""")
        put(3, name = "Window fern", extra = ""","Id":"${id(3).uppercase()}"""")
        put(1, 2, kind = "propagations")
        val expected = ProfileGeneration(2, id(3), "Window fern")
        assertEquals(expected, plant(1))
        assertEquals(expected, batch(1))
        assertNotNull(PlantReader(store, space, TimeZone.UTC).loadOne(expected.oldestId))
    }

    @Test fun cyclesStopAtTheLastDistinctPlantAndACuttingIsNotAnAncestorOfItself() = runTest {
        put(1, 2, "A"); put(2, 3, "B"); put(3, 1, "C")
        put(1, 1, kind = "propagations")
        assertEquals(ProfileGeneration(2, id(3), "C"), plant(1))
        assertEquals(ProfileGeneration(3, id(3), "C"), batch(1))
        put(4, 4); put(4, 4, kind = "propagations")
        assertNull(plant(4)); assertNull(batch(4))
    }
}
