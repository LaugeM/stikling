package app.stikling.plants

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.model.PlantStatus
import app.stikling.core.plantform.PlantAction
import app.stikling.core.plantform.PlantFlag
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.io.IOException
import kotlin.time.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** The actions from the menu against the in-memory store. What each one writes is tested in core. */
class PlantActionsSessionTest {
    private val store = MemoryRecordStore()
    private val clock = object : Clock { override fun now() = TodayRecords.now }
    private var made = 0
    private var told = 0
    private var current = true
    private val fern = """{"id":"${id(1)}","nickname":"Fern","future":{"kept":true}}"""

    private suspend fun page(over: RecordStore = store, active: ActiveRecords = ActiveRecords(), plant: Int = 1) = PlantPageSession(
        over, clock, TimeZone.UTC, "en", id(plant), active, isCurrent = { current }, saved = { told++ }, newId = { id(9000 + ++made) },
    ).also { it.load() }

    private suspend fun rows(kind: String, space: RecordSpace = MainSpaces.collection) = store.list(space, kind).map { it.data }
    private suspend fun plant(n: Int) = rows("plants").first { it.text("id") == id(n) }
    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

    @Test
    fun deletingAPlantThatSharesAPotBothTakesItOutAndDeletesIt() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","pottedWithPlantId":"${id(2)}","pottedWithSince":"${day(-9)}","innerPotId":"${id(40)}","future":1}""",
            """{"id":"${id(2)}","nickname":"Ivy","count":3,"future":2}""")
        val page = page()

        assertTrue(page.act(PlantAction.Delete))

        val gone = plant(1)
        assertNotNull(gone.text("deletedAt"))
        // Taken out first, or it would still point at the pot when it is put back
        assertNull(gone.text("pottedWithPlantId"))
        assertNull(gone.text("pottedWithSince"))
        assertNull(gone.text("innerPotId"))
        val left = plant(2)
        assertEquals("2", left.text("count"))
        assertNull(left.text("deletedAt"))
        assertEquals("2", left.text("future"))
        assertEquals(setOf(id(1), id(2)), rows("timeline").map { it.text("subjectId") }.toSet())
        assertEquals(PlantPagePhase.Gone, page.state.phase)
        assertEquals(JustSaved.Action(PlantAction.Delete), page.state.saved)
    }

    @Test
    fun deletingThePlantTheOthersArePottedInWithLetsEachOfThemOut() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","count":3}""", """{"id":"${id(2)}","nickname":"Ivy","pottedWithPlantId":"${id(1)}"}""",
            """{"id":"${id(3)}","nickname":"Moss","pottedWithPlantId":"${id(1)}"}""")
        val page = page()
        assertEquals(listOf("Ivy", "Moss"), page.state.standing!!.pottedHere.map { it.nickname })

        assertTrue(page.act(PlantAction.Delete))

        assertNotNull(plant(1).text("deletedAt"))
        // Each of the three writes to the pot's plant counts
        assertNull(plant(1).text("count"))
        for (n in listOf(2, 3)) {
            assertNull(plant(n).text("pottedWithPlantId"))
            assertNull(plant(n).text("deletedAt"))
        }
    }

    @Test
    fun pottingTogetherChangesBothPlantsOrNone() = runBlocking {
        store.put("plants", fern, """{"id":"${id(2)}","nickname":"Ivy"}""")
        var fail = true
        val failing = object : RecordStore by store {
            override suspend fun saveLocal(records: List<RawRecord>) {
                if (fail) throw IOException("The disk is full.")
                store.saveLocal(records)
            }
        }
        val page = page(failing)
        val before = rows("plants")

        assertFalse(page.act(PlantAction.PotTogether(id(2), day(0))))
        assertEquals(SaveProblem.Failed, page.state.problem)
        assertEquals(before, rows("plants"))
        assertTrue(rows("timeline").isEmpty())
        assertEquals(0, told)

        fail = false
        assertTrue(page.act(PlantAction.PotTogether(id(2), day(0))))
        assertEquals(id(2), plant(1).text("pottedWithPlantId"))
        assertEquals("2", plant(2).text("count"))
        assertEquals("true", plant(1)["future"]!!.jsonObject.text("kept"))
        assertEquals(id(2), page.state.standing!!.pottedWith)
        assertEquals(1, told)
        // Both are queued for the next sync, with what went in the history
        assertEquals(setOf("plants", "timeline"), store.pending(MainSpaces.collection, setOf("plants", "timeline"), 100, null)
            .mapNotNull { it.record?.key?.kind }.toSet())
    }

    @Test
    fun splittingOffUsesTheLatestPlantAndSavesOneBatch() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","count":4,"placeId":"${id(20)}","light":"Low","tags":["Old"],"notes":"Old note","future":{"kept":true}}""")
        store.put("places", """{"id":"${id(20)}","name":"Old"}""", """{"id":"${id(21)}","name":"New"}""")
        val batches = mutableListOf<List<RawRecord>>()
        val capturing = object : RecordStore by store {
            override suspend fun saveLocal(records: List<RawRecord>) {
                batches += records.toList()
                store.saveLocal(records)
            }
        }
        val page = page(capturing)
        assertEquals(4, page.state.standing!!.count)
        // The page was read at four, but the action plans from the five now stored under the pull lock.
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","count":5,"placeId":"${id(21)}","light":"DirectSun","likesWater":"EvenlyMoist","tags":["New"],"notes":"New note","future":{"kept":true},"another":7}""")
        assertFalse(page.act(PlantAction.SplitOff(2, 4, " Pup ", day(0))))
        assertTrue(batches.isEmpty())
        assertEquals(0, told)
        val action = PlantAction.SplitOff(2, 5, " Pup ", day(0))

        assertTrue(page.act(action))

        assertEquals(1, batches.size)
        val batch = batches.single()
        assertEquals(6, batch.size)
        val plants = batch.filter { it.key.kind == "plants" }.map { it.data }
        assertEquals(3, plants.size)
        val source = plants.single { it.text("id") == id(1) }
        val children = plants.filter { it.text("id") != id(1) }
        assertEquals("3", source.text("count"))
        assertEquals("New note", source.text("notes"))
        assertEquals("true", source["future"]!!.jsonObject.text("kept"))
        assertEquals("7", source.text("another"))
        assertEquals(listOf("Pup 1", "Pup 2"), children.mapNotNull { it.text("nickname") }.sorted())
        for (child in children) {
            assertEquals(id(21), child.text("placeId"))
            assertEquals("DirectSun", child.text("light"))
            assertEquals("EvenlyMoist", child.text("likesWater"))
            assertEquals(listOf("New"), child["tags"]!!.jsonArray.map { it.jsonPrimitive.content })
            assertEquals(JsonNull, child["notes"])
            assertNull(child["future"])
            assertNull(child["another"])
        }
        assertEquals(3, batch.count { it.key.kind == "timeline" })
        assertEquals(1, told)
        assertEquals(JustSaved.Action(action), page.state.saved)
    }

    @Test
    fun aSecondTapWhileTheFirstIsSavedDoesNothing() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","count":5}""")
        val gate = CompletableDeferred<Unit>()
        val slow = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T {
                gate.await()
                return store.withPullLock(block)
            }
        }
        val page = page(slow)

        val first = async { page.act(PlantAction.SomeDied(1, 5, day(0))) }
        while (!page.state.busy) yield()
        assertFalse(page.act(PlantAction.SomeDied(1, 5, day(0))))
        gate.complete(Unit)
        assertTrue(first.await())

        assertEquals("4", plant(1).text("count"))
        assertEquals(1, rows("timeline").size)
    }

    @Test
    fun anActionStartedBeforeTheCollectionChangedIsNotSaved() = runBlocking {
        store.put("plants", fern)
        val page = page()
        current = false

        assertFalse(page.act(PlantAction.Rest(day(0))))

        assertEquals(SaveProblem.Failed, page.state.problem)
        assertNull(plant(1).text("dormantSince"))
        assertEquals(0, told)
    }

    @Test
    fun aHelperAndAViewerAreRefused() = runBlocking {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val active = ActiveRecords(Login(null), id(98), id(99), role)
            store.saveLocal(listOf(TodayRecords.record("plants", fern, active.space)))
            val page = page(active = active)
            assertFalse(page.act(PlantAction.Favourite(true)))
            assertNotNull(page.state.problem)
            assertNull(rows("plants", active.space).single().text("favourite"))
        }
    }

    @Test
    fun aChangeThatCameInTheMeantimeIsSaidAndNotWrittenOver() = runBlocking {
        store.put("plants", fern)
        val page = page()
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","dormantSince":"${day(-4)}"}""")

        assertFalse(page.act(PlantAction.Rest(day(0))))
        assertEquals(SaveProblem.Changed, page.state.problem)
        assertEquals("${day(-4)}", plant(1).text("dormantSince"))
        // The page shows it as it is now
        assertEquals(day(-4), page.state.standing!!.dormantSince)
    }

    @Test
    fun aPlantThatWasPottedWithAnotherInTheMeantimeIsNotMarkedAsGone() = runBlocking {
        store.put("plants", fern, """{"id":"${id(2)}","nickname":"Ivy"}""")
        val page = page()
        val changes = page.state.departure!!.to(PlantStatus.Died).changes
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","pottedWithPlantId":"${id(2)}"}""")

        assertFalse(page.setStatus(changes))

        assertEquals(SaveProblem.Changed, page.state.problem)
        assertNotEquals("Died", plant(1).text("status"))
    }

    @Test
    fun aDeletedPlantThatComesBackCanBeOpenedAgain() = runBlocking {
        store.put("plants", fern)
        val page = page()
        assertTrue(page.act(PlantAction.Delete))

        page.left()
        assertNull(page.state.saved)
        // Not Gone, which would say that it is missing until it is read again
        assertEquals(PlantPagePhase.Loading, page.state.phase)

        store.put("plants", fern)
        page.load()
        assertEquals(PlantPagePhase.Ready, page.state.phase)
        assertNotNull(page.state.page)
    }

    @Test
    fun leavingThePageKeepsWhatElseItSays() = runBlocking {
        store.put("plants", fern)
        val page = page()
        assertTrue(page.act(PlantAction.Favourite(true)))
        page.left()
        assertEquals(JustSaved.Action(PlantAction.Favourite(true)), page.state.saved)
        assertEquals(PlantPagePhase.Ready, page.state.phase)
    }

    @Test
    fun whatTheSheetsOfferFollowsASyncAndAnErrorIsSaid() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","parentPlantId":"${id(2)}"}""", """{"id":"${id(2)}","nickname":"Mother","nameNote":"AB 100"}""")
        var broken = true
        val shaky = object : RecordStore by store {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
                if (broken && kind == "sellers") throw IOException("It can't be read.") else store.list(space, kind)
        }
        val page = page(shaky)
        assertEquals(OffersState.None, page.state.offers)
        page.readOffers()
        assertEquals(OffersState.Failed, page.state.offers)
        assertEquals(PlantPagePhase.Ready, page.state.phase)

        broken = false
        page.readOffers()
        assertEquals("AB 100", (page.state.offers as OffersState.Ready).offers.carriedNote)
        store.put("places", """{"id":"${id(20)}","name":"Kitchen"}""")
        page.load()
        assertEquals(listOf("Kitchen"), (page.state.offers as OffersState.Ready).offers.choices.rooms.map { it.name })
        // One that can't be read again leaves what is there
        broken = true
        page.load()
        assertTrue(page.state.offers is OffersState.Ready)
    }

    @Test
    fun aPlantThisVersionCannotReadHasNoActions() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","medium":"FromTheFuture"}""")
        val page = page()
        assertNull(page.state.standing)
        assertFalse(page.act(PlantAction.Flag(null, PlantFlag("Look closer"))))
        assertEquals(SaveProblem.Failed, page.state.problem)
        page.readOffers()
        assertEquals(OffersState.Failed, page.state.offers)
    }
}
