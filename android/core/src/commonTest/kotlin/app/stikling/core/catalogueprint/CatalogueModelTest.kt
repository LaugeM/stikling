package app.stikling.core.catalogueprint

import app.stikling.core.model.NameQualifier
import app.stikling.core.model.Place
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.datetime.TimeZone
import kotlin.test.assertFailsWith
import app.stikling.core.model.PlantStatus
import app.stikling.core.today.Places
import kotlinx.datetime.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test

private val words = CatalogueWords(
    title = "Plant catalogue",
    noRoom = "No room",
    noGenus = "No genus",
    goneGroup = "Gone",
    nameUnknown = "Name unknown",
    nameNone = "Unnamed plant",
)

private fun plant(
    id: String,
    nickname: String? = null,
    genus: String? = null,
    species: String? = null,
    cultivar: String? = null,
    qualifier: NameQualifier? = null,
    note: String? = null,
    placeId: String? = null,
    status: PlantStatus = PlantStatus.Active,
    statusSince: LocalDate? = null,
    pottedWith: String? = null,
    livesElsewhere: Boolean = false,
    number: String? = null,
    acquiredOn: String? = null,
    price: String? = null,
    coverPhotoId: String? = null,
    deleted: Boolean = false,
) = CataloguePlant(
    id = id,
    nickname = nickname,
    genus = genus,
    species = species,
    cultivar = cultivar,
    nameQualifier = qualifier,
    nameNote = note,
    placeId = placeId,
    status = status,
    statusSince = statusSince,
    pottedWithPlantId = pottedWith,
    livesElsewhere = livesElsewhere,
    collectionNumber = number,
    acquiredOn = acquiredOn,
    pricePaid = price,
    coverPhotoId = coverPhotoId,
    isDeleted = deleted,
)

private fun place(id: String, name: String, roomId: String? = null, leftOn: LocalDate? = null) =
    Place(id = id, name = name, roomId = roomId, leftOn = leftOn)

class CatalogueModelTest {

    private val livingRoom = place("room-1", "Living room")
    private val kitchen = place("room-2", "Kitchen")
    private val shelf = place("spot-1", "Shelf", roomId = "room-1")
    private val places = Places(listOf(livingRoom, kitchen, shelf))

    @Test fun groupsByRoomWithSpotsUnderTheirRoom() {
        val plants = listOf(
            plant("p1", nickname = "Fern", placeId = "room-1"),
            plant("p2", nickname = "Basil", placeId = "spot-1"),
            plant("p3", nickname = "Cactus", placeId = "room-2"),
        )
        val view = CatalogueBuilder.build(plants, places, { null }, emptySet(),
            CatalogueChoices(), words, "en")
        assertEquals(listOf("Kitchen", "Living room"), view.groups.map { it.heading })
        assertEquals(listOf("Cactus"), view.groups[0].rows.map { it.name })
        assertEquals(listOf("Basil", "Fern"), view.groups[1].rows.map { it.name }.sorted())
    }

    @Test fun nullInAnOldRoundOrderNeverWidensThePrintedRoomToTheWholeCollection() {
        val room = "00000000-0000-4000-8000-000000000001"
        val spot = "00000000-0000-4000-8000-000000000002"
        val roomRow = RawRecord.read(MainSpaces.collection, "places",
            """{"id":"$room","name":"Exchange room","RoundOrder":[null,"$spot"],"future":{"x":7}}""")
        val spotRow = RawRecord.read(MainSpaces.collection, "places",
            """{"id":"$spot","name":"Shelf","roomId":"$room"}""")
        val list = listOf(plant("offer", nickname = "Offered", placeId = spot), plant("other", nickname = "Private"))
        for (language in listOf("en", "da")) {
            val places = cataloguePlaces(listOf(roomRow, spotRow), RecordReader(TimeZone.UTC))
            val view = CatalogueBuilder.build(list, places, { null }, emptySet(), CatalogueChoices(roomId = room), words, language)
            assertEquals(listOf("offer"), view.groups.flatMap { it.rows }.map { it.plantId })
            assertEquals("Exchange room", view.title)
        }
    }

    @Test fun anOldRoomWithANullNameKeepsItsIdAndDoesNotBlockAnotherRoomCatalogue() {
        val wanted = "00000000-0000-4000-8000-000000000031"
        val older = "00000000-0000-4000-8000-000000000033"
        val good = RawRecord.read(MainSpaces.collection, "places",
            """{"id":"$wanted","name":"Exchange room"}""")
        val oldJson = """{"id":"$older","name":"Old spelling","NAME":null,"roundOrder":[null],"future":[7]}"""
        val old = RawRecord.read(MainSpaces.collection, "places", oldJson)
        val rows = listOf(plant("offer", nickname = "Offered", placeId = wanted),
            plant("other", nickname = "Private", placeId = older))
        for (language in listOf("en", "da")) {
            val places = cataloguePlaces(listOf(good, old), RecordReader(TimeZone.UTC))
            assertEquals(setOf(wanted, older), places.currentRooms.map { it.id }.toSet())
            assertEquals("", places.find(older)?.name)
            assertEquals(emptyList(), places.find(older)?.roundOrder)
            val view = CatalogueBuilder.build(rows, places, { null }, emptySet(),
                CatalogueChoices(roomId = wanted), words, language)
            assertEquals(listOf("offer"), view.groups.flatMap { it.rows }.map { it.plantId })
            assertEquals("Exchange room", view.title)
            val otherView = CatalogueBuilder.build(rows, places, { null }, emptySet(),
                CatalogueChoices(roomId = older), words, language)
            assertEquals(listOf("other"), otherView.groups.flatMap { it.rows }.map { it.plantId })
        }
        assertEquals(oldJson, old.json)
    }

    @Test fun unreadableRoomRecordsBlockPrintingRatherThanSilentlyChangingTheScope() {
        val invalid = RawRecord.read(MainSpaces.collection, "places",
            """{"id":"00000000-0000-4000-8000-000000000001","name":"Room","outdoors":null}""")
        assertFailsWith<IllegalArgumentException> { cataloguePlaces(listOf(invalid), RecordReader(TimeZone.UTC)) }
    }

    @Test fun anUnreadableLivePlantNeverProducesAPartialPrintableCatalogue() {
        val known = RawRecord.read(MainSpaces.collection, "plants",
            """{"id":"00000000-0000-4000-8000-000000000001","nickname":"Known","tags":[null,"old"],"pricePaid":7.5,"future":[7]}""")
        val unknown = RawRecord.read(MainSpaces.collection, "plants",
            """{"id":"00000000-0000-4000-8000-000000000002","nickname":"Also mine","status":"future-status","pricePaid":100}""")
        val deleted = RawRecord.read(MainSpaces.collection, "plants",
            """{"id":"00000000-0000-4000-8000-000000000003","deletedAt":"2026-01-01T10:00:00Z"}""")
        val reader = RecordReader(TimeZone.UTC)
        assertEquals("7.5", cataloguePlants(listOf(known, deleted), reader).single().pricePaid)
        assertFailsWith<IllegalArgumentException> { cataloguePlants(listOf(known, unknown, deleted), reader) }
    }

    @Test fun groupsByGenusWithNullGenusLast() {
        val plants = listOf(
            plant("p1", genus = "monstera", species = "deliciosa"),
            plant("p2", genus = "Hoya", species = "carnosa"),
            plant("p3", nickname = "Mystery"),
        )
        val view = CatalogueBuilder.build(plants, places, { null }, emptySet(),
            CatalogueChoices(grouping = CatalogueGrouping.Genus), words, "en")
        assertEquals(listOf("Hoya", "Monstera", "No genus"), view.groups.map { it.heading })
    }

    @Test fun roomScopeIncludesSpotsAndIgnoresUnknownPlaceIds() {
        val plants = listOf(
            plant("p1", nickname = "Fern", placeId = "room-1"),
            plant("p2", nickname = "Basil", placeId = "spot-1"),
            plant("p3", nickname = "Cactus", placeId = "room-2"),
            plant("p4", nickname = "Unknown", placeId = "nonexistent"),
        )
        val view = CatalogueBuilder.build(plants, places, { null }, emptySet(),
            CatalogueChoices(roomId = "room-1"), words, "en")
        assertEquals(2, view.count)
        assertEquals("Living room", view.title)
        // An unknown place id lists everything when no room is picked
        val all = CatalogueBuilder.build(plants, places, { null }, emptySet(),
            CatalogueChoices(), words, "en")
        assertEquals(4, all.count)
    }

    @Test fun spotIdInChoicesStandsForItsRoom() {
        val plants = listOf(
            plant("p1", nickname = "Fern", placeId = "room-1"),
            plant("p2", nickname = "Basil", placeId = "spot-1"),
            plant("p3", nickname = "Cactus", placeId = "room-2"),
        )
        val view = CatalogueBuilder.build(plants, places, { null }, emptySet(),
            CatalogueChoices(roomId = "spot-1"), words, "en")
        assertEquals(2, view.count)
        assertEquals("Living room", view.title)
    }

    @Test fun gonePlantsFormTheirOwnGroupLastWhenIncluded() {
        val plants = listOf(
            plant("p1", nickname = "Fern"),
            plant("p2", nickname = "Old rose", status = PlantStatus.Died,
                statusSince = LocalDate(2024, 6, 12)),
            plant("p3", nickname = "Given fig", status = PlantStatus.GivenAway),
        )
        val without = CatalogueBuilder.build(plants, places, { null }, emptySet(),
            CatalogueChoices(), words, "en")
        assertEquals(1, without.count)
        assertEquals(2, without.goneLeftOut)
        assertEquals(0, without.goneListed)

        val with = CatalogueBuilder.build(plants, places, { null }, emptySet(),
            CatalogueChoices(includeGone = true), words, "en")
        assertEquals(3, with.count)
        assertEquals(2, with.goneListed)
        assertEquals(0, with.goneLeftOut)
        assertEquals("Gone", with.groups.last().heading)
        assertTrue(with.groups.last().isGone)
        assertEquals(listOf(PlantStatus.GivenAway, PlantStatus.Died), with.groups.last().rows.map { it.left })
    }

    @Test fun pottedWithAndLivesElsewhereAreNotInTheCollection() {
        val plants = listOf(
            plant("p1", nickname = "Fern"),
            plant("p2", nickname = "Pup", pottedWith = "p1"),
            plant("p3", nickname = "At grandma", livesElsewhere = true),
        )
        val view = CatalogueBuilder.build(plants, places, { null }, emptySet(),
            CatalogueChoices(), words, "en")
        assertEquals(1, view.count)
        assertEquals("Fern", view.groups[0].rows[0].name)
    }

    @Test fun deletedAndExamplePlantsAreExcluded() {
        val plants = listOf(
            plant("p1", nickname = "Fern"),
            plant("p2", nickname = "Deleted", deleted = true),
            plant("7db60cf3-d06e-457c-a97c-ff19251aa1a5", nickname = "Example mother"),
            plant("12144010-7f4f-46b1-a1d8-375e6e9f8b84", nickname = "Example young"),
        )
        val view = CatalogueBuilder.build(plants, places, { null }, emptySet(),
            CatalogueChoices(), words, "en")
        assertEquals(1, view.count)
        assertEquals("Fern", view.groups[0].rows[0].name)
    }

    @Test fun rowsSortByNumberThenNameThenId() {
        val plants = listOf(
            plant("p1", nickname = "Zebra", number = "10"),
            plant("p2", nickname = "Apple", number = "2"),
            plant("p3", nickname = "Banana", number = null),
            plant("p4", nickname = "Apple", number = "2"),
        )
        val view = CatalogueBuilder.build(plants, places, { null }, emptySet(),
            CatalogueChoices(), words, "en")
        val rows = view.groups[0].rows
        // Number 2 before 10, then by name, then by id; no number last
        assertEquals(listOf("p2", "p4", "p1", "p3"), rows.map { it.plantId })
    }

    @Test fun priceTotalsExcludeTheGoneGroup() {
        val plants = listOf(
            plant("p1", nickname = "Fern", price = "100.50"),
            plant("p2", nickname = "Basil", price = "25.25"),
            plant("p3", nickname = "No price"),
            plant("p4", nickname = "Gone", status = PlantStatus.Sold, price = "999"),
        )
        val view = CatalogueBuilder.build(plants, places, { null }, emptySet(),
            CatalogueChoices(showPrice = true, includeGone = true), words, "en")
        // Overall total is for plants in the collection only
        assertEquals("125.75", view.priceTotal)
        assertEquals(2, view.pricedCount)
        // The gone group has its own total
        val goneGroup = view.groups.last()
        assertTrue(goneGroup.isGone)
        assertEquals("999", goneGroup.priceTotal)
    }

    @Test fun referencePhotosAreNeverShownAsCovers() {
        val plants = listOf(
            plant("p1", nickname = "Fern", coverPhotoId = "ref-photo"),
            plant("p2", nickname = "Basil", coverPhotoId = "own-photo"),
        )
        val view = CatalogueBuilder.build(plants, places, { null },
            setOf("ref-photo"), CatalogueChoices(), words, "en")
        val rows = view.groups[0].rows.associateBy { it.name }
        assertNull(rows["Fern"]?.photoId)
        assertEquals("own-photo", rows["Basil"]?.photoId)
    }

    @Test fun photoAltFallsBackToThePlantName() {
        val plants = listOf(
            plant("p1", nickname = "Fern", coverPhotoId = "photo-1"),
            plant("p2", nickname = "Basil", coverPhotoId = "photo-2"),
        )
        val view = CatalogueBuilder.build(plants, places, { id ->
            if (id == "photo-1") "  A fern photo  " else null
        }, emptySet(), CatalogueChoices(), words, "en")
        val rows = view.groups[0].rows.associateBy { it.name }
        assertEquals("A fern photo", rows["Fern"]?.photoAlt)
        assertEquals("Basil", rows["Basil"]?.photoAlt)
    }

    @Test fun botanicalNameOnlyUnderANickname() {
        val withNick = plant("p1", nickname = "Big one", genus = "monstera", species = "deliciosa")
        val withoutNick = plant("p2", genus = "monstera", species = "deliciosa")
        val view = CatalogueBuilder.build(listOf(withNick, withoutNick), places, { null },
            emptySet(), CatalogueChoices(), words, "en")
        val rows = view.groups[0].rows.associateBy { it.plantId }
        assertEquals("Monstera deliciosa", rows["p1"]?.botanical)
        assertNull(rows["p2"]?.botanical)
        // Without a nickname the botanical name is the display name
        assertEquals("Monstera deliciosa", rows["p2"]?.name)
    }

    @Test fun nameFallbacksForUnknownAndMissingNames() {
        val unknown = plant("p1", qualifier = NameQualifier.Unknown)
        val none = plant("p2")
        val view = CatalogueBuilder.build(listOf(unknown, none), places, { null },
            emptySet(), CatalogueChoices(), words, "en")
        val names = view.groups[0].rows.map { it.name }.toSet()
        assertTrue("Name unknown" in names)
        assertTrue("Unnamed plant" in names)
    }

    @Test fun qualifierFormatsTheBotanicalName() {
        val cf = plant("p1", nickname = "A", genus = "Hoya", species = "carnosa",
            qualifier = NameQualifier.Cf)
        val sp = plant("p2", nickname = "B", genus = "Hoya", species = "carnosa",
            qualifier = NameQualifier.Sp)
        val cultivar = plant("p3", nickname = "C", genus = "Hoya", species = "carnosa",
            cultivar = "Krimson Queen")
        val view = CatalogueBuilder.build(listOf(cf, sp, cultivar), places, { null },
            emptySet(), CatalogueChoices(), words, "en")
        val botanicals = view.groups[0].rows.associateBy { it.plantId }.mapValues { it.value.botanical }
        assertEquals("Hoya cf. carnosa", botanicals["p1"])
        assertEquals("Hoya sp.", botanicals["p2"])
        assertEquals("Hoya carnosa 'Krimson Queen'", botanicals["p3"])
    }

    @Test fun placeNameUsesMiddleDotInsteadOfSlash() {
        val plants = listOf(
            plant("p1", nickname = "Fern", placeId = "spot-1"),
        )
        val view = CatalogueBuilder.build(plants, places, { null }, emptySet(),
            CatalogueChoices(), words, "en")
        assertEquals("Living room · Shelf", view.groups[0].rows[0].place)
    }

    @Test fun hundredsOfRowsBuildQuicklyAndCorrectly() {
        val rooms = (1..10).map { place("room-$it", "Room $it") }
        val manyPlaces = Places(rooms)
        val plants = (1..500).map { i ->
            plant("p$i", nickname = "Plant $i", genus = "Genus${i % 20}",
                placeId = "room-${(i % 10) + 1}", number = "$i",
                price = if (i % 3 == 0) "10.00" else null)
        }
        val start = kotlin.time.TimeSource.Monotonic.markNow()
        val view = CatalogueBuilder.build(plants, manyPlaces, { null }, emptySet(),
            CatalogueChoices(showPrice = true), words, "en")
        val elapsed = start.elapsedNow().inWholeNanoseconds
        assertEquals(500, view.count)
        assertEquals(10, view.groups.size)
        val expectedPriced = (1..500).count { it % 3 == 0 }
        assertEquals(expectedPriced, view.pricedCount)
        assertTrue(elapsed < 5_000_000_000L, "Build of 500 rows took ${elapsed / 1_000_000} ms")
    }

    @Test fun normalizeCodeTrimsLowercasesAndStripsHash() {
        assertEquals("117a", normalizeCode("  #117A "))
        assertEquals("117", normalizeCode("117"))
        assertNull(normalizeCode(""))
        assertNull(normalizeCode("  "))
        assertNull(normalizeCode(null))
    }

    @Test fun sortKeyOrdersByLeadingNumberThenText() {
        assertEquals(2 to "2", sortKey("2"))
        assertEquals(10 to "10", sortKey("#10"))
        assertEquals(Int.MAX_VALUE to "abc", sortKey("abc"))
        assertNull(sortKey(null))
        assertNull(sortKey(""))
    }

    @Test fun addDecAddsExactDecimalStrings() {
        assertEquals("125.75", addDec("100.50", "25.25"))
        assertEquals("0.3", addDec("0.1", "0.2"))
        assertEquals("2", addDec("1", "1"))
        assertEquals("100", addDec("99.99", "0.01"))
    }

    @Test fun genusOfCapitalizesAndLowercases() {
        assertEquals("Monstera", genusOf("monstera "))
        assertEquals("Hoya", genusOf("HOYA"))
        assertNull(genusOf(null))
        assertNull(genusOf("  "))
    }
}
