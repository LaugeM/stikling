package app.stikling.core.propagations

import app.stikling.core.storage.*
import app.stikling.core.storedRecord
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

class CuttingWebParityTest {
    private val fake = TodayStore(JsonObject(emptyMap()))
    private val rows = mutableMapOf<RecordKey, RawRecord>()
    private val store = object : RecordStore by fake {
        override suspend fun find(key: RecordKey) = rows[key]
        override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
            ids.mapNotNull { rows[RecordKey(space, kind, it)] }
        override suspend fun list(space: RecordSpace, kind: String) = rows.values.filter { it.key.space == space && it.key.kind == kind }
    }
    private val loader = PropagationLoader(store, fake.space, TimeZone.UTC)
    private fun id(n: Int) = "c0030000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private fun put(kind: String, n: Int, fields: String) {
        val raw = storedRecord(fake.space, kind, """{"id":"${id(n)}",$fields}""", false)
        rows[raw.key] = raw
    }
    private suspend fun current() = loader.load(LocalDate(2026, 9, 20), "en")

    @Test fun shiftSelectsInDisplayOrderButLabelsFollowVisibleChronologicalOrder() = runTest {
        put("propagations", 1, """"nickname":"Mint first","stage":"Rooted","startedOn":"2026-09-01"""")
        put("propagations", 2, """"nickname":"Mint trial","experiment":"Tray","startedOn":"2026-09-08"""")
        put("propagations", 3, """"nickname":"Fern","stage":"Started","startedOn":"2026-09-05"""")
        val list = current()
        val order = BatchRows(list.filter(Progress.Active), Progress.Active, "en").pickedOrder
        assertEquals(listOf(id(2), id(3), id(1)), order)
        val selected = pickCuttings(order, listOf(id(2)), id(2), id(1), true)
        val mint = BatchRows(list.filter(Progress.Active, "Mint"), Progress.Active, "en").pickedOrder
        assertEquals(listOf(id(1), id(2)), list.cuttingLabels(mint, selected))
        assertEquals(emptyList(), pickCuttings(order, selected, id(1), id(2), true))
        assertEquals(listOf(id(1)), pickCuttings(mint, emptyList(), id(3), id(1), true))
        assertEquals(selected, pickCuttings(mint, selected, id(2), id(3), true))
    }

    @Test fun onlyTheLiveTypedSourceCanSupplyTheActualPottedPlantsCover() {
        fun photo(n: Int, subject: Int, kind: String?, day: Int, extra: String = "") {
            val typed = kind?.let { ""","subjectType":"$it"""" }.orEmpty()
            put("photos", n, """"subjectId":"${id(subject)}"$typed,"takenAt":"2026-09-${day.toString().padStart(2, '0')}T08:00:00Z"$extra""")
        }
        photo(10, 1, "Propagation", 2)
        photo(11, 1, "Pot", 19)
        photo(12, 1, null, 18)
        photo(13, 1, "Plant", 17)
        photo(14, 2, "Propagation", 16)
        photo(15, 1, "Propagation", 15, ""","deletedAt":"2026-09-19T00:00:00Z"""")
        photo(16, 1, "Propagation", 14, ""","isReference":true""")
        photo(17, 1, "Propagation", 25)
        var n = 50
        val ctx = app.stikling.core.today.WriteContext(fake.space, kotlin.time.Instant.parse("2026-09-21T12:00:00Z"),
            TimeZone.UTC, null) { id(n++) }
        fun inherited(chosen: Int?): String? {
            val selected = chosen?.let { ""","coverPhotoId":"${id(it)}"""" }.orEmpty()
            put("propagations", 1, """"nickname":"Fictional mint","startedOn":"2026-09-01"$selected""")
            val batch = rows.getValue(RecordKey(fake.space, "propagations", id(1)))
            val result = PotUpWrites(ctx, app.stikling.core.sync.CollectionRole.Editor)
                .potUp(batch, PotUpRequest(1, LocalDate(2026, 9, 20), "Fictional child"),
                    emptyList(), rows.values.filter { it.key.kind == "photos" }, emptyList(), emptyList())
            val plant = result.filterIsInstance<app.stikling.core.today.RecordWrite.New>().map { it.record }.single { it.key.kind == "plants" }
            assertEquals(id(1), plant.data.id("fromPropagationId"))
            return plant.data.id("coverPhotoId")
        }
        for (wrong in listOf(null, 11, 12, 13, 14, 15, 16)) assertEquals(id(10), inherited(wrong))
        assertEquals(id(17), inherited(17)) // An explicitly selected own cover need not predate pot-up.
        rows.remove(RecordKey(fake.space, "photos", id(10)))
        assertNull(inherited(11))
    }

    @Test fun helperCareRowMatchesTheWriterEvenForPascalCaseOwnerAndNeverRemovesSomeoneElses() = runTest {
        put("propagations", 1, """"nickname":"Fictional mint","startedOn":"2026-09-01"""")
        for (n in listOf(3, 4)) put("propagationCareLogs", n, """"PropagationId":"${id(1)}","CreatedBy":"${id(n).uppercase()}",
            "Kind":"ChangedWater","OccurredOn":"2026-09-05"""")
        val helper = app.stikling.core.sync.CollectionRole.Helper
        val model = PropagationSheetLoader(store, fake.space, MainSpaces.person, TimeZone.UTC)
        val data = assertNotNull(model.load(id(1), helper, id(3), "en"))
        assertEquals(mapOf(id(3) to true, id(4) to false), data.care.associate { it.id to it.mayRemove })
        val ctx = app.stikling.core.today.WriteContext(fake.space, kotlin.time.Instant.parse("2026-09-06T12:00:00Z"),
            TimeZone.UTC, id(3)) { id(50) }
        assertTrue(PropagationCareWrites.delete(rows.getValue(RecordKey(fake.space, "propagationCareLogs", id(3))), helper, ctx).isNotEmpty())
        assertFailsWith<IllegalArgumentException> {
            PropagationCareWrites.delete(rows.getValue(RecordKey(fake.space, "propagationCareLogs", id(4))), helper, ctx)
        }
    }

    @Test fun existingContainerShowsAvailabilityForBatchesNotUnitsAndIgnoresFinishedOrDeletedCuttings() {
        put("pots", 8, """"name":"Rack cup","forPropagation":true,"owned":3""")
        put("propagations", 1, """"nickname":"Fictional A","initialCount":9,"containerPotId":"${id(8)}"""")
        put("propagations", 2, """"nickname":"Fictional B","container":" rack  CUP """")
        put("propagations", 3, """"stage":"Done","container":"Rack cup"""")
        put("propagations", 4, """"stage":"Failed","container":"Rack cup"""")
        put("propagations", 5, """"deletedAt":"2026-09-10T00:00:00Z","containerPotId":"${id(8)}"""")
        val form = assertNotNull(BatchFormLoader({ kind -> rows.values.filter { it.key.kind == kind } }, TimeZone.UTC)
            .load(BatchFormRequest(), app.stikling.core.sync.CollectionRole.Editor, LocalDate(2026, 9, 20), "en"))
        assertEquals(CuttingContainerUse("Rack cup", 3, 2), form.containerUse("rack  CUP"))
        assertEquals(1, form.containerUse("rack cup")?.free)
        assertTrue(form.matchingContainers("racK  cup").isEmpty())
        assertEquals(listOf("Rack cup"), form.matchingContainers("cup"))
        assertNull(form.containerUse("Unknown"))
    }

    @Test fun sizeUsesTheSourceContainerAndExactThresholdAndUsesOnlyItsOwnLivePotPhoto() = runTest {
        put("propagations", 1, """"nickname":"Fictional mint","container":"Old cup","containerPotId":"${id(2)}"""")
        put("pots", 2, """"forPropagation":true,"name":"Renamed cup","topCm":5.3""")
        put("pots", 3, """"group":"Inner","name":"Small pot","topCm":10.3,"coverPhotoId":"${id(7)}"""")
        put("pots", 4, """"group":"Standalone","name":"Large pot","topCm":10.3001""")
        put("pots", 5, """"group":"Outer","name":"Cover","topCm":15""")
        put("photos", 6, """"subjectType":"Pot","subjectId":"${id(3)}","takenAt":"2026-09-10T00:00:00Z"""")
        put("photos", 7, """"subjectType":"Plant","subjectId":"${id(3)}","takenAt":"2026-09-15T00:00:00Z"""")
        val data = assertNotNull(PropagationSheetLoader(store, fake.space, MainSpaces.person, TimeZone.UTC)
            .load(id(1), app.stikling.core.sync.CollectionRole.Editor, null, "en"))
        assertEquals(listOf(id(3), id(4)), data.pots.map { it.id })
        assertEquals(id(6), data.pots.first().picture?.id)
        assertEquals(listOf("Small pot"), data.potNames("en"))
        assertEquals(CuttingPotWidth("5.3", "10.3", false), data.widthChange(id(3)))
        assertTrue(assertNotNull(data.widthChange(id(4))).warn)
        assertNull(data.widthChange(id(5)))
    }

    @Test fun detailsResolveTheirOwnLiveSourceContainerAndSoilBatchWithoutSaving() = runTest {
        put("propagations", 1, """"nickname":"Fern","splitFromId":"${id(2)}","container":"Old glass","containerPotId":"${id(3)}",
            "soilMixId":"${id(4)}","soilBatchId":"${id(5)}","rootingAids":[1,"Cinnamon"],"traits":["Striped"],
            "arrivedIn":"Poor","arrivalProblems":["Pests","future"],"arrivalNote":"Parcel wet","unknown":{"v":1.00}""")
        put("propagations", 2, """"nickname":"Source fern"""")
        put("pots", 3, """"name":"New glass","forPropagation":true""")
        put("soilMixes", 4, """"name":"Porous","retiredOn":"2026-08-01","unit":"Parts","ingredients":[{"name":"Pumice","amount":2}]""")
        put("soilBatches", 5, """"soilMixId":"${id(4)}","mixedOn":"2026-07-12"""")
        val original = rows.toMap()
        suspend fun setup() = loader.history(assertNotNull(current().batch(id(1)))).profile.setup
        val facts = setup()
        assertEquals(id(2), facts.splitFromId)
        assertEquals("Source fern", facts.splitFromName)
        assertEquals("New glass", facts.container)
        assertEquals(MixChoice(id(4), "Porous", "2 × Pumice", true), facts.mix)
        assertEquals(LocalDate(2026, 7, 12), facts.mixedOn)
        assertEquals(listOf("RootingGel", "Cinnamon"), facts.rootingAids)
        assertEquals(listOf("Striped"), facts.traits)
        assertTrue(facts.poorArrival)
        assertEquals(listOf("Pests"), facts.arrivalProblems)
        assertEquals("Parcel wet", facts.arrivalNote)
        assertEquals(original, rows)

        put("propagations", 2, """"nickname":"Gone","deletedAt":"2026-09-05T00:00:00Z"""")
        put("pots", 3, """"name":"Gone","forPropagation":true,"deletedAt":"2026-09-05T00:00:00Z"""")
        put("soilBatches", 5, """"soilMixId":"${id(7)}","mixedOn":"2026-07-12"""")
        val after = setup()
        assertNull(after.splitFromId)
        assertNull(after.mixedOn)
        assertEquals("Old glass", after.container)
    }
}
