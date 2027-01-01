package app.stikling.core.plants

import app.stikling.core.care.CareKind
import app.stikling.core.care.WateringForm
import app.stikling.core.model.TimelineEvent
import app.stikling.core.care.TimelineKind
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordOwner
import app.stikling.core.timeline.MentionReader
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.HarvestUnit
import app.stikling.core.today.TodayStore
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import app.stikling.core.storedRecord
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

open class PlantPageTest {
    /** Whether the stored records have their fields spelled another way. */
    protected open val respelled = false

    private val rows = mutableMapOf<String, MutableList<String>>()
    @Test
    fun wickReadingNeedsBothWaterAndALiveReferencedOuterPot() = runTest {
        put("pots", 8, """"name":"Reservoir pot"""")
        put("pots", 9, """"deletedAt":"2026-03-04T00:00:00Z"""")
        val wet = """"waterInOuterPot":true,"outerPotWatering":"Wick""""
        val pot = """"outerPotId":"${id(8)}""""
        put("plants", 1, "$pot,$wet")
        put("plants", 2, """$pot,$wet,"WaterInOuterPot":false""")
        put("plants", 3, """"outerPotId":"${id(9)}",$wet""")
        put("plants", 4, """$pot,"waterInOuterPot":true""")
        put("plants", 5, """$pot,$wet,"OuterPotWatering":"FutureValue"""")
        put("plants", 6, """"outerPotId":"${id(7)}",$wet""")
        put("plants", 7, """$pot,"waterInOuterPot":true,"OuterPotWatering":0""")
        val reader = plantReader()
        for (role in CollectionRole.entries) for (n in 1..7) {
            val read = assertNotNull(reader.page(id(n), "en", me, role, LocalDate(2026, 12, 17)))
            assertEquals(n in setOf(1, 7), read.wickInOuterPot, "$role: plant $n")
        }
    }

    private val me = id(900)
    private fun id(n: Int) = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private fun put(kind: String, n: Int, fields: String) {
        rows.getOrPut(kind) { mutableListOf() } += """{"id":"${id(n)}",$fields}"""
    }
    private fun care(n: Int, day: String, fields: String) =
        put("careLogs", n, """"plantId":"${id(1)}","occurredOn":"$day","createdAt":"${day}T0$n:00:00Z","createdBy":"$me",$fields""")
    private fun entry(n: Int, at: String, fields: String) =
        put("timeline", n, """"subjectType":"Plant","subjectId":"${id(1)}","occurredAt":"$at","createdAt":"$at","createdBy":"$me",$fields""")

    private fun plantReader(): PlantReader {
        val empty = TodayStore(JsonObject(emptyMap()))
        val store = object : RecordStore by empty {
            override suspend fun list(space: RecordSpace, kind: String) =
                rows[kind].orEmpty().map { storedRecord(space, kind, it, respelled) }
            override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
                list(space, kind).filter { it.key.id in ids }
        }
        return PlantReader(store, empty.space, TimeZone.UTC)
    }

    private suspend fun page(role: CollectionRole = CollectionRole.Editor, person: String = me): PlantPage? {
        return plantReader().page(id(1), "en", person, role, LocalDate(2026, 12, 17))
    }

    @Test
    fun waterInAboutComesOnlyFromTheOpenPlantInEitherLanguage() = runTest {
        put("plants", 1, """"waterType":"Tap"""")
        put("plants", 2, """"waterType":"Demineralised"""")
        put("plants", 3, """"waterType":"Rain"""")
        put("plants", 4, """"nickname":"Unspecified"""")
        val read = plantReader()
        for (language in listOf("da", "en")) {
            for ((n, expected) in listOf(3 to PlantWater.Rain, 4 to null, 2 to PlantWater.Demineralised,
                1 to PlantWater.Tap, 3 to PlantWater.Rain)) {
                val opened = assertNotNull(read.page(id(n), language, me, CollectionRole.Viewer, LocalDate(2026, 12, 17)))
                assertEquals(id(n), opened.row.plant.id)
                assertEquals(expected, opened.waterType)
            }
        }
    }

    @Test
    fun waterWithoutAKnownStoredStringHasNoDetailOrFallback() = runTest {
        val tokens = listOf("null", "\"\"", "\"  \"", "\"Pond\"", "\"rain\"", "2", "true", "[]", "{}", "\"19\"")
        tokens.forEachIndexed { index, token -> put("plants", index + 1, """"waterType":$token""") }
        val read = plantReader()
        tokens.forEachIndexed { index, token ->
            val opened = read.page(id(index + 1), "da", me, CollectionRole.Viewer, LocalDate(2026, 12, 17))
            assertNull(assertNotNull(opened, token).waterType, token)
        }
    }

    @Test
    fun waterReadsTheLastSpellingAndOnlyEnumsTheWebRecognizes() = runTest {
        put("plants", 1, """"waterType":"Tap","WaterType":" 2 """")
        put("plants", 2, """"waterType":"Rain","WaterType":"New value"""")
        put("plants", 3, """"waterType":"Tap, Demineralised"""")
        val read = plantReader()
        val actual = (1..3).map { n ->
            assertNotNull(read.page(id(n), "en", me, CollectionRole.Editor, LocalDate(2026, 12, 17))).waterType
        }
        assertEquals(listOf(PlantWater.Rain, null, PlantWater.Demineralised), actual)
    }

    @Test
    fun lastTakenIsCountedFromThisParentAndNotItsSeedsOrTheSameSplitTwice() = runTest {
        val today = LocalDate(2026, 12, 17)
        put("plants", 1, """"nickname":"Mother"""")
        fun batch(n: Int, date: String, extra: String, parent: Int = 1) =
            put("propagations", n, """"parentPlantId":"${id(parent)}","startedOn":"$date",$extra""")
        batch(2, "2026-12-17", """"type":"Seed","initialCount":30""")
        batch(3, "2025-12-17", """"initialCount":10""")
        batch(4, "2025-12-18", """"type":"Division","initialCount":5,"splitOffCount":2""")
        batch(5, "2026-12-15", """"initialCount":2,"stage":"Done"""")
        batch(6, "2026-12-16", """"initialCount":9,"deletedAt":"2026-12-17T00:00:00Z"""")
        batch(7, "2026-12-17", """"initialCount":12""", parent = 99)
        assertEquals(PlantPage.LastTaken(LocalDate(2026, 12, 15), 5), page(CollectionRole.Viewer)!!.lastTaken(today))
    }

    @Test
    fun aPlantWithOnlySeedsHasNoLastTakenFactAndAnOldCuttingHasNoYearCount() = runTest {
        val today = LocalDate(2026, 12, 17)
        put("plants", 1, """"nickname":"Mother"""")
        put("propagations", 2, """"parentPlantId":"${id(1)}","type":"Seed","startedOn":"2026-12-17"""")
        assertNull(page()!!.lastTaken(today))
        put("propagations", 3, """"parentPlantId":"${id(1)}","startedOn":"2020-05-01"""")
        assertEquals(PlantPage.LastTaken(LocalDate(2020, 5, 1), 0), page()!!.lastTaken(today))
    }

    @Test
    fun aRepotMarkerOpensTheCareRowThatTheRealPlantDiaryKeeps() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        care(2, "2026-12-10", """"kind":"Repotted"""")
        entry(3, "2026-12-10T02:00:00Z", """"kind":"Change","text":"Repotted","lines":[{"key":"Care","args":[{"enum":"CareKind.Repotted"}]}]""")
        val diary = assertNotNull(page()).diary
        val ids = diary.flatMap { day -> day.entries.map { it.id } + day.lines.map { it.id } }.toSet()
        assertTrue(id(2) in ids)
        assertFalse(id(3) in ids, "the Care timeline line is not a second diary row")
        val reader = plantReader()
        val backing = object : RecordStore by reader.store {
            override suspend fun find(key: app.stikling.core.storage.RecordKey) =
                list(key.space, key.kind).firstOrNull { it.key == key }
        }
        val curve = assertNotNull(app.stikling.core.measurements.GrowthCurveLoader(backing, reader.space,
            app.stikling.core.storage.MainSpaces.person, TimeZone.UTC)
            .load(id(1), app.stikling.core.care.SubjectType.Plant, false, ids))
        assertEquals(id(2), curve.events.single().entryId, "the triangle must open the visible care row")
    }

    @Test
    fun aCrossWithNoSeedlingsOpensTheFamilyOfEitherParentForAnyReader() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        put("crosses", 2, """"podParentPlantId":"${id(88)}","pollenParentPlantId":"${id(1)}","deletedAt":"2026-12-17T09:00:00Z"""")
        put("crosses", 3, """"podParentPlantId":"${id(88)}","note":"${id(1)}"""")
        assertFalse(page(CollectionRole.Viewer)!!.hasFamily)
        put("crosses", 4, """"podParentPlantId":"${id(88)}","pollenParentPlantId":"${id(1)}"""")
        assertTrue(page(CollectionRole.Viewer)!!.hasFamily)
        assertTrue(page(CollectionRole.Helper)!!.hasFamily)
    }

    @Test
    fun familyLinkIncludesAParentWhoLivesElsewhereWithoutAddingHerToThePlantList() = runTest {
        put("plants", 1, """"nickname":"Fern","parentPlantId":"${id(2)}"""")
        put("plants", 2, """"nickname":"Mother","livesElsewhere":true""")

        assertEquals(listOf(id(1)), plantReader().load("en").rows.map { it.plant.id })
        assertEquals("Mother", page(CollectionRole.Viewer)!!.parent?.plant?.nickname)
        assertTrue(page(CollectionRole.Editor)!!.hasFamily)
    }

    @Test
    fun linkedSpotSavedViewAndProfileUseDifferentScopesAfterAPlaceMerge() = runTest {
        val room = id(2)
        val spot = id(3)
        val alias = id(4)
        put("places", 2, """"name":"Room"""")
        put("places", 3, """"name":"Shelf","roomId":"$room"""")
        put("places", 4, """"mergedIntoId":"$spot","deletedAt":"2026-12-01T10:00:00Z"""")
        put("plants", 1, """"nickname":"Child","placeId":"$alias","parentPlantId":"${id(6)}"""")
        put("plants", 6, """"nickname":"Parent","placeId":"$spot","tags":["rIbBoN"],"livesElsewhere":true""")
        put("plants", 7, """"nickname":"Shelf mate","placeId":"$spot"""")
        put("plants", 8, """"nickname":"Floor","placeId":"$room","tags":["FloorTag"]""")
        put("plants", 9, """"placeId":"$alias","status":"Died"""")
        put("plants", 11, """"tags":["Ghost"],"livesElsewhere":true,"deletedAt":"2026-12-01T10:00:00Z"""")
        put("savedViews", 10, """"name":"Ribbon shelf","filters":"room=$room&spot=$alias&tag=Ribbon"""")
        val reader = plantReader()
        val list = reader.load("en")
        val saved = PlantViews(reader.store.list(reader.space, "savedViews"), false).views.single()
        fun PlantList.ids(q: PlantQuery) = filter(q).map { it.plant.id }.toSet()

        // Plants → saved view: the stored alias still matches the selected chip, not a sibling or the away parent.
        val viewQuery = list.available(saved.filters)
        assertEquals(emptySet(), list.ids(viewQuery), "An away-only tag must not reveal untagged plants on the shelf")
        assertEquals(listOf("Ribbon"), viewQuery.tags)
        assertTrue(saved.matches(viewQuery, PlantDisplay()))
        assertEquals(listOf("FloorTag"), list.tags) // An unpicked away-only tag is not an ordinary choice.
        assertEquals(listOf("FloorTag", "Ribbon"), list.tagChoices(viewQuery.tags))
        val floorTags = list.available(PlantQuery(tags = listOf("floorTAG", "Ghost", "FLOORTAG"))).tags
        assertEquals(listOf("floorTAG"), floorTags)
        assertEquals(floorTags, list.tagChoices(floorTags)) // Same choice, checked in the saved spelling.
        // Show in Plants is a fresh active list, not the narrower saved view from the tab.
        val linked = list.available(PlantQuery(room = alias), linkedPlace = alias)
        assertEquals("room=$room&spot=$spot", linked.encode())
        assertEquals(linked, list.available(PlantQuery(), linkedPlace = spot))
        assertEquals(PlantQuery(room = room), list.available(PlantQuery(), linkedPlace = room))
        assertEquals(setOf(id(1), id(7)), list.ids(linked))
        assertEquals(setOf(id(1), id(7), id(8)), list.ids(PlantQuery(room = room)))
        assertEquals(id(6), page(CollectionRole.Viewer)?.parent?.plant?.id)
        assertTrue(id(6) !in list.ids(PlantQuery(status = PlantGroup.All)))

        // A refresh loses the place, not the explicit link. Ordinary saved views still drop a missing filter.
        rows.remove("places")
        put("places", 2, """"name":"Room"""")
        val refreshed = reader.load("en")
        assertTrue(refreshed.ids(refreshed.available(linked, linkedPlace = alias)).isEmpty())
        val after = refreshed.available(saved.filters)
        assertNull(after.spot)
        assertEquals(listOf("Ribbon"), after.tags)
        assertTrue(refreshed.ids(after).isEmpty())
        assertEquals(setOf(id(8)), refreshed.ids(after.copy(tags = emptyList())))
    }

    @Test
    fun familyLinkIncludesAChildWhoLivesElsewhereWithoutAddingItToThePlantList() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        put("plants", 2, """"nickname":"Child","parentPlantId":"${id(1)}","livesElsewhere":true""")

        assertEquals(listOf(id(1)), plantReader().load("en").rows.map { it.plant.id })
        assertEquals(listOf("Child"), page(CollectionRole.Helper)!!.youngPlants.map { it.plant.nickname })
        assertTrue(page(CollectionRole.Editor)!!.hasFamily)
    }

    @Test
    fun familyLinkIgnoresDeletedRelativesEvenIfTheyLiveElsewhere() = runTest {
        put("plants", 1, """"nickname":"Fern","parentPlantId":"${id(2)}","fromPropagationId":"${id(4)}"""")
        put("plants", 2, """"nickname":"Deleted mother","livesElsewhere":true,"deletedAt":"2026-12-17T09:00:00Z"""")
        put("plants", 3, """"nickname":"Deleted child","parentPlantId":"${id(1)}","deletedAt":"2026-12-17T09:00:00Z"""")

        assertEquals(listOf(id(1)), plantReader().load("en").rows.map { it.plant.id })
        put("plants", 4, """"nickname":"Not the source cutting"""")
        assertFalse(page(CollectionRole.Viewer)!!.hasFamily)
        put("propagations", 4, """"deletedAt":"2026-12-17T09:00:00Z"""")
        assertFalse(page(CollectionRole.Viewer)!!.hasFamily)
    }

    @Test
    fun switchingSpaceRereadsFamilyDiaryAndBacklinksEvenWhenAllTheirIdsAreReused() = runTest {
        val spaces = listOf("north", "south").map { RecordSpace(RecordOwner.Collection, it) }
        val records = spaces.flatMap { space ->
            fun record(kind: String, n: Int, fields: String) =
                storedRecord(space, kind, """{"id":"${id(n)}",$fields}""", respelled)
            listOf(
                record("plants", 1, """"nickname":"Focus","parentPlantId":"${id(2)}""""),
                record("plants", 2, """"nickname":"Mother ${space.id}","livesElsewhere":true"""),
                record("propagations", 2, """"nickname":"Cutting ${space.id}""""),
                record("timeline", 3, """"subjectId":"${id(1)}","kind":"Note","text":"Diary ${space.id}","occurredAt":"2026-03-01T10:00:00Z""""),
                record("timeline", 4, """"subjectId":"${id(2)}","subjectType":"Propagation","kind":"Note","text":"@Focus ${space.id}",
                    "occurredAt":"2026-03-02T10:00:00Z","mentions":[{"kind":"Plant","id":"${id(1)}","name":"Focus"}]"""),
            )
        }
        val store = object : RecordStore by TodayStore(JsonObject(emptyMap())) {
            override suspend fun list(space: RecordSpace, kind: String) = records.filter { it.key.space == space && it.key.kind == kind }
            override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
                list(space, kind).filter { it.key.id in ids }
        }
        for (space in spaces + spaces.first()) {
            val page = assertNotNull(PlantReader(store, space, TimeZone.UTC)
                .page(id(1), "en", me, CollectionRole.Viewer, LocalDate(2026, 3, 3)))
            assertEquals("Mother ${space.id}", page.parent?.plant?.nickname)
            assertEquals("Diary ${space.id}", (page.diary.single().entries.single() as DiaryNote).text)
            val tree = assertNotNull(PlantHistoryPages(store, space, TimeZone.UTC).family(id(1), "en"))
            assertEquals("Mother ${space.id}", tree.ancestors.single().plant.name)
            val backlink = MentionReader(store, space, TimeZone.UTC, "en") { "Pot" }.profile(id(1), emptyList()).notes.single()
            assertEquals("Cutting ${space.id}", backlink.source?.name)
            assertEquals("@Focus ${space.id}", backlink.snippet)
        }
    }

    @Test
    fun viewerReadsTypedHistoryLinksWithoutMixingInTheCuttingWithTheSameId() = runTest {
        put("plants", 1, """"nickname":"Focal plant"""")
        put("propagations", 1, """"nickname":"Different cutting"""")
        val at = "2026-03-01T10:00:00Z"
        fun link(n: Int, fields: String) = entry(n, at, """"kind":"Created","text":"History $n",$fields""")
        link(10, """"relatedId":"${id(2)}","relatedType":0""")
        link(11, """"relatedId":"${id(2)}","relatedType":"pRoPaGaTiOn"""")
        link(12, """"relatedId":"${id(2)}"""")
        link(13, """"relatedId":"${id(2)}","relatedType":"Plant","pestCaseId":"${id(5)}"""")
        link(14, """"relatedId":"${id(2)}","relatedType":"Plant","pestCaseId":"${id(6)}"""")
        put("pestCases", 5, """"pest":"Thrips"""")
        put("pestCases", 6, """"pest":"Thrips","deletedAt":"$at"""")
        put("timeline", 15, """"subjectType":"Propagation","subjectId":"${id(1)}","kind":"Note","occurredAt":"$at","text":"Only on the cutting"""")
        val entries = page(CollectionRole.Viewer)!!.diary.single().entries.filterIsInstance<DiaryNote>()
        assertEquals(mapOf(
            id(10) to DiaryLink(DiaryLinkKind.Plant, id(2)),
            id(11) to DiaryLink(DiaryLinkKind.Propagation, id(2)),
            id(12) to DiaryLink(DiaryLinkKind.Propagation, id(2)),
            id(13) to DiaryLink(DiaryLinkKind.PestCase, id(5)),
            id(14) to DiaryLink(DiaryLinkKind.Plant, id(2)),
        ), entries.associate { it.id to it.link })
        assertTrue(entries.none { it.canChange })
    }

    @Test
    fun aPodParentNeedsNoDirectParentOfItsOwnToHaveAFamily() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        put("crosses", 2, """"podParentPlantId":"${id(1)}","pollenParentName":"Outside"""")
        assertTrue(page()!!.hasFamily)
    }

    @Test
    fun theLastSpellingOfTheCareKindAndMoistureWins() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        care(2, "2026-12-10", """"kind":"Watered"""")
        care(3, "2026-12-12", """"kind":"Watered","Kind":9,"moisture":1,"Moisture":4""")

        val page = page()!!
        assertEquals(4, page.lastReading?.moisture)
        assertEquals(id(2), page.lastWatering?.id)
    }

    @Test
    fun careLogsWithImportedNamesAreReadAsTheWebReadsThem() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        care(2, "2026-12-10", """"kind":"Watered"""")
        care(3, "2026-12-12", """"kind":"Watered","DeletedAt":"2026-12-12T09:00:00Z"""")
        put("careLogs", 4, """"PlantId":"${id(1)}","OccurredOn":"2026-12-11","Kind":"Harvested","OwnKindId":"${id(60)}","HarvestAmount":2""")

        val page = page()!!
        val logged = page.diary.flatMap { it.entries }.filterIsInstance<DiaryCare>()
        assertEquals(id(2), page.lastWatering?.id)
        assertEquals(setOf(id(2), id(4)), logged.map { it.id }.toSet())
        val harvest = logged.single { it.id == id(4) }
        assertEquals(id(60), harvest.ownKindId)
        assertEquals("2", harvest.harvestAmount)
    }

    @Test
    fun historyLinesWithImportedNamesAreReadAsTheWebReadsThem() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        entry(2, "2026-12-10T10:00:00Z", """"kind":"Note","text":"Gone","DeletedAt":"2026-12-11T09:00:00Z"""")
        put("timeline", 3, """"SubjectType":"Plant","SubjectId":"${id(1)}","OccurredAt":"2026-12-11T10:00:00Z","Kind":"Note","Text":"Here"""")

        val notes = page()!!.diary.flatMap { it.entries }.filterIsInstance<DiaryNote>()

        assertEquals(listOf(id(3)), notes.map { it.id })
        assertEquals("Here", notes.single().text)
    }

    @Test
    fun harvestUnitsUseTheWebsCaseSensitiveStringConverter() = runTest {
        val fields = listOf(
            """"harvestUnit":"1"""",
            """"harvestUnit":"Pieces","HARVESTUNIT":"pieces"""",
            """"HarvestUnit":1""",
            """"HARVESTUNIT":"Pieces"""",
        )
        val selected = fields.map { field ->
            rows.clear()
            put("plants", 1, """"nickname":"Fern"""")
            care(2, "2026-12-10", """"kind":"Harvested","harvestAmount":1,"harvestUnit":"Grams"""")
            care(3, "2026-12-12", """"kind":"Harvested","harvestAmount":2,$field""")
            page()!!.lastHarvestUnit
        }
        assertEquals(listOf(HarvestUnit.Pieces, HarvestUnit.Grams, HarvestUnit.Grams, HarvestUnit.Pieces), selected)
    }

    @Test
    fun aHarvestEnteredLaterOnTheSameCareDayChoosesTheUnit() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        for ((n, unit, written) in listOf(
            Triple(2, "Grams", "2026-12-10T16:00:00Z"),
            Triple(3, "Pieces", "2026-12-12T09:00:00Z"),
        )) {
            put("careLogs", n, """"plantId":"${id(1)}","occurredOn":"2026-12-10","createdAt":"$written","kind":"Harvested","harvestAmount":2,"harvestUnit":"$unit"""")
        }
        for (order in 1..2) {
            val page = page()!!
            assertEquals(HarvestUnit.Pieces, page.lastHarvestUnit)
            assertEquals(listOf(id(2), id(3)), page.diary.single().entries.map { it.id })
            rows.getValue("careLogs").reverse()
        }
    }

    @Test
    fun aMeterReadingStoredAsANumberStillAppearsAsAMeterReading() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        care(2, "2026-12-10", """"kind":"Watered"""")
        care(3, "2026-12-12", """"kind":9,"moisture":4""")

        val page = page()!!
        assertEquals(id(3), page.lastReading?.id)
        assertEquals(id(2), page.lastWatering?.id)
    }

    @Test
    fun onlyAHarvestCanChooseTheUnitForTheNextHarvest() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        care(2, "2026-12-10", """"kind":"Harvested","harvestAmount":2,"harvestUnit":"Pieces"""")
        care(3, "2026-12-12", """"kind":"Rotated","harvestUnit":"Grams"""")

        assertEquals(HarvestUnit.Pieces, page()!!.lastHarvestUnit)
    }

    @Test
    fun anOwnKindThatCountsAsWateringIsTheLastWatering() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        care(2, "2026-12-10", """"kind":"Watered"""")
        care(3, "2026-12-12", """"kind":"Watered","ownKindId":"${id(60)}","ownKindName":"Bottom watered"""")
        care(4, "2026-12-13", """"kind":"Rotated","ownKindId":"${id(61)}","ownKindName":"Misted"""")

        val last = page()!!.lastWatering!!
        assertEquals(id(3), last.id)
        assertFalse(last.isWatering)
    }

    @Test
    fun anOwnKindIsCalledByItsLastNameAlsoWhenRemoved() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        put("ownCareKinds", 60, """"name":"Showered"""")
        put("ownCareKinds", 61, """"name":"Polished","deletedAt":"2026-12-14T09:00:00Z"""")
        care(2, "2026-12-12", """"kind":"Rotated","ownKindId":"${id(60)}","ownKindName":"Misted"""")
        care(3, "2026-12-11", """"kind":"Rotated","ownKindId":"${id(61)}","ownKindName":"Dusted"""")
        put("ownCareKinds", 62, """"deletedAt":"2026-12-14T09:00:00Z"""")
        care(4, "2026-12-10", """"kind":"Rotated","ownKindId":"${id(62)}","ownKindName":"Wiped"""")

        val logged = page()!!.diary.flatMap { it.entries }.filterIsInstance<DiaryCare>()
        assertEquals(listOf("Showered", "Polished", null), logged.map { it.currentName })
        assertEquals(listOf<String?>("Misted", "Dusted", "Wiped"), logged.map { it.ownName })
    }

    @Test
    fun measurementsOfARemovedKindShowItsLastName() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        put("ownMeasureKinds", 60, """"name":"Knuder","deletedAt":"2026-12-14T09:00:00Z"""")
        put("ownMeasureKinds", 61, """"deletedAt":"2026-12-14T09:00:00Z"""")
        entry(2, "2026-12-10T10:00:00Z", """"kind":"Change","event":"Measured"""")
        for ((n, kind, name) in listOf(Triple(3, 60, "Nodes"), Triple(4, 61, "Spikes"))) {
            put("measurements", n, """"plantId":"${id(1)}","subjectType":"Plant","subjectId":"${id(1)}","entryId":"${id(2)}","ownKindId":"${id(kind)}","ownKindName":"$name","value":3""")
        }

        val note = page()!!.diary.flatMap { it.entries }.filterIsInstance<DiaryNote>().single()

        assertEquals(listOf<String?>("Knuder", "Spikes"), note.measures.map { it.name })
    }

    @Test
    fun aHarvestWithoutAUnitDoesNotChooseTheNextOne() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        care(2, "2026-12-10", """"kind":"Harvested","harvestAmount":2,"harvestUnit":"Pieces"""")
        care(3, "2026-12-12", """"kind":"Harvested","harvestAmount":5""")

        val page = page()!!
        assertEquals(HarvestUnit.Pieces, page.lastHarvestUnit)
        assertEquals(HarvestUnit.Grams, (page.diary.first().entries.single() as DiaryCare).harvestUnit)
    }

    @Test
    fun theDiaryGathersNotesPhotosCareAndHistoryByDate() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        put("photos", 30, """"subjectType":"Plant","subjectId":"${id(1)}","takenAt":"2026-12-10T09:00:00Z"""")
        put("photos", 31, """"subjectType":"Plant","subjectId":"${id(1)}","takenAt":"2026-12-10T09:00:00Z","isReference":true""")
        care(2, "2026-12-12", """"kind":"Watered"""")
        care(3, "2026-12-10", """"kind":"MoistureReading","moisture":4""")
        entry(10, "2026-12-12T08:00:00Z", """"kind":"Note","text":"New leaf","edits":[{"text":"Leaf","occurredAt":"2026-12-11T08:00:00Z"}]""")
        entry(11, "2026-12-10T09:00:00Z", """"kind":"Photo","photoIds":["${id(30)}"]""")
        entry(12, "2026-12-12T10:00:00Z", """"kind":"Change","text":"Moved to Hall","lines":[{"key":"MovedTo","args":[{"text":"Hall"}]}]""")
        entry(13, "2026-12-09T10:00:00Z", """"kind":"Photo","photoIds":["${id(31)}"]""")
        entry(14, "2026-12-08T10:00:00Z", """"kind":"Change","event":"Pest","pestCaseId":"${id(80)}","text":"Thrips found"""")

        val page = page()!!
        assertEquals(listOf(id(30)), page.row.pictures.map { it.id })
        assertEquals(listOf(id(31)), page.row.references.map { it.id })
        assertEquals(listOf("2026-12-12", "2026-12-10", "2026-12-08"), page.diary.map { it.day.toString() })
        val (first, second, third) = page.diary
        assertEquals(listOf(id(10), id(2)), first.entries.map { it.id })
        assertEquals(listOf("Moved to Hall"), first.lines.map { it.saved })
        val note = first.entries.first() as DiaryNote
        assertEquals("Leaf", note.earlier.single().text)
        assertTrue(note.canCorrect)
        assertEquals(listOf(id(11), id(3)), second.entries.map { it.id })
        assertEquals(id(30), (second.entries.first() as DiaryNote).photos.single().id)
        val pest = third.entries.single() as DiaryNote
        assertEquals(TimelineKind.Change to TimelineEvent.Pest, pest.kind to pest.event)
        assertTrue(pest.canChange && !pest.canCorrect)
        assertEquals(id(2), page.lastWatering?.id)
        assertEquals(4, page.lastReading?.moisture)
        assertEquals(0, page.unreadable)
    }

    @Test
    fun aNoteThatHasComeBackAndBeenDoneIsMarked() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        entry(10, "2025-12-17T08:00:00Z", """"kind":"Note","text":"Done","comesBackOn":"2026-12-17","cameBackDoneOn":"2026-12-17"""")
        entry(11, "2025-12-16T08:00:00Z", """"kind":"Note","text":"Waiting","comesBackOn":"2026-12-17"""")

        val notes = page()!!.diary.flatMap { it.entries }.filterIsInstance<DiaryNote>().associateBy { it.id }

        assertTrue(notes.getValue(id(10)).cameBack)
        assertFalse(notes.getValue(id(11)).cameBack)
    }

    @Test
    fun aPlantThatLivesWithSomeoneElseHasAPageWithoutBeingInTheList() = runTest {
        put("plants", 1, """"nickname":"Fern","livesElsewhere":true,"livesWith":" Grandma """")
        entry(10, "2026-12-12T08:00:00Z", """"kind":"Note","text":"New leaf"""")

        val page = page()!!
        assertEquals("Grandma", page.row.livesWith)
        assertFalse(page.row.active)
        assertEquals(listOf(id(10)), page.diary.single().entries.map { it.id })
        assertTrue(page.youngPlants.isEmpty())
    }

    @Test
    fun anUnreadableEntryIsCountedAndTheRestIsShown() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        care(2, "2026-12-12", """"kind":"Sung to","notes":"From a newer version"""")
        put("careLogs", 3, """"plantId":"${id(1)}","occurredOn":"someday","kind":"Watered"""")
        put("careLogs", 4, """"plantId":"${id(1)}","occurredOn":"2026-12-11","kind":"Fertilised","products":[{"name":"Mix","amount":{"odd":1}}]""")
        put("timeline", 10, """"subjectId":"${id(1)}","kind":"Note","text":"No date"""")
        put("pots", 50, """"selfWatering":7""")
        put("problems", 60, """"subjectId":"${id(1)}","startedOn":"then"""")
        put("feeds", 70, """"name":"Broken","products":"none"""")

        val page = page()!!
        assertEquals(3, page.unreadable)
        val only = page.diary.single().entries.single() as DiaryCare
        assertNull(only.kind)
        assertEquals("From a newer version", only.notes)
        assertTrue(page.problems.isEmpty() && page.choices.feeds.isEmpty())
    }

    @Test
    fun careThatIsAlsoInTheHistoryIsShownOnce() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        care(2, "2026-12-12", """"kind":"Repotted"""")
        fun line(n: Int, at: String, kind: String) = entry(n, at, """"kind":"Change","text":"$kind","lines":[{"key":"Care","args":[{"enum":"CareKind.$kind"}]}]""")
        line(10, "2026-12-12T02:00:01Z", "Repotted")
        line(11, "2026-12-12T02:00:01Z", "Pruned")
        line(12, "2026-12-12T03:00:00Z", "Repotted")

        assertEquals(listOf(id(12), id(11)), page()!!.diary.single().lines.map { it.id })
    }

    @Test
    fun aHelperChangesOnlyTheirOwnNotesAndCareAndAViewerNothing() = runTest {
        // What a helper may change goes by the exact names, as the server checks them
        if (respelled) return@runTest
        put("plants", 1, """"nickname":"Fern"""")
        care(2, "2026-12-12", """"kind":"Watered"""")
        entry(10, "2026-12-12T08:00:00Z", """"kind":"Note","text":"Mine"""")
        entry(11, "2026-12-12T07:00:00Z", """"kind":"Photo","text":"A photo"""")

        suspend fun changeable(role: CollectionRole, person: String = me) =
            page(role, person)!!.diary.single().entries.filter { it.canChange }.map { it.id }.toSet()
        assertEquals(setOf(id(2), id(10)), changeable(CollectionRole.Helper))
        assertEquals(emptySet(), changeable(CollectionRole.Helper, id(901)))
        assertEquals(emptySet(), changeable(CollectionRole.Viewer))
        assertEquals(setOf(id(2), id(10), id(11)), changeable(CollectionRole.Editor, id(901)))
    }

    @Test
    fun thePageKnowsTheFamilyTheProblemsAndWhatCareCanBeGiven() = runTest {
        put("plants", 1, """"nickname":"Fern","medium":"Leca","parentPlantId":"${id(4)}","fromPropagationId":"${id(41)}","attention":{"reason":"Drooping","since":"2026-12-01"}""")
        put("plants", 4, """"nickname":"Mother"""")
        put("plants", 5, """"nickname":"Child","parentPlantId":"${id(1)}"""")
        put("propagations", 40, """"nickname":"Cutting","parentPlantId":"${id(1)}"""")
        put("propagations", 41, """"nickname":"Origin","parentPlantId":"${id(4)}"""")
        put("problems", 60, """"subjectId":"${id(1)}","startedOn":"2026-12-02","signs":["Drooping"]""")
        put("problems", 61, """"subjectId":"${id(1)}","startedOn":"2026-11-02","closedOn":"2026-11-20"""")
        put("pestCases", 80, """"pest":"Thrips","scope":"PickedPlants","plantIds":["${id(1)}"],"startedOn":"2026-12-01"""")
        put("pestCases", 81, """"pest":"Scale","scope":"PickedPlants","plantIds":["${id(4)}"],"startedOn":"2026-12-01"""")
        put("pestCases", 82, """"pest":"Aphids","scope":"Everywhere","status":"Resolved","startedOn":"2026-12-01"""")
        put("pestTreatments", 90, """"caseId":"${id(82)}","occurredOn":"2026-12-10","daysBeforeEating":7""")
        put("pestTreatments", 91, """"caseId":"${id(81)}","occurredOn":"2026-12-10","daysBeforeEating":70""")
        put("pestTreatments", 92, """"caseId":"${id(80)}","occurredOn":"2026-12-10","daysBeforeEating":70,"skipped":true""")
        put("pestTreatments", 93, """"plantId":"${id(1)}","kind":"Checked","occurredOn":"2026-12-09"""")
        put("products", 20, """"name":"Silica","defaultDose":0.5,"unit":"Millilitres"""")
        put("feeds", 21, """"name":"Aroid feed","products":[{"productId":"${id(20)}","name":"Old name","amount":2}]""")
        put("ownCareKinds", 22, """"name":"Misted"""")
        care(2, "2026-12-12", """"kind":"Harvested","harvestAmount":3,"harvestUnit":"Pieces"""")

        val page = page()!!
        assertEquals(WateringForm.Reservoir, page.form)
        assertEquals("Drooping", page.attention?.reason)
        assertEquals(listOf("Mother", "Origin"), listOf(page.parent?.plant?.nickname, page.cameFrom?.propagation?.nickname))
        assertEquals(listOf("Child"), page.youngPlants.map { it.plant.nickname })
        assertEquals(listOf("Cutting"), page.propagations.map { it.propagation.nickname })
        assertEquals(listOf(id(60)), page.problems.map { it.id })
        assertEquals(listOf(id(80)), page.pests.map { it.id })
        assertEquals(LocalDate(2026, 12, 9), page.lastChecked)
        assertEquals("Silica", page.choices.feeds.single().doses.single()["name"]?.let { (it as JsonPrimitive).content })
        assertEquals(CareDose("Silica", "0.5", "Millilitres", "1", "Litres"), CareDose.of(page.choices.products.single().doses.single()))
        assertEquals("Misted", page.choices.ownKinds.single().name)
        assertEquals(HarvestUnit.Pieces, page.lastHarvestUnit)
        // The wait runs from the treatment until the day before it ends, also after the pests are gone
        assertEquals(LocalDate(2026, 12, 17), page.choices.waitUntil(LocalDate(2026, 12, 16)))
        assertNull(page.choices.waitUntil(LocalDate(2026, 12, 17)))
        assertNull(page.choices.waitUntil(LocalDate(2026, 12, 9)))
    }

    @Test
    fun aDeletedPlantHasNoPage() = runTest {
        put("plants", 1, """"nickname":"Fern","deletedAt":"2026-12-01T10:00:00Z"""")
        assertNull(page())
    }
    @Test
    fun aHistoryEntryKeepsItsLines() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        entry(2, "2026-12-10T10:00:00Z", """"kind":"Change","text":"Placed in Window","lines":[{"key":"PlacedIn","args":[{"text":"Window"}]}]""")

        val line = page()!!.diary.flatMap { it.lines }.single().lines.single()

        assertEquals(JsonPrimitive("PlacedIn"), line["key"])
        assertEquals(JsonPrimitive("Window"), line.getValue("args").jsonArray.single().jsonObject["text"])
    }

}

class RespelledPlantPageTest : PlantPageTest() {
    override val respelled = true
}
