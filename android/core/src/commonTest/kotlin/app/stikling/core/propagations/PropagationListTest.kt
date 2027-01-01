package app.stikling.core.propagations

import app.stikling.core.respelledRows
import app.stikling.core.goldenVectors
import app.stikling.core.care.TimelineKind
import app.stikling.core.model.*
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.names.EverydayNames
import app.stikling.core.stats.YearCardFormat
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.TodayStore
import kotlin.test.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

open class PropagationListTest {
    protected open fun spell(rows: JsonObject) = rows

    /** A store that also answers findMany, and records the kinds it was asked for, each only once. */
    private fun listStore(rows: JsonObject, asked: MutableSet<String> = mutableSetOf()): Pair<RecordStore, RecordSpace> {
        val spelled = spell(rows)
        val base = TodayStore(spelled)
        val store = object : RecordStore by base {
            override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>): List<RawRecord> {
                assertTrue(asked.add(kind), "Read $kind twice")
                assertEquals(base.space, space)
                return (spelled[kind] as? JsonArray).orEmpty()
                    .map { RawRecord.read(space, kind, it.toString()) }
                    .filter { it.key.id in ids }
            }
        }
        return store to base.space
    }

    @Test
    fun aSharedResultIncludesFilteredOutBatchesAndOnlyChosenOwnPhotos() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        val (store, space) = listStore(Json.parseToJsonElement("""{
            "propagations":[
                {"id":"${id(1)}","experiment":"Tray","medium":"Water","initialCount":5,"splitOffCount":1,"failedCount":1,
                 "startedOn":"2026-03-01","rootedOn":"2026-03-05","coverPhotoId":"${id(4)}"},
                {"id":"${id(2)}","experiment":"tray","medium":"Water","stage":"Done","initialCount":2,
                 "startedOn":"2026-03-01","rootedOn":"2026-03-06","coverPhotoId":"${id(5)}"},
                {"id":"${id(3)}","experiment":"TRAY","medium":"Soil","initialCount":3,"startedOn":"2026-03-01"}],
            "photos":[
                {"id":"${id(4)}","subjectType":"Propagation","subjectId":"${id(1)}","isReference":true},
                {"id":"${id(5)}","subjectType":"Propagation","subjectId":"${id(2)}","frame":{"x":0.2}}]
        }""").jsonObject)
        val list = PropagationLoader(store, space, TimeZone.UTC).load(LocalDate(2026, 4, 6), "en")
        val result = assertNotNull(list.experimentResult("tray", "en"))
        assertTrue(result.running)
        assertFalse(result.seeds)
        val water = result.rows.first()
        assertEquals(GrowingMedium.Water, water.medium)
        assertEquals(5, water.rooted)
        assertEquals(6, water.total)
        assertEquals(5, water.averageDays)
        assertEquals(id(5), water.photo?.id)
        assertEquals(0.2, water.photo?.frame?.x)
        assertEquals(MediumResult(GrowingMedium.Soil, 0, 3, null, null), result.rows.last())
        assertNull(list.experimentResult("gone", "en"))
    }

    @Test
    fun supersededPreparationCannotPublishItsLateDataOrItsError() = runTest {
        for (fail in listOf(false, true)) {
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val published = mutableListOf<String?>()
            val old = launch {
                published += preparePropagationView {
                    started.complete(Unit)
                    // Like a local reader that has already started and cannot be interrupted immediately.
                    withContext(NonCancellable) { finish.await() }
                    if (fail) error("Older read failed")
                    "Mint"
                }.getOrNull()
            }
            started.await()
            old.cancel()
            try {
                published += preparePropagationView { "Fern" }.getOrThrow()
            } finally { finish.complete(Unit) }
            old.join()
            assertEquals(listOf<String?>("Fern"), published.toList())
        }
        // A genuine failure of the current read still reaches the page's retry state.
        assertTrue(preparePropagationView<String> { error("Current read failed") }.isFailure)
    }

    @Test
    fun aNewPictureDoesNotKeepTheFailedSizeOrAcceptItsDelayedError() = runTest {
        val states = mutableListOf<String>()
        suspend fun draw(block: suspend () -> String) = drawPicturePreview(Dispatchers.Default,
            { result: Result<String>? -> states += result?.fold({ it }, { "Failed" }) ?: "Loading" }, block)

        draw { error("No square picture") }
        draw { "Portrait" }
        assertEquals(listOf("Loading", "Failed", "Loading", "Portrait"), states)

        states.clear()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val old = launch {
            draw {
                started.complete(Unit)
                withContext(NonCancellable) {
                    finish.await()
                    error("Late exception reading the square picture")
                }
            }
        }
        started.await()
        old.cancel()
        try {
            draw { "Story" }
        } finally { finish.complete(Unit) }
        old.join()
        assertEquals(listOf("Loading", "Loading", "Story"), states)
    }

    @Test
    fun resultPictureSizesAndFilenamesMatchTheWeb() {
        assertEquals("stikling-forsøg-med-æble-1-result.jpg", experimentPictureFileName("  Forsøg / med Æble #1!  "))
        assertEquals("stikling-experiment-result.jpg", experimentPictureFileName(" ../🙂/! "))
        assertEquals("stikling-İstanbul-σοσ-result.jpg", experimentPictureFileName("İstanbul ΣΟΣ"))
        assertEquals("stikling-" + "a".repeat(39) + "-result.jpg", experimentPictureFileName("a".repeat(39) + " soil"))
        assertEquals(listOf(5, 7, 8), YearCardFormat.entries.map { it.experimentStyle.maxRows })
        assertEquals(listOf(1080, 1350, 1536), YearCardFormat.entries.map { it.experimentStyle.safeBottom })
    }

    @Test
    fun preparedListHasIndexedHeadingsAndBatchesWithoutRereadingGroupsOnTheUi() = runTest {
        fun id(n: Int) = "fe100000-0000-4000-8000-" + n.toString().padStart(12, '0')
        // One short group per batch used to register two LazyColumn intervals each, for every search.
        val entries = (1..400).map { n ->
            """{"id":"${id(n)}","experiment":"Tray $n","nickname":"Fern $n","startedOn":"2026-03-01"}"""
        } + """{"id":"${id(401)}","nickname":"Mint","startedOn":"2026-03-02"}"""
        val (store, space) = listStore(Json.parseToJsonElement("""{"propagations":[${entries.joinToString()}]}""").jsonObject)
        val list = PropagationLoader(store, space, TimeZone.UTC).load(LocalDate(2026, 4, 6), "da")
        val batches = list.filter(Progress.Active)
        var reads = 0
        val counted = object : AbstractList<Batch>() {
            override val size get() = batches.size
            override fun get(index: Int): Batch { reads++; return batches[index] }
        }
        val screen = BatchRows(counted, Progress.Active, "da")
        assertEquals(802, screen.items.size)
        val beforeDisplay = reads
        val third = assertIs<BatchListItem.Entry>(screen.items[3])
        assertSame(list.batch(third.key), third.batch)
        assertSame(third.experiment, assertIs<BatchListItem.Heading>(screen.items[2]).experiment)
        assertEquals(id(401), screen.items.last().key)
        assertEquals(beforeDisplay, reads, "Reading ready-to-display items must not walk the full list")
        assertEquals(listOf("stage:Started", id(401)),
            BatchRows(list.filter(Progress.Active, "Mint"), Progress.Active, "da").items.map { it.key })
        assertNull(list.batch(null))
    }

    @Test
    fun manyCrossesReadTheParentListOnlyALinearNumberOfTimes() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        val size = 40
        val rows = (1..size)
        val props = rows.joinToString { """{"id":"${id(it)}","seedLotId":"${id(100 + it)}","type":"Seed"}""" }
        val lots = rows.joinToString { """{"id":"${id(100 + it)}","crossId":"${id(200 + it)}"}""" }
        val crosses = rows.joinToString {
            """{"id":"${id(200 + it)}","podParentPlantId":"${id(300 + it)}","pollenParentName":"Beta","pollinatedOn":"2026-01-03"}"""
        }
        val plants = rows.joinToString { """{"id":"${id(300 + it)}","nickname":"Plant $it"}""" }
        val (base, space) = listStore(Json.parseToJsonElement("""{
            "propagations":[$props],"seedLots":[$lots],"crosses":[$crosses],"plants":[$plants]
        }""").jsonObject)
        var reads = 0
        val store = object : RecordStore by base {
            override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>): List<RawRecord> {
                val found = base.findMany(space, kind, ids)
                if (kind != "plants") return found
                return object : AbstractList<RawRecord>() {
                    override val size get() = found.size
                    override fun get(index: Int): RawRecord {
                        reads++
                        return found[index]
                    }
                }
            }
        }
        val batches = PropagationLoader(store, space, TimeZone.UTC).load(LocalDate(2026, 4, 6), "en").filter(Progress.All)
        assertEquals(size, batches.count { it.parentIsCross })
        assertTrue(reads <= size * 3, "Read $reads parent rows for $size crosses")
    }

    @Test
    fun namedExperimentsOrderAndCompareTheVisibleBatchesLikeTheWeb() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        fun row(n: Int, x: String) = """{"id":"${id(n)}",$x}"""
        val entries = listOf(
            row(1, """"experiment":" Bench ","nickname":"A","startedOn":"2026-03-01","type":"Cutting","medium":"Water","rootedOn":"2026-03-09","rootingAids":["Cinnamon"]"""),
            row(2, """"experiment":"bench","nickname":"B","startedOn":"2026-03-02","type":"Division","medium":"Water","rootedOn":"2026-03-07","rootingAids":[2]"""),
            row(3, """"experiment":"BENCH","nickname":"C","startedOn":"2026-04-04","type":"Leaf","medium":"Soil""""),
            row(4, """"experiment":"Later","startedOn":"2026-04-15""""),
            row(5, """"experiment":"bench","startedOn":"2026-03-01","stage":"Done""""),
            row(6, """"experiment":"bench","startedOn":"2026-03-01","deletedAt":"2026-04-01T00:00:00Z""""),
            row(7, """"nickname":"Ordinary""""))
        val store = TodayStore(spell(Json.parseToJsonElement("""{"propagations":[${entries.joinToString(",")}]}""").jsonObject))
        val list = PropagationLoader(store, store.space, TimeZone.UTC).load(LocalDate(2026, 4, 25), "en")
        val groups = list.filter(Progress.Active).experiments("en")
        assertEquals(listOf("Later","Bench"), groups.map { it.name })
        val bench = groups.last()
        assertEquals(listOf(id(2), id(1), id(3)), bench.batches.map { it.id })
        assertEquals(listOf(ExperimentFactor.Medium, ExperimentFactor.Type, ExperimentFactor.StartMonth, ExperimentFactor.RootingAids), bench.differences)
        assertEquals(ExperimentFactor.Type, bench.distinguishingFactor(bench.batches.first()))
        assertEquals(listOf(id(5)), list.filter(Progress.Finished).experiments("en").single().batches.map { it.id })
        assertTrue(list.filter(Progress.Active, "Ordinary").experiments("en").isEmpty())
    }

    @Test
    fun comparisonUsesTheWholeCollectionAndNoBarForAnUnrootedFinishedBatch() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        val rows = listOf(
            """"experiment":"Tray","nickname":"pending","firstRootOn":"2026-03-08","firstLeafOn":"2026-03-12","cormSizeMm":"5.5"""",
            """"experiment":"tray","nickname":"finished","stage":"Failed","cormSizeMm":{"old":5}""",
            """"experiment":"Tray","nickname":"rooted","stage":"Rooted","rootedOn":"2026-03-06"""",
            """"nickname":"outside","rootedOn":"2026-03-05"""",
            """"nickname":"outside2","rootedOn":"2026-03-06"""",
            """"nickname":"sleeping","dormantSince":"2026-03-01"""",
            """"nickname":"elsewhere","medium":"OrchidBark"""")
        val json = rows.mapIndexed { i, fields ->
            """{"id":"${id(i)}","type":"Corm","startedOn":"2026-03-01",$fields}"""
        }.joinToString(",")
        val store = TodayStore(spell(Json.parseToJsonElement("""{"propagations":[$json]}""").jsonObject))
        val list = PropagationLoader(store, store.space, TimeZone.UTC).load(LocalDate(2026, 3, 21), "en")
        val all = list.filter(Progress.All)
        val group = all.experiments("en").single()
        val pending = group.batches.single { it.displayName == "pending" }
        val finished = group.batches.single { it.displayName == "finished" }
        assertEquals(7, pending.firstRootDay)
        assertEquals(11, pending.firstLeafDay)
        assertEquals("5.5", pending.cormSizeMm)
        assertNull(finished.cormSizeMm)
        assertEquals(1f, group.barShare(pending))
        assertEquals(0.25f, group.barShare(group.batches.single { it.displayName == "rooted" }))
        assertNull(group.barShare(finished))
        assertEquals(7, all.size)
        assertEquals(listOf("pending"), all.filter(list::slowerThanUsual).map { it.displayName })
    }

    @Test
    fun aMonthBoundaryDoesNotClaimDifferentConditionsForBatchesStartedADayApart() = runTest {
        val store = TodayStore(spell(Json.parseToJsonElement("""{"propagations":[
            {"id":"abcdef00-1234-4567-89ab-000000000001","experiment":"Drops","startedOn":"2026-05-01","genus":"Testia","species":"alba","medium":"Water"},
            {"id":"abcdef00-1234-4567-89ab-000000000002","experiment":"drops","startedOn":"2026-04-30","genus":"Testia","medium":"Perlite"}]}""").jsonObject))
        val group = PropagationLoader(store, store.space, TimeZone.UTC).load(LocalDate(2026, 5, 2), "en")
            .filter(Progress.All).experiments("en").single()
        assertEquals("drops", group.name)
        assertEquals(listOf(ExperimentFactor.Medium), group.differences)
        assertTrue(group.eachHasOwnMedium)
        assertNull(group.distinguishingFactor(group.batches.first()))
    }

    @Test
    fun aCuttingCanBeFoundByItsLocalEverydayNameButNeverByAnUncertainSpecies() = runTest {
        val known = "abcdef00-1234-4567-89ab-000000000001"
        val unknown = "abcdef00-1234-4567-89ab-000000000002"
        val store = TodayStore(spell(Json.parseToJsonElement("""{"propagations":[
            {"id":"$known","genus":"Testia","species":"alba","collectionNumber":"P-29"},
            {"id":"$unknown","genus":"Testia","species":"alba","nameQualifier":"Sp"}]}""").jsonObject))
        val book = EverydayNameBook(listOf(EverydayNames.read("""{"language":"da","plants":[
            {"genus":"Testia","species":"alba","names":["Vinduesurt"]}]}""")), "da")
        val list = PropagationLoader(store, store.space, TimeZone.UTC).load(LocalDate(2026, 12, 30), "da", book)
        assertEquals(listOf(known), list.filter(Progress.Active, "Vinduesurt").map { it.id })
        assertEquals(known, list.filter(Progress.All, "vindues P-29").single().id)
        assertEquals("Vinduesurt", list.filter(Progress.All).first { it.id == known }.everyday)
        assertNull(list.filter(Progress.All).first { it.id == unknown }.everyday)
    }

    @Test
    fun aSowingFromALivingCrossShowsTheCrossAsItsParent() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        val asked = mutableSetOf<String>()
        val (store, space) = listStore(Json.parseToJsonElement("""{
            "propagations":[{"id":"${id(1)}","type":"Seed","seedLotId":"${id(2)}","startedOn":"2026-03-01"}],
            "seedLots":[{"id":"${id(2)}","crossId":"${id(3)}"}],
            "crosses":[{"id":"${id(3)}","name":"Dark Star","podParentName":"Alfa","pollenParentName":"Beta","pollinatedOn":"2026-01-03"}]
        }""").jsonObject, asked)
        val batch = PropagationLoader(store, space, TimeZone.UTC).load(LocalDate(2026, 4, 6), "en").filter(Progress.All).single()
        assertEquals("Dark Star (Alfa × Beta)", batch.parent)
        assertNull(batch.parentPlant)
        assertTrue(batch.parentIsCross)
        assertEquals(setOf("seedLots", "crosses"), asked)
    }

    @Test
    fun theCrossWinsOverTheParentPlantButThePlantIsNotLost() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        val asked = mutableSetOf<String>()
        val (store, space) = listStore(Json.parseToJsonElement("""{
            "propagations":[{"id":"${id(1)}","type":"Seed","seedLotId":"${id(2)}","parentPlantId":"${id(4)}","startedOn":"2026-03-01"}],
            "seedLots":[{"id":"${id(2)}","crossId":"${id(3)}"}],
            "crosses":[{"id":"${id(3)}","name":"Dark Star","podParentName":"Alfa","pollenParentName":"Beta","pollinatedOn":"2026-01-03"}],
            "plants":[{"id":"${id(4)}","nickname":"Mother"}]
        }""").jsonObject, asked)
        val batch = PropagationLoader(store, space, TimeZone.UTC).load(LocalDate(2026, 4, 6), "en").filter(Progress.All).single()
        assertEquals("Dark Star (Alfa × Beta)", batch.parent)
        assertEquals("Mother", batch.parentPlant)
        assertTrue(batch.parentIsCross)
        assertEquals(setOf("seedLots", "crosses", "plants"), asked)
    }

    @Test
    fun aRemovedCrossOrLotFallsBackToTheParentPlantAndThenToTheEverydayName() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        val gone = ""","deletedAt":"2026-02-01T00:00:00Z""""
        suspend fun load(lot: String, cross: String, plant: Boolean, everyday: EverydayNameBook? = null): Batch {
            val parentField = if (plant) ""","parentPlantId":"${id(4)}"""" else ""
            val (store, space) = listStore(Json.parseToJsonElement("""{
                "propagations":[{"id":"${id(1)}","type":"Seed","seedLotId":"${id(2)}","genus":"Testia","species":"alba"$parentField,"startedOn":"2026-03-01"}],
                "seedLots":[{"id":"${id(2)}","crossId":"${id(3)}"$lot}],
                "crosses":[{"id":"${id(3)}","name":"Dark Star","podParentName":"Alfa","pollenParentName":"Beta"$cross}],
                "plants":[{"id":"${id(4)}","nickname":"Mother"}]
            }""").jsonObject)
            return PropagationLoader(store, space, TimeZone.UTC).load(LocalDate(2026, 4, 6), "da", everyday).filter(Progress.All).single()
        }
        val book = EverydayNameBook(listOf(EverydayNames.read("""{"language":"da","plants":[
            {"genus":"Testia","species":"alba","names":["Vinduesurt"]}]}""")), "da")
        // A removed cross falls back to the parent plant
        val removedCross = load("", gone, plant = true)
        assertEquals("Mother", removedCross.parent)
        assertEquals("Mother", removedCross.parentPlant)
        assertFalse(removedCross.parentIsCross)
        // A removed lot falls back the same way, whatever its cross says
        val removedLot = load(gone, "", plant = true)
        assertEquals("Mother", removedLot.parent)
        assertFalse(removedLot.parentIsCross)
        // With no parent plant either, the everyday name is what the list shows
        val orphan = load("", gone, plant = false, book)
        assertNull(orphan.parent)
        assertNull(orphan.parentPlant)
        assertEquals("Vinduesurt", orphan.everyday)
    }

    @Test
    fun noSeedLotMeansNoReadsForLotsOrCrosses() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        val asked = mutableSetOf<String>()
        val (store, space) = listStore(Json.parseToJsonElement("""{
            "propagations":[
                {"id":"${id(1)}","nickname":"Basil","parentPlantId":"${id(3)}","startedOn":"2026-03-01"},
                {"id":"${id(2)}","nickname":"Mint","parentPlantId":"${id(3)}","startedOn":"2026-03-02"}],
            "plants":[{"id":"${id(3)}","nickname":"Mother"}]
        }""").jsonObject, asked)
        val list = PropagationLoader(store, space, TimeZone.UTC).load(LocalDate(2026, 4, 6), "en").filter(Progress.All)
        assertEquals(listOf("Mother", "Mother"), list.map { it.parent })
        assertEquals(setOf("plants"), asked)
    }

    @Test
    fun aFinishedBatchHasTheSameStageInTheListAndOnItsPage() = runTest {
        val id = "abcdef00-1234-4567-89ab-000000000001"
        for (fields in listOf(""""Stage":"Done"""", """"stage":"Started","Stage":"Done"""", """"Stage":3""")) {
            val input = """{"propagations":[{"id":"$id","startedOn":"2026-04-01",$fields}]}"""
            val store = TodayStore(Json.parseToJsonElement(input).jsonObject)
            val list = PropagationLoader(store, store.space, TimeZone.UTC).load(LocalDate(2026, 4, 6), "en")
            val batch = list.filter(Progress.Finished).single()
            assertEquals(PropagationStage.Done, batch.stage)
            assertEquals(batch.stage, batch.propagation.stage)
        }
    }

    @Test
    fun webListAndProfile() = runTest {
        val cases = Json.parseToJsonElement(goldenVectors("propagation-list")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val input = case.jsonObject.getValue("input").jsonObject
            val store = TodayStore(spell(JsonObject(input - "batches" - "today" - "search" + ("propagations" to input.getValue("batches")))))
            val loader = PropagationLoader(store, store.space, TimeZone.UTC)
            val list = loader.load(LocalDate.parse(input.getValue("today").jsonPrimitive.content), "en")
            assertFalse("timeline" in store.reads)
            val all = list.filter(Progress.All)
            val first = all.first()
            val history = loader.history(first)
            fun ids(values: List<String>) = JsonArray(values.map(::JsonPrimitive))
            val actual = buildJsonObject {
                put("active", ids(list.filter(Progress.Active).map { it.id }))
                put("finished", ids(list.filter(Progress.Finished).map { it.id }))
                put("found", ids(list.filter(Progress.Active, input.getValue("search").jsonPrimitive.content).map { it.id }))
                putJsonArray("all") {
                    for (batch in all) addJsonObject {
                        put("id", batch.id)
                        put("displayName", batch.displayName)
                        put("startedCount", batch.propagation.startedCount)
                        put("remainingCount", batch.propagation.remainingCount)
                        put("spareAvailable", batch.spareAvailable)
                        put("days", batch.days)
                        put("daysToRoot", batch.daysToRoot)
                    }
                }
                put("photos", ids(first.photos.map { it.id }))
                put("cover", first.cover?.id)
                put("timeline", ids(history.entries.map { it.id }))
            }
            assertEquals(case.jsonObject["expected"], actual)
        }
    }

    @Test
    fun aNewerStageUnderAnotherSpellingKeepsTheBatchInTheList() = runTest {
        val id = "abcdef00-1234-4567-89ab-000000000001"
        val input = """{"propagations":[{"id":"$id","nickname":"Paper cutting","stage":"Started","Stage":"Budding",
            "startedOn":"2026-04-01","createdAt":"2026-04-01T09:00:00Z","updatedAt":"2026-04-01T09:00:00Z"}]}"""
        val store = TodayStore(Json.parseToJsonElement(input).jsonObject)

        val list = PropagationLoader(store, store.space, TimeZone.UTC).load(LocalDate(2026, 4, 6), "en")

        assertEquals(listOf(id), list.filter(Progress.All).map { it.id })
    }

    @Test
    fun anExplicitNullEnumFieldReadsAsTheDefault() = runTest {
        val id = "abcdef00-1234-4567-89ab-000000000001"
        val input = """
            {
              "propagations":[{"id":"$id","nickname":"Paper cutting","stage":null,"type":null,"medium":null,
                "startedOn":"2026-04-01","createdAt":"2026-04-01T09:00:00Z","updatedAt":"2026-04-01T09:00:00Z","deletedAt":null}],
              "timeline":[{"id":"abcdef00-1234-4567-89ab-000000000202","subjectId":"$id","subjectType":"Propagation",
                "kind":null,"text":"First green","occurredAt":"2026-04-04T09:00:00Z","createdAt":"2026-04-04T09:00:00Z","deletedAt":null}],
              "propagationCareLogs":[{"id":"abcdef00-1234-4567-89ab-000000000203","propagationId":"$id",
                "occurredOn":"2026-04-06","kind":null,"createdAt":"2026-04-06T09:00:00Z","updatedAt":"2026-04-06T09:00:00Z","deletedAt":null}]
            }
        """
        val store = TodayStore(Json.parseToJsonElement(input).jsonObject)
        val loader = PropagationLoader(store, store.space, TimeZone.UTC)
        val list = loader.load(LocalDate(2026, 4, 6), "en")
        val row = list.filter(Progress.All).single()
        assertEquals(PropagationStage.Started, row.stage)
        assertEquals(PropagationStage.Started, row.propagation.stage)
        assertEquals(PropagationType.Cutting, row.propagation.type)
        assertEquals(GrowingMedium.Water, row.propagation.medium)
        val history = loader.history(row)
        assertEquals(TimelineKind.Created, history.entries.single().kind)
        assertEquals(PropagationCareKind.Watered, history.care.single().kind)
    }

    @Test
    fun futureValuesDoNotLoseNotesOrBorrowAnotherSubjectsPhoto() = runTest {
        val id = "abcdef00-1234-4567-89ab-000000000001"
        val other = "abcdef00-1234-4567-89ab-000000000002"
        val input = """
            {
              "propagations":[{"id":"$id","stage":"Future","type":"Bud","medium":"Mix","coverPhotoId":"$other",
                "notes":"Keep me","unknown":{"n":2}},{"id":"$other","deletedAt":"2026-01-03T00:00:00Z"}],
              "photos":[{"id":"$other","subjectId":"$id","subjectType":"Plant"}],
              "timeline":[{"id":"$id","subjectId":"$id","subjectType":"Propagation","kind":"Future",
                  "text":"First green","occurredAt":"2026-04-04T23:30:00Z"},
                {"id":"$other","subjectId":"$other","subjectType":"Propagation","kind":"Note"}],
              "propagationCareLogs":[{"id":"$id","propagationId":"$id","occurredOn":"2026-04-06","kind":"Mist"},
                {"id":"$other","propagationId":"$id","occurredOn":"2026-04-07","deletedAt":"2026-04-08T00:00:00Z"}]
            }
        """
        val store = TodayStore(Json.parseToJsonElement(input).jsonObject)
        val loader = PropagationLoader(store, store.space, TimeZone.of("+02:00"))
        val list = loader.load(LocalDate(2026, 4, 6), "da")
        val row = list.filter(Progress.All).single()
        assertNull(row.cover)
        assertNull(row.stage)
        assertNull(row.days)
        assertEquals(PropagationType.Other, row.propagation.type)
        assertEquals(GrowingMedium.Other, row.propagation.medium)
        assertEquals("Keep me", row.notes)
        assertTrue(list.filter(Progress.Active, "unrelated").isEmpty())
        val history = loader.history(row)
        assertEquals("First green", history.entries.single().text)
        assertEquals(LocalDate(2026, 4, 5), history.entries.single().day)
        assertNull(history.care.single().kind)
    }

    @Test
    fun referencePhotosAreKeptApartFromItsOwn() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-00000000000$n"
        fun photo(n: Int, day: Int, more: String) =
            """{"id":"${id(n)}","subjectId":"${id(1)}","subjectType":"Propagation","takenAt":"2026-03-0${day}T09:00:00Z"$more}"""
        val reference = ""","isReference":true"""
        val input = """{"propagations":[{"id":"${id(1)}","coverPhotoId":"${id(3)}"}],"photos":[
            ${photo(2, 1, "")},${photo(3, 2, reference)},${photo(4, 3, ""","description":"In a shop"$reference""")},
            ${photo(5, 4, """$reference,"deletedAt":"2026-04-08T00:00:00Z"""")}]}"""
        val store = TodayStore(spell(Json.parseToJsonElement(input).jsonObject))
        val row = PropagationLoader(store, store.space, TimeZone.UTC).load(LocalDate(2026, 4, 9), "en").filter(Progress.All).single()
        assertEquals(listOf(id(2)), row.photos.map { it.id })
        assertEquals(id(2), row.cover?.id)
        assertEquals(listOf(id(4), id(3)), row.references.map { it.id })
        assertEquals("In a shop", row.references.first().description)
    }

    @Test
    fun aDeleteInAnotherSpellingIsLeftOutOfTheListAndTheHistory() = runTest {
        val id = "abcdef00-1234-4567-89ab-000000000001"
        val other = "abcdef00-1234-4567-89ab-000000000002"
        val gone = """"deletedAt":null,"DeletedAt":"2026-04-08T00:00:00Z""""
        val input = """
            {
              "propagations":[{"id":"$id","nickname":"Paper cutting"},{"id":"$other","nickname":"Gone",$gone}],
              "photos":[{"id":"$other","subjectId":"$id","subjectType":"Propagation",$gone}],
              "timeline":[{"id":"$other","subjectId":"$id","subjectType":"Propagation","kind":"Note","text":"Gone",
                "occurredAt":"2026-04-04T09:00:00Z",$gone}],
              "propagationCareLogs":[{"id":"$other","propagationId":"$id","occurredOn":"2026-04-07",$gone}]
            }
        """
        val store = TodayStore(Json.parseToJsonElement(input).jsonObject)
        val loader = PropagationLoader(store, store.space, TimeZone.UTC)
        val row = loader.load(LocalDate(2026, 4, 9), "en").filter(Progress.All).single()
        assertEquals(id, row.id)
        assertTrue(row.photos.isEmpty())
        val history = loader.history(row)
        assertTrue(history.entries.isEmpty())
        assertTrue(history.care.isEmpty())
    }
}

/** The same vectors with every field name spelled another way, so a read by an exact name shows. */
class RespelledPropagationListTest : PropagationListTest() {
    override fun spell(rows: JsonObject) = rows.respelledRows()
}
