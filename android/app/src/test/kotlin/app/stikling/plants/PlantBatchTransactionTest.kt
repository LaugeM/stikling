package app.stikling.plants

import app.stikling.core.model.PlantStatus
import app.stikling.core.plants.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.PlantCareEntry
import app.stikling.core.today.WriteContext
import app.stikling.storage.contract.MemoryRecordStore
import java.io.IOException
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.Assert.*
import org.junit.Test

/** The same planner and locked single-transaction save invoked by the Plants action sheet. */
class PlantBatchTransactionTest {
    private val store = MemoryRecordStore()
    private val space = MainSpaces.collection
    private fun id(n: Int) = "aa000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun plant(n: Int, extra: String) = RawRecord.read(space, "plants", """{"id":"${id(n)}",$extra}""")
    private val host = plant(1, """"nickname":"Aloe","future":"keep"""")
    private val mate = plant(2, """"nickname":"Mint","pottedWithPlantId":"${id(1)}"""")
    private val fern = plant(3, """"nickname":"Fern"""")
    private var next = 30
    private val ctx = WriteContext(space, Instant.parse("2026-03-04T12:00:00Z"), TimeZone.UTC, id(10)) { id(next++) }
    private var notifications = 0

    private suspend fun pick(vararg ids: Int): Pair<Map<String, String>, Map<String, String>> {
        val list = PlantReader(store, space, TimeZone.UTC).load("en")
        val versions = list.rows.filter { row -> ids.any { row.plant.id == id(it) } }.associate { it.plant.id to it.listVersion }
        val mates = list.companionsWhenPicked(versions.keys).values.flatMap { it.entries }.filter { it.key !in versions }
        return versions to mates.associate { it.key to it.value }
    }

    private suspend fun RecordStore.write(versions: Map<String, String>, action: PlantBatch) =
        saveSelectedPlants({ ctx }, MainSpaces.person, CollectionRole.Editor, versions, action, false,
            isCurrent = { true }, saved = { notifications++ })

    @Test fun anotherKindWithTheSameIdIsNotAnInterruptedNote() = runBlocking {
        val submitted = id(100)
        store.saveLocal(listOf(RawRecord.read(space, "careLogs",
            """{"id":"$submitted","plantId":"${id(1)}","kind":"Watered","occurredOn":"2026-03-04"}""")))
        assertFalse(store.batchSaved(RecordKey(space, "timeline", submitted)))
    }

    @Test fun repeatedStateSavesDoNotEvictAnotherOpenLargeSelection() {
        val plants = (1..3000).associate { id(it) to "version" }
        val cache = PickCache()
        val first = PickSnapshot(plants)
        val older = cache.save(first)
        val other = PickSnapshot(plants, batch = PlantSelection(plants))
        repeat(15) { cache.save(other.copy()) }
        assertEquals(first, cache.restore(older))
    }

    @Test fun labelIdsArePartOfTheSameBoundedSnapshotRatherThanAnUnboundedPageRoute() {
        val ids = (1..15_000).map(::id)
        val cache = PickCache()
        val key = cache.save(PickSnapshot(labels = ids))
        assertTrue(key.length < 100)
        assertEquals(ids, cache.restore(key).labels)
        assertEquals(PickSnapshot(lost = true), PickCache().restore(key))
    }

    @Test fun aLargeRestoredGroupNeverLogsOnlyThePlantsThatStillExist() = runBlocking {
        val rows = (1..1200).map { plant(it, """"nickname":"Plant $it"""") }
        store.saveLocal(rows)
        val list = PlantReader(store, space, TimeZone.UTC).load("en")
        val versions = list.rows.associate { it.plant.id to it.listVersion }
        val cache = PickCache()
        val key = cache.save(PickSnapshot(versions, batch = PlantSelection(versions)))
        val restored = cache.restore(key).batch.versions
        store.saveLocal(listOf(plant(1200, """"deletedAt":"2026-03-04T12:30:00Z"""")))
        try { store.write(restored, PlantBatch.Note("Fresh leaves")); fail("No part of this group may be saved") }
        catch (_: SelectionGone) {}
        assertEquals(0, notifications)
        assertTrue(store.list(space, "timeline").isEmpty())
        store.saveLocal(listOf(rows.last()))
        assertEquals(1200, store.write(restored, PlantBatch.Note("Fresh leaves")).second.changed)
        assertEquals(1200, store.list(space, "timeline").size)
    }

    @Test fun anInterruptedSaveCanBeRecognisedByItsFirstRecord() = runBlocking {
        store.saveLocal(listOf(host, fern))
        val actions = listOf(PlantBatch.Note("Fresh leaves") to "timeline",
            PlantBatch.Care(PlantCareEntry(LocalDate(2026, 3, 4))) to "careLogs",
            PlantBatch.Checked to "pestTreatments")
        for ((index, pair) in actions.withIndex()) {
            val (action, kind) = pair
            val submitted = id(100 + index)
            val versions = pick(1, 3).first
            val receipt = RecordKey(space, kind, submitted)
            assertFalse(store.batchSaved(receipt))
            try {
                store.saveSelectedPlants({ ctx }, MainSpaces.person, CollectionRole.Editor, versions, action, false,
                    firstId = submitted, isCurrent = { true }, saved = { throw InterruptedException("Synthetic stop after commit") })
                fail("The interrupted caller must not receive the result")
            } catch (_: InterruptedException) {}
            assertTrue(store.batchSaved(receipt))
            assertNotNull(store.find(RecordKey(space, kind, submitted)))
            assertEquals(2, store.list(space, kind).size)
        }
    }

    @Test fun onlyTypedTagsSplitAtCommasAndNewlines() = runBlocking {
        store.saveLocal(listOf(host))
        val tags = batchTags(listOf("Red, white", "Kitchen"), " Kitchen, Mint\n Green ")
        assertEquals(listOf("Red, white", "Kitchen", "Mint", "Green"), tags)
        store.write(pick(1).first, PlantBatch.Tags(tags))
        assertEquals("""["Red, white","Kitchen","Mint","Green"]""", store.find(host.key)!!.data["tags"].toString())
    }

    @Test fun largeSelectionsRestoreTogetherOrAskForANewSelection() {
        val plants = (1..3000).associate { id(it) to "version" }
        val picks = PickSnapshot(plants, plants.mapValues { emptyMap() }, PlantSelection(plants), plants.keys.toList())
        val cache = PickCache()
        val key = cache.save(picks)
        assertTrue(key.length < 100)
        assertEquals(picks, cache.restore(key))
        assertEquals(PickSnapshot(lost = true), PickCache().restore(key))
        val cold = PickSnapshot(plants)
        assertEquals(PickSnapshot(lost = true), PickCache().restore(cache.save(cold)))
        val small = PickSnapshot(mapOf(id(1) to "version"))
        assertEquals(small, PickCache().restore(cache.save(small)))
    }

    @Test fun anEditedPotMateAsksAgainAndASeparatelyDeadPlantIsNotSold() = runBlocking {
        store.saveLocal(listOf(host, mate, fern))
        val (versions, companions) = pick(1, 3)
        val remote = plant(2, """"nickname":"Mint now","future":42,"pottedWithPlantId":"${id(1)}"""")
        store.saveLocal(listOf(remote))
        suspend fun conflict(versions: Map<String, String>, action: PlantBatch): SelectionChanged {
            try { store.write(versions, action) } catch (e: SelectionChanged) { return e }
            throw AssertionError("Expected the newer pot mate to require a decision")
        }
        val first = conflict(versions, PlantBatch.Status(PlantStatus.Sold, "None", companions))
        assertEquals(0, notifications)
        assertTrue(store.list(space, "timeline").isEmpty())
        val died = plant(2, """"nickname":"Mint now","future":42,"status":"Died","pottedWithPlantId":"${id(1)}"""")
        store.saveLocal(listOf(died))
        val second = conflict(first.current, first.action)
        assertEquals(0, notifications)
        val (_, result) = store.write(second.current, second.action)
        assertEquals(2, result.changed)
        assertEquals(1, notifications)
        assertEquals(died, store.find(died.key))
        assertEquals(host.data["future"], store.find(host.key)!!.data["future"])
    }

    @Test fun failureOfTheSingleStoreCommitDoesNotLeavePartialTagsOrHistory() = runBlocking {
        store.saveLocal(listOf(host, fern))
        val (versions, _) = pick(1, 3)
        val action = PlantBatch.Tags(listOf("Kitchen"))
        var attempts = 0
        val failing = object : RecordStore by store {
            override suspend fun saveLocal(records: List<RawRecord>) {
                attempts++
                assertEquals(setOf(host.key, fern.key), records.filter { it.key.kind == "plants" }.map { it.key }.toSet())
                throw IOException("Synthetic store failure")
            }
        }
        try { failing.write(versions, action); fail("The save should fail") } catch (_: IOException) {}
        assertEquals(1, attempts)
        assertEquals(0, notifications)
        assertEquals(listOf(host, fern), store.list(space, "plants"))
        assertTrue(store.list(space, "timeline").isEmpty())
        assertEquals(2, store.write(versions, action).second.changed)
        assertEquals(1, notifications)
        assertTrue(store.list(space, "plants").all { "Kitchen" in it.data["tags"].toString() })
    }

    @Test fun aCollectionSwitchBetweenPlanningAndTheCommitDoesNotSaveAnything() = runBlocking {
        store.saveLocal(listOf(host, fern))
        val (versions, _) = pick(1, 3)
        var checks = 0
        try {
            store.saveSelectedPlants({ ctx }, MainSpaces.person, CollectionRole.Editor, versions, PlantBatch.Note("Fresh leaves"),
                false, isCurrent = { ++checks == 1 }, saved = { notifications++ })
            fail("A write must not survive the change of collection")
        } catch (_: IllegalStateException) {}
        assertEquals(2, checks)
        assertEquals(0, notifications)
        assertTrue(store.list(space, "timeline").isEmpty())
    }

    @Test fun deletionOfOneSelectionNeverSavesTheNoteOnTheOtherPlantAlone() = runBlocking {
        store.saveLocal(listOf(host, fern))
        val (versions, _) = pick(1, 3)
        store.saveLocal(listOf(plant(3, """"deletedAt":"2026-03-04T12:30:00Z"""")))
        try { store.write(versions, PlantBatch.Note("Fresh leaves")); fail("Part of the selection disappeared") }
        catch (_: SelectionGone) {}
        assertEquals(0, notifications)
        assertTrue(store.list(space, "timeline").isEmpty())
    }
}
